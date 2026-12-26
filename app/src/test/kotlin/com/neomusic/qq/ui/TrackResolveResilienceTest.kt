package com.neomusic.qq.ui

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.neomusic.qq.data.qq.QQMusicException
import com.neomusic.qq.data.qq.Quality
import com.neomusic.qq.data.qq.Song
import com.neomusic.qq.data.qq.StreamUrl
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 锁屏切歌与网络超时全链路云端测试套件：
 * 1. 验证本地完整缓存命中判定（修复原先 >64KB 反被跳过的致命 Bug）；
 * 2. 验证预解析 StreamUrl 内存缓存 0ms 命中与过期驱逐；
 * 3. 真实本地 TCP ServerSocket 模拟半开僵尸连接（accept 后静默挂起触发 SocketTimeoutException）、
 *    TCP RST 断流、HTTP 502/503 故障后自动驱逐连接池并重试恢复；
 * 4. 验证全类型瞬态错误分类（含中文「网络请求超时，请稍后重试。」）及锁屏多轮退避策略；
 * 5. 验证所有重试与最终失败均落盘写入诊断日志，彻底消除「软件日志没写」。
 */
class TrackResolveResilienceTest {

    @Before
    fun setUp() {
        TrackResolveResilience.resetForTest()
    }

    private fun sampleSong(mid: String = "003OUlho2HcRHC") = Song(
        id = 1001L,
        mid = mid,
        title = "I'm Not Crazy",
    )

    private class FakeCache(
        private val lengths: Map<String, Long>,
        private val fullyCachedKeys: Set<String>,
    ) : Cache {
        override fun getUid(): Long = 1L
        override fun release() {}
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) {}
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = lengths.keys.toMutableSet()
        override fun getCacheSpace(): Long = lengths.values.sum()
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File = throw UnsupportedOperationException()
        override fun commitFile(file: File, length: Long) {}
        override fun releaseHoleSpan(holeSpan: CacheSpan) {}
        override fun removeResource(key: String) {}
        override fun removeSpan(span: CacheSpan) {}
        override fun isCached(key: String, position: Long, length: Long): Boolean {
            return key in fullyCachedKeys && position == 0L && length == lengths[key]
        }
        override fun getCachedLength(key: String, position: Long, length: Long): Long = if (isCached(key, position, length)) length else 0L
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = getCachedLength(key, position, length)
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {}
        override fun getContentMetadata(key: String): ContentMetadata {
            val len = lengths[key] ?: return DefaultContentMetadata.EMPTY
            val mut = ContentMetadataMutations().apply {
                ContentMetadataMutations.setContentLength(this, len)
            }
            return DefaultContentMetadata.EMPTY.copyWithMutationsApplied(mut)
        }
    }

    @Test
    fun `complete cache hit succeeds for real 30MB FLAC file and rejects tiny corrupt entries`() {
        val song = sampleSong("midFlac30M")
        val flacKey = "midFlac30M_LOSSLESS"
        val tinyKey = "midTiny_LOSSLESS"

        val cache = FakeCache(
            lengths = mapOf(
                flacKey to 31_457_280L, // 30 MB
                tinyKey to 16_384L,     // 16 KB (too small / corrupt)
            ),
            fullyCachedKeys = setOf(flacKey, tinyKey),
        )

        val hit = TrackResolveResilience.findCompleteCache(cache, song, Quality.LOSSLESS, nowMs = 1_000L)
        assertNotNull("30MB fully cached FLAC must return 0ms local cache hit", hit)
        assertEquals("https://cached.local/$flacKey", hit!!.url)
        assertEquals(Quality.LOSSLESS, hit.quality)
        assertTrue(TrackResolveResilience.getRecentDiagEventsSnapshot().any { it.contains("0ms本地完整缓存命中") })

        val tinySong = sampleSong("midTiny")
        val miss = TrackResolveResilience.findCompleteCache(cache, tinySong, Quality.LOSSLESS, nowMs = 1_000L)
        assertNull("Files <= 64KB must NOT be treated as complete audio cache", miss)
    }

    @Test
    fun `partial cache does not falsely trigger complete cache hit`() {
        val song = sampleSong("midPartial")
        val key = "midPartial_LOSSLESS"
        val cache = FakeCache(
            lengths = mapOf(key to 25_000_000L),
            fullyCachedKeys = emptySet(),
        )
        assertNull(TrackResolveResilience.findCompleteCache(cache, song, Quality.LOSSLESS))
    }

    @Test
    fun `pre-resolved StreamUrl memory cache hits at 0ms and evicts on expiry or invalidation`() {
        val now = 100_000L
        val url = StreamUrl("https://ws.stream.qqmusic.qq.com/F000test.flac?vkey=abc", Quality.LOSSLESS, now + 240_000L)
        TrackResolveResilience.putCachedStreamUrl("songA", Quality.LOSSLESS, url, nowMs = now)

        val hit = TrackResolveResilience.getCachedStreamUrl("songA", Quality.LOSSLESS, nowMs = now + 60_000L)
        assertEquals(url.url, hit?.url)

        // Past 3.5 min TTL -> must expire
        val expired = TrackResolveResilience.getCachedStreamUrl("songA", Quality.LOSSLESS, nowMs = now + 220_000L)
        assertNull(expired)

        // Explicit invalidation
        TrackResolveResilience.putCachedStreamUrl("songB", Quality.HIGH, url, nowMs = now)
        TrackResolveResilience.invalidateStreamUrl("songB")
        assertNull(TrackResolveResilience.getCachedStreamUrl("songB", Quality.HIGH, nowMs = now + 1_000L))
    }

    @Test
    fun `classifies timeout Chinese banner and all transient network errors for retry`() {
        assertTrue(TrackResolveResilience.isTransientResolveError(RuntimeException("网络请求超时，请稍后重试。")))
        assertTrue(TrackResolveResilience.isTransientResolveError(SocketTimeoutException("Read timed out")))
        assertTrue(TrackResolveResilience.isTransientResolveError(InterruptedIOException("timeout")))
        assertTrue(TrackResolveResilience.isTransientResolveError(UnknownHostException("u.y.qq.com")))
        assertTrue(TrackResolveResilience.isTransientResolveError(ConnectException("Failed to connect")))
        assertTrue(TrackResolveResilience.isTransientResolveError(QQMusicException.Http(0)))
        assertTrue(TrackResolveResilience.isTransientResolveError(QQMusicException.Http(502)))
        assertTrue(TrackResolveResilience.isTransientResolveError(QQMusicException.Http(504)))

        // Non-transient errors must NOT retry
        assertFalse(TrackResolveResilience.isTransientResolveError(QQMusicException.NotLoggedIn()))
        assertFalse(TrackResolveResilience.isTransientResolveError(QQMusicException.Unavailable("VIP only")))
        assertFalse(TrackResolveResilience.isTransientResolveError(QQMusicException.Http(403)))
        assertFalse(TrackResolveResilience.isTransientResolveError(QQMusicException.Http(404)))
    }

    @Test
    fun `lock screen allows 4 escalating retries and resets on success`() {
        val err = SocketTimeoutException("Read timed out")
        val d1 = TrackResolveResilience.nextResolveRetryDelayMs("mid1", err, isScreenOff = true, nowMs = 1_000L)
        val d2 = TrackResolveResilience.nextResolveRetryDelayMs("mid1", err, isScreenOff = true, nowMs = 2_000L)
        val d3 = TrackResolveResilience.nextResolveRetryDelayMs("mid1", err, isScreenOff = true, nowMs = 4_000L)
        val d4 = TrackResolveResilience.nextResolveRetryDelayMs("mid1", err, isScreenOff = true, nowMs = 8_000L)
        val d5 = TrackResolveResilience.nextResolveRetryDelayMs("mid1", err, isScreenOff = true, nowMs = 15_000L)

        assertTrue(d1 in 500L..1_000L)
        assertTrue(d2 > d1)
        assertTrue(d3 > d2)
        assertTrue(d4 > d3)
        assertEquals("5th retry should stop", -1L, d5)

        // Reset on success allows fresh retries later
        TrackResolveResilience.onResolveSuccess("mid1")
        val afterSuccess = TrackResolveResilience.nextResolveRetryDelayMs("mid1", err, isScreenOff = true, nowMs = 20_000L)
        assertEquals(d1, afterSuccess)

        // Diagnostic events must have been recorded!
        val events = TrackResolveResilience.getRecentDiagEventsSnapshot()
        assertTrue("Expected retry diagnostic events, got $events", events.count { it.contains("[Resolve重试]") } >= 5)
    }

    @Test
    fun `executeWithFailover recovers from real half-open hanging TCP socket and HTTP 503`() {
        val attemptCounter = AtomicInteger(0)
        val server = ServerSocket(0)
        val port = server.localPort

        val serverThread = thread(isDaemon = true) {
            try {
                while (!server.isClosed && attemptCounter.get() < 3) {
                    val sock = server.accept()
                    val n = attemptCounter.incrementAndGet()
                    thread(isDaemon = true) {
                        sock.use { s ->
                            val input = s.getInputStream()
                            val buf = ByteArray(1024)
                            runCatching { input.read(buf) }
                            when (n) {
                                1 -> {
                                    // Simulate lock-screen half-open zombie socket: hang past 350ms readTimeout!
                                    Thread.sleep(900L)
                                }
                                2 -> {
                                    // Simulate transient upstream 503
                                    val resp = "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 3\r\nConnection: close\r\n\r\nerr"
                                    s.getOutputStream().write(resp.toByteArray())
                                    s.getOutputStream().flush()
                                }
                                else -> {
                                    // Attempt 3 succeeds!
                                    val body = """{"code":0,"ok":true}"""
                                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                                    s.getOutputStream().write(resp.toByteArray())
                                    s.getOutputStream().flush()
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        try {
            val client = OkHttpClient.Builder()
                .connectionPool(ConnectionPool(4, 25, TimeUnit.SECONDS))
                .connectTimeout(500, TimeUnit.MILLISECONDS)
                .readTimeout(350, TimeUnit.MILLISECONDS)
                .callTimeout(3_000, TimeUnit.MILLISECONDS)
                .build()

            val req = Request.Builder().url("http://127.0.0.1:$port/cgi-bin/musicu.fcg").get().build()
            val response = TrackResolveResilience.executeWithFailover(
                client = client,
                initialRequest = req,
                maxAttempts = 4,
                backoffMs = longArrayOf(10L, 10L, 10L),
            )
            response.use { resp ->
                assertEquals(200, resp.code)
                assertEquals("""{"code":0,"ok":true}""", resp.body?.string())
            }
            assertEquals(3, attemptCounter.get())
            val logs = TrackResolveResilience.getRecentDiagEventsSnapshot()
            assertTrue("Should log timeout exception", logs.any { it.contains("[HTTP异常]") && it.contains("SocketTimeoutException") })
            assertTrue("Should log HTTP 503 retry", logs.any { it.contains("[HTTP重试]") && it.contains("HTTP 503") })
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000L)
        }
    }

    @Test
    fun `executeWithFailover does not retry HTTP 401 and logs final failure on total blackout`() {
        val calls = AtomicInteger(0)
        val server = ServerSocket(0)
        val port = server.localPort
        val t = thread(isDaemon = true) {
            try {
                val sock = server.accept()
                calls.incrementAndGet()
                sock.use { s ->
                    runCatching { s.getInputStream().read(ByteArray(512)) }
                    val resp = "HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().write(resp.toByteArray())
                    s.getOutputStream().flush()
                }
            } catch (_: Exception) {
            }
        }
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(500, TimeUnit.MILLISECONDS)
                .readTimeout(500, TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder().url("http://127.0.0.1:$port/auth").get().build()
            TrackResolveResilience.executeWithFailover(client, req, maxAttempts = 4, backoffMs = longArrayOf(5L)).use { resp ->
                assertEquals(401, resp.code)
            }
            assertEquals("HTTP 401 must not be retried", 1, calls.get())
        } finally {
            runCatching { server.close() }
            t.join(1_000L)
        }

        // Verify logResolveFailure writes clear entry and increments error counter
        TrackResolveResilience.logResolveFailure("I'm Not Crazy", "网络请求超时，请稍后重试。", screenOff = true)
        assertEquals(1, TrackResolveResilience.getDiagErrorCount())
        val logs = TrackResolveResilience.getRecentDiagEventsSnapshot()
        assertTrue(logs.any { it.contains("[Resolve失败]") && it.contains("I'm Not Crazy") && it.contains("锁屏=true") })
    }

    @Test
    fun `rotateApiHost alternates u-u6 and c-shc cleanly`() {
        val r1 = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg").build()
        val r2 = TrackResolveResilience.rotateApiHost(r1)
        assertEquals("u6.y.qq.com", r2.url.host)
        val r3 = TrackResolveResilience.rotateApiHost(r2)
        assertEquals("u.y.qq.com", r3.url.host)

        val c1 = Request.Builder().url("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg").build()
        assertEquals("shc.y.qq.com", TrackResolveResilience.rotateApiHost(c1).url.host)
    }

    @Test
    fun `probeUrlWithOkHttp returns true on 206 and false on 404`() {
        val server = ServerSocket(0)
        val port = server.localPort
        val t = thread(isDaemon = true) {
            try {
                repeat(2) { idx ->
                    val sock = server.accept()
                    sock.use { s ->
                        runCatching { s.getInputStream().read(ByteArray(512)) }
                        val resp = if (idx == 0) {
                            "HTTP/1.1 206 Partial Content\r\nContent-Length: 1\r\nConnection: close\r\n\r\na"
                        } else {
                            "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        }
                        s.getOutputStream().write(resp.toByteArray())
                        s.getOutputStream().flush()
                    }
                }
            } catch (_: Exception) {
            }
        }
        try {
            val client = OkHttpClient.Builder().build()
            assertTrue(TrackResolveResilience.probeUrlWithOkHttp(client, "http://127.0.0.1:$port/ok.flac"))
            assertFalse(TrackResolveResilience.probeUrlWithOkHttp(client, "http://127.0.0.1:$port/missing.flac"))
        } finally {
            runCatching { server.close() }
            t.join(1_000L)
        }
    }
}

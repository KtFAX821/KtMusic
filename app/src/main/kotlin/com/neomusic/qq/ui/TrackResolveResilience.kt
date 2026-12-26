package com.neomusic.qq.ui

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import com.neomusic.qq.data.qq.IPv4FirstDns
import com.neomusic.qq.data.qq.QQMusicException
import com.neomusic.qq.data.qq.Quality
import com.neomusic.qq.data.qq.Song
import com.neomusic.qq.data.qq.StreamUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 锁屏切歌与音源解析高可用引擎：
 * 1. 修复本地完整缓存命中判定（contentLength > 64KB 且全部已缓存 -> 0ms 零网络请求直播）。
 * 2. 内存预解析 StreamUrl 缓存（NextSongPreCacheWorker 预解析下一首后，锁屏切歌直接 0ms 命中，
 *    即使音频尚未 100% 缓存完也无需在锁屏 Doze 窗口冷请求 API）。
 * 3. 连接池短保活 + 死连接瞬时驱逐 + u.y.qq.com <-> u6.y.qq.com 多主备切换重试，
 *    根治锁屏 3 分钟后复用 NAT 半开僵尸 socket 触发 15s readTimeout 报错。
 * 4. 覆盖全类型瞬态网络错误（含「网络请求超时」/SocketTimeoutException/5xx）的自动退避重试，
 *    锁屏期自动续期 WakeLock + WifiLock，避免切歌直接停在 03:23/03:23。
 * 5. 全链路写入软件诊断日志（PlaybackDiag），确保每一次重试、缓存命中与失败都可追溯。
 */
object TrackResolveResilience {
    internal const val MIN_COMPLETE_CACHE_BYTES = 65_536L
    private const val STREAM_URL_CACHE_MAX_ENTRIES = 64
    private const val STREAM_URL_SAFETY_MARGIN_MS = 20_000L
    private const val STREAM_URL_MAX_TTL_MS = 210_000L // 3.5 分钟
    private const val RETRY_WINDOW_MS = 90_000L
    private const val PRECACHE_RETRY_COOLDOWN_MS = 12_000L

    private data class CachedUrlEntry(
        val streamUrl: StreamUrl,
        val validUntilMs: Long,
    )

    private val urlCache = ConcurrentHashMap<String, CachedUrlEntry>()
    private val precacheLastFailMs = ConcurrentHashMap<String, Long>()

    // 切歌重试状态（按 songMid 追踪，避免 playToken 递增丢失计数）
    private val retryLock = Any()
    @Volatile
    private var lastRetrySongMid: String? = null
    @Volatile
    private var retryAttemptCount: Int = 0
    @Volatile
    private var lastRetryAtMs: Long = 0L

    // 内存诊断环（便于单元测试校验，同时镜像写入 APK 的 PlaybackDiag）
    private val recentDiagEvents = ArrayList<String>(64)
    private val diagErrorCounter = AtomicInteger(0)

    // 缓存反射方法，避免重复查找开销
    @Volatile
    private var diagResolved = false
    @Volatile
    private var playbackDiagAddEvent: java.lang.reflect.Method? = null
    @Volatile
    private var playbackDiagErrorCountField: java.lang.reflect.Field? = null
    @Volatile
    private var diagInterceptorPoolField: java.lang.reflect.Field? = null
    @Volatile
    private var diagInterceptorLastErrorField: java.lang.reflect.Field? = null

    /**
     * 修复后的完整本地缓存命中检查：
     * 仅当 contentLength > 64KB 且 [0, contentLength) 100% 落盘时返回 0ms 本地命中。
     */
    @JvmStatic
    fun findCompleteCache(
        cache: Cache?,
        song: Song?,
        quality: Quality?,
        nowMs: Long = System.currentTimeMillis(),
    ): StreamUrl? {
        if (cache == null || song == null || quality == null) return null
        val mid = song.mid
        if (mid.isEmpty()) return null
        return runCatching {
            for (q in quality.fallbacks) {
                val key = "${mid}_${q.name}"
                val meta = cache.getContentMetadata(key) ?: continue
                val contentLength = ContentMetadata.getContentLength(meta)
                if (contentLength > MIN_COMPLETE_CACHE_BYTES && cache.isCached(key, 0L, contentLength)) {
                    logDiag("Cache", "0ms本地完整缓存命中: $key (${contentLength / 1024}KB)")
                    return@runCatching StreamUrl(
                        url = "https://cached.local/$key",
                        quality = q,
                        expiresAt = nowMs + 3_600_000L,
                    )
                }
            }
            null
        }.getOrNull()
    }

    @JvmStatic
    fun putCachedStreamUrl(
        songMid: String?,
        quality: Quality?,
        streamUrl: StreamUrl?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (songMid.isNullOrEmpty() || quality == null || streamUrl == null) return
        if (streamUrl.url.isEmpty() || streamUrl.url.startsWith("https://cached.local/")) return
        val effectiveExpiry = minOf(
            streamUrl.expiresAt - STREAM_URL_SAFETY_MARGIN_MS,
            nowMs + STREAM_URL_MAX_TTL_MS,
        )
        if (effectiveExpiry <= nowMs + 5_000L) return
        if (urlCache.size >= STREAM_URL_CACHE_MAX_ENTRIES) {
            pruneExpiredUrls(nowMs)
            if (urlCache.size >= STREAM_URL_CACHE_MAX_ENTRIES) {
                urlCache.clear()
            }
        }
        val key = "${songMid}_${quality.name}"
        urlCache[key] = CachedUrlEntry(streamUrl, effectiveExpiry)
    }

    @JvmStatic
    fun getCachedStreamUrl(
        songMid: String?,
        quality: Quality?,
        nowMs: Long = System.currentTimeMillis(),
    ): StreamUrl? {
        if (songMid.isNullOrEmpty() || quality == null) return null
        val key = "${songMid}_${quality.name}"
        val entry = urlCache[key] ?: return null
        if (nowMs >= entry.validUntilMs) {
            urlCache.remove(key)
            return null
        }
        logDiag("Cache", "0ms预解析URL命中: $key")
        return entry.streamUrl
    }

    @JvmStatic
    fun invalidateStreamUrl(songMid: String?) {
        if (songMid.isNullOrEmpty()) return
        val prefix = "${songMid}_"
        val it = urlCache.keys.iterator()
        while (it.hasNext()) {
            if (it.next().startsWith(prefix)) it.remove()
        }
    }

    private fun pruneExpiredUrls(nowMs: Long) {
        val it = urlCache.entries.iterator()
        while (it.hasNext()) {
            if (nowMs >= it.next().value.validUntilMs) it.remove()
        }
    }

    /**
     * 判断音源解析异常是否为可恢复的瞬态网络错误。
     * 覆盖「网络请求超时，请稍后重试。」、HTTP 0/408/429/5xx、SocketTimeoutException、
     * InterruptedIOException、UnknownHostException、ConnectException 等。
     */
    @JvmStatic
    fun isTransientResolveError(error: Throwable?): Boolean {
        if (error == null) return false
        if (error is QQMusicException.NotLoggedIn || error is QQMusicException.Unavailable) {
            return false
        }
        if (error is QQMusicException.Http) {
            val s = error.status
            if (s == 0 || s == 408 || s == 429 || s >= 500) return true
            if (s in 400..499) return false
        }
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 6) {
            when (cur) {
                is SocketTimeoutException,
                is InterruptedIOException,
                is UnknownHostException,
                is ConnectException,
                is NoRouteToHostException,
                is IOException -> return true
            }
            val msg = cur.message.orEmpty()
            if (msg.isNotEmpty()) {
                if (msg.contains("HTTP 0") ||
                    msg.contains("超时") ||
                    msg.contains("连接中断") ||
                    msg.contains("无法连接") ||
                    msg.contains("DNS", ignoreCase = true) ||
                    msg.contains("resolve host", ignoreCase = true) ||
                    msg.contains("UnknownHost", ignoreCase = true) ||
                    msg.contains("timeout", ignoreCase = true) ||
                    msg.contains("timed out", ignoreCase = true) ||
                    msg.contains("reset by peer", ignoreCase = true) ||
                    msg.contains("unexpected end of stream", ignoreCase = true)
                ) {
                    return true
                }
            }
            cur = cur.cause
            depth += 1
        }
        return false
    }

    @JvmStatic
    fun maxResolveRetries(isScreenOff: Boolean): Int = if (isScreenOff) 4 else 3

    @JvmStatic
    fun retryDelayMs(attemptIndex: Int, isScreenOff: Boolean): Long {
        val base = when (attemptIndex) {
            0 -> 500L
            1 -> 1_200L
            2 -> 2_500L
            else -> 4_000L
        }
        return if (isScreenOff) base + 300L else base
    }

    /**
     * 决定 resolveAndPlay 失败后是否继续自动重试。
     * 返回 >= 0 表示应退避等待的毫秒数；返回 -1L 表示不再重试（非瞬态错误或已达最大重试次数）。
     */
    @JvmStatic
    fun nextResolveRetryDelayMs(
        songMid: String?,
        error: Throwable?,
        isScreenOff: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        if (!isTransientResolveError(error)) return -1L
        val mid = songMid.orEmpty()
        val attempt: Int
        synchronized(retryLock) {
            if (mid != lastRetrySongMid || nowMs - lastRetryAtMs > RETRY_WINDOW_MS) {
                lastRetrySongMid = mid
                retryAttemptCount = 0
            }
            val max = maxResolveRetries(isScreenOff)
            if (retryAttemptCount >= max) {
                return -1L
            }
            attempt = retryAttemptCount
            retryAttemptCount += 1
            lastRetryAtMs = nowMs
        }
        val delay = retryDelayMs(attempt, isScreenOff)
        invalidateStreamUrl(mid)
        evictSharedConnectionPool()
        LockScreenGuard.acquireTransitionWakeLock()
        val reason = error?.message ?: error?.javaClass?.simpleName ?: "unknown"
        logDiag(
            "Resolve重试",
            "第${attempt + 1}/${maxResolveRetries(isScreenOff)}次(${delay}ms) | $reason | 锁屏=$isScreenOff",
        )
        return delay
    }

    @JvmStatic
    fun onResolveSuccess(songMid: String?) {
        synchronized(retryLock) {
            if (songMid == null || songMid == lastRetrySongMid) {
                retryAttemptCount = 0
            }
        }
    }

    /**
     * 带连接池驱逐 + 主备域名切换（u.y.qq.com <-> u6.y.qq.com）+ 退避重试的同步 OkHttp 执行器。
     * 用于 BatchVkeyHelper 等关键音源解析请求，彻底消除锁屏半开僵尸连接导致的 15s 超时。
     */
    @JvmStatic
    @Throws(IOException::class)
    fun executeWithFailover(
        client: OkHttpClient,
        initialRequest: Request,
        maxAttempts: Int = 4,
        backoffMs: LongArray = longArrayOf(250L, 600L, 1_200L),
        sleepFn: (Long) -> Unit = { Thread.sleep(it) },
    ): Response {
        var req = initialRequest
        var lastIo: IOException? = null
        val total = maxAttempts.coerceAtLeast(1)

        for (attempt in 0 until total) {
            val host = req.url.host
            val t0 = System.nanoTime()
            try {
                val resp = client.newCall(req).execute()
                val code = resp.code
                if (code in 500..599 && attempt < total - 1) {
                    resp.close()
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                    logDiag("HTTP重试", "$host HTTP $code (${elapsedMs}ms) -> 第${attempt + 2}/$total 次")
                    evictPool(client)
                    req = rotateApiHost(req)
                    val delay = backoffMs.getOrElse(attempt) { backoffMs.lastOrNull() ?: 500L }
                    if (delay > 0L) runCatching { sleepFn(delay) }
                    continue
                }
                return resp
            } catch (e: IOException) {
                lastIo = e
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                IPv4FirstDns.markHostFailed(host)
                IPv4FirstDns.markIpFailed(e.message)
                evictPool(client)
                evictSharedConnectionPool()
                val screenOff = LockScreenGuard.isScreenOff()
                logDiag(
                    "HTTP异常",
                    "$host ${e.javaClass.simpleName}: ${e.message} (${elapsedMs}ms, 尝试${attempt + 1}/$total, 锁屏=$screenOff)",
                )
                if (attempt < total - 1) {
                    req = rotateApiHost(req)
                    val delay = backoffMs.getOrElse(attempt) { backoffMs.lastOrNull() ?: 500L }
                    if (delay > 0L) runCatching { sleepFn(delay) }
                }
            }
        }
        throw lastIo ?: IOException("All $total attempts failed for ${initialRequest.url.host}")
    }

    /**
     * 使用 OkHttp（带 IPv4FirstDns + NO_PROXY + 2.5s 超时）探测 Hi-Res URL 可达性，
     * 替代原本绕过 DNS 优化的原生 HttpURLConnection。
     */
    @JvmStatic
    fun probeUrlWithOkHttp(baseClient: OkHttpClient?, url: String): Boolean {
        return runCatching {
            val probeClient = (baseClient?.newBuilder() ?: OkHttpClient.Builder().dns(IPv4FirstDns()).proxy(Proxy.NO_PROXY))
                .connectTimeout(2_500, TimeUnit.MILLISECONDS)
                .readTimeout(2_500, TimeUnit.MILLISECONDS)
                .callTimeout(3_500, TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-0")
                .header("User-Agent", "QQMusic 14090008(android 10)")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                resp.code in 200..299
            }
        }.getOrDefault(false)
    }

    @JvmStatic
    fun rotateApiHost(request: Request): Request {
        val host = request.url.host
        val nextHost = when (host) {
            "u.y.qq.com" -> "u6.y.qq.com"
            "u6.y.qq.com" -> "u.y.qq.com"
            "c.y.qq.com" -> "shc.y.qq.com"
            "shc.y.qq.com" -> "c.y.qq.com"
            else -> return request
        }
        val newUrl = request.url.newBuilder().host(nextHost).build()
        return request.newBuilder().url(newUrl).build()
    }

    /**
     * 预缓存失败后判断是否允许清空 lastQueuedKey 以便下次心跳重试（带 12s 冷却防刷屏）。
     */
    @JvmStatic
    fun canRetryPrecache(key: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (key.isNullOrEmpty()) return false
        val prev = precacheLastFailMs[key] ?: 0L
        if (nowMs - prev < PRECACHE_RETRY_COOLDOWN_MS) return false
        precacheLastFailMs[key] = nowMs
        return true
    }

    @JvmStatic
    fun logResolveFailure(songTitle: String?, reason: String?, screenOff: Boolean = LockScreenGuard.isScreenOff()) {
        val detail = readLastHttpError()
        val msg = buildString {
            append("[Resolve失败] ")
            if (!songTitle.isNullOrBlank()) append(songTitle).append(" | ")
            append(reason ?: "未知错误")
            if (!detail.isNullOrBlank()) append(" | 底层=").append(detail)
            append(" | 锁屏=").append(screenOff)
        }
        diagErrorCounter.incrementAndGet()
        recordDiagRaw(msg, incrementApkErrorCount = true)
    }

    @JvmStatic
    fun logDiag(tag: String, message: String) {
        recordDiagRaw("[$tag] $message", incrementApkErrorCount = false)
    }

    internal fun getRecentDiagEventsSnapshot(): List<String> = synchronized(recentDiagEvents) {
        ArrayList(recentDiagEvents)
    }

    internal fun getDiagErrorCount(): Int = diagErrorCounter.get()


    @JvmStatic
    fun putCachedStreamUrl(songMid: String?, quality: Quality?, streamUrl: StreamUrl?) {
        putCachedStreamUrl(songMid, quality, streamUrl, System.currentTimeMillis())
    }

    @JvmStatic
    fun getCachedStreamUrl(songMid: String?, quality: Quality?): StreamUrl? {
        return getCachedStreamUrl(songMid, quality, System.currentTimeMillis())
    }

    @JvmStatic
    fun nextResolveRetryDelayMs(songMid: String?, error: Throwable?): Long {
        return nextResolveRetryDelayMs(songMid, error, LockScreenGuard.isScreenOff(), System.currentTimeMillis())
    }

    @JvmStatic
    @Throws(IOException::class)
    fun executeWithFailover(client: OkHttpClient, initialRequest: Request): Response {
        return executeWithFailover(
            client = client,
            initialRequest = initialRequest,
            maxAttempts = 4,
            backoffMs = longArrayOf(250L, 600L, 1_200L),
        )
    }

    @JvmStatic
    fun canRetryPrecache(key: String?): Boolean {
        return canRetryPrecache(key, System.currentTimeMillis())
    }

    @JvmStatic
    fun logResolveFailure(vm: AppViewModel?, reason: String?) {
        val title = runCatching { vm?.nowPlaying?.title }.getOrNull()
        logResolveFailure(title, reason, LockScreenGuard.isScreenOff())
    }

    /**
     * 在主线程异步延迟触发 resolveAndPlay(retry = true)，避免阻塞主线程，
     * 并在触发前校验 playToken 未被用户手动切歌覆盖。
     */
    @JvmStatic
    fun scheduleResolveRetry(vm: AppViewModel?, expectedToken: Int, delayMs: Long) {
        if (vm == null) return
        val runnable = Runnable {
            runCatching {
                val tokenField = AppViewModel::class.java.getDeclaredField("playToken").apply { isAccessible = true }
                val currentToken = tokenField.getInt(vm)
                if (currentToken != expectedToken) return@runCatching
                val m = AppViewModel::class.java.getDeclaredMethod("resolveAndPlay", Boolean::class.javaPrimitiveType).apply {
                    isAccessible = true
                }
                m.invoke(vm, true)
            }
        }
        val posted = runCatching {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(runnable, delayMs.coerceAtLeast(0L))
        }.getOrDefault(false)
        if (!posted) {
            runnable.run()
        }
    }

    internal fun resetForTest() {
        urlCache.clear()
        precacheLastFailMs.clear()
        synchronized(retryLock) {
            lastRetrySongMid = null
            retryAttemptCount = 0
            lastRetryAtMs = 0L
        }
        synchronized(recentDiagEvents) {
            recentDiagEvents.clear()
        }
        diagErrorCounter.set(0)
    }

    private fun evictPool(client: OkHttpClient) {
        runCatching { client.connectionPool.evictAll() }
    }

    private fun evictSharedConnectionPool() {
        ensureDiagReflection()
        runCatching {
            val pool = diagInterceptorPoolField?.get(null) as? okhttp3.ConnectionPool
            pool?.evictAll()
        }
    }

    private fun readLastHttpError(): String? {
        ensureDiagReflection()
        return runCatching {
            diagInterceptorLastErrorField?.get(null) as? String
        }.getOrNull()
    }

    private fun recordDiagRaw(line: String, incrementApkErrorCount: Boolean) {
        synchronized(recentDiagEvents) {
            if (recentDiagEvents.size >= 64) {
                recentDiagEvents.removeAt(0)
            }
            recentDiagEvents.add(line)
        }
        ensureDiagReflection()
        runCatching {
            if (incrementApkErrorCount) {
                val f = playbackDiagErrorCountField
                if (f != null) {
                    val cur = f.getInt(null)
                    f.setInt(null, cur + 1)
                }
            }
            playbackDiagAddEvent?.invoke(null, line)
        }
    }

    private fun ensureDiagReflection() {
        if (diagResolved) return
        diagResolved = true
        runCatching {
            val cls = Class.forName("com.neomusic.qq.ui.PlaybackDiag")
            playbackDiagAddEvent = cls.getMethod("addEvent", String::class.java)
            playbackDiagErrorCountField = cls.getField("errorCount")
        }
        runCatching {
            val cls = Class.forName("com.neomusic.qq.data.qq.DiagInterceptor")
            diagInterceptorPoolField = cls.getField("sPool")
            diagInterceptorLastErrorField = cls.getField("lastError")
        }
    }
}

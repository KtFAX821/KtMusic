package com.neomusic.qq.data.qq

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 防龟速 / 零卡顿容灾音频流 DataSource：
 * 1. 强制 HTTP/1.1 + 独立连接池（16 连接 / 3 分钟保活 / 每主机 12 并发），避免 HTTP/2 队头阻塞。
 * 2. IPv4 优先多协议 DNS + 4s 快速建连超时 + 12s 抗抖动读超时 + 无总时长 callTimeout 截断。
 * 3. open() 原地多 CDN 节点无缝容灾：建连超时/断流/5xx 时立即切往健康 IPv4 CDN 重试。
 * 4. read() 播放中途断流无缝断点续传：遇到 `ProtocolException: unexpected end of stream` /
 *    弱网闪断时，直接在原地按已读字节偏移 `Range: bytes=(pos+read)-...` 换节点续传，
 *    不抛致命错误给 ExoPlayer，消除 [Recovery] 1000ms 退避卡顿。
 * 5. 实时吞吐看门狗：连续 2 个 1.5s 窗口速度 < 96 KB/s 自动冷却慢节点并触发换源。
 */
@UnstableApi
class FastAudioDataSource(
    private val client: OkHttpClient,
    private val userAgent: String,
    private val referer: String,
) : BaseDataSource(/* isNetwork = */ true) {

    private var currentDataSpec: DataSpec? = null
    private var currentUri: Uri? = null
    private var currentHost: String? = null
    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var bytesReadSinceOpen: Long = 0L
    private var midStreamRetries: Int = 0
    private var opened = false

    private var windowStartMs: Long = 0L
    private var windowBytes: Long = 0L
    private var slowWindows: Int = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        currentDataSpec = dataSpec
        currentUri = dataSpec.uri
        bytesReadSinceOpen = 0L
        midStreamRetries = 0
        windowStartMs = SystemClock.elapsedRealtime()
        windowBytes = 0L
        slowWindows = 0

        val length = openStreamWithFailover(
            dataSpec = dataSpec,
            startPosition = dataSpec.position,
            requestedLength = dataSpec.length,
            preferredHost = dataSpec.uri.host,
            excludeHost = null,
        )
        opened = true
        transferStarted(dataSpec)
        return length
    }

    private fun openStreamWithFailover(
        dataSpec: DataSpec,
        startPosition: Long,
        requestedLength: Long,
        preferredHost: String?,
        excludeHost: String?,
    ): Long {
        val rawUrl = dataSpec.uri.toString()
        val parsedUrl = rawUrl.toHttpUrlOrNull()
        val initialHost = preferredHost ?: dataSpec.uri.host
        val candidateHosts = if (parsedUrl != null && !initialHost.isNullOrBlank()) {
            buildCandidateHosts(initialHost, excludeHost)
        } else {
            listOf(initialHost.orEmpty())
        }

        var lastIo: IOException? = null

        for (index in candidateHosts.indices) {
            val host = candidateHosts[index]
            val isLast = index == candidateHosts.lastIndex
            val targetUrl = if (parsedUrl != null && host.isNotEmpty() && !host.equals(parsedUrl.host, ignoreCase = true)) {
                parsedUrl.newBuilder().host(host).build().toString()
            } else {
                rawUrl
            }
            currentHost = host.ifEmpty { initialHost }

            val reqBuilder = Request.Builder().url(targetUrl)
            val ua = userAgent.trim()
            if (ua.isNotEmpty()) reqBuilder.header("User-Agent", ua)
            val ref = referer.trim()
            if (ref.isNotEmpty()) reqBuilder.header("Referer", ref)
            for ((k, v) in dataSpec.httpRequestHeaders) reqBuilder.header(k, v)
            if (startPosition > 0L || requestedLength != C.LENGTH_UNSET.toLong()) {
                val end = if (requestedLength != C.LENGTH_UNSET.toLong()) {
                    (startPosition + requestedLength - 1).toString()
                } else {
                    ""
                }
                reqBuilder.header("Range", "bytes=$startPosition-$end")
            }

            val resp = try {
                client.newCall(reqBuilder.build()).execute()
            } catch (e: IOException) {
                markCdnHostFailed(currentHost)
                IPv4FirstDns.markHostFailed(currentHost)
                IPv4FirstDns.markIpFailed(e.message)
                lastIo = e
                if (!isLast) continue
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e,
                    dataSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }

            val code = resp.code
            if (!resp.isSuccessful) {
                val retryableHttp = (code >= 500 || code == 408)
                if (retryableHttp) {
                    markCdnHostFailed(currentHost)
                    if (!isLast) {
                        runCatching { resp.close() }
                        continue
                    }
                }
                val headers = resp.headers.toMultimap()
                val msg = resp.message
                runCatching { resp.close() }
                throw HttpDataSource.InvalidResponseCodeException(
                    code,
                    msg,
                    null,
                    headers,
                    dataSpec,
                    ByteArray(0),
                )
            }

            // 若是中途断点续传（startPosition > 0），服务器必须返回 206 才是从断点开始，
            // 若返回 200（忽略了 Range）则不能错位拼接，直接关闭并抛异常交给上层重定位。
            if (startPosition > 0L && code == 200 && excludeHost != null) {
                runCatching { resp.close() }
                throw IOException("CDN host $currentHost ignored Range resume at $startPosition")
            }

            response = resp
            val body = resp.body
            inputStream = body?.byteStream()
            val contentLen = body?.contentLength() ?: C.LENGTH_UNSET.toLong()
            bytesRemaining = when {
                requestedLength != C.LENGTH_UNSET.toLong() -> requestedLength
                contentLen >= 0L -> contentLen
                else -> C.LENGTH_UNSET.toLong()
            }
            return bytesRemaining
        }

        throw HttpDataSource.HttpDataSourceException.createForIOException(
            lastIo ?: IOException("All CDN hosts failed for $rawUrl"),
            dataSpec,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(bytesRemaining, length.toLong()).toInt()
        }

        val read = readWithMidStreamResume(buffer, offset, toRead)
        if (read == -1) return C.RESULT_END_OF_INPUT
        bytesReadSinceOpen += read
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= read
        }
        bytesTransferred(read)

        // 实时吞吐看门狗：连续 2 个 1.5s 窗口速度 < 96 KB/s 且仍有剩余大块数据 -> 自动熔断换节点
        windowBytes += read
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - windowStartMs
        if (elapsed >= SPEED_WINDOW_MS) {
            val bps = (windowBytes * 1000L) / maxOf(1L, elapsed)
            val hasMoreData = bytesRemaining == C.LENGTH_UNSET.toLong() || bytesRemaining > MIN_REMAINING_FOR_FAILOVER
            if (isSlowThroughput(bps) && hasMoreData) {
                slowWindows += 1
                if (slowWindows >= MAX_SLOW_WINDOWS) {
                    val host = currentHost
                    markCdnHostFailed(host)
                    closeQuietly()
                    throw IOException("CDN host $host throttled (${bps / 1024} KB/s), switching host")
                }
            } else {
                slowWindows = 0
            }
            windowStartMs = now
            windowBytes = 0L
        }
        return read
    }

    /**
     * 播放中途遇到 `ProtocolException: unexpected end of stream` 或连接闪断时，
     * 直接按当前已读偏移无缝切换到下一个健康 CDN 续传，最多原地恢复 2 次，避免 ExoPlayer 报错卡顿。
     */
    private fun readWithMidStreamResume(buffer: ByteArray, offset: Int, toRead: Int): Int {
        while (true) {
            val stream = inputStream ?: return -1
            try {
                val n = stream.read(buffer, offset, toRead)
                if (n == -1 && bytesRemaining != C.LENGTH_UNSET.toLong() && bytesRemaining > 0L) {
                    throw IOException("Premature silent EOF with $bytesRemaining bytes remaining")
                }
                return n
            } catch (e: IOException) {
                val failedHost = currentHost
                markCdnHostFailed(failedHost)
                IPv4FirstDns.markHostFailed(failedHost)
                IPv4FirstDns.markIpFailed(e.message)

                val spec = currentDataSpec
                if (spec == null || midStreamRetries >= MAX_MID_STREAM_RETRIES) {
                    throw e
                }
                midStreamRetries += 1
                closeQuietly()
                val resumePos = spec.position + bytesReadSinceOpen
                val resumeLen = bytesRemaining
                try {
                    openStreamWithFailover(
                        dataSpec = spec,
                        startPosition = resumePos,
                        requestedLength = resumeLen,
                        preferredHost = failedHost,
                        excludeHost = failedHost,
                    )
                    windowStartMs = SystemClock.elapsedRealtime()
                    windowBytes = 0L
                    slowWindows = 0
                } catch (_: IOException) {
                    throw e
                }
            }
        }
    }

    override fun getUri(): Uri? = response?.request?.url?.toString()?.let(Uri::parse) ?: currentUri

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap() ?: emptyMap()

    override fun close() {
        if (opened) {
            opened = false
            transferEnded()
        }
        closeQuietly()
        currentDataSpec = null
    }

    private fun closeQuietly() {
        runCatching { inputStream?.close() }
        runCatching { response?.close() }
        inputStream = null
        response = null
    }

    companion object {
        const val SPEED_WINDOW_MS = 1_500L
        const val MIN_BYTES_PER_SEC = 96L * 1024L // 96 KB/s
        const val MAX_SLOW_WINDOWS = 2
        const val MIN_REMAINING_FOR_FAILOVER = 128L * 1024L
        private const val MAX_OPEN_HOSTS = 3
        private const val MAX_MID_STREAM_RETRIES = 2
        private const val NETWORK_CHANGE_DEBOUNCE_MS = 3_000L

        private val sLastEvictMs = AtomicLong(0L)

        private val QQ_STREAM_CDN_HOSTS = setOf(
            "dl.stream.qqmusic.qq.com",
            "ws.stream.qqmusic.qq.com",
            "isure.stream.qqmusic.qq.com",
            "dl6.stream.qqmusic.qq.com",
            "ws6.stream.qqmusic.qq.com",
            "aqqmusic.tc.qq.com",
        )

        // 故障切换优先切往 IPv4 主力 CDN，避免再落入双栈/IPv6 较慢节点（ws6/dl6）
        private val IPV4_FALLBACK_CDN_HOSTS = listOf(
            "dl.stream.qqmusic.qq.com",
            "ws.stream.qqmusic.qq.com",
            "isure.stream.qqmusic.qq.com",
            "aqqmusic.tc.qq.com",
        )

        internal fun isSlowThroughput(bytesPerSec: Long): Boolean = bytesPerSec < MIN_BYTES_PER_SEC

        internal fun buildCandidateHosts(initialHost: String, excludeHost: String? = null): List<String> {
            val normalized = initialHost.trim().lowercase()
            if (normalized !in QQ_STREAM_CDN_HOSTS) return listOf(initialHost)
            val result = ArrayList<String>(MAX_OPEN_HOSTS)
            if (excludeHost == null || !initialHost.equals(excludeHost, ignoreCase = true)) {
                result.add(initialHost)
            }
            // 先挑未冷却的健康 IPv4 CDN 节点
            for (fallback in IPV4_FALLBACK_CDN_HOSTS) {
                if (result.size >= MAX_OPEN_HOSTS) break
                if (!fallback.equals(excludeHost, ignoreCase = true) &&
                    result.none { it.equals(fallback, ignoreCase = true) } &&
                    !isCdnHostCooledDown(fallback)
                ) {
                    result.add(fallback)
                }
            }
            // 若都被冷却则仍补齐兜底，保证至少有可用节点
            for (fallback in IPV4_FALLBACK_CDN_HOSTS) {
                if (result.size >= MAX_OPEN_HOSTS) break
                if (result.none { it.equals(fallback, ignoreCase = true) }) {
                    result.add(fallback)
                }
            }
            return result.ifEmpty { listOf(initialHost) }
        }

        val streamingClient: OkHttpClient by lazy {
            val dispatcher = Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 12
            }
            IPv4FirstDns.warmUpAsync()
            OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(16, 3, TimeUnit.MINUTES))
                .protocols(listOf(Protocol.HTTP_1_1))
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .proxy(Proxy.NO_PROXY)
                .dns(IPv4FirstDns())
                .build()
        }

        @JvmStatic
        fun createWithHeaders(userAgent: String, referer: String): DataSource =
            FastAudioDataSource(streamingClient, userAgent, referer)

        /**
         * 网络切换时带 3 秒防抖地清理陈旧连接池，避免双卡 5G + Wi-Fi 连续触发回调风暴打断正常播放。
         */
        @JvmStatic
        fun onNetworkChanged() {
            val now = runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() }
            val prev = sLastEvictMs.get()
            if (now - prev < NETWORK_CHANGE_DEBOUNCE_MS) return
            if (!sLastEvictMs.compareAndSet(prev, now)) return
            runCatching { streamingClient.connectionPool.evictAll() }
        }

        private fun isCdnHostCooledDown(host: String): Boolean {
            return runCatching {
                val cls = Class.forName("com.neomusic.qq.data.qq.CdnRacer")
                val method = cls.getDeclaredMethod("isCooledDown", String::class.java)
                method.isAccessible = true
                val res = if (java.lang.reflect.Modifier.isStatic(method.modifiers)) {
                    method.invoke(null, host)
                } else {
                    val inst = cls.getDeclaredField("INSTANCE").get(null)
                    method.invoke(inst, host)
                }
                res as? Boolean ?: false
            }.getOrDefault(false)
        }

        private fun markCdnHostFailed(host: String?) {
            if (host.isNullOrBlank()) return
            runCatching {
                val cls = Class.forName("com.neomusic.qq.data.qq.CdnRacer")
                val method = cls.getDeclaredMethod("markFailed", String::class.java)
                method.isAccessible = true
                if (java.lang.reflect.Modifier.isStatic(method.modifiers)) {
                    method.invoke(null, host)
                } else {
                    val inst = cls.getDeclaredField("INSTANCE").get(null)
                    method.invoke(inst, host)
                }
            }
        }
    }
}

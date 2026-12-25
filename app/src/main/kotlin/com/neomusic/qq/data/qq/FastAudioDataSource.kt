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

/**
 * 防龟速 / 零卡顿容灾音频流 DataSource：
 * 1. 强制 HTTP/1.1 + 独立连接池（16 连接 / 3 分钟保活 / 每主机 12 并发），避免 HTTP/2 队头阻塞。
 * 2. IPv4 优先多协议 DNS + 4s 快速建连超时 + 12s 抗抖动读超时 + 无总时长 callTimeout 截断。
 * 3. 原地多 CDN 节点无缝容灾：当单个 CDN（如 ws6/dl6）建连超时、断流或返回 5xx 时，
 *    在 open() 内部立即无缝切换至健康 IPv4 CDN（dl/ws/isure/aqqmusic）重试同一 Range，
 *    不触发 ExoPlayer 致命报错与 [Recovery] 退避卡顿。
 * 4. 实时吞吐看门狗：连续 2 个 1.5s 窗口速度 < 96 KB/s 自动冷却慢节点并触发换源。
 */
@UnstableApi
class FastAudioDataSource(
    private val client: OkHttpClient,
    private val userAgent: String,
    private val referer: String,
) : BaseDataSource(/* isNetwork = */ true) {

    private var currentUri: Uri? = null
    private var currentHost: String? = null
    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false

    private var windowStartMs: Long = 0L
    private var windowBytes: Long = 0L
    private var slowWindows: Int = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        currentUri = dataSpec.uri
        val initialHost = dataSpec.uri.host
        currentHost = initialHost
        windowStartMs = SystemClock.elapsedRealtime()
        windowBytes = 0L
        slowWindows = 0

        val rawUrl = dataSpec.uri.toString()
        val parsedUrl = rawUrl.toHttpUrlOrNull()
        val candidateHosts = if (parsedUrl != null && !initialHost.isNullOrBlank()) {
            buildCandidateHosts(initialHost)
        } else {
            listOf(initialHost.orEmpty())
        }

        var lastIo: IOException? = null
        var lastBadResp: Response? = null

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
            if (dataSpec.position > 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
                val end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    (dataSpec.position + dataSpec.length - 1).toString()
                } else {
                    ""
                }
                reqBuilder.header("Range", "bytes=${dataSpec.position}-$end")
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
                        lastBadResp = null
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

            response = resp
            lastBadResp = null
            val body = resp.body
            inputStream = body?.byteStream()
            val contentLen = body?.contentLength() ?: C.LENGTH_UNSET.toLong()
            bytesRemaining = when {
                dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
                contentLen >= 0L -> contentLen
                else -> C.LENGTH_UNSET.toLong()
            }
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        }

        runCatching { lastBadResp?.close() }
        throw HttpDataSource.HttpDataSourceException.createForIOException(
            lastIo ?: IOException("All CDN hosts failed for $rawUrl"),
            dataSpec,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = inputStream ?: return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(bytesRemaining, length.toLong()).toInt()
        }
        val read = try {
            stream.read(buffer, offset, toRead)
        } catch (e: IOException) {
            markCdnHostFailed(currentHost)
            IPv4FirstDns.markHostFailed(currentHost)
            IPv4FirstDns.markIpFailed(e.message)
            throw e
        }
        if (read == -1) return C.RESULT_END_OF_INPUT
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

    override fun getUri(): Uri? = response?.request?.url?.toString()?.let(Uri::parse) ?: currentUri

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap() ?: emptyMap()

    override fun close() {
        if (opened) {
            opened = false
            transferEnded()
        }
        closeQuietly()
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

        internal fun buildCandidateHosts(initialHost: String): List<String> {
            val normalized = initialHost.trim().lowercase()
            if (normalized !in QQ_STREAM_CDN_HOSTS) return listOf(initialHost)
            val result = ArrayList<String>(MAX_OPEN_HOSTS)
            result.add(initialHost)
            // 先挑未冷却的健康 IPv4 CDN 节点
            for (fallback in IPV4_FALLBACK_CDN_HOSTS) {
                if (result.size >= MAX_OPEN_HOSTS) break
                if (!fallback.equals(normalized, ignoreCase = true) && !isCdnHostCooledDown(fallback)) {
                    result.add(fallback)
                }
            }
            // 若都被冷却则仍补齐兜底，保证至少有 2 个备选
            for (fallback in IPV4_FALLBACK_CDN_HOSTS) {
                if (result.size >= MAX_OPEN_HOSTS) break
                if (result.none { it.equals(fallback, ignoreCase = true) }) {
                    result.add(fallback)
                }
            }
            return result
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
         * 网络切换（Wi-Fi <-> 5G / VPN 重连）时立即清理陈旧半开连接，避免复用到死 Socket 触发 5s 超时。
         */
        @JvmStatic
        fun onNetworkChanged() {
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

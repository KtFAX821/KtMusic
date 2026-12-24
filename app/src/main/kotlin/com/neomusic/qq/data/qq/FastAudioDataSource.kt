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
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * 防龟速音频流 DataSource：
 * 1. 强制 HTTP/1.1 + 独立连接池（12 连接 / 每主机 12 并发），让 4 路分块预缓存各自走独立 TCP 连接，
 *    避免 HTTP/2 单连接多路复用在限速 CDN 节点上互相队头阻塞。
 * 2. IPv4 优先 DNS + 5s 连接超时 + 8s 读超时 + 无总时长 callTimeout 截断（避免大体积 FLAC 30 秒被掐断）。
 * 3. 实时吞吐看门狗：若单个节点连续 2 个统计窗口（共 3 秒）速度低于 96 KB/s，自动调用 CdnRacer.markFailed
 *    冷却该龟速节点并抛出可重试 IOException，驱动分块器立刻无缝切换到下一个健康 CDN 节点。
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
        currentHost = dataSpec.uri.host
        windowStartMs = SystemClock.elapsedRealtime()
        windowBytes = 0L
        slowWindows = 0

        val reqBuilder = Request.Builder().url(dataSpec.uri.toString())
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
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        response = resp

        val code = resp.code
        if (!resp.isSuccessful) {
            val headers = resp.headers.toMultimap()
            closeQuietly()
            if (code >= 500) markCdnHostFailed(currentHost)
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                resp.message,
                null,
                headers,
                dataSpec,
                ByteArray(0),
            )
        }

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

        internal fun isSlowThroughput(bytesPerSec: Long): Boolean = bytesPerSec < MIN_BYTES_PER_SEC

        val streamingClient: OkHttpClient by lazy {
            val dispatcher = Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 12
            }
            OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(12, 2, TimeUnit.MINUTES))
                .protocols(listOf(Protocol.HTTP_1_1))
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val all = InetAddress.getAllByName(hostname).toList()
                        val v4 = all.filterIsInstance<Inet4Address>()
                        return if (v4.isNotEmpty()) v4 + all.filterNot { it is Inet4Address } else all
                    }
                })
                .build()
        }

        @JvmStatic
        fun createWithHeaders(userAgent: String, referer: String): DataSource =
            FastAudioDataSource(streamingClient, userAgent, referer)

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

package com.neomusic.qq.data.qq

import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Parallel HTTPS First-Byte (TTFB) racer across candidate CDN hosts supplied by [MusicSourceConfig].
 * - Probes each active candidate with an HTTPS HEAD request (TLS handshake + first response header).
 * - Treats 2xx/3xx/403/404 as reachable first-byte responses; 5xx or IO errors mark the host failed.
 * - Caches the fastest healthy host for [CACHE_TTL_MS] (300s) and cools down failed hosts for [COOLDOWN_MS] (180s).
 */
class CdnRacerEngine(
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val prober: HostProber = HttpTtfbProber(),
) {
    companion object {
        const val CONNECT_TIMEOUT_MS = 1200L
        const val READ_TIMEOUT_MS = 1500L
        const val RACE_WAIT_MS = 1800L
        const val CACHE_TTL_MS = 300_000L
        const val COOLDOWN_MS = 180_000L
    }

    data class ProbeResult(
        val host: String,
        val ttfbMs: Long,
        val httpCode: Int = 0,
        val ok: Boolean = false,
    )

    fun interface HostProber {
        fun probe(host: String): ProbeResult
    }

    /**
     * Default HTTPS TTFB prober: measures time from request dispatch to first HTTP response headers.
     */
    class HttpTtfbProber(
        private val probePath: String = "/",
        private val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CONNECT_TIMEOUT_MS + READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val all = InetAddress.getAllByName(hostname).toList()
                    val v4 = all.filterIsInstance<Inet4Address>()
                    return if (v4.isNotEmpty()) v4 + all.filterNot { it is Inet4Address } else all
                }
            })
            .build(),
    ) : HostProber {
        override fun probe(host: String): ProbeResult {
            val start = SystemClock.elapsedRealtime()
            val normalizedPath = if (probePath.startsWith("/")) probePath else "/$probePath"
            val req = Request.Builder()
                .url("https://$host$normalizedPath")
                .head()
                .header("Connection", "keep-alive")
                .build()
            return runCatching {
                client.newCall(req).execute().use { resp ->
                    val elapsed = maxOf(1L, SystemClock.elapsedRealtime() - start)
                    val code = resp.code
                    // Any non-5xx HTTP response proves DNS + TCP + TLS + HTTP first-byte succeeded.
                    val healthy = code in 200..499
                    ProbeResult(host = host, ttfbMs = if (healthy) elapsed else Long.MAX_VALUE, httpCode = code, ok = healthy)
                }
            }.getOrElse {
                ProbeResult(host = host, ttfbMs = Long.MAX_VALUE, httpCode = -1, ok = false)
            }
        }
    }

    /**
     * Lightweight TCP:443 connect RTT fallback prober.
     */
    class TcpConnectProber(private val timeoutMs: Int = CONNECT_TIMEOUT_MS.toInt()) : HostProber {
        override fun probe(host: String): ProbeResult {
            val start = SystemClock.elapsedRealtime()
            return runCatching {
                val addrs = InetAddress.getAllByName(host)
                val ipv4 = addrs.firstOrNull { it is Inet4Address } ?: addrs.first()
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(ipv4, 443), timeoutMs)
                }
                val elapsed = maxOf(1L, SystemClock.elapsedRealtime() - start)
                ProbeResult(host = host, ttfbMs = elapsed, httpCode = 0, ok = true)
            }.getOrElse {
                ProbeResult(host = host, ttfbMs = Long.MAX_VALUE, httpCode = -1, ok = false)
            }
        }
    }

    private val probeExecutor = Executors.newCachedThreadPool()
    private val failedUntil = ConcurrentHashMap<String, Long>()
    private val lastResults = ConcurrentHashMap<String, ProbeResult>()

    @Volatile
    private var cachedBestHost: String? = null

    @Volatile
    private var cachedAtMs: Long = 0L

    fun isCooledDown(host: String): Boolean {
        val until = failedUntil[host] ?: return false
        if (clockMs() >= until) {
            failedUntil.remove(host)
            return false
        }
        return true
    }

    fun markFailed(host: String) {
        if (host.isBlank()) return
        failedUntil[host] = clockMs() + COOLDOWN_MS
        if (cachedBestHost == host) {
            cachedBestHost = null
            cachedAtMs = 0L
        }
    }

    fun getLastProbeResult(host: String): ProbeResult? = lastResults[host]

    fun clearState() {
        failedUntil.clear()
        lastResults.clear()
        cachedBestHost = null
        cachedAtMs = 0L
    }

    fun race(candidates: List<String>): String? {
        val clean = candidates.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) return null
        val active = clean.filter { !isCooledDown(it) }
        val pool = active.ifEmpty { clean }

        val latch = CountDownLatch(pool.size)
        val bestHost = AtomicReference<String?>(null)
        val bestTtfb = AtomicLong(Long.MAX_VALUE)

        for (host in pool) {
            probeExecutor.execute {
                try {
                    val res = prober.probe(host)
                    lastResults[host] = res
                    if (res.ok && res.ttfbMs < Long.MAX_VALUE) {
                        var cur = bestTtfb.get()
                        while (res.ttfbMs < cur) {
                            if (bestTtfb.compareAndSet(cur, res.ttfbMs)) {
                                bestHost.set(host)
                                break
                            }
                            cur = bestTtfb.get()
                        }
                    } else {
                        markFailed(host)
                    }
                } finally {
                    latch.countDown()
                }
            }
        }

        runCatching { latch.await(RACE_WAIT_MS, TimeUnit.MILLISECONDS) }
        val winner = bestHost.get() ?: pool.first()
        cachedBestHost = winner
        cachedAtMs = clockMs()
        return winner
    }

    fun pickBestHost(candidates: List<String> = MusicSourceConfig.cdnCandidates): String? {
        val now = clockMs()
        val cached = cachedBestHost
        if (cached != null && !isCooledDown(cached) && (now - cachedAtMs) < CACHE_TTL_MS) {
            return cached
        }
        return race(candidates)
    }

    fun warmUpAsync(candidates: List<String> = MusicSourceConfig.cdnCandidates) {
        if (candidates.isEmpty()) return
        probeExecutor.execute { pickBestHost(candidates) }
    }
}

object CdnRacer {
    private val defaultEngine = CdnRacerEngine()

    fun isCooledDown(host: String): Boolean = defaultEngine.isCooledDown(host)
    fun markFailed(host: String) = defaultEngine.markFailed(host)
    fun race(candidates: List<String>): String? = defaultEngine.race(candidates)
    fun pickBestHost(candidates: List<String> = MusicSourceConfig.cdnCandidates): String? =
        defaultEngine.pickBestHost(candidates)
    fun warmUpAsync(candidates: List<String> = MusicSourceConfig.cdnCandidates) =
        defaultEngine.warmUpAsync(candidates)
    fun getLastProbeResult(host: String): CdnRacerEngine.ProbeResult? =
        defaultEngine.getLastProbeResult(host)
}

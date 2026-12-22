package com.neomusic.qq

import com.neomusic.qq.data.qq.CdnRacerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CdnRacerTest {

    @Test
    fun `picks lowest HTTP TTFB host and excludes 5xx unhealthy hosts`() {
        var now = 1_000L
        val racer = CdnRacerEngine(
            clockMs = { now },
            prober = { host ->
                when (host) {
                    "cdn-a.example.test" -> CdnRacerEngine.ProbeResult(host, ttfbMs = 180L, httpCode = 200, ok = true)
                    "cdn-b.example.test" -> CdnRacerEngine.ProbeResult(host, ttfbMs = 65L, httpCode = 403, ok = true)
                    "cdn-c.example.test" -> CdnRacerEngine.ProbeResult(host, ttfbMs = Long.MAX_VALUE, httpCode = 502, ok = false)
                    else -> CdnRacerEngine.ProbeResult(host, ttfbMs = 300L, httpCode = 200, ok = true)
                }
            },
        )

        val winner = racer.pickBestHost(listOf("cdn-a.example.test", "cdn-b.example.test", "cdn-c.example.test"))
        assertEquals("cdn-b.example.test", winner)
        assertTrue(racer.isCooledDown("cdn-c.example.test"))
        assertFalse(racer.isCooledDown("cdn-b.example.test"))
    }

    @Test
    fun `caches winner for 300s and re-races after TTL expires`() {
        var now = 10_000L
        val probeCalls = AtomicInteger(0)
        val racer = CdnRacerEngine(
            clockMs = { now },
            prober = { host ->
                probeCalls.incrementAndGet()
                val latency = if (now < 200_000L) {
                    if (host == "cdn-1.example.test") 50L else 120L
                } else {
                    if (host == "cdn-2.example.test") 40L else 200L
                }
                CdnRacerEngine.ProbeResult(host, ttfbMs = latency, httpCode = 200, ok = true)
            },
        )
        val hosts = listOf("cdn-1.example.test", "cdn-2.example.test")

        assertEquals("cdn-1.example.test", racer.pickBestHost(hosts))
        val afterFirstRace = probeCalls.get()
        assertEquals(2, afterFirstRace)

        // Within 300s TTL -> must serve cache without probing
        now += 120_000L
        assertEquals("cdn-1.example.test", racer.pickBestHost(hosts))
        assertEquals(afterFirstRace, probeCalls.get())

        // Past 300s TTL -> re-races and picks faster cdn-2
        now += 200_000L
        assertEquals("cdn-2.example.test", racer.pickBestHost(hosts))
        assertEquals(afterFirstRace + 2, probeCalls.get())
    }

    @Test
    fun `cooldown expires after 180s and invalidates cached winner on markFailed`() {
        var now = 5_000L
        val racer = CdnRacerEngine(
            clockMs = { now },
            prober = { host ->
                val ms = if (host == "fast.example.test") 30L else 90L
                CdnRacerEngine.ProbeResult(host, ttfbMs = ms, httpCode = 200, ok = true)
            },
        )
        val hosts = listOf("fast.example.test", "backup.example.test")

        assertEquals("fast.example.test", racer.pickBestHost(hosts))
        racer.markFailed("fast.example.test")
        assertTrue(racer.isCooledDown("fast.example.test"))

        // Immediately switches to backup while fast is cooled down
        assertEquals("backup.example.test", racer.pickBestHost(hosts))

        // After 180s cooldown + cache invalidation, fast is eligible again
        now += CdnRacerEngine.COOLDOWN_MS + 1L
        assertFalse(racer.isCooledDown("fast.example.test"))
        now += CdnRacerEngine.CACHE_TTL_MS
        assertEquals("fast.example.test", racer.pickBestHost(hosts))
    }

    @Test
    fun `returns null for empty candidate list`() {
        val racer = CdnRacerEngine(clockMs = { 0L }, prober = { CdnRacerEngine.ProbeResult(it, 10L, 200, true) })
        assertNull(racer.pickBestHost(emptyList()))
    }
}

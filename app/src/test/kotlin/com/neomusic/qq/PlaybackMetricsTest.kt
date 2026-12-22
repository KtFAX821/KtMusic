package com.neomusic.qq

import com.neomusic.qq.ui.MetricsStorage
import com.neomusic.qq.ui.PlaybackMetricsTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackMetricsTest {

    private class InMemoryStorage : MetricsStorage {
        private val ints = mutableMapOf<String, Int>()
        private val longs = mutableMapOf<String, Long>()
        private val strings = mutableMapOf<String, String>()
        override fun getInt(key: String, def: Int) = ints[key] ?: def
        override fun getLong(key: String, def: Long) = longs[key] ?: def
        override fun getString(key: String, def: String) = strings[key] ?: def
        override fun putInt(key: String, value: Int) { ints[key] = value }
        override fun putLong(key: String, value: Long) { longs[key] = value }
        override fun putString(key: String, value: String) { strings[key] = value }
    }

    @Test
    fun `computes exact P50 and P95 across network buckets`() {
        var now = 1_000L
        val tracker = PlaybackMetricsTracker(InMemoryStorage(), clockMs = { now })

        // Record 20 Wi-Fi samples: 100ms, 200ms, ..., 2000ms
        for (i in 1..20) {
            tracker.markPlayRequested(PlaybackMetricsTracker.BUCKET_WIFI)
            now += i * 100L
            assertEquals(i * 100L, tracker.markFirstAudioReady())
        }
        // Record 4 Cellular samples: 800, 1200, 1600, 3200
        for (ms in listOf(800L, 1200L, 1600L, 3200L)) {
            tracker.recordFirstPlayLatency(ms, PlaybackMetricsTracker.BUCKET_CELLULAR)
        }

        // Wi-Fi: 20 samples -> P50 = 10th (1000ms), P95 = 19th (1900ms)
        assertEquals(1000L, tracker.firstPlayP50Ms(PlaybackMetricsTracker.BUCKET_WIFI))
        assertEquals(1900L, tracker.firstPlayP95Ms(PlaybackMetricsTracker.BUCKET_WIFI))

        // Cellular: 4 samples -> P50 = 2nd (1200ms), P95 = 4th (3200ms)
        assertEquals(1200L, tracker.firstPlayP50Ms(PlaybackMetricsTracker.BUCKET_CELLULAR))
        assertEquals(3200L, tracker.firstPlayP95Ms(PlaybackMetricsTracker.BUCKET_CELLULAR))
    }

    @Test
    fun `rejects invalid TTFA outliers and caps rolling window at 200`() {
        var now = 1_000L
        val tracker = PlaybackMetricsTracker(InMemoryStorage(), clockMs = { now })

        tracker.markPlayRequested()
        now += 90_000L // > 60s outlier
        assertNull(tracker.markFirstAudioReady())
        assertEquals(0L, tracker.firstPlayP50Ms())

        for (i in 1..250) {
            tracker.recordFirstPlayLatency(i.toLong() * 10L)
        }
        val samples = tracker.getFirstPlaySamples()
        assertEquals(PlaybackMetricsTracker.MAX_SAMPLES, samples.size)
        assertEquals(510L, samples.first())
        assertEquals(2500L, samples.last())
    }

    @Test
    fun `experienceScore incorporates first-play latency penalty alongside stalls and errors`() {
        val tracker = PlaybackMetricsTracker(InMemoryStorage())
        assertEquals(100, tracker.experienceScore())

        // High TTFA: P50=1800ms (>1200 -> -5), P95=4500ms (>4000 -> -20) => -25
        tracker.recordFirstPlayLatency(1800L)
        tracker.recordFirstPlayLatency(4500L)
        assertEquals(75, tracker.experienceScore())

        // 2 stalls (-8), 1 early EOF (-5), 2 errors (-6) => 75 - 19 = 56
        tracker.recordStall(400L)
        tracker.recordStall(600L)
        tracker.recordEarlyEof()
        tracker.recordError()
        tracker.recordError()
        assertEquals(56, tracker.experienceScore())
        assertTrue(tracker.formatSummary().contains("首播 P50/P95:"))
    }
}

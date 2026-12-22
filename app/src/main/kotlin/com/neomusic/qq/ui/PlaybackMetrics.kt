package com.neomusic.qq.ui

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import kotlin.math.ceil

interface MetricsStorage {
    fun getInt(key: String, def: Int): Int
    fun getLong(key: String, def: Long): Long
    fun getString(key: String, def: String): String
    fun putInt(key: String, value: Int)
    fun putLong(key: String, value: Long)
    fun putString(key: String, value: String)
}

class SharedPrefsMetricsStorage(private val prefs: SharedPreferences) : MetricsStorage {
    override fun getInt(key: String, def: Int): Int = prefs.getInt(key, def)
    override fun getLong(key: String, def: Long): Long = prefs.getLong(key, def)
    override fun getString(key: String, def: String): String = prefs.getString(key, def) ?: def
    override fun putInt(key: String, value: Int) { prefs.edit().putInt(key, value).apply() }
    override fun putLong(key: String, value: Long) { prefs.edit().putLong(key, value).apply() }
    override fun putString(key: String, value: String) { prefs.edit().putString(key, value).apply() }
}

/**
 * Persistent playback health & First-Play (Time-To-First-Audio, TTFA) P50/P95 tracker.
 * - Tracks rolling windows (up to [MAX_SAMPLES] = 200) globally and per network bucket (WIFI / CELLULAR / OTHER).
 * - Incorporates TTFA latency into the 0..100 experience score alongside stalls, early EOFs, and errors.
 */
class PlaybackMetricsTracker(
    private val storage: MetricsStorage,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    companion object {
        const val PREF_NAME = "ktmusic_playback_metrics"
        const val BUCKET_WIFI = "WIFI"
        const val BUCKET_CELLULAR = "CELLULAR"
        const val BUCKET_OTHER = "OTHER"

        const val MAX_SAMPLES = 200
        const val MAX_VALID_TTFA_MS = 60_000L

        private const val KEY_STALL_COUNT = "stall_count"
        private const val KEY_STALL_MS = "stall_ms"
        private const val KEY_ERROR_COUNT = "error_count"
        private const val KEY_EOF_COUNT = "eof_count"
        private const val KEY_TTFA_ALL = "ttfa_samples_all"
        private const val KEY_TTFA_PREFIX = "ttfa_samples_"

        /**
         * Nearest-rank percentile calculation (p in 1..100). Returns 0L if [samples] is empty.
         */
        fun computePercentile(samples: List<Long>, percentile: Int): Long {
            if (samples.isEmpty()) return 0L
            val clampedP = percentile.coerceIn(1, 100)
            val sorted = samples.sorted()
            val idx = (ceil(clampedP / 100.0 * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
            return sorted[idx]
        }
    }

    @Volatile
    private var pendingPlayStartMs: Long = -1L

    @Volatile
    private var pendingNetworkBucket: String = BUCKET_OTHER

    fun markPlayRequested(networkBucket: String = BUCKET_OTHER) {
        pendingPlayStartMs = clockMs()
        pendingNetworkBucket = normalizeBucket(networkBucket)
    }

    /**
     * Records Time-To-First-Audio when player reaches STATE_READY after [markPlayRequested].
     * Returns the recorded latency in ms, or null if no pending request or out-of-range.
     */
    fun markFirstAudioReady(): Long? {
        val start = pendingPlayStartMs
        if (start < 0L) return null
        pendingPlayStartMs = -1L
        val elapsed = clockMs() - start
        if (elapsed <= 0L || elapsed > MAX_VALID_TTFA_MS) return null
        recordFirstPlayLatency(elapsed, pendingNetworkBucket)
        return elapsed
    }

    fun recordFirstPlayLatency(latencyMs: Long, networkBucket: String = BUCKET_OTHER) {
        if (latencyMs <= 0L || latencyMs > MAX_VALID_TTFA_MS) return
        val bucket = normalizeBucket(networkBucket)
        appendSample(KEY_TTFA_ALL, latencyMs)
        appendSample(KEY_TTFA_PREFIX + bucket, latencyMs)
    }

    fun getFirstPlaySamples(bucket: String? = null): List<Long> {
        val key = if (bucket.isNullOrBlank()) KEY_TTFA_ALL else KEY_TTFA_PREFIX + normalizeBucket(bucket)
        val raw = storage.getString(key, "")
        if (raw.isBlank()) return emptyList()
        return raw.split(",").mapNotNull { it.trim().toLongOrNull() }.filter { it in 1L..MAX_VALID_TTFA_MS }
    }

    fun firstPlayP50Ms(bucket: String? = null): Long = computePercentile(getFirstPlaySamples(bucket), 50)
    fun firstPlayP95Ms(bucket: String? = null): Long = computePercentile(getFirstPlaySamples(bucket), 95)

    fun recordStall(durationMs: Long) {
        storage.putInt(KEY_STALL_COUNT, storage.getInt(KEY_STALL_COUNT, 0) + 1)
        storage.putLong(KEY_STALL_MS, storage.getLong(KEY_STALL_MS, 0L) + maxOf(0L, durationMs))
    }

    fun recordError() {
        storage.putInt(KEY_ERROR_COUNT, storage.getInt(KEY_ERROR_COUNT, 0) + 1)
    }

    fun recordEarlyEof() {
        storage.putInt(KEY_EOF_COUNT, storage.getInt(KEY_EOF_COUNT, 0) + 1)
    }

    fun experienceScore(): Int {
        val stalls = storage.getInt(KEY_STALL_COUNT, 0)
        val eofs = storage.getInt(KEY_EOF_COUNT, 0)
        val errors = storage.getInt(KEY_ERROR_COUNT, 0)
        val p50 = firstPlayP50Ms()
        val p95 = firstPlayP95Ms()

        val stallPenalty = minOf(stalls * 4, 40)
        val eofPenalty = minOf(eofs * 5, 20)
        val errorPenalty = minOf(errors * 3, 15)
        val p95Penalty = when {
            p95 <= 1500L -> 0
            p95 <= 2500L -> 5
            p95 <= 4000L -> 12
            else -> 20
        }
        val p50Penalty = if (p50 > 1200L) 5 else 0
        val ttfaPenalty = minOf(p95Penalty + p50Penalty, 25)

        return maxOf(0, 100 - stallPenalty - eofPenalty - errorPenalty - ttfaPenalty)
    }

    fun formatSummary(): String {
        val p50 = firstPlayP50Ms()
        val p95 = firstPlayP95Ms()
        val wifiP50 = firstPlayP50Ms(BUCKET_WIFI)
        val wifiP95 = firstPlayP95Ms(BUCKET_WIFI)
        val cellP50 = firstPlayP50Ms(BUCKET_CELLULAR)
        val cellP95 = firstPlayP95Ms(BUCKET_CELLULAR)
        return "播放体验分: ${experienceScore()} | 首播 P50/P95: ${p50}ms/${p95}ms" +
            " (Wi-Fi ${wifiP50}/${wifiP95}ms, 蜂窝 ${cellP50}/${cellP95}ms)" +
            " | 卡顿 ${storage.getInt(KEY_STALL_COUNT, 0)} 次 (${storage.getLong(KEY_STALL_MS, 0L)}ms)" +
            " | 提前EOF ${storage.getInt(KEY_EOF_COUNT, 0)} | 错误 ${storage.getInt(KEY_ERROR_COUNT, 0)}"
    }

    fun appendSummary(out: MutableList<String>) {
        out.add(formatSummary())
    }

    private fun appendSample(key: String, value: Long) {
        val current = getFirstPlaySamplesByKey(key).toMutableList()
        current.add(value)
        val trimmed = if (current.size > MAX_SAMPLES) current.takeLast(MAX_SAMPLES) else current
        storage.putString(key, trimmed.joinToString(","))
    }

    private fun getFirstPlaySamplesByKey(key: String): List<Long> {
        val raw = storage.getString(key, "")
        if (raw.isBlank()) return emptyList()
        return raw.split(",").mapNotNull { it.trim().toLongOrNull() }
    }

    private fun normalizeBucket(bucket: String): String = when (bucket.uppercase()) {
        BUCKET_WIFI -> BUCKET_WIFI
        BUCKET_CELLULAR -> BUCKET_CELLULAR
        else -> BUCKET_OTHER
    }
}

object PlaybackMetrics {
    @Volatile
    private var tracker: PlaybackMetricsTracker? = null

    fun init(context: Context) {
        if (tracker == null) {
            val prefs = context.applicationContext.getSharedPreferences(
                PlaybackMetricsTracker.PREF_NAME,
                Context.MODE_PRIVATE,
            )
            tracker = PlaybackMetricsTracker(SharedPrefsMetricsStorage(prefs))
        }
    }

    fun markPlayRequested(networkBucket: String = PlaybackMetricsTracker.BUCKET_OTHER) =
        tracker?.markPlayRequested(networkBucket)

    fun markFirstAudioReady(): Long? = tracker?.markFirstAudioReady()
    fun recordStall(durationMs: Long) = tracker?.recordStall(durationMs)
    fun recordError() = tracker?.recordError()
    fun recordEarlyEof() = tracker?.recordEarlyEof()
    fun firstPlayP50Ms(bucket: String? = null): Long = tracker?.firstPlayP50Ms(bucket) ?: 0L
    fun firstPlayP95Ms(bucket: String? = null): Long = tracker?.firstPlayP95Ms(bucket) ?: 0L
    fun experienceScore(): Int = tracker?.experienceScore() ?: 100
    fun appendSummary(out: MutableList<String>) { tracker?.appendSummary(out) }
}

package com.neomusic.qq.ui

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.Song
import com.neomusic.qq.data.qq.artistArtwork
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

enum class StatsRange(val label: String) {
    TODAY("今日"),
    MONTH("本月"),
    YEAR("今年"),
    ALL("全部"),
}

data class FunEquivalent(
    val valueText: String,
    val label: String,
)

data class ChartBar(
    val label: String,
    val ms: Long,
    val isPeak: Boolean,
)

data class TopSongItem(
    val song: Song,
    val plays: Int,
    val ms: Long,
)

data class TopArtistItem(
    val name: String,
    val mid: String?,
    val artwork: String?,
    val plays: Int,
    val ms: Long,
    val ratio: Float,
)

data class StatsSnapshot(
    val range: StatsRange,
    val periodLabel: String,
    val selectedYear: Int,
    val totalMs: Long,
    val totalPlays: Int,
    val uniqueSongs: Int,
    val uniqueArtists: Int,
    val activeDays: Int,
    val equivalents: List<FunEquivalent>,
    val chartTitle: String,
    val peakSummary: String,
    val chartBars: List<ChartBar>,
    val topSongs: List<TopSongItem>,
    val topArtists: List<TopArtistItem>,
)

/**
 * 本地听歌数据统计引擎：
 * - 以 1 秒心跳精确累加真实播放时长（暂停不计、拖动不虚增、单次跳变上限 5 秒）。
 * - 单曲累计真实播放满 15 秒计 1 次有效播放，支持单曲循环重复计数。
 * - 按日分桶 (`yyyy-MM-dd`) + 24 小时数组原子持久化至 `filesDir/listening_stats.json`，
 *   支持 今日 / 本月 / 今年 / 全部 维度实时聚合、趣味换算与 TOP 榜单。
 */
object ListeningStats {
    const val PAGE_TITLE = "听歌数据"
    internal const val EFFECTIVE_PLAY_MS = 15_000L
    private const val MAX_TICK_DELTA_MS = 5_000L
    private const val SAVE_INTERVAL_TICKS = 10

    internal data class SongMeta(
        val id: Long,
        val mid: String,
        val title: String,
        val artist: String,
        val artistMid: String?,
        val albumMid: String,
        val albumName: String,
        val mediaMid: String,
        val durationMs: Long,
    ) {
        fun toSong(): Song = Song(
            id = id,
            mid = mid,
            title = title,
            artists = listOf(ArtistRef(id = 0L, mid = artistMid, name = artist)),
            albumMid = albumMid,
            albumName = albumName,
            durationMs = durationMs,
            mediaMid = mediaMid.ifBlank { mid },
        )
    }

    internal data class Counter(
        var ms: Long = 0L,
        var plays: Int = 0,
    )

    internal data class ArtistCounter(
        var mid: String? = null,
        var ms: Long = 0L,
        var plays: Int = 0,
    )

    internal data class DayBucket(
        var totalMs: Long = 0L,
        var totalPlays: Int = 0,
        val hourlyMs: LongArray = LongArray(24),
        val songs: MutableMap<String, Counter> = LinkedHashMap(),
        val artists: MutableMap<String, ArtistCounter> = LinkedHashMap(),
    )

    val revisionState: MutableState<Int> = mutableIntStateOf(0)

    private val lock = Any()
    private val songMeta = LinkedHashMap<String, SongMeta>()
    private val days = LinkedHashMap<String, DayBucket>()

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }

    @Volatile
    private var storeFile: File? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var attached = false

    @Volatile
    private var viewModelRef: AppViewModel? = null

    private var lastWallMs: Long = 0L
    private var lastPosMs: Long = 0L
    private var sessionMid: String = ""
    private var sessionAccumMs: Long = 0L
    private var sessionCounted: Boolean = false
    private var wasPlaying: Boolean = false
    private var dirty: Boolean = false
    private var ticksSinceSave: Int = 0

    private val tickRunnable = object : Runnable {
        override fun run() {
            val vm = viewModelRef
            if (vm != null) {
                runCatching {
                    recordTick(
                        isPlaying = vm.isPlaying,
                        song = vm.nowPlaying,
                        positionMs = vm.positionMs,
                        nowWallMs = System.currentTimeMillis(),
                        today = LocalDate.now(),
                        hour = LocalTime.now().hour,
                    )
                    PlaybackResumeStore.onTick(vm)
                }
            }
            mainHandler?.postDelayed(this, 1_000L)
        }
    }

    @JvmStatic
    fun attach(viewModel: AppViewModel, app: Application) {
        viewModelRef = viewModel
        if (attached) return
        attached = true
        appContext = app.applicationContext
        storeFile = File(app.filesDir, "listening_stats.json")
        ListeningStatsBackup.init(app.applicationContext)
        CloudPlayReporter.init(app.applicationContext)
        SessionTokenRefresher.attach(viewModel, app)
        CloudRecentSync.attach(viewModel, app)
        LockScreenGaplessQueue.attach(viewModel)
        PlaybackResumeStore.attach(viewModel, app)
        ioExecutor.execute {
            val raw = loadRawFromDisk()
            if (!raw.isNullOrBlank()) {
                synchronized(lock) {
                    mergeFromJson(raw)
                }
                bumpRevisionOnMain()
            }
        }
        mainHandler?.postDelayed(tickRunnable, 1_000L)
    }

    internal fun resetForTest() {
        synchronized(lock) {
            songMeta.clear()
            days.clear()
            lastWallMs = 0L
            lastPosMs = 0L
            sessionMid = ""
            sessionAccumMs = 0L
            sessionCounted = false
            wasPlaying = false
            dirty = false
            ticksSinceSave = 0
        }
    }

    internal fun recordTick(
        isPlaying: Boolean,
        song: Song?,
        positionMs: Long,
        nowWallMs: Long,
        today: LocalDate = LocalDate.now(),
        hour: Int = LocalTime.now().hour,
    ) {
        var shouldFlushNow = false
        var changed = false
        var songToReportCloud: Song? = null

        synchronized(lock) {
            if (!isPlaying || song == null || song.mid.isBlank()) {
                if (wasPlaying && dirty) {
                    shouldFlushNow = true
                }
                wasPlaying = false
                lastWallMs = 0L
                lastPosMs = positionMs
            } else {
                val dt = if (lastWallMs > 0L && nowWallMs > lastWallMs) {
                    (nowWallMs - lastWallMs).coerceIn(0L, MAX_TICK_DELTA_MS)
                } else {
                    1_000L
                }
                lastWallMs = nowWallMs
                wasPlaying = true

                val switched = song.mid != sessionMid
                val looped = !switched && lastPosMs > 20_000L && positionMs in 0L..5_000L
                if (switched || looped) {
                    if (switched && dirty) shouldFlushNow = true
                    sessionMid = song.mid
                    sessionAccumMs = 0L
                    sessionCounted = false
                }
                lastPosMs = positionMs

                val dayKey = today.toString()
                val bucket = days.getOrPut(dayKey) { DayBucket() }
                val safeHour = hour.coerceIn(0, 23)
                val primaryArtist = song.artists.firstOrNull()
                val artistName = song.artist.ifBlank { primaryArtist?.name.orEmpty().ifBlank { "未知歌手" } }
                val artistMid = primaryArtist?.mid?.takeIf { it.isNotBlank() }

                songMeta[song.mid] = SongMeta(
                    id = song.id,
                    mid = song.mid,
                    title = song.title,
                    artist = artistName,
                    artistMid = artistMid,
                    albumMid = song.albumMid.orEmpty(),
                    albumName = song.albumName,
                    mediaMid = song.mediaMid.orEmpty(),
                    durationMs = song.durationMs,
                )

                bucket.totalMs += dt
                bucket.hourlyMs[safeHour] += dt
                val sc = bucket.songs.getOrPut(song.mid) { Counter() }
                sc.ms += dt
                val ac = bucket.artists.getOrPut(artistName) { ArtistCounter(mid = artistMid) }
                if (ac.mid.isNullOrBlank() && artistMid != null) ac.mid = artistMid
                ac.ms += dt

                sessionAccumMs += dt
                if (!sessionCounted && sessionAccumMs >= EFFECTIVE_PLAY_MS) {
                    sessionCounted = true
                    bucket.totalPlays += 1
                    sc.plays += 1
                    ac.plays += 1
                    shouldFlushNow = true
                    songToReportCloud = song
                }

                dirty = true
                changed = true
                ticksSinceSave += 1
                if (ticksSinceSave >= SAVE_INTERVAL_TICKS) {
                    shouldFlushNow = true
                }
            }

            if (shouldFlushNow && dirty) {
                dirty = false
                ticksSinceSave = 0
                val payload = serializeToJson()
                persistAsync(payload)
            }
        }

        if (changed) {
            bumpRevisionOnMain()
        }
        val reportSong = songToReportCloud
        if (reportSong != null) {
            runCatching {
                CloudPlayReporter.reportAsync(reportSong, viewModelRef?.credential)
            }
        }
    }

    fun selectableDates(today: LocalDate = LocalDate.now()): List<LocalDate> {
        synchronized(lock) {
            val set = LinkedHashSet<LocalDate>()
            for (i in 0L until 30L) {
                set.add(today.minusDays(i))
            }
            for (k in days.keys) {
                runCatching { LocalDate.parse(k) }.getOrNull()?.let { d ->
                    if (!d.isAfter(today)) set.add(d)
                }
            }
            return set.sortedDescending()
        }
    }

    fun selectableMonths(today: LocalDate = LocalDate.now()): List<YearMonth> {
        synchronized(lock) {
            val currentYm = YearMonth.from(today)
            val earliest = days.keys
                .mapNotNull { k ->
                    if (k.length >= 7) runCatching { YearMonth.parse(k.substring(0, 7)) }.getOrNull() else null
                }
                .minOrNull()
            val minYm = minOf(earliest ?: currentYm, currentYm.minusMonths(23))
            val out = ArrayList<YearMonth>()
            var cur = currentYm
            while (!cur.isBefore(minYm)) {
                out.add(cur)
                cur = cur.minusMonths(1)
            }
            return out
        }
    }

    fun selectableYears(today: LocalDate = LocalDate.now()): List<Int> {
        synchronized(lock) {
            val earliest = days.keys
                .mapNotNull { if (it.length >= 4) it.substring(0, 4).toIntOrNull() else null }
                .minOrNull()
            val minYear = minOf(earliest ?: today.year, today.year - 5)
            val maxYear = maxOf(today.year, earliest ?: today.year)
            return (maxYear downTo minYear).toList()
        }
    }

    fun buildSnapshot(
        range: StatsRange,
        today: LocalDate = LocalDate.now(),
        date: LocalDate = today,
        month: YearMonth = YearMonth.from(today),
        year: Int = today.year,
    ): StatsSnapshot {
        synchronized(lock) {
            val dayKey = date.toString()
            val monthPrefix = String.format(Locale.US, "%04d-%02d", month.year, month.monthValue)
            val yearPrefix = String.format(Locale.US, "%04d", year)

            val matchedDays = days.entries.filter { (key, _) ->
                when (range) {
                    StatsRange.TODAY -> key == dayKey
                    StatsRange.MONTH -> key.startsWith(monthPrefix)
                    StatsRange.YEAR -> key.startsWith(yearPrefix)
                    StatsRange.ALL -> true
                }
            }

            var totalMs = 0L
            var totalPlays = 0
            val songAgg = LinkedHashMap<String, Counter>()
            val artistAgg = LinkedHashMap<String, ArtistCounter>()
            val hourlyAgg = LongArray(24)

            for ((_, bucket) in matchedDays) {
                totalMs += bucket.totalMs
                totalPlays += bucket.totalPlays
                for (h in 0 until 24) {
                    hourlyAgg[h] += bucket.hourlyMs[h]
                }
                for ((mid, c) in bucket.songs) {
                    val agg = songAgg.getOrPut(mid) { Counter() }
                    agg.ms += c.ms
                    agg.plays += c.plays
                }
                for ((name, c) in bucket.artists) {
                    val agg = artistAgg.getOrPut(name) { ArtistCounter(mid = c.mid) }
                    if (agg.mid.isNullOrBlank() && !c.mid.isNullOrBlank()) agg.mid = c.mid
                    agg.ms += c.ms
                    agg.plays += c.plays
                }
            }

            val topSongs = songAgg.entries
                .sortedWith(compareByDescending<Map.Entry<String, Counter>> { it.value.plays }
                    .thenByDescending { it.value.ms })
                .take(10)
                .mapNotNull { (mid, c) ->
                    val meta = songMeta[mid] ?: return@mapNotNull null
                    TopSongItem(song = meta.toSong(), plays = c.plays, ms = c.ms)
                }

            val sortedArtists = artistAgg.entries
                .sortedWith(compareByDescending<Map.Entry<String, ArtistCounter>> { it.value.ms }
                    .thenByDescending { it.value.plays })
                .take(10)
            val maxArtistMs = sortedArtists.firstOrNull()?.value?.ms?.coerceAtLeast(1L) ?: 1L
            val artistFallbackArt = LinkedHashMap<String, String>()
            for (item in topSongs) {
                val art = item.song.artwork
                if (!art.isNullOrBlank()) {
                    artistFallbackArt.putIfAbsent(item.song.artist, art)
                }
            }
            val topArtists = sortedArtists.map { (name, c) ->
                val resolvedArt = artistArtwork(c.mid)?.takeIf { it.isNotBlank() }
                    ?: artistFallbackArt[name]
                TopArtistItem(
                    name = name,
                    mid = c.mid,
                    artwork = resolvedArt,
                    plays = c.plays,
                    ms = c.ms,
                    ratio = (c.ms.toFloat() / maxArtistMs.toFloat()).coerceIn(0.06f, 1f),
                )
            }

            val currentYm = YearMonth.from(today)
            val periodLabel = when (range) {
                StatsRange.TODAY -> when {
                    date == today -> StatsRange.TODAY.label
                    date == today.minusDays(1) -> "昨日"
                    date.year == today.year -> "${date.monthValue} 月 ${date.dayOfMonth} 日"
                    else -> "${date.year} 年 ${date.monthValue} 月 ${date.dayOfMonth} 日"
                }
                StatsRange.MONTH -> when {
                    month == currentYm -> StatsRange.MONTH.label
                    month.year == today.year -> "${month.monthValue} 月"
                    else -> "${month.year} 年 ${month.monthValue} 月"
                }
                StatsRange.YEAR -> if (year == today.year) StatsRange.YEAR.label else "${year} 年"
                StatsRange.ALL -> StatsRange.ALL.label
            }
            val (chartTitle, peakSummary, bars) = buildChart(
                range = range,
                today = today,
                targetDate = date,
                targetMonth = month,
                targetYear = year,
                periodLabel = periodLabel,
                matchedDays = matchedDays,
                hourlyAgg = hourlyAgg,
            )

            return StatsSnapshot(
                range = range,
                periodLabel = periodLabel,
                selectedYear = year,
                totalMs = totalMs,
                totalPlays = totalPlays,
                uniqueSongs = songAgg.size,
                uniqueArtists = artistAgg.size,
                activeDays = matchedDays.count { it.value.totalMs > 0L },
                equivalents = buildEquivalents(totalMs),
                chartTitle = chartTitle,
                peakSummary = peakSummary,
                chartBars = bars,
                topSongs = topSongs,
                topArtists = topArtists,
            )
        }
    }

    internal fun buildEquivalents(totalMs: Long): List<FunEquivalent> {
        val minutes = totalMs / 60_000.0
        if (minutes <= 0.0) {
            return listOf(
                FunEquivalent("0 部", "标准电影"),
                FunEquivalent("0 张", "完整专辑"),
                FunEquivalent("0 首", "标准单曲"),
            )
        }
        return when {
            minutes < 120.0 -> listOf(
                FunEquivalent(formatOneDecimal(minutes / 3.8) + " 首", "标准单曲"),
                FunEquivalent(formatOneDecimal(minutes / 24.0) + " 集", "番剧 / 剧集"),
                FunEquivalent(formatOneDecimal(minutes / 120.0) + " 部", "院线电影"),
            )
            minutes < 24.0 * 60.0 -> listOf(
                FunEquivalent(formatOneDecimal(minutes / 120.0) + " 部", "院线电影"),
                FunEquivalent(formatOneDecimal(minutes / 42.0) + " 张", "完整专辑"),
                FunEquivalent(formatOneDecimal(minutes / 270.0) + " 趟", "京沪高铁"),
            )
            else -> listOf(
                FunEquivalent(String.format(Locale.US, "%.0f 部", minutes / 120.0), "院线电影"),
                FunEquivalent(String.format(Locale.US, "%.0f 张", minutes / 42.0), "完整专辑"),
                FunEquivalent(formatOneDecimal(minutes / 2640.0) + " 圈", "环飞地球"),
            )
        }
    }

    private fun buildChart(
        range: StatsRange,
        today: LocalDate,
        targetDate: LocalDate,
        targetMonth: YearMonth,
        targetYear: Int,
        periodLabel: String,
        matchedDays: List<Map.Entry<String, DayBucket>>,
        hourlyAgg: LongArray,
    ): Triple<String, String, List<ChartBar>> {
        return when (range) {
            StatsRange.TODAY -> {
                val buckets = (0 until 12).map { idx ->
                    val startH = idx * 2
                    val ms = hourlyAgg[startH] + hourlyAgg[startH + 1]
                    Pair(String.format(Locale.US, "%02d", startH), ms)
                }
                val maxMs = buckets.maxOfOrNull { it.second } ?: 0L
                val peakIdx = if (maxMs > 0L) buckets.indexOfFirst { it.second == maxMs } else -1
                val summary = if (peakIdx >= 0) {
                    val h = peakIdx * 2
                    "峰值 ${String.format(Locale.US, "%02d:00-%02d:00", h, h + 2)} · ${formatDurationCompact(maxMs)}"
                } else {
                    "暂无时段记录"
                }
                val bars = buckets.mapIndexed { i, (lbl, ms) -> ChartBar(lbl, ms, i == peakIdx && maxMs > 0L) }
                val title = if (targetDate == today) "今日时段分布" else "${periodLabel}时段分布"
                Triple(title, summary, bars)
            }
            StatsRange.MONTH -> {
                val dayMap = matchedDays.associate { it.key to it.value.totalMs }
                val raw = (1..targetMonth.lengthOfMonth()).map { d ->
                    val key = String.format(Locale.US, "%04d-%02d-%02d", targetMonth.year, targetMonth.monthValue, d)
                    val lbl = if (d == 1 || d == 10 || d == 20 || d == targetMonth.lengthOfMonth()) "$d" else ""
                    Triple(d, lbl, dayMap[key] ?: 0L)
                }
                val maxMs = raw.maxOfOrNull { it.third } ?: 0L
                val peak = if (maxMs > 0L) raw.firstOrNull { it.third == maxMs } else null
                val summary = if (peak != null) {
                    "单日最高 ${targetMonth.monthValue}/${peak.first} · ${formatDurationCompact(maxMs)}"
                } else {
                    "${periodLabel}暂无记录"
                }
                val bars = raw.map { ChartBar(it.second, it.third, peak != null && it.first == peak.first) }
                val title = if (targetMonth.year == today.year) {
                    "${targetMonth.monthValue} 月每日听歌"
                } else {
                    "${targetMonth.year} 年 ${targetMonth.monthValue} 月每日听歌"
                }
                Triple(title, summary, bars)
            }
            StatsRange.YEAR -> {
                val monthTotals = LongArray(12)
                for ((k, b) in matchedDays) {
                    val m = k.substring(5, 7).toIntOrNull()
                    if (m != null && m in 1..12) monthTotals[m - 1] += b.totalMs
                }
                val maxMs = monthTotals.maxOrNull() ?: 0L
                val peakIdx = if (maxMs > 0L) monthTotals.indexOfFirst { it == maxMs } else -1
                val summary = if (peakIdx >= 0) {
                    "年度最高 ${peakIdx + 1} 月 · ${formatDurationCompact(maxMs)}"
                } else {
                    if (targetYear == today.year) "今年暂无记录" else "${targetYear} 年暂无记录"
                }
                val bars = (0 until 12).map { i ->
                    val lbl = "${i + 1}月"
                    ChartBar(lbl, monthTotals[i], i == peakIdx && maxMs > 0L)
                }
                Triple("${targetYear} 年月度趋势", summary, bars)
            }
            StatsRange.ALL -> {
                val byMonth = LinkedHashMap<String, Long>()
                for ((k, b) in matchedDays.sortedBy { it.key }) {
                    val ymKey = if (k.length >= 7) k.substring(0, 7) else continue
                    byMonth[ymKey] = (byMonth[ymKey] ?: 0L) + b.totalMs
                }
                val recent = byMonth.entries.toList().takeLast(12)
                val maxMs = recent.maxOfOrNull { it.value } ?: 0L
                val peak = if (maxMs > 0L) recent.firstOrNull { it.value == maxMs } else null
                val summary = if (peak != null) {
                    "最高月份 ${peak.key} · ${formatDurationCompact(maxMs)}"
                } else {
                    "暂无历史记录"
                }
                val bars = recent.map { (ymKey, ms) ->
                    ChartBar(ymKey.substring(2).replace("-", "/"), ms, peak != null && ymKey == peak.key)
                }
                Triple("历史月度趋势", summary, bars)
            }
        }
    }

    fun formatDurationHero(ms: Long): String {
        val totalSec = (ms / 1_000L).coerceAtLeast(0L)
        val hours = totalSec / 3_600L
        val mins = (totalSec % 3_600L) / 60L
        val secs = totalSec % 60L
        return when {
            hours > 0L -> "${hours} 小时 ${mins} 分钟"
            mins > 0L -> "${mins} 分钟"
            secs > 0L -> "${secs} 秒"
            else -> "0 分钟"
        }
    }

    fun formatDurationCompact(ms: Long): String {
        val totalSec = (ms / 1_000L).coerceAtLeast(0L)
        val hours = totalSec / 3_600L
        val mins = (totalSec % 3_600L) / 60L
        val secs = totalSec % 60L
        return when {
            hours > 0L -> if (mins > 0L) "${hours}h ${mins}m" else "${hours}h"
            mins > 0L -> "${mins} 分钟"
            secs > 0L -> "${secs} 秒"
            else -> "0 分钟"
        }
    }

    private fun formatOneDecimal(value: Double): String {
        val rounded = kotlin.math.round(value * 10.0) / 10.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }

    fun exportJson(): String = synchronized(lock) {
        serializeToJson()
    }

    fun parseBackupPreview(raw: String): StatsBackupPreview? {
        if (raw.isBlank()) return null
        return runCatching {
            val root = Json.parseToJsonElement(raw).jsonObject
            val daysObj = root["days"] as? JsonObject ?: return null
            var totalMs = 0L
            var totalPlays = 0
            var activeDayCount = 0
            val songMids = LinkedHashSet<String>()
            var firstDay: String? = null
            var lastDay: String? = null

            for ((dayKey, el) in daysObj) {
                val o = el as? JsonObject ?: continue
                val dMs = (o["ms"]?.jsonPrimitive?.longOrNull ?: 0L).coerceAtLeast(0L)
                val dPlays = (o["p"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
                totalMs += dMs
                totalPlays += dPlays
                if (dMs > 0L || dPlays > 0) {
                    activeDayCount += 1
                    if (firstDay == null || dayKey < firstDay) firstDay = dayKey
                    if (lastDay == null || dayKey > lastDay) lastDay = dayKey
                }
                val sObj = o["s"] as? JsonObject
                if (sObj != null) {
                    for (mid in sObj.keys) {
                        if (mid.isNotBlank()) songMids.add(mid)
                    }
                }
            }

            val metaObj = root["meta"] as? JsonObject
            if (metaObj != null && songMids.isEmpty()) {
                for (mid in metaObj.keys) {
                    if (mid.isNotBlank()) songMids.add(mid)
                }
            }

            StatsBackupPreview(
                dayCount = activeDayCount,
                totalMs = totalMs,
                totalPlays = totalPlays,
                songCount = songMids.size,
                firstDay = firstDay,
                lastDay = lastDay,
                rawJson = raw,
            )
        }.getOrNull()
    }

    fun importFromJson(
        raw: String,
        mode: StatsImportMode = StatsImportMode.SMART_MERGE,
    ): Boolean {
        if (parseBackupPreview(raw) == null) return false
        val root = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return false
        val payload = synchronized(lock) {
            when (mode) {
                StatsImportMode.REPLACE -> {
                    songMeta.clear()
                    days.clear()
                    mergeFromJson(raw)
                }
                StatsImportMode.SMART_MERGE -> {
                    smartMergeRoot(root)
                }
            }
            dirty = false
            ticksSinceSave = 0
            serializeToJson()
        }
        persistAsync(payload)
        bumpRevisionOnMain()
        return true
    }

    private fun smartMergeRoot(root: JsonObject) {
        val metaObj = root["meta"] as? JsonObject
        if (metaObj != null) {
            for ((mid, el) in metaObj) {
                if (mid.isBlank()) continue
                val o = el as? JsonObject ?: continue
                val incoming = SongMeta(
                    id = o["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    mid = mid,
                    title = o["t"]?.jsonPrimitive?.content.orEmpty(),
                    artist = o["a"]?.jsonPrimitive?.content.orEmpty(),
                    artistMid = o["am"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    albumMid = o["alM"]?.jsonPrimitive?.content.orEmpty(),
                    albumName = o["alN"]?.jsonPrimitive?.content.orEmpty(),
                    mediaMid = o["mm"]?.jsonPrimitive?.content.orEmpty(),
                    durationMs = o["d"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
                val existing = songMeta[mid]
                if (existing == null) {
                    songMeta[mid] = incoming
                } else {
                    songMeta[mid] = existing.copy(
                        id = if (existing.id != 0L) existing.id else incoming.id,
                        title = existing.title.ifBlank { incoming.title },
                        artist = existing.artist.ifBlank { incoming.artist },
                        artistMid = existing.artistMid ?: incoming.artistMid,
                        albumMid = existing.albumMid.ifBlank { incoming.albumMid },
                        albumName = existing.albumName.ifBlank { incoming.albumName },
                        mediaMid = existing.mediaMid.ifBlank { incoming.mediaMid },
                        durationMs = maxOf(existing.durationMs, incoming.durationMs),
                    )
                }
            }
        }

        val daysObj = root["days"] as? JsonObject ?: return
        for ((dayKey, el) in daysObj) {
            val o = el as? JsonObject ?: continue
            val isNewDay = dayKey !in days
            val bucket = days.getOrPut(dayKey) { DayBucket() }
            val inMs = (o["ms"]?.jsonPrimitive?.longOrNull ?: 0L).coerceAtLeast(0L)
            val inPlays = (o["p"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)

            val hArr = o["h"] as? JsonArray
            if (hArr != null) {
                val len = minOf(24, hArr.size)
                for (h in 0 until len) {
                    val v = (hArr[h].jsonPrimitive.longOrNull ?: 0L).coerceAtLeast(0L)
                    bucket.hourlyMs[h] = if (isNewDay) v else maxOf(bucket.hourlyMs[h], v)
                }
            }

            val sObj = o["s"] as? JsonObject
            if (sObj != null) {
                for ((mid, sel) in sObj) {
                    val so = sel as? JsonObject ?: continue
                    val sms = (so["ms"]?.jsonPrimitive?.longOrNull ?: 0L).coerceAtLeast(0L)
                    val sp = (so["p"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
                    val c = bucket.songs.getOrPut(mid) { Counter() }
                    c.ms = if (isNewDay) sms else maxOf(c.ms, sms)
                    c.plays = if (isNewDay) sp else maxOf(c.plays, sp)
                }
            }

            val aObj = o["a"] as? JsonObject
            if (aObj != null) {
                for ((name, ael) in aObj) {
                    val ao = ael as? JsonObject ?: continue
                    val mid = ao["m"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    val ams = (ao["ms"]?.jsonPrimitive?.longOrNull ?: 0L).coerceAtLeast(0L)
                    val ap = (ao["p"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
                    val c = bucket.artists.getOrPut(name) { ArtistCounter(mid = mid) }
                    if (c.mid.isNullOrBlank() && mid != null) c.mid = mid
                    c.ms = if (isNewDay) ams else maxOf(c.ms, ams)
                    c.plays = if (isNewDay) ap else maxOf(c.plays, ap)
                }
            }

            val hourlySum = bucket.hourlyMs.sum()
            val songMsSum = bucket.songs.values.sumOf { it.ms }
            val songPlaysSum = bucket.songs.values.sumOf { it.plays }
            bucket.totalMs = maxOf(bucket.totalMs, inMs, hourlySum, songMsSum)
            bucket.totalPlays = maxOf(bucket.totalPlays, inPlays, songPlaysSum)
        }
    }

    internal fun serializeToJson(): String {
        val root = buildJsonObject {
            put("v", 1)
            put("meta", buildJsonObject {
                for ((mid, m) in songMeta) {
                    put(mid, buildJsonObject {
                        put("id", m.id)
                        put("t", m.title)
                        put("a", m.artist)
                        put("am", m.artistMid ?: "")
                        put("alM", m.albumMid)
                        put("alN", m.albumName)
                        put("mm", m.mediaMid)
                        put("d", m.durationMs)
                    })
                }
            })
            put("days", buildJsonObject {
                for ((dayKey, b) in days) {
                    put(dayKey, buildJsonObject {
                        put("ms", b.totalMs)
                        put("p", b.totalPlays)
                        put("h", buildJsonArray {
                            for (h in 0 until 24) add(kotlinx.serialization.json.JsonPrimitive(b.hourlyMs[h]))
                        })
                        put("s", buildJsonObject {
                            for ((mid, c) in b.songs) {
                                put(mid, buildJsonObject {
                                    put("ms", c.ms)
                                    put("p", c.plays)
                                })
                            }
                        })
                        put("a", buildJsonObject {
                            for ((name, c) in b.artists) {
                                put(name, buildJsonObject {
                                    put("m", c.mid ?: "")
                                    put("ms", c.ms)
                                    put("p", c.plays)
                                })
                            }
                        })
                    })
                }
            })
        }
        return root.toString()
    }

    internal fun mergeFromJson(raw: String) {
        runCatching {
            val root = Json.parseToJsonElement(raw).jsonObject
            val metaObj = root["meta"] as? JsonObject
            if (metaObj != null) {
                for ((mid, el) in metaObj) {
                    if (mid.isBlank() || mid in songMeta) continue
                    val o = el as? JsonObject ?: continue
                    songMeta[mid] = SongMeta(
                        id = o["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                        mid = mid,
                        title = o["t"]?.jsonPrimitive?.content.orEmpty(),
                        artist = o["a"]?.jsonPrimitive?.content.orEmpty(),
                        artistMid = o["am"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                        albumMid = o["alM"]?.jsonPrimitive?.content.orEmpty(),
                        albumName = o["alN"]?.jsonPrimitive?.content.orEmpty(),
                        mediaMid = o["mm"]?.jsonPrimitive?.content.orEmpty(),
                        durationMs = o["d"]?.jsonPrimitive?.longOrNull ?: 0L,
                    )
                }
            }

            val daysObj = root["days"] as? JsonObject
            if (daysObj != null) {
                for ((dayKey, el) in daysObj) {
                    val o = el as? JsonObject ?: continue
                    val bucket = days.getOrPut(dayKey) { DayBucket() }
                    bucket.totalMs += o["ms"]?.jsonPrimitive?.longOrNull ?: 0L
                    bucket.totalPlays += o["p"]?.jsonPrimitive?.intOrNull ?: 0

                    val hArr = o["h"] as? JsonArray
                    if (hArr != null) {
                        val len = minOf(24, hArr.size)
                        for (h in 0 until len) {
                            bucket.hourlyMs[h] += hArr[h].jsonPrimitive.longOrNull ?: 0L
                        }
                    }

                    val sObj = o["s"] as? JsonObject
                    if (sObj != null) {
                        for ((mid, sel) in sObj) {
                            val so = sel as? JsonObject ?: continue
                            val c = bucket.songs.getOrPut(mid) { Counter() }
                            c.ms += so["ms"]?.jsonPrimitive?.longOrNull ?: 0L
                            c.plays += so["p"]?.jsonPrimitive?.intOrNull ?: 0
                        }
                    }

                    val aObj = o["a"] as? JsonObject
                    if (aObj != null) {
                        for ((name, ael) in aObj) {
                            val ao = ael as? JsonObject ?: continue
                            val mid = ao["m"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                            val c = bucket.artists.getOrPut(name) { ArtistCounter(mid = mid) }
                            if (c.mid.isNullOrBlank() && mid != null) c.mid = mid
                            c.ms += ao["ms"]?.jsonPrimitive?.longOrNull ?: 0L
                            c.plays += ao["p"]?.jsonPrimitive?.intOrNull ?: 0
                        }
                    }
                }
            }
        }
    }

    private fun bumpRevisionOnMain() {
        val h = mainHandler
        if (h == null || Looper.myLooper() == h.looper) {
            revisionState.value += 1
        } else {
            h.post { revisionState.value += 1 }
        }
    }

    private fun persistAsync(payload: String) {
        val target = storeFile
        val ctx = appContext
        if (target == null && ctx == null) return
        ioExecutor.execute {
            if (target != null) {
                runCatching {
                    val tmp = File(target.parentFile, "${target.name}.tmp")
                    tmp.writeText(payload, Charsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(payload, Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
            if (ctx != null) {
                runCatching {
                    ListeningStatsBackup.mirrorPayloadIfBound(ctx, payload)
                }
            }
        }
    }

    private fun loadRawFromDisk(): String? {
        val target = storeFile ?: return null
        if (!target.exists()) return null
        return runCatching { target.readText(Charsets.UTF_8) }.getOrNull()
    }
}

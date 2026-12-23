package com.neomusic.qq

import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.Song
import com.neomusic.qq.ui.ListeningStats
import com.neomusic.qq.ui.StatsRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class ListeningStatsTest {

    @Before
    fun setUp() {
        ListeningStats.resetForTest()
    }

    private fun song(mid: String, title: String, artist: String, artistMid: String = "AM_$artist") = Song(
        id = mid.hashCode().toLong(),
        mid = mid,
        title = title,
        artists = listOf(ArtistRef(id = 1L, mid = artistMid, name = artist)),
        albumMid = "ALB_$mid",
        albumName = "Album",
        durationMs = 240_000L,
        mediaMid = mid,
    )

    @Test
    fun `accumulates real playback duration and ignores paused ticks`() {
        val s = song("M1", "Song A", "Artist A")
        val day = LocalDate.of(2026, 12, 24)
        var t = 1_000_000L
        // 16 ticks of 1s playing -> 16s duration, 1 effective play (>= 15s)
        for (i in 0 until 16) {
            ListeningStats.recordTick(true, s, i * 1_000L, t, day, 21)
            t += 1_000L
        }
        // 10 ticks paused -> must not add duration or plays
        for (i in 0 until 10) {
            ListeningStats.recordTick(false, s, 16_000L, t, day, 21)
            t += 1_000L
        }

        val snap = ListeningStats.buildSnapshot(StatsRange.TODAY, day)
        assertEquals(16_000L, snap.totalMs)
        assertEquals(1, snap.totalPlays)
        assertEquals(1, snap.topSongs.size)
        assertEquals("M1", snap.topSongs.first().song.mid)
    }

    @Test
    fun `short skips under 15s do not increment play count while repeat-1 loop counts again`() {
        val skipped = song("SKIP", "Quick Skip", "Artist X")
        val looped = song("LOOP", "Repeat Song", "Artist Y")
        val day = LocalDate.of(2026, 12, 24)
        var t = 2_000_000L

        // 5 seconds of skipped song -> 0 plays
        for (i in 0 until 5) {
            ListeningStats.recordTick(true, skipped, i * 1_000L, t, day, 10)
            t += 1_000L
        }
        // 25 seconds of looped song -> 1 play
        for (i in 0 until 25) {
            ListeningStats.recordTick(true, looped, i * 1_000L, t, day, 10)
            t += 1_000L
        }
        // Loop back to position 1000ms and play 16 more seconds -> 2nd play!
        for (i in 1..16) {
            ListeningStats.recordTick(true, looped, i * 1_000L, t, day, 10)
            t += 1_000L
        }

        val snap = ListeningStats.buildSnapshot(StatsRange.TODAY, day)
        assertEquals(2, snap.totalPlays)
        val top = snap.topSongs.first()
        assertEquals("LOOP", top.song.mid)
        assertEquals(2, top.plays)
    }

    @Test
    fun `aggregates day month year and all ranges accurately`() {
        val s1 = song("S1", "Daily Hit", "Jay")
        val s2 = song("S2", "Monthly Hit", "Eason")
        val s3 = song("S3", "Last Year Classic", "JJ")

        val today = LocalDate.of(2026, 12, 24)
        val earlierMonth = LocalDate.of(2026, 12, 5)
        val earlierYear = LocalDate.of(2026, 6, 12)
        val lastYear = LocalDate.of(2025, 11, 1)

        fun play20s(s: Song, d: LocalDate, h: Int) {
            var t = 10_000_000L
            for (i in 0 until 20) {
                ListeningStats.recordTick(true, s, i * 1_000L, t, d, h)
                t += 1_000L
            }
            ListeningStats.recordTick(false, s, 20_000L, t, d, h)
        }

        play20s(s1, today, 22)
        play20s(s2, earlierMonth, 14)
        play20s(s2, earlierYear, 9)
        play20s(s3, lastYear, 8)

        assertEquals(20_000L, ListeningStats.buildSnapshot(StatsRange.TODAY, today).totalMs)
        assertEquals(40_000L, ListeningStats.buildSnapshot(StatsRange.MONTH, today).totalMs)
        assertEquals(60_000L, ListeningStats.buildSnapshot(StatsRange.YEAR, today).totalMs)
        assertEquals(80_000L, ListeningStats.buildSnapshot(StatsRange.ALL, today).totalMs)
        assertEquals("Eason", ListeningStats.buildSnapshot(StatsRange.YEAR, today).topArtists.first().name)
    }

    @Test
    fun `json round-trip preserves buckets and metadata`() {
        val s = song("RT1", "Round Trip", "Singer Z")
        val day = LocalDate.of(2026, 12, 24)
        var t = 5_000_000L
        for (i in 0 until 18) {
            ListeningStats.recordTick(true, s, i * 1_000L, t, day, 20)
            t += 1_000L
        }
        val json = ListeningStats.serializeToJson()

        ListeningStats.resetForTest()
        ListeningStats.mergeFromJson(json)

        val snap = ListeningStats.buildSnapshot(StatsRange.TODAY, day)
        assertEquals(18_000L, snap.totalMs)
        assertEquals(1, snap.totalPlays)
        assertEquals("Round Trip", snap.topSongs.single().song.title)
        assertEquals("Singer Z", snap.topArtists.single().name)
    }

    @Test
    fun `builds sensible fun equivalents across scales`() {
        val shortEq = ListeningStats.buildEquivalents(48 * 60_000L) // 48 min
        assertEquals(3, shortEq.size)
        assertTrue(shortEq.any { it.label.contains("番剧") })

        val midEq = ListeningStats.buildEquivalents(5 * 3_600_000L) // 5 hours
        assertTrue(midEq.any { it.label.contains("高铁") })

        val longEq = ListeningStats.buildEquivalents(50 * 3_600_000L) // 50 hours
        assertTrue(longEq.any { it.label.contains("地球") })
    }

    @Test
    fun `filters arbitrary historical years and exposes selectable years`() {
        val s2025 = song("Y25", "2025 Anthem", "Artist 2025")
        val s2026 = song("Y26", "2026 Hit", "Artist 2026")
        val today = LocalDate.of(2026, 12, 24)

        fun play20s(s: Song, d: LocalDate) {
            var ts = 20_000_000L
            for (i in 0 until 20) {
                ListeningStats.recordTick(true, s, i * 1_000L, ts, d, 19)
                ts += 1_000L
            }
            ListeningStats.recordTick(false, s, 20_000L, ts, d, 19)
        }

        play20s(s2025, LocalDate.of(2025, 8, 15))
        play20s(s2026, today)

        val snap2025 = ListeningStats.buildSnapshot(StatsRange.YEAR, today, year = 2025)
        assertEquals("2025 年", snap2025.periodLabel)
        assertEquals("2025 年月度趋势", snap2025.chartTitle)
        assertEquals(20_000L, snap2025.totalMs)
        assertEquals("Y25", snap2025.topSongs.single().song.mid)

        val snap2024 = ListeningStats.buildSnapshot(StatsRange.YEAR, today, year = 2024)
        assertEquals("2024 年", snap2024.periodLabel)
        assertEquals(0L, snap2024.totalMs)

        val years = ListeningStats.selectableYears(today)
        assertEquals(2026, years.first())
        assertTrue(years.contains(2025))
        assertTrue(years.contains(2021))
    }

    @Test
    fun `filters arbitrary historical dates and months`() {
        val sDec5 = song("D5", "Dec 5 Song", "Artist D")
        val sJun = song("J6", "June Song", "Artist J")
        val today = LocalDate.of(2026, 12, 24)

        fun play20s(s: Song, d: LocalDate) {
            var ts = 30_000_000L
            for (i in 0 until 20) {
                ListeningStats.recordTick(true, s, i * 1_000L, ts, d, 16)
                ts += 1_000L
            }
            ListeningStats.recordTick(false, s, 20_000L, ts, d, 16)
        }

        play20s(sDec5, LocalDate.of(2026, 12, 5))
        play20s(sJun, LocalDate.of(2026, 6, 18))

        val daySnap = ListeningStats.buildSnapshot(StatsRange.TODAY, today, date = LocalDate.of(2026, 12, 5))
        assertEquals("12 月 5 日", daySnap.periodLabel)
        assertEquals("12 月 5 日时段分布", daySnap.chartTitle)
        assertEquals(20_000L, daySnap.totalMs)
        assertEquals("D5", daySnap.topSongs.single().song.mid)

        val monthSnap = ListeningStats.buildSnapshot(StatsRange.MONTH, today, month = YearMonth.of(2026, 6))
        assertEquals("6 月", monthSnap.periodLabel)
        assertEquals("6 月每日听歌", monthSnap.chartTitle)
        assertEquals(20_000L, monthSnap.totalMs)
        assertEquals("J6", monthSnap.topSongs.single().song.mid)

        assertTrue(ListeningStats.selectableDates(today).contains(LocalDate.of(2026, 6, 18)))
        assertTrue(ListeningStats.selectableMonths(today).contains(YearMonth.of(2026, 6)))
    }
}

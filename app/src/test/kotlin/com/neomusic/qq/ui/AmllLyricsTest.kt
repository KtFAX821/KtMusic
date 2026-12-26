package com.neomusic.qq.ui

import com.neomusic.qq.data.qq.parseQrc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmllLyricsTest {

    @Test
    fun `synthesizes continuous per-character timeline for pure music chinese lyric`() {
        val text = "此歌曲为没有填词的纯音乐，请您欣赏"
        val line = AmllLine(startMs = 0L, endMs = 68_000L, text = text)
        val words = synthesizeWords(line)

        assertEquals(text.length, words.size)
        assertEquals(text, words.joinToString("") { it.text })
        assertEquals(0L, words.first().startMs)
        assertEquals(68_000L, words.last().endMs)
        for (i in 1 until words.size) {
            assertEquals(words[i - 1].endMs, words[i].startMs)
            assertTrue(words[i].endMs > words[i].startMs)
        }
    }

    @Test
    fun `keeps latin words intact with trailing space and splits cjk per character`() {
        val line = AmllLine(startMs = 1_000L, endMs = 11_000L, text = "Pure Music 纯音乐")
        val words = synthesizeWords(line)

        assertEquals(listOf("Pure ", "Music ", "纯", "音", "乐"), words.map { it.text })
        assertEquals(1_000L, words.first().startMs)
        assertEquals(11_000L, words.last().endMs)
    }

    @Test
    fun `handles empty text gracefully`() {
        val line = AmllLine(startMs = 0L, endMs = 5_000L, text = "")
        assertTrue(synthesizeWords(line).isEmpty())
    }

    @Test
    fun `parseQrc does not double-add start on early lines with absolute word timestamps`() {
        val qrc = "[3000,4000]世(3000,500)界(3500,500)"
        val lines = parseQrc(qrc)
        assertEquals(1, lines.size)
        assertEquals(3000L, lines[0].startMs)
        assertEquals(3000L, lines[0].words[0].startMs)
        assertEquals(3500L, lines[0].words[0].endMs)
        assertEquals(3500L, lines[0].words[1].startMs)
        assertEquals(4000L, lines[0].words[1].endMs)
    }

    @Test
    fun `parseQrc still supports relative word timestamps`() {
        val qrc = "[3000,4000]世(0,500)界(500,500)"
        val lines = parseQrc(qrc)
        assertEquals(1, lines.size)
        assertEquals(3000L, lines[0].words[0].startMs)
        assertEquals(3500L, lines[0].words[1].startMs)
    }

    @Test
    fun `parseQrc and parseAmllLyrics honor offset tag`() {
        val qrc = "[offset:500]\n[5000,2000]你(5000,1000)好(6000,1000)"
        val qrcLines = parseQrc(qrc)
        assertEquals(4500L, qrcLines[0].startMs)
        assertEquals(4500L, qrcLines[0].words[0].startMs)
        assertEquals(6500L, qrcLines[0].endMs)

        val lrc = "[offset:-600]\n[00:10.00]第一句\n[00:15.00]第二句"
        val lrcLines = parseAmllLyrics(lrc, 30_000L)
        assertEquals(10_600L, lrcLines[0].startMs)
        assertEquals(15_600L, lrcLines[1].startMs)
    }

    @Test
    fun `smooth clock anchors immediately, updates frozen on paused seek, and caps extrapolation`() {
        val clock = SmoothClock()
        val t0 = 1_000_000_000L
        clock.onTick(10_000L, t0)
        clock.setPlaying(true, t0)

        // 120ms later -> 10_120ms
        assertEquals(10_120L, clock.valueAt(t0 + 120_000_000L))
        // 500ms later without new tick (buffering) -> capped at +250ms (10_250ms)
        assertEquals(10_250L, clock.valueAt(t0 + 500_000_000L))

        // Pause freezes at rendered (10_250ms)
        clock.setPlaying(false, t0 + 500_000_000L)
        assertEquals(10_250L, clock.valueAt(t0 + 900_000_000L))

        // Seeking while paused updates frozen position immediately
        clock.onTick(25_000L, t0 + 950_000_000L)
        assertEquals(25_000L, clock.valueAt(t0 + 1_000_000_000L))
    }
}

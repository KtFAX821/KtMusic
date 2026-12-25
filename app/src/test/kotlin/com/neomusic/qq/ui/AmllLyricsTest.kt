package com.neomusic.qq.ui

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
}

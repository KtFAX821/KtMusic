package com.neomusic.qq.data.qq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrcTest {

    @Test
    fun unwrapLyricXmlPreservesLinesAfterUnescapedDoubleQuotes() {
        // Reproduces Cornelia Street (Taylor Swift): unescaped " before "I rent a place on Cornelia Street"
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <QrcInfos>
            <QrcHeadInfo SaveTime="123" Version="100"/>
            <LyricInfo LyricCount="1">
            <Lyric_1 LyricType="1" LyricContent="[0,2000]We (0,500)were (500,500)in (1000,500)the (1500,500)backseat
            [2000,3000]Drunk (2000,1000)on (3000,1000)something (4000,1000)stronger
            [5000,3000]"I (5000,500)rent (5500,500)a (6000,500)place (6500,500)on (7000,500)Cornelia (7500,300)Street"
            [8000,2000]I (8000,500)say (8500,500)casually (9000,500)in (9500,500)the (9800,200)car"/>
            </LyricInfo>
            </QrcInfos>
        """.trimIndent()

        val decoded = decodeQrcPayload(xml)
        assertNotNull(decoded)
        val lines = parseQrc(decoded!!)
        assertEquals(4, lines.size)
        assertTrue(lines[2].text.contains("Cornelia Street"))
        assertTrue(lines[3].text.contains("casually in the car"))
    }

    @Test
    fun parseQrcHandlesPlainLineWithoutWordTagsAndCrLf() {
        val raw = "[1000,2000]Plain line without word tags\r\n[3000,2000]Word(3000,1000)Timed(4000,1000)"
        val lines = parseQrc(raw)
        assertEquals(2, lines.size)
        assertEquals("Plain line without word tags", lines[0].text)
        assertEquals("WordTimed", lines[1].text)
    }
}

package com.neomusic.qq.data.qq

import com.neomusic.qq.data.CoverPalette

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 数据层解析的单元测试。
 *
 * 全部用内联的最小 JSON，而不是线上抓包 fixture：fixture 会被接口变动拖坏，
 * 而这里要锁的是解析规则本身（新旧两种歌曲形态、歌单 creator 的三种写法、
 * 凭据规范化、音质前缀映射、QRC 解密与词级时间轴）。
 */
class QQMusicParsingTest {

    private fun obj(text: String): JsonObject =
        Json.parseToJsonElement(text) as JsonObject

    // MARK: 歌曲

    @Test
    fun `new song shape parses singers album and media mid`() {
        val song = parseSong(
            obj(
                """{"id":123,"mid":"002abc","name":"Title","interval":215,
                   "singer":[{"id":1,"mid":"s1","name":"A"},{"id":2,"mid":"s2","title":"B"}],
                   "album":{"id":9,"mid":"alb","title":"Album"},"file":{"media_mid":"mm"}}""",
            ),
        )
        assertNotNull(song)
        assertEquals(123L, song!!.id)
        assertEquals("002abc", song.mid)
        assertEquals("Title", song.title)
        assertEquals(215_000L, song.durationMs)
        assertEquals("A / B", song.artist)
        assertEquals("alb", song.albumMid)
        assertEquals("Album", song.albumName)
        assertEquals("mm", song.mediaMid)
        assertEquals("https://y.qq.com/music/photo_new/T002R500x500M000alb.jpg", song.artwork)
    }

    @Test
    fun `legacy song shape parses songmid and strMediaMid`() {
        val song = parseSong(
            obj(
                """{"songid":55,"songmid":"003xyz","songname":"Old","albummid":"a2",
                   "albumname":"A2","strMediaMid":"mm2","singer":[{"id":3,"name":"C"}]}""",
            ),
        )
        assertNotNull(song)
        assertEquals(55L, song!!.id)
        assertEquals("003xyz", song.mid)
        assertEquals("Old", song.title)
        assertEquals("a2", song.albumMid)
        assertEquals("mm2", song.mediaMid)
    }

    @Test
    fun `song without mid is dropped instead of producing a broken entry`() {
        assertNull(parseSong(obj("""{"id":1,"name":"NoMid"}""")))
    }

    // MARK: 歌单

    @Test
    fun `playlist creator accepts object string and owner fallback`() {
        val fromObject = parsePlaylist(
            obj("""{"dissid":1,"dissname":"P1","creator":{"name":"N1"}}"""),
            ownerName = "fallback",
            subscribed = true,
        )
        val fromString = parsePlaylist(
            obj("""{"dissid":2,"dissname":"P2","creator":"N2"}"""),
            ownerName = "fallback",
            subscribed = false,
        )
        val fromOwner = parsePlaylist(
            obj("""{"dissid":3,"dissname":"P3"}"""),
            ownerName = "owner",
            subscribed = false,
        )
        assertEquals("N1", fromObject?.creator)
        assertTrue(fromObject!!.isSubscribed)
        assertEquals("N2", fromString?.creator)
        assertEquals("owner", fromOwner?.creator)
    }

    @Test
    fun `playlist without positive id or title is dropped`() {
        assertNull(parsePlaylist(obj("""{"dissid":0,"dissname":"X"}"""), "", false))
        assertNull(parsePlaylist(obj("""{"dissid":9}"""), "", false))
    }

    // MARK: 凭据

    @Test
    fun `cookie uin drops the o prefix and leading zeroes`() {
        val credential = QQCredential.fromCookie("uin=o0123456789; qm_keyst=ABCDEFGHIJKL")
        assertNotNull(credential)
        assertEquals("123456789", credential!!.uin)
        assertTrue(credential.isValid)
    }

    @Test
    fun `cookie accepts wechat wxuin and qqmusic_key alias`() {
        val credential = QQCredential.fromCookie("wxuin=o01234567; qqmusic_key=ZZZZZZZZZZZ")
        assertNotNull(credential)
        assertEquals("1234567", credential!!.uin)
        assertEquals("ZZZZZZZZZZZ", credential.musicKey)
    }

    @Test
    fun `cookie missing uin or ticket is rejected with a reason`() {
        assertNull(QQCredential.fromCookie("qm_keyst=ABCDEFGHIJKL"))
        assertNull(QQCredential.fromCookie("uin=o0123456789"))
        assertNull(QQCredential.fromCookie(""))
        assertEquals("缺少 uin", QQCredential.missingFields("qm_keyst=ABCDEFGHIJKL"))
        assertEquals("缺少 qm_keyst / qqmusic_key", QQCredential.missingFields("uin=123456789"))
        assertNull(QQCredential.missingFields("uin=123456789; qm_keyst=ABCDEFGHIJKL"))
    }

    // MARK: 音质

    @Test
    fun `quality filename follows the verified prefix mapping`() {
        assertEquals("M500abcdefmedia.mp3", Quality.STANDARD.filename("abcdef", "media"))
        assertEquals("M800abcdefmedia.mp3", Quality.HIGH.filename("abcdef", "media"))
        assertEquals("F000abcdefflacmedia.flac", Quality.LOSSLESS.filename("abcdef", "flacmedia"))
        assertEquals(
            "media_mid 为空串时退回 songmid",
            "F000abcdefabcdef.flac",
            Quality.LOSSLESS.filename("abcdef", ""),
        )
        // 线上实测只有这三档能真拿到（A000/RS01/O801 全部 404），档位数本身也要守住。
        assertEquals("只有三档真实音质", 3, Quality.entries.size)
        assertEquals("标准档不降级", listOf(Quality.STANDARD), Quality.STANDARD.fallbacks)
        assertEquals(
            "无损按 320 → 128 降级",
            listOf(Quality.LOSSLESS, Quality.HIGH, Quality.STANDARD),
            Quality.LOSSLESS.fallbacks,
        )
    }

    // MARK: 逐字歌词（QRC）

    private val qrcKey = byteArrayOf(
        0x40, 0x5D, 0x22, 0x31, 0x30, 0x30, 0x30, 0x32, 0x32, 0x30,
        0x36, 0x31, 0x33, 0x35, 0x32, 0x30, 0x31, 0x30, 0x30,
    )

    private fun encodeQrcPayload(text: String, subtract: Boolean): String {
        val raw = text.toByteArray(Charsets.UTF_8)
        val deflater = java.util.zip.Deflater()
        deflater.setInput(raw)
        deflater.finish()
        val buffer = ByteArray(raw.size * 2 + 256)
        val size = deflater.deflate(buffer)
        deflater.end()
        val out = ByteArray(size) { i ->
            val k = qrcKey[i % qrcKey.size].toInt() and 0xFF
            val b = buffer[i].toInt() and 0xFF
            (if (subtract) (b + k) and 0xFF else b xor k).toByte()
        }
        return out.joinToString("") { "%02X".format(it) }
    }

    @Test
    fun `qrc payload decodes in both known key encodings`() {
        val text = "[0,1000](0,500,Hel)(500,500,lo)"
        assertEquals(text, decodeQrcPayload(encodeQrcPayload(text, subtract = false)))
        assertEquals(text, decodeQrcPayload(encodeQrcPayload(text, subtract = true)))
        assertNull("不是十六进制就直接失败", decodeQrcPayload("zzzz"))
        assertNull("空串直接失败", decodeQrcPayload(""))
    }

    @Test
    fun `qrc parser keeps word timings and skips tag lines`() {
        val lines = parseQrc(
            "[1000,2000]Hello (0,500)world(500,800)\n" +
                "[ti:title]\n" +
                "[offset:0]\n" +
                "[5000,1000]Again(0,1000)\n",
        )
        assertEquals(2, lines.size)
        assertEquals("Hello world", lines[0].text)
        assertEquals(1000L, lines[0].words[0].startMs)
        assertEquals(1500L, lines[0].words[0].endMs)
        assertEquals(2300L, lines[0].words[1].endMs)
        assertEquals(5000L, lines[1].startMs)
    }

    @Test
    fun `reveal advances word by word and interpolates inside a word`() {
        val line = parseQrc("[0,2000]abcd(0,1000)efgh(1000,1000)").single()
        assertEquals(0.0, line.revealedChars(0).toDouble(), 0.001)
        assertEquals(2.0, line.revealedChars(500).toDouble(), 0.001)
        assertEquals(4.0, line.revealedChars(1000).toDouble(), 0.001)
        assertEquals(6.0, line.revealedChars(1500).toDouble(), 0.001)
        assertEquals(8.0, line.revealedChars(2000).toDouble(), 0.001)
    }

    @Test
    fun `empty or tag-only lyrics produce nothing instead of throwing`() {
        assertEquals(0, parseQrc("").size)
        assertEquals(0, parseQrc("[ti:only tags]").size)
        assertFalse(parseQrc("[0,100](0,100)").isNotEmpty())
    }

    @Test
    fun `real qrc payload from lyric_download decrypts into word timed lines`() {
        val raw = javaClass.classLoader!!
            .getResourceAsStream("qqmusic/qrc_xiang.xml")!!
            .bufferedReader().readText()
        val cdata = Regex("""<content[^>]*><!\[CDATA\[(.*?)]]></content>""", RegexOption.DOT_MATCHES_ALL)
            .find(raw)!!.groupValues[1]
        val payload = decodeQrcPayload(cdata)
        assertNotNull("3DES + 裸 deflate 应该能解开线上载荷", payload)
        val lines = parseQrc(payload!!)
        assertTrue("行数=${lines.size} payloadHead=${payload.take(220).replace("\n", "\\n")}", lines.size > 20)
        assertTrue("词数应该大于 100，实际 ${lines.sumOf { it.words.size }}", lines.sumOf { it.words.size } > 100)
        assertTrue("首行不该是空的", lines.first().text.isNotBlank())
        assertTrue("词时间必须递增", lines.first().words.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
    }

    // MARK: 封面取色

    @Test
    fun `palette extraction recovers the dominant colours`() {
        val red = 0xFFCC2222.toInt()
        val green = 0xFF22CC44.toInt()
        val blue = 0xFF2244CC.toInt()
        val pixels = IntArray(400) { i ->
            when {
                i < 200 -> red
                i < 300 -> green
                else -> blue
            }
        }
        val palette = CoverPalette.extract(pixels, k = 3)
        assertEquals("三个簇都应该保留", 3, palette.size)
        fun near(actual: Int, expected: Int): Boolean {
            fun ch(c: Int, s: Int) = (c ushr s) and 0xFF
            return kotlin.math.abs(ch(actual, 16) - ch(expected, 16)) <= 12 &&
                kotlin.math.abs(ch(actual, 8) - ch(expected, 8)) <= 12 &&
                kotlin.math.abs(ch(actual, 0) - ch(expected, 0)) <= 12
        }
        assertTrue("最大的簇应该是红色 ${palette.map { Integer.toHexString(it) }}", near(palette[0], red))
        assertTrue("其余簇应覆盖绿与蓝", palette.drop(1).any { near(it, green) } && palette.any { near(it, blue) })
    }

    @Test
    fun `palette ignores transparent and near black pixels`() {
        val pixels = IntArray(100) { i ->
            when {
                i < 50 -> 0x00000000
                i < 80 -> 0xFF050505.toInt()
                else -> 0xFFF8F8F8.toInt()
            }
        }
        assertEquals("全是无效像素时应返回空", 0, CoverPalette.extract(pixels, k = 3).size)
    }

    @Test
    fun `lyricify gaussian kernel is symmetric and normalised`() {
        val (center, taps) = com.neomusic.qq.data.LyricifyGaussian.kernelTaps()
        assertEquals("hlsl 里是 77 抽头", 77, taps.size)
        // 成对采样 + 中心点，总和应归一化到 1。
        val total = center + 2f * taps.sumOf { it.second.toDouble() }.toFloat()
        assertEquals("核必须归一化", 1.0, total.toDouble(), 0.002)
        // 成对双线性采样的半像素中心：2i + 1.5，最后一抽被压到 153.0。
        assertEquals(1.5f, taps.first().first, 0.01f)
        assertEquals(153.0f, taps.last().first, 0.01f)
        taps.zipWithNext().forEach { (a, b) -> assertTrue("偏移必须单调递增", b.first > a.first) }
        taps.dropLast(1).forEachIndexed { i, (offset, _) ->
            // 末尾几个抽头有 ~0.01 的累积漂移（hlsl 表本身如此），容差给到 0.05。
            assertEquals(2f * i + 1.5f, offset, 0.05f)
        }
        taps.zipWithNext().forEach { (a, b) -> assertTrue("权重应单调递减", a.second > b.second) }
    }

    @Test
    fun `pinch mesh matches lyricify control grid math`() {
        val mesh = com.neomusic.qq.data.LyricifyPinch.build(presetIndex = 0, subdivisionLevels = 0)
        assertEquals("portrait 预设是 6x6", 6, mesh.rows)
        assertEquals(36, mesh.vertices.size)
        assertEquals("(6-1)*(6-1)*6 个索引", 150, mesh.indices.size)
        // 四角必须是 NDC 的 (±1, ±1)：控制点 0,0 与 1,1 经 *2-1 得到。
        val first = mesh.vertices.first()
        assertEquals(-1f, first.fromX, 0.001f)
        assertEquals(-1f, first.fromY, 0.001f)
        val lastV = mesh.vertices.last()
        assertEquals(1f, lastV.fromX, 0.001f)
        assertEquals(1f, lastV.fromY, 0.001f)
    }

    @Test
    fun `pinch phase and easing follow the shader`() {
        // phase = acos(sin(t*pi/5))/pi：t=0 时 sin=0 -> acos(0)=pi/2 -> 0.5
        assertEquals(0.5, com.neomusic.qq.data.LyricifyPinch.phaseAt(0.0), 1e-6)
        // 缓动在两端收敛到 0 与 1
        assertEquals(0.0, com.neomusic.qq.data.LyricifyPinch.pinchMix(0.0), 1e-6)
        assertEquals(1.0, com.neomusic.qq.data.LyricifyPinch.pinchMix(1.0), 1e-6)
        // 三个实例的周期与 hlsl 一致
        assertEquals(120.0, com.neomusic.qq.data.LyricifyPinch.rotationPeriodSec(0), 1e-6)
        assertEquals(90.0, com.neomusic.qq.data.LyricifyPinch.rotationPeriodSec(1), 1e-6)
        assertEquals(70.0, com.neomusic.qq.data.LyricifyPinch.rotationPeriodSec(2), 1e-6)
    }

    @Test
    fun `interlude range only appears for long gaps`() {
        val short = listOf(
            com.neomusic.qq.ui.AmllLine(0, 1_000, "a"),
            com.neomusic.qq.ui.AmllLine(1_500, 2_000, "b"),
        )
        val long = listOf(
            com.neomusic.qq.ui.AmllLine(0, 1_000, "a"),
            com.neomusic.qq.ui.AmllLine(4_500, 5_000, "b"),
        )
        assertNull("空档只有 500ms，不该出圆点", com.neomusic.qq.ui.interludeRange(short, 0))
        assertEquals(1_000L..4_500L, com.neomusic.qq.ui.interludeRange(long, 0))
        assertNull("最后一行没有下一行", com.neomusic.qq.ui.interludeRange(long, 1))
    }

    @Test
    fun `short word still gets a visible fade band`() {
        // like 这类短词：宽度 60px，过渡带原始像素 48px，按固定像素会退化成一条线
        val (a, b) = com.neomusic.qq.ui.wordFadeStops(30f, 60f, 48f)
        assertTrue("过渡带必须有正向宽度 a=$a b=$b", b - a >= 0.2f)
        assertTrue("亮色段必须存在 a=$a", a >= 0f)
        assertTrue("过渡不能超出词尾 b=$b", b <= 1f)
        val (c, d) = com.neomusic.qq.ui.wordFadeStops(60f, 60f, 48f)
        assertEquals("整词唱完：过渡带到末尾", 1f, d)
    }

    @Test
    fun `rewritePlayHost keeps path and vkey query`() {
        val original = "https://aqqmusic.tc.qq.com/amobile.music.tc.qq.com/M500song.mp3?vkey=ABC123&guid=42&uin=0"
        val rewritten = com.neomusic.qq.data.qq.rewritePlayHost(original, "dl.stream.qqmusic.qq.com")
        assertTrue("主机应被替换：$rewritten", rewritten.contains("dl.stream.qqmusic.qq.com"))
        assertTrue("路径要保留", rewritten.contains("/amobile.music.tc.qq.com/M500song.mp3"))
        assertTrue("vkey 要保留", rewritten.contains("vkey=ABC123"))
        assertTrue("guid/uin 要保留", rewritten.contains("guid=42") && rewritten.contains("uin=0"))
        assertEquals("非法 URL 原样返回", "not a url", com.neomusic.qq.data.qq.rewritePlayHost("not a url", "x"))
    }

    @Test
    fun `fav playlist row tolerates real field names`() {
        val json = """{"tid":9806191761,"dirId":18,"name":"过滤掉了听腻的","songnum":97,"logo":"https://music-file.y.qq.com/x.jpg","dirShow":1,"uin":"oioz7KEsNK6Foc"}"""
        val row = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
        val playlist = com.neomusic.qq.data.qq.favPlaylistFrom(row)
        assertNotNull("真实样本应能解析", playlist)
        assertEquals(9806191761L, playlist!!.id)
        assertEquals(18L, playlist!!.dirid)
        assertEquals("过滤掉了听腻的", playlist.title)
        assertEquals(97, playlist.trackCount)
        assertTrue("应标记为收藏歌单", playlist.isSubscribed)
        assertTrue("封面应保留", playlist.artwork!!.contains("music-file.y.qq.com"))
        assertNull(
            "缺标题要丢弃",
            com.neomusic.qq.data.qq.favPlaylistFrom(
                kotlinx.serialization.json.Json.parseToJsonElement("""{"dirId":3}""") as kotlinx.serialization.json.JsonObject,
            ),
        )
    }
}

package com.neomusic.qq.data.qq

import com.neomusic.qq.data.CoverPalette

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 数据层解析的单元测试。
 *
 * 这里只使用内联最小 JSON 与明确标注为虚构的合成 fixture，锁住解析规则本身：
 * 新旧歌曲形态、歌单 creator 的三种写法、凭据规范化、音质前缀映射、
 * 外部 QRC 解码器注入与词级时间轴。样例中的名称、编号、歌词、域名和令牌均为测试编造。
 */
class QQMusicParsingTest {
    private val testArtworkBase = "https://images.example.test"

    @Before
    fun setUp() {
        MusicSourceConfig.artworkBaseUrl = testArtworkBase
    }

    @After
    fun tearDown() {
        MusicSourceConfig.artworkBaseUrl = ""
        MusicSourceConfig.qrcDecryptor = null
    }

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
        assertEquals("$testArtworkBase/T002R500x500M000alb.jpg", song.artwork)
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

    /** 测试专用的原始 deflate 压缩；不涉及任何真实 QRC 密钥或生产加密实现。 */
    private fun rawDeflate(text: String): ByteArray {
        val raw = text.toByteArray(Charsets.UTF_8)
        val deflater = java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(raw)
        deflater.finish()
        val buffer = ByteArray(raw.size * 2 + 64)
        val size = deflater.deflate(buffer)
        deflater.end()
        return buffer.copyOf(size)
    }

    @Test
    fun `qrc payload decodes plaintext and synthetic hex through injected decoder`() {
        val text = "[0,1000](0,500,Hel)(500,500,lo)"
        assertEquals(text, decodeQrcPayload(text))
        assertEquals(text, decodeQrcPayload("<Lyric_1 LyricContent=\"$text\"/>"))
        val compressed = rawDeflate(text)
        val hex = compressed.joinToString("") { "%02X".format(it) }
        MusicSourceConfig.qrcDecryptor = null
        assertNull(decodeQrcPayload(hex))
        MusicSourceConfig.qrcDecryptor = { input -> if (input == hex) compressed else null }
        assertEquals(text, decodeQrcPayload(hex))
        assertNull("非十六进制输入直接失败", decodeQrcPayload("zzzz"))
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
    fun `synthetic qrc xml fixture yields invented word timed lyrics`() {
        val raw = javaClass.classLoader!!
            .getResourceAsStream("qqmusic/qrc_xiang.xml")!!
            .bufferedReader().readText()
        assertTrue("样例必须明确标注为合成数据", raw.contains("SYNTHETIC_TEST_DATA"))
        val cdata = raw.substringAfter("<![CDATA[").substringBefore("]]>")
        val payload = decodeQrcPayload(cdata)
        assertNotNull("合成明文歌词样例应可直接解析", payload)
        val decoded = payload!!
        val lines = parseQrc(decoded)
        assertEquals(24, lines.size)
        assertEquals(144, lines.sumOf { it.words.size })
        assertEquals("星港第01号纸船慢慢驶向晨雾", lines.first().text)
        assertEquals("星港第24号纸船慢慢驶向晨雾", lines.last().text)
        assertTrue("歌词文字均为虚构占位词", decoded.contains("虚构"))
        assertTrue("行时间应严格递增", lines.map { it.startMs }.zipWithNext().all { (a, b) -> a < b })
        assertTrue("词时间必须非递减", lines.first().words.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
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
    fun `lyricify gaussian kernel is paired normalised and monotonic`() {
        val (center, taps) = com.neomusic.qq.data.LyricifyGaussian.kernelTaps()
        assertEquals("运行时生成 64 组对称采样", 64, taps.size)
        assertTrue("中心权重应为正", center > 0f)
        val total = center + 2f * taps.sumOf { it.second.toDouble() }.toFloat()
        assertEquals("核必须归一化", 1.0, total.toDouble(), 0.002)
        val offsets = taps.map { it.first }
        assertTrue("偏移必须为正且严格递增", offsets.all { it > 0f } && offsets.zipWithNext().all { (a, b) -> b > a })
        assertTrue("成对权重必须严格递减", taps.zipWithNext().all { (a, b) -> a.second > b.second })
        assertTrue("首个采样偏移位于 1 与 2 之间", offsets.first() in 1.0f..2.0f)
        assertTrue("末组偏移位于 126.5 与 128 之间", offsets.last() in 126.5f..128.0f)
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
    fun `pinch phase easing and rotation periods match current formulas`() {
        // phase = (1 - cos(t*pi/6)) / 2：从 0 平滑升到 1，再周期性返回。
        assertEquals(0.0, com.neomusic.qq.data.LyricifyPinch.phaseAt(0.0), 1e-6)
        assertEquals(0.5, com.neomusic.qq.data.LyricifyPinch.phaseAt(3.0), 1e-6)
        assertEquals(1.0, com.neomusic.qq.data.LyricifyPinch.phaseAt(6.0), 1e-6)
        assertEquals(0.0, com.neomusic.qq.data.LyricifyPinch.phaseAt(12.0), 1e-6)
        // 五次 Smootherstep 在两端的值。
        assertEquals(0.0, com.neomusic.qq.data.LyricifyPinch.pinchMix(0.0), 1e-6)
        assertEquals(0.5, com.neomusic.qq.data.LyricifyPinch.pinchMix(0.5), 1e-6)
        assertEquals(1.0, com.neomusic.qq.data.LyricifyPinch.pinchMix(1.0), 1e-6)
        // 三个图层的自转周期。
        assertEquals(108.0, com.neomusic.qq.data.LyricifyPinch.rotationPeriodSec(0), 1e-6)
        assertEquals(84.0, com.neomusic.qq.data.LyricifyPinch.rotationPeriodSec(1), 1e-6)
        assertEquals(64.0, com.neomusic.qq.data.LyricifyPinch.rotationPeriodSec(2), 1e-6)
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
    fun `rewritePlayHost keeps path and query using reserved test domains`() {
        val original = "https://origin.media.example.test/archive/M500demo.mp3?token=DEMO_TOKEN&lane=42&listener=0"
        val rewritten = com.neomusic.qq.data.qq.rewritePlayHost(original, "edge.media.example.test")
        assertTrue("主机应被替换：$rewritten", rewritten.contains("edge.media.example.test"))
        assertTrue("路径要保留", rewritten.contains("/archive/M500demo.mp3"))
        assertTrue("令牌参数要保留", rewritten.contains("token=DEMO_TOKEN"))
        assertTrue("lane/listener 要保留", rewritten.contains("lane=42") && rewritten.contains("listener=0"))
        assertEquals("非法 URL 原样返回", "not a url", com.neomusic.qq.data.qq.rewritePlayHost("not a url", "x"))
    }

    @Test
    fun `fav playlist row accepts synthetic v_list fields`() {
        val json = """{"tid":900010020,"dirId":42,"name":"虚构收藏：雨天练习室","songnum":12,"logo":"https://images.example.test/playlists/rain-room.jpg","dirShow":1,"uin":"demo-listener"}"""
        val row = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
        val playlist = com.neomusic.qq.data.qq.favPlaylistFrom(row)
        assertNotNull("虚构样例应能解析", playlist)
        assertEquals(900010020L, playlist!!.id)
        assertEquals(42L, playlist!!.dirid)
        assertEquals("虚构收藏：雨天练习室", playlist.title)
        assertEquals(12, playlist.trackCount)
        assertTrue("应标记为收藏歌单", playlist.isSubscribed)
        assertEquals("https://images.example.test/playlists/rain-room.jpg", playlist.artwork)
        assertNull(
            "缺标题要丢弃",
            com.neomusic.qq.data.qq.favPlaylistFrom(
                kotlinx.serialization.json.Json.parseToJsonElement("""{"dirId":3}""") as kotlinx.serialization.json.JsonObject,
            ),
        )
    }
}


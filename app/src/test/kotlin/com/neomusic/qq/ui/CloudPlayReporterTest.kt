package com.neomusic.qq.ui

import com.neomusic.qq.data.qq.QQCredential
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class CloudPlayReporterTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        CloudPlayReporter.resetForTest()
    }

    @Test
    fun `builds exact PC private ReportPlayRecentlyInfo payload and normalizes cookie`() {
        val cred = QQCredential(
            uin = "2986845860",
            musicKey = "Q_H_L_test_key_123456",
            cookie = "uin=o2986845860; qm_keyst=Q_H_L_test_key_123456",
        )
        val body = CloudPlayReporter.buildReportBodyJson(
            songId = 42123456L,
            nowSec = 1766742000L,
            cred = cred,
            guid = "AABBCCDDEEFF00112233445566778899",
        )
        val root = json.parseToJsonElement(body).jsonObject
        val comm = root["comm"]!!.jsonObject
        assertEquals("19", comm["ct"]!!.jsonPrimitive.content)
        assertEquals("2276", comm["cv"]!!.jsonPrimitive.content)
        assertEquals("qqmusic", comm["tmeAppID"]!!.jsonPrimitive.content)
        assertEquals("AABBCCDDEEFF00112233445566778899", comm["guid"]!!.jsonPrimitive.content)
        assertEquals("2986845860", comm["uin"]!!.jsonPrimitive.content)
        assertEquals("Q_H_L_test_key_123456", comm["authst"]!!.jsonPrimitive.content)
        assertEquals(2, comm["tmeLoginType"]!!.jsonPrimitive.int)

        val reqObj = root["music.musicasset.PlayRecentlyWrite.ReportPlayRecentlyInfo"]!!.jsonObject
        assertEquals("music.musicasset.PlayRecentlyWrite", reqObj["module"]!!.jsonPrimitive.content)
        assertEquals("ReportPlayRecentlyInfo", reqObj["method"]!!.jsonPrimitive.content)
        val item = reqObj["param"]!!.jsonObject["data"]!!.jsonArray[0].jsonObject
        assertEquals("42123456", item["id"]!!.jsonPrimitive.content)
        assertEquals(1766742000L, item["lastTime"]!!.jsonPrimitive.long)
        assertEquals(1, item["listenCnt"]!!.jsonPrimitive.int)
        assertEquals(2, item["type"]!!.jsonPrimitive.int)

        val cookie = CloudPlayReporter.buildNormalizedCookie(cred)
        assertTrue(cookie.contains("qqmusic_uin=2986845860"))
        assertTrue(cookie.contains("qqmusic_key=Q_H_L_test_key_123456"))
        assertTrue(cookie.contains("tmeLoginType=2"))
    }

    @Test
    fun `detects WeChat login type 1 when wxuin is present without uin`() {
        assertEquals(1, CloudPlayReporter.detectLoginType("wxuin=115292150460; qm_keyst=W_X_test"))
        assertEquals(1, CloudPlayReporter.detectLoginType("uin=123456; tmeLoginType=1"))
        assertEquals(2, CloudPlayReporter.detectLoginType("uin=123456; qm_keyst=Q_H_L_test"))
    }

    @Test
    fun `reportSync succeeds on ret=0 and fails cleanly on non-zero ret`() {
        val server = ServerSocket(0)
        val port = server.localPort
        val capturedContentType = AtomicReference<String>("")

        val t = thread(isDaemon = true) {
            try {
                repeat(2) { idx ->
                    server.accept().use { sock ->
                        val raw = ByteArray(4096)
                        val len = sock.getInputStream().read(raw)
                        val reqText = String(raw, 0, len.coerceAtLeast(0))
                        reqText.lineSequence().firstOrNull { it.startsWith("Content-Type:", ignoreCase = true) }?.let {
                            capturedContentType.set(it)
                        }
                        val ret = if (idx == 0) 0 else 1000
                        val respBody = """{"code":0,"music.musicasset.PlayRecentlyWrite.ReportPlayRecentlyInfo":{"code":0,"data":{"ret":$ret}}}"""
                        val http = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${respBody.toByteArray().size}\r\nConnection: close\r\n\r\n$respBody"
                        sock.getOutputStream().write(http.toByteArray())
                        sock.getOutputStream().flush()
                    }
                }
            } catch (_: Exception) {
            }
        }

        try {
            val client = OkHttpClient.Builder().build()
            val cred = QQCredential("2986845860", "Q_H_L_test_key_123456", "uin=2986845860; qm_keyst=Q_H_L_test_key_123456")
            val ok = CloudPlayReporter.reportSync(42L, "Test Song", cred, 1766742000L, "http://127.0.0.1:$port/cgi-bin/musicu.fcg", client)
            assertTrue("Expected ret=0 to succeed, got $ok", ok.isSuccess)
            assertTrue(capturedContentType.get().contains("application/x-www-form-urlencoded", ignoreCase = true))

            val fail = CloudPlayReporter.reportSync(42L, "Test Song", cred, 1766742001L, "http://127.0.0.1:$port/cgi-bin/musicu.fcg", client)
            assertTrue("Expected ret=1000 to fail", fail.isFailure)
            assertTrue(fail.exceptionOrNull()?.message.orEmpty().contains("ret=1000"))
        } finally {
            runCatching { server.close() }
            t.join(1_000L)
        }
    }

    @Test
    fun `fetchCloudRecentPlays parses official PlayRecentlyRead response`() {
        val server = ServerSocket(0)
        val port = server.localPort
        val t = thread(isDaemon = true) {
            try {
                server.accept().use { sock ->
                    runCatching { sock.getInputStream().read(ByteArray(4096)) }
                    val respBody = """{"code":0,"music.musicasset.PlayRecentlyRead.GetPlayRecentlyInfo":{"code":0,"data":{"code":0,"type":2,"updateTime":1766742000,"data":{"songList":[{"track":{"id":101,"mid":"001abc","name":"I'm Not Crazy"},"lastTime":1766742000,"listenCnt":5,"lastPlayDevice":0}]}}}}"""
                    val http = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${respBody.toByteArray().size}\r\nConnection: close\r\n\r\n$respBody"
                    sock.getOutputStream().write(http.toByteArray())
                    sock.getOutputStream().flush()
                }
            } catch (_: Exception) {
            }
        }

        try {
            val client = OkHttpClient.Builder().build()
            val cred = QQCredential("2986845860", "Q_H_L_test_key_123456", "uin=2986845860; qm_keyst=Q_H_L_test_key_123456")
            val res = CloudPlayReporter.fetchCloudRecentPlays(cred, 10, "http://127.0.0.1:$port/cgi-bin/musicu.fcg", client)
            assertTrue("Expected success, got $res", res.isSuccess)
            val list = res.getOrThrow()
            assertEquals(1, list.size)
            assertEquals(101L, list[0].songId)
            assertEquals("I'm Not Crazy", list[0].title)
            assertEquals(5, list[0].listenCnt)
        } finally {
            runCatching { server.close() }
            t.join(1_000L)
        }
    }
}

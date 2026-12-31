package com.neomusic.qq.ui

import com.neomusic.qq.data.qq.QQCredential
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SessionTokenRefresherTest {

    @Before
    fun setUp() {
        SessionTokenRefresher.setRecordForTest(null)
    }

    @Test
    fun parseLoginResponseToRecord_capturesFullRefreshMaterial() {
        val raw = """
            {
              "code": 0,
              "req_0": {
                "code": 0,
                "data": {
                  "musicid": 2986845860,
                  "musickey": "Q_H_L_63k3NoldTicket1234567890",
                  "refresh_key": "rk_abc123",
                  "refresh_token": "rt_xyz789",
                  "openid": "OPENID_001",
                  "access_token": "AT_999",
                  "encrypt_uin": "oKS57iCsow**",
                  "musickeyCreateTime": 1700000000,
                  "keyExpiresIn": 259200
                }
              }
            }
        """.trimIndent()

        val rec = SessionTokenRefresher.parseLoginResponseToRecord(raw, nowMs = 1700000500_000L)
        assertNotNull(rec)
        rec!!
        assertEquals("2986845860", rec.musicId)
        assertEquals("Q_H_L_63k3NoldTicket1234567890", rec.musicKey)
        assertEquals("rk_abc123", rec.refreshKey)
        assertEquals("rt_xyz789", rec.refreshToken)
        assertEquals("OPENID_001", rec.openId)
        assertEquals("AT_999", rec.accessToken)
        assertEquals("oKS57iCsow**", rec.encryptUin)
        assertEquals(2, rec.loginType)
        assertEquals(1700000000L + 259200L, rec.expiredAtSec)
        assertTrue(rec.hasRefreshMaterial)
    }

    @Test
    fun shouldProactivelyRefresh_respectsIntervalAndExpiryLead() {
        val baseMs = 1_700_000_000_000L
        val rec = SessionTokenRecord(
            musicId = "123456",
            musicKey = "Q_H_L_ticket",
            refreshKey = "rk_1",
            refreshToken = "rt_1",
            openId = "op_1",
            accessToken = "at_1",
            createdAtSec = baseMs / 1000L,
            expiresInSec = 259200L,
            expiredAtSec = baseMs / 1000L + 259200L,
            lastRefreshWallMs = baseMs,
        )

        assertFalse(SessionTokenRefresher.shouldProactivelyRefresh(rec, baseMs + 3600_000L))
        assertTrue(SessionTokenRefresher.shouldProactivelyRefresh(rec, baseMs + 6L * 3600_000L))

        val nearExpiryRec = rec.copy(
            expiredAtSec = (baseMs / 1000L) + 10L * 3600L,
            lastRefreshWallMs = baseMs,
        )
        assertTrue(SessionTokenRefresher.shouldProactivelyRefresh(nearExpiryRec, baseMs + 60_000L))
    }

    @Test
    fun buildRefreshRequestJson_formatsLiltQQAndWeChatPayloads() {
        val dev = SessionDeviceProfile("AID1", "UDID1", "QIMEI1")
        val qqRec = SessionTokenRecord(
            musicId = "2986845860",
            musicKey = "Q_H_L_ticket",
            refreshKey = "rk_qq",
            refreshToken = "rt_qq",
            openId = "open_qq",
            accessToken = "at_qq",
            loginType = 2,
            expiresInSec = 259200L,
        )
        val qqJson = Json.parseToJsonElement(
            SessionTokenRefresher.buildRefreshRequestJson(qqRec, dev),
        ).jsonObject
        val qqParam = qqJson["req"]!!.jsonObject["param"]!!.jsonObject
        assertEquals(2, qqParam["loginMode"]!!.jsonPrimitive.int)
        assertEquals(2986845860L, qqParam["musicid"]!!.jsonPrimitive.long)
        assertEquals("rk_qq", qqParam["refresh_key"]!!.jsonPrimitive.content)
        assertEquals("at_qq", qqParam["access_token"]!!.jsonPrimitive.content)

        val wxRec = qqRec.copy(
            musicKey = "W_X_ticket",
            unionId = "union_wx",
            loginType = 1,
        )
        val wxJson = Json.parseToJsonElement(
            SessionTokenRefresher.buildRefreshRequestJson(wxRec, dev),
        ).jsonObject
        val wxParam = wxJson["req"]!!.jsonObject["param"]!!.jsonObject
        assertEquals("2986845860", wxParam["str_musicid"]!!.jsonPrimitive.content)
        assertEquals("union_wx", wxParam["unionid"]!!.jsonPrimitive.content)
    }

    @Test
    fun parseRefreshResponse_preservesOmittedRefreshKeyAndUpdatesCookie() {
        val prev = SessionTokenRecord(
            musicId = "2986845860",
            musicKey = "Q_H_L_old",
            refreshKey = "rk_keep_me",
            refreshToken = "rt_keep_me",
            openId = "open_keep",
            accessToken = "at_keep",
            encryptUin = "euin_old",
            loginType = 2,
        )
        val curCred = QQCredential(
            uin = "2986845860",
            musicKey = "Q_H_L_old",
            cookie = "uin=2986845860; qm_keyst=Q_H_L_old; psrf_qqopenid=open_keep",
            encryptUin = "euin_old",
        )
        val respJson = """
            {
              "code": 0,
              "req": {
                "code": 0,
                "data": {
                  "musicid": 2986845860,
                  "musickey": "Q_H_L_NEW_FRESH_KEY_999",
                  "keyExpiresIn": 259200
                }
              }
            }
        """.trimIndent()

        val outcome = SessionTokenRefresher.parseRefreshResponse(respJson, prev, curCred, nowMs = 1_700_100_000_000L)
        assertTrue(outcome is SessionRefreshOutcome.Refreshed)
        val refreshed = outcome as SessionRefreshOutcome.Refreshed
        assertEquals("Q_H_L_NEW_FRESH_KEY_999", refreshed.record.musicKey)
        assertEquals("rk_keep_me", refreshed.record.refreshKey)
        assertEquals("rt_keep_me", refreshed.record.refreshToken)
        assertEquals("open_keep", refreshed.record.openId)
        assertEquals("Q_H_L_NEW_FRESH_KEY_999", refreshed.updatedCredential.musicKey)
        assertTrue(refreshed.updatedCredential.cookie.contains("qm_keyst=Q_H_L_NEW_FRESH_KEY_999"))
        assertTrue(refreshed.updatedCredential.cookie.contains("qqmusic_key=Q_H_L_NEW_FRESH_KEY_999"))
        assertTrue(refreshed.updatedCredential.cookie.contains("psrf_qqopenid=open_keep"))
    }

    @Test
    fun parseRefreshResponse_distinguishesRejectionFromTransientError() {
        val prev = SessionTokenRecord(
            musicId = "10001",
            musicKey = "Q_H_L_old",
            refreshKey = "rk",
            refreshToken = "rt",
            openId = "op",
            accessToken = "at",
        )
        val cred = QQCredential("10001", "Q_H_L_old", "uin=10001; qm_keyst=Q_H_L_old")

        val rejected = SessionTokenRefresher.parseRefreshResponse(
            """{"code":0,"req":{"code":104400,"data":{}}}""",
            prev,
            cred,
            1_700_000_000_000L,
        )
        assertTrue(rejected is SessionRefreshOutcome.Rejected)
        assertEquals(104400, (rejected as SessionRefreshOutcome.Rejected).code)

        val transient = SessionTokenRefresher.parseRefreshResponse(
            """{"code":500}""",
            prev,
            cred,
            1_700_000_000_000L,
        )
        assertTrue(transient is SessionRefreshOutcome.TransientError)
    }

    @Test
    fun refreshIfEligible_endToEndHttpRotationSucceeds() {
        val respJson = """
            {
              "code": 0,
              "req": {
                "code": 0,
                "data": {
                  "musicid": 2986845860,
                  "musickey": "Q_H_L_ROTATED_TOKEN",
                  "refresh_key": "rk_rotated_2",
                  "keyExpiresIn": 259200
                }
              }
            }
        """.trimIndent()
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(respJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            }
            .build()

        val initial = SessionTokenRecord(
            musicId = "2986845860",
            musicKey = "Q_H_L_INITIAL",
            refreshKey = "rk_initial_1",
            refreshToken = "rt_1",
            openId = "op_1",
            accessToken = "at_1",
            lastRefreshWallMs = 1_000L,
        )
        SessionTokenRefresher.setRecordForTest(initial)
        val cred = QQCredential("2986845860", "Q_H_L_INITIAL", "uin=2986845860; qm_keyst=Q_H_L_INITIAL")

        val outcome = SessionTokenRefresher.refreshIfEligible(
            currentCred = cred,
            force = true,
            nowMs = 1_700_000_000_000L,
            endpoint = "https://u.y.qq.com/cgi-bin/musicu.fcg",
            client = mockClient,
        )
        assertTrue(outcome is SessionRefreshOutcome.Refreshed)
        val r = outcome as SessionRefreshOutcome.Refreshed
        assertEquals("Q_H_L_ROTATED_TOKEN", r.record.musicKey)
        assertEquals("rk_rotated_2", r.record.refreshKey)
        assertEquals("Q_H_L_ROTATED_TOKEN", r.updatedCredential.musicKey)
    }
}

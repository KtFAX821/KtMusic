package com.neomusic.qq

import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.ui.CredentialRefresher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialRefresherTest {

    @Test
    fun `proactive refresh triggers on first run and after 12h interval`() {
        val t0 = 1_000_000L
        assertTrue(CredentialRefresher.shouldProactiveRefresh(0L, t0))
        assertFalse(CredentialRefresher.shouldProactiveRefresh(t0, t0 + 6L * 3600L * 1000L))
        assertTrue(CredentialRefresher.shouldProactiveRefresh(t0, t0 + CredentialRefresher.PROACTIVE_INTERVAL_MS))
    }

    @Test
    fun `reactive refresh enforces 5 minute cooldown`() {
        val t0 = 5_000_000L
        assertTrue(CredentialRefresher.shouldReactiveRefresh(0L, t0))
        assertFalse(CredentialRefresher.shouldReactiveRefresh(t0, t0 + 60_000L))
        assertTrue(CredentialRefresher.shouldReactiveRefresh(t0, t0 + CredentialRefresher.REACTIVE_COOLDOWN_MS))
    }

    @Test
    fun `mergeCookies deduplicates keys and keeps latest non-empty ticket`() {
        val merged = CredentialRefresher.mergeCookies(
            listOf(
                "uin=o123456; qm_keyst=OLD_TICKET_111; psrf_qqrefresh_token=REF_AAA",
                "qm_keyst=NEW_TICKET_222; qm_keyst=; euin=ENC_999",
            ),
        )
        assertTrue(merged.contains("uin=o123456"))
        assertTrue(merged.contains("qm_keyst=NEW_TICKET_222"))
        assertFalse(merged.contains("OLD_TICKET_111"))
        assertTrue(merged.contains("psrf_qqrefresh_token=REF_AAA"))
        assertTrue(merged.contains("euin=ENC_999"))
    }

    @Test
    fun `hasKeyChanged detects rotated keys and ignores unchanged or blank`() {
        assertTrue(CredentialRefresher.hasKeyChanged("OLD_KEY_123", "NEW_KEY_456"))
        assertFalse(CredentialRefresher.hasKeyChanged("SAME_KEY_123", "SAME_KEY_123"))
        assertFalse(CredentialRefresher.hasKeyChanged("OLD_KEY_123", ""))
        assertFalse(CredentialRefresher.hasKeyChanged("OLD_KEY_123", null))
    }

    @Test
    fun `preserveEncryptUin retains existing encryptUin when refreshed cookie omits it`() {
        val cur = QQCredential("123456", "OLD_KEY_123", "uin=123456; qm_keyst=OLD_KEY_123", encryptUin = "ENC_EXISTING")
        val ref = QQCredential("123456", "NEW_KEY_456", "uin=123456; qm_keyst=NEW_KEY_456", encryptUin = "")
        val merged = CredentialRefresher.preserveEncryptUin(ref, cur)
        assertEquals("ENC_EXISTING", merged.encryptUin)
        assertEquals("NEW_KEY_456", merged.musicKey)
    }
}

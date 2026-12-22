package com.neomusic.qq

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.neomusic.qq.ui.SmartLoadErrorPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

@UnstableApi
class SmartLoadErrorPolicyTest {

    @Test
    fun `5xx retries at 500ms then 1500ms then stops`() {
        val policy = SmartLoadErrorPolicy(isOnlineProvider = { true })
        assertEquals(500L, policy.computeRetryDelayMs(502, 1))
        assertEquals(1500L, policy.computeRetryDelayMs(503, 2))
        assertEquals(C.TIME_UNSET, policy.computeRetryDelayMs(500, 3))
    }

    @Test
    fun `401 403 404 410 fail immediately without Media3 retry`() {
        val policy = SmartLoadErrorPolicy(isOnlineProvider = { true })
        for (code in listOf(401, 403, 404, 410)) {
            assertEquals(C.TIME_UNSET, policy.computeRetryDelayMs(code, 1))
        }
    }

    @Test
    fun `generic IO retries once at 400ms when online and never when offline`() {
        val onlinePolicy = SmartLoadErrorPolicy(isOnlineProvider = { true })
        assertEquals(400L, onlinePolicy.computeRetryDelayMs(null, 1))
        assertEquals(C.TIME_UNSET, onlinePolicy.computeRetryDelayMs(null, 2))

        val offlinePolicy = SmartLoadErrorPolicy(isOnlineProvider = { false })
        assertEquals(C.TIME_UNSET, offlinePolicy.computeRetryDelayMs(null, 1))
    }
}

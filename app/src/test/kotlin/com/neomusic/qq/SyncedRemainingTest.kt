package com.neomusic.qq

import com.neomusic.qq.ui.formatDuration
import com.neomusic.qq.ui.formatRemaining
import com.neomusic.qq.ui.syncedRemainingMs
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncedRemainingTest {

    @Test
    fun ticksInExactLockstepWithFractionalDuration() {
        // 3:54.650 -> totalSec = 234 (matches 1:27 + 2:27 = 3:54)
        val durationMs = 234_650L
        val totalSec = durationMs / 1000L

        for (posMs in 0L..durationMs step 123L) {
            val elapsedSec = posMs / 1000L
            val remMs = syncedRemainingMs(durationMs, posMs)
            val remSec = remMs / 1000L
            assertEquals("elapsed + remaining must stay locked to totalSec at posMs=$posMs",
                totalSec, elapsedSec + remSec)
        }

        // Exact boundary check around 1:27 -> 1:28
        assertEquals("1:27", formatDuration(87_999L))
        assertEquals("-2:27", formatRemaining(syncedRemainingMs(durationMs, 87_999L)))
        assertEquals("1:28", formatDuration(88_000L))
        assertEquals("-2:26", formatRemaining(syncedRemainingMs(durationMs, 88_000L)))
    }

    @Test
    fun handlesEdgeCasesCleanly() {
        assertEquals(0L, syncedRemainingMs(0L, 0L))
        assertEquals(0L, syncedRemainingMs(-100L, 500L))
        assertEquals(234_000L, syncedRemainingMs(234_650L, -500L))
        assertEquals(0L, syncedRemainingMs(234_650L, 234_000L))
        assertEquals(0L, syncedRemainingMs(234_650L, 250_000L))
    }
}

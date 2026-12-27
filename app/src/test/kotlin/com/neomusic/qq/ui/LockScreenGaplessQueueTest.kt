package com.neomusic.qq.ui

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockScreenGaplessQueueTest {

    @Test
    fun gaplessMediaIdRoundTripAndMidExtraction() {
        val id = LockScreenGaplessQueue.buildGaplessMediaId(2, "003OUlho2HcRHC")
        assertEquals("gapless:2:003OUlho2HcRHC", id)
        assertEquals(2 to "003OUlho2HcRHC", LockScreenGaplessQueue.parseGaplessMediaId(id))
        assertEquals("003OUlho2HcRHC", LockScreenGaplessQueue.extractSongMid(id, null))
        assertEquals(
            "001ABC",
            LockScreenGaplessQueue.extractSongMid("", "001ABC_FLAC"),
        )
        assertNull(LockScreenGaplessQueue.parseGaplessMediaId("normal_id"))
    }

    @Test
    fun endedSongMismatchRetriesCurrentInsteadOfSkippingToFourth() {
        // 复现用户反馈场景：第 2 首 (mid2) 结束时 currentIndex 已变成 2 (第 3 首 mid3)，
        // 但第 3 首没播出来；再次收到 mid2 的 STATE_ENDED 时，必须重试当前第 3 首，绝不跳到第 4 首！
        val action = LockScreenGaplessQueue.decideEndedAction(
            endedSongMid = "mid_song_2",
            nowPlayingMid = "mid_song_3",
            currentIndex = 2,
            queueSize = 10,
            lastEndedSongMid = "mid_song_2",
            lastEndedTimeMs = 100_000L,
            nowMs = 102_000L,
        )
        assertEquals(LockScreenGaplessQueue.EndedAction.RETRY_CURRENT, action)
    }

    @Test
    fun normalSongEndAdvancesNextOnceAndDeduplicatesRapidRepeat() {
        val first = LockScreenGaplessQueue.decideEndedAction(
            endedSongMid = "mid_song_2",
            nowPlayingMid = "mid_song_2",
            currentIndex = 1,
            queueSize = 10,
            lastEndedSongMid = null,
            lastEndedTimeMs = 0L,
            nowMs = 50_000L,
        )
        assertEquals(LockScreenGaplessQueue.EndedAction.ADVANCE_NEXT, first)

        val dup = LockScreenGaplessQueue.decideEndedAction(
            endedSongMid = "mid_song_2",
            nowPlayingMid = "mid_song_2",
            currentIndex = 1,
            queueSize = 10,
            lastEndedSongMid = "mid_song_2",
            lastEndedTimeMs = 50_000L,
            nowMs = 51_000L,
        )
        assertEquals(LockScreenGaplessQueue.EndedAction.IGNORE_DUP, dup)
    }

    @Test
    fun lastSongInQueueStopsPlaying() {
        val action = LockScreenGaplessQueue.decideEndedAction(
            endedSongMid = "mid_last",
            nowPlayingMid = "mid_last",
            currentIndex = 4,
            queueSize = 5,
            lastEndedSongMid = null,
            lastEndedTimeMs = 0L,
            nowMs = 80_000L,
        )
        assertEquals(LockScreenGaplessQueue.EndedAction.STOP_PLAYING, action)
    }

    @Test
    fun lockScreenPlayInterceptsOnlyEndedAndIdleStates() {
        assertTrue(LockScreenGaplessQueue.shouldInterceptLockScreenPlay(Player.STATE_ENDED))
        assertTrue(LockScreenGaplessQueue.shouldInterceptLockScreenPlay(Player.STATE_IDLE))
        assertFalse(LockScreenGaplessQueue.shouldInterceptLockScreenPlay(Player.STATE_READY))
        assertFalse(LockScreenGaplessQueue.shouldInterceptLockScreenPlay(Player.STATE_BUFFERING))
    }
}

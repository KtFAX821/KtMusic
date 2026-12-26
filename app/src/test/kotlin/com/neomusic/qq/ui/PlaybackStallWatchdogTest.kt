package com.neomusic.qq.ui

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackStallWatchdogTest {

    @Test
    fun readyFrozenTriggersEscalatingRecoveryAndStopsAfterStage3() {
        val sm = PlaybackStallStateMachine()
        // Initial tick establishes mediaKey and baseline position
        assertEquals(
            PlaybackStallStateMachine.ActionType.NONE,
            sm.evaluate(1000L, "song1", true, true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 103_000L, 163_000L, 216_000L).type,
        )
        // Still frozen at 3400ms (2400ms elapsed < 2500ms)
        assertEquals(
            PlaybackStallStateMachine.ActionType.NONE,
            sm.evaluate(3400L, "song1", true, true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 103_000L, 163_000L, 216_000L).type,
        )
        // Stage 1 at 3500ms (2500ms elapsed) -> SOFT_SEEK_KICK at exact 103_000ms
        val d1 = sm.evaluate(3500L, "song1", true, true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 103_000L, 163_000L, 216_000L)
        assertEquals(PlaybackStallStateMachine.ActionType.SOFT_SEEK_KICK, d1.type)
        assertEquals(103_000L, d1.seekPosMs)

        // Stage 2 at 7000ms (+3500ms) -> HARD_REPREPARE
        val d2 = sm.evaluate(7000L, "song1", true, true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 103_000L, 163_000L, 216_000L)
        assertEquals(PlaybackStallStateMachine.ActionType.HARD_REPREPARE, d2.type)

        // Stage 3 at 11500ms (+4500ms) -> EVICT_AND_REPREPARE
        val d3 = sm.evaluate(11500L, "song1", true, true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 103_000L, 163_000L, 216_000L)
        assertEquals(PlaybackStallStateMachine.ActionType.EVICT_AND_REPREPARE, d3.type)

        // No further infinite loops after Stage 3
        assertEquals(
            PlaybackStallStateMachine.ActionType.NONE,
            sm.evaluate(30_000L, "song1", true, true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 103_000L, 163_000L, 216_000L).type,
        )
    }

    @Test
    fun normalPlaybackProgressNeverTriggers() {
        val sm = PlaybackStallStateMachine()
        for (i in 0..50) {
            val d = sm.evaluate(
                nowMs = 1000L + i * 100L,
                mediaKey = "song1",
                playWhenReady = true,
                isPlaying = true,
                playbackState = Player.STATE_READY,
                suppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                posMs = 10_000L + i * 100L,
                bufferedPosMs = 70_000L,
                durationMs = 200_000L,
            )
            assertEquals(PlaybackStallStateMachine.ActionType.NONE, d.type)
        }
    }

    @Test
    fun pausedOrAudioFocusSuppressedOrNearEndNeverTriggers() {
        val sm = PlaybackStallStateMachine()
        sm.evaluate(1000L, "song1", true, true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 50_000L, 110_000L, 200_000L)
        // Paused
        assertEquals(
            PlaybackStallStateMachine.ActionType.NONE,
            sm.evaluate(10_000L, "song1", false, false, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 50_000L, 110_000L, 200_000L).type,
        )
        // Transient audio focus loss
        assertEquals(
            PlaybackStallStateMachine.ActionType.NONE,
            sm.evaluate(20_000L, "song1", true, true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS, 50_000L, 110_000L, 200_000L).type,
        )
        // Near end of song
        assertEquals(
            PlaybackStallStateMachine.ActionType.NONE,
            sm.evaluate(30_000L, "song1", true, true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 199_500L, 200_000L, 200_000L).type,
        )
    }

    @Test
    fun bufferingDeadlockTriggersReconnect() {
        val sm = PlaybackStallStateMachine()
        sm.evaluate(1000L, "song2", true, false, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 40_000L, 41_000L, 200_000L)
        assertEquals(
            PlaybackStallStateMachine.ActionType.NONE,
            sm.evaluate(9_000L, "song2", true, false, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 40_000L, 41_000L, 200_000L).type,
        )
        val d = sm.evaluate(11_000L, "song2", true, false, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_NONE, 40_000L, 41_000L, 200_000L)
        assertEquals(PlaybackStallStateMachine.ActionType.EVICT_AND_REPREPARE, d.type)
    }
}

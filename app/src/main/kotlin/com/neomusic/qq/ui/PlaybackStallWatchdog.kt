package com.neomusic.qq.ui

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.neomusic.qq.data.qq.FastAudioDataSource

/**
 * 播放假死 / 缓冲卡死自愈看门狗：
 * 专门解决“已缓存、按钮仍显示 ||（isPlaying=true / STATE_READY），但进度停在某秒不出声”
 * 以及“STATE_BUFFERING 且缓冲长期不增长”的假死场景。
 *
 * 仅在主线程 100ms 轮询中调用，带严格防误触守卫（暂停、音频焦点压制、曲末均不触发）
 * 与阶梯式恢复上限，避免死循环。
 */
internal class PlaybackStallStateMachine {

    enum class ActionType {
        NONE,
        SOFT_SEEK_KICK,
        HARD_REPREPARE,
        EVICT_AND_REPREPARE,
    }

    data class Decision(
        val type: ActionType,
        val seekPosMs: Long = 0L,
        val reason: String = "",
    )

    private var lastMediaKey: String? = null
    private var lastPosMs: Long = -1L
    private var lastBufferedMs: Long = -1L
    private var readyStallStartMs: Long = 0L
    private var bufferingStallStartMs: Long = 0L
    private var readyHealStage: Int = 0
    private var bufferingHealCount: Int = 0
    private var lastHealAtMs: Long = 0L

    fun evaluate(
        nowMs: Long,
        mediaKey: String?,
        playWhenReady: Boolean,
        isPlaying: Boolean,
        playbackState: Int,
        suppressionReason: Int,
        posMs: Long,
        bufferedPosMs: Long,
        durationMs: Long,
    ): Decision {
        if (mediaKey != lastMediaKey) {
            reset(mediaKey, posMs, bufferedPosMs, nowMs)
            return NONE
        }

        // 暂停、空闲、已结束或处于系统音频焦点压制时不干预
        if (!playWhenReady ||
            playbackState == Player.STATE_IDLE ||
            playbackState == Player.STATE_ENDED ||
            suppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        ) {
            readyStallStartMs = nowMs
            bufferingStallStartMs = nowMs
            readyHealStage = 0
            bufferingHealCount = 0
            lastPosMs = posMs
            lastBufferedMs = bufferedPosMs
            return NONE
        }

        // 接近曲末（< 800ms）属于正常收尾，不误判为卡死
        if (durationMs > 0L && posMs >= durationMs - END_MARGIN_MS) {
            readyStallStartMs = nowMs
            bufferingStallStartMs = nowMs
            lastPosMs = posMs
            lastBufferedMs = bufferedPosMs
            return NONE
        }

        // 场景 A：STATE_READY 且 isPlaying=true（界面显示 ||），但播放位置完全停滞
        if (playbackState == Player.STATE_READY && isPlaying) {
            bufferingStallStartMs = nowMs
            bufferingHealCount = 0
            lastBufferedMs = bufferedPosMs

            if (posMs != lastPosMs) {
                lastPosMs = posMs
                readyStallStartMs = nowMs
                readyHealStage = 0
                return NONE
            }

            if (readyStallStartMs == 0L) {
                readyStallStartMs = nowMs
                return NONE
            }

            return when (readyHealStage) {
                0 -> if (nowMs - readyStallStartMs >= STAGE1_READY_STALL_MS) {
                    readyHealStage = 1
                    lastHealAtMs = nowMs
                    Decision(
                        ActionType.SOFT_SEEK_KICK,
                        posMs,
                        "[Watchdog] 播放位置停滞(${posMs / 1000}s)，自动刷新音频输出",
                    )
                } else NONE

                1 -> if (nowMs - lastHealAtMs >= STAGE2_READY_STALL_MS) {
                    readyHealStage = 2
                    lastHealAtMs = nowMs
                    Decision(
                        ActionType.HARD_REPREPARE,
                        posMs,
                        "[Watchdog] 音频通路仍卡死(${posMs / 1000}s)，执行重载续播",
                    )
                } else NONE

                2 -> if (nowMs - lastHealAtMs >= STAGE3_READY_STALL_MS) {
                    readyHealStage = 3
                    lastHealAtMs = nowMs
                    Decision(
                        ActionType.EVICT_AND_REPREPARE,
                        posMs,
                        "[Watchdog] 清理连接池并强制重连(${posMs / 1000}s)",
                    )
                } else NONE

                else -> NONE
            }
        }

        // 场景 B：STATE_BUFFERING 且缓冲位置长期不增长
        if (playbackState == Player.STATE_BUFFERING) {
            readyStallStartMs = nowMs
            readyHealStage = 0
            lastPosMs = posMs

            if (bufferedPosMs > lastBufferedMs + BUFFER_PROGRESS_EPSILON_MS) {
                lastBufferedMs = bufferedPosMs
                bufferingStallStartMs = nowMs
                bufferingHealCount = 0
                return NONE
            }

            if (bufferingStallStartMs == 0L) {
                bufferingStallStartMs = nowMs
                return NONE
            }

            if (bufferingHealCount < MAX_BUFFERING_HEALS &&
                nowMs - bufferingStallStartMs >= BUFFERING_STALL_MS &&
                nowMs - lastHealAtMs >= BUFFERING_HEAL_COOLDOWN_MS
            ) {
                bufferingHealCount += 1
                lastHealAtMs = nowMs
                bufferingStallStartMs = nowMs
                return Decision(
                    ActionType.EVICT_AND_REPREPARE,
                    posMs,
                    "[Watchdog] 缓冲停滞(${posMs / 1000}s)，清理连接并重连",
                )
            }
            return NONE
        }

        readyStallStartMs = nowMs
        bufferingStallStartMs = nowMs
        lastPosMs = posMs
        lastBufferedMs = bufferedPosMs
        return NONE
    }

    private fun reset(mediaKey: String?, posMs: Long, bufferedPosMs: Long, nowMs: Long) {
        lastMediaKey = mediaKey
        lastPosMs = posMs
        lastBufferedMs = bufferedPosMs
        readyStallStartMs = nowMs
        bufferingStallStartMs = nowMs
        readyHealStage = 0
        bufferingHealCount = 0
        lastHealAtMs = 0L
    }

    companion object {
        val NONE = Decision(ActionType.NONE)
        const val END_MARGIN_MS = 800L
        const val STAGE1_READY_STALL_MS = 2_500L
        const val STAGE2_READY_STALL_MS = 3_500L
        const val STAGE3_READY_STALL_MS = 4_500L
        const val BUFFERING_STALL_MS = 10_000L
        const val BUFFERING_HEAL_COOLDOWN_MS = 8_000L
        const val BUFFER_PROGRESS_EPSILON_MS = 500L
        const val MAX_BUFFERING_HEALS = 2
    }
}

@UnstableApi
object PlaybackStallWatchdog {
    private val machine = PlaybackStallStateMachine()
    private var mutedSinceMs: Long = 0L

    @JvmStatic
    fun onTick(player: ExoPlayer?) {
        if (player == null) return
        runCatching {
            val nowMs = SystemClock.elapsedRealtime()
            // 锁屏/后台淡入异常残留静音兜底：正在播放且音量长期低于 0.05 时强制恢复满音量
            if (player.isPlaying && player.playbackState == Player.STATE_READY && player.volume < 0.05f) {
                if (mutedSinceMs == 0L) {
                    mutedSinceMs = nowMs
                } else if (nowMs - mutedSinceMs >= 1_200L) {
                    mutedSinceMs = 0L
                    player.volume = 1.0f
                    logDiag("[Watchdog] 检测到锁屏/淡入异常静音，已自动恢复音量")
                }
            } else {
                mutedSinceMs = 0L
            }
            val item = player.currentMediaItem
            val mediaKey = item?.mediaId?.ifEmpty { item.localConfiguration?.uri?.toString() }
            val decision = machine.evaluate(
                nowMs = SystemClock.elapsedRealtime(),
                mediaKey = mediaKey,
                playWhenReady = player.playWhenReady,
                isPlaying = player.isPlaying,
                playbackState = player.playbackState,
                suppressionReason = player.playbackSuppressionReason,
                posMs = player.currentPosition.coerceAtLeast(0L),
                bufferedPosMs = player.bufferedPosition.coerceAtLeast(0L),
                durationMs = player.duration,
            )
            when (decision.type) {
                PlaybackStallStateMachine.ActionType.NONE -> Unit
                PlaybackStallStateMachine.ActionType.SOFT_SEEK_KICK -> {
                    logDiag(decision.reason)
                    player.seekTo(decision.seekPosMs)
                    player.play()
                }
                PlaybackStallStateMachine.ActionType.HARD_REPREPARE -> {
                    logDiag(decision.reason)
                    player.pause()
                    player.seekTo(decision.seekPosMs)
                    player.prepare()
                    player.play()
                }
                PlaybackStallStateMachine.ActionType.EVICT_AND_REPREPARE -> {
                    logDiag(decision.reason)
                    FastAudioDataSource.onNetworkChanged()
                    player.pause()
                    player.seekTo(decision.seekPosMs)
                    player.prepare()
                    player.play()
                }
            }
        }
    }

    private fun logDiag(msg: String) {
        if (msg.isEmpty()) return
        runCatching {
            val cls = Class.forName("com.neomusic.qq.ui.PlaybackDiag")
            val method = cls.getDeclaredMethod("addEvent", String::class.java)
            method.isAccessible = true
            method.invoke(null, msg)
        }
    }
}

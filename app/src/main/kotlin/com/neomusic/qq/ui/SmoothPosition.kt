package com.neomusic.qq.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos

/**
 * 把播放器采样到的进度插值成**按帧推进**的高精度时钟，并以 `State` 形式暴露。
 *
 * 关键同步保障：
 * 1. `onTick(rawMs)` 立即记录 `System.nanoTime()` 作为锚点，消除等下一帧才锚定带来的 16~50ms 延迟；
 * 2. 配合 AppViewModel 100ms 轮询，将外推上限收紧至 250ms，避免弱网缓冲期间歌词提前跑飞；
 * 3. 暂停状态下拖动进度条、点击歌词或切歌时同步更新 `frozen`，不再停留在旧时间点；
 * 4. 正常播放微抖动（< 40ms 回退）平滑吸收，大幅跳转（Seek / 切歌 / 卡顿恢复）立刻对齐。
 */
@Composable
fun rememberSmoothPositionState(rawMs: Long, playing: Boolean): State<Long> {
    val clock = remember { SmoothClock() }
    val value = remember { mutableLongStateOf(rawMs) }

    LaunchedEffect(rawMs) { clock.onTick(rawMs, System.nanoTime()) }
    LaunchedEffect(playing) { clock.setPlaying(playing, System.nanoTime()) }

    LaunchedEffect(Unit) {
        var frames = 0
        while (true) {
            withFrameNanos { now ->
                value.longValue = clock.valueAt(now)
                if (++frames % 12 == 0 && SHOW_CLOCK_LOG) {
                    android.util.Log.d(
                        "ClockDbg",
                        "smooth=${value.longValue} raw=${clock.lastTick} playing=$playing",
                    )
                }
            }
        }
    }
    return value
}

/** 逐帧时钟的调试日志开关；日常关掉。 */
private const val SHOW_CLOCK_LOG = false

/** 单次外推的上限：配合 100ms 采样，缓冲/卡顿时最多外推 250ms 即停住，防止歌词提前跑偏。 */
private const val MAX_EXTRAPOLATION_MS = 250L

/** 正常播放中允许吸收的微小回退抖动阈值（ms）；超过该值判定为 Seek/切歌/缓冲回正并立即对齐。 */
private const val MICRO_JITTER_MS = 40L

internal class SmoothClock {
    var lastTick = 0L
        private set

    private var playing = false
    private var anchorAtNanos = 0L

    /** 上一帧真正显示出去的进度。 */
    private var rendered = 0L

    /** 暂停瞬间的冻结值。 */
    private var frozen = 0L

    fun onTick(ms: Long, nowNanos: Long = System.nanoTime()) {
        val clamped = ms.coerceAtLeast(0L)
        val delta = clamped - rendered
        lastTick = clamped
        anchorAtNanos = nowNanos
        if (!playing) {
            // 暂停时拖动进度条、点歌词跳转或切歌，必须立即刷新冻结值
            frozen = clamped
            rendered = clamped
        } else if (delta < -MICRO_JITTER_MS || delta > 350L) {
            // 明显跳转（Seek / 切歌 / 缓冲后回正）：立即对齐
            rendered = clamped
        }
    }

    fun setPlaying(value: Boolean, nowNanos: Long = System.nanoTime()) {
        if (!value) {
            frozen = rendered
            if (SHOW_CLOCK_LOG) {
                android.util.Log.d("ClockDbg", "pause freeze=$frozen lastTick=$lastTick delta=${frozen - lastTick}")
            }
        } else if (!playing) {
            // 恢复播放时以当前冻结值或最新 tick 重新锚定，避免跳变
            lastTick = frozen.coerceAtLeast(0L)
            anchorAtNanos = nowNanos
        }
        playing = value
    }

    fun valueAt(nowNanos: Long): Long {
        if (!playing) {
            rendered = frozen
            return frozen
        }
        if (anchorAtNanos == 0L) anchorAtNanos = nowNanos
        val elapsed = ((nowNanos - anchorAtNanos) / 1_000_000L).coerceIn(0L, MAX_EXTRAPOLATION_MS)
        val candidate = lastTick + elapsed
        // 吸收 < 40ms 的微小抖动，防止逐字渐变闪回；大幅回退已在 onTick 中对齐
        val v = if (rendered > candidate && (rendered - candidate) <= MICRO_JITTER_MS) {
            rendered
        } else {
            candidate
        }
        rendered = v
        return v
    }
}

package com.neomusic.qq.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos

/**
 * 把「每 500ms 采一次的播放进度」插值成**按帧推进**的时钟，并以 `State` 形式暴露。
 *
 * 三个要点，都是踩出来的：
 *
 * 1. **必须插值**。`viewModel.positionMs` 来自 `delay(500)` 的轮询，一秒只变两次；
 *    逐字高亮直接读它就会像进度条一样 0 → 15 → 50 地跳。
 * 2. **必须是 `State`，不能直接返回 `Long`**。返回 `Long` 会让读它的 composable 每帧重组，
 *    实测歌词页 p50 从 8ms 掉到 34ms。改成 `State` 后消费方只在绘制/字符边界上读。
 * 3. **必须跟随播放状态**。暂停时 `positionMs` 不再更新，但外推不能继续——
 *    否则暂停后歌词会一直往前走（这个 bug 真的出现过）。所以暂停即冻结在最后一次 tick，
 *    并且外推最多 600ms，防止缓冲期间无限漂移。
 */
@Composable
fun rememberSmoothPositionState(rawMs: Long, playing: Boolean): State<Long> {
    val clock = remember { SmoothClock() }
    val value = remember { mutableLongStateOf(rawMs) }

    LaunchedEffect(rawMs) { clock.onTick(rawMs) }
    LaunchedEffect(playing) { clock.setPlaying(playing) }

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

/** 单次外推的上限：缓冲/卡顿时宁可停住，也不要一直往前跑。 */
private const val MAX_EXTRAPOLATION_MS = 600L

private class SmoothClock {
    var lastTick = 0L
        private set

    private var playing = false
    private var anchorAtNanos = 0L

    /** 上一帧真正显示出去的进度。暂停时必须冻结在它上面，而不是退回 lastTick。 */
    private var rendered = 0L

    /** 暂停瞬间的冻结值。 */
    private var frozen = 0L

    fun onTick(ms: Long) {
        lastTick = ms
        anchorAtNanos = 0L
    }

    fun setPlaying(value: Boolean) {
        if (!value) {
            // 关键：冻结在「最后一次显示的值」，而不是原始的 lastTick。
            // 原始 tick 每 500ms 才更新一次，而画面每帧都在外推；若直接退回 lastTick，
            // 进度会**倒退**最多 600ms，正在唱的那个词的渐变会突然跳回去，
            // 看起来就是暂停瞬间高亮闪一下（只有半唱的词才看得出，已唱完的词 100% 不变）。
            frozen = rendered
            if (SHOW_CLOCK_LOG) {
                android.util.Log.d("ClockDbg", "pause freeze=$frozen lastTick=$lastTick delta=${frozen - lastTick}")
            }
        }
        playing = value
        anchorAtNanos = 0L
    }

    fun valueAt(nowNanos: Long): Long {
        // 暂停：绝不外推，也不回退。
        if (!playing) {
            rendered = frozen
            return frozen
        }
        if (anchorAtNanos == 0L) anchorAtNanos = nowNanos
        val elapsed = ((nowNanos - anchorAtNanos) / 1_000_000L).coerceIn(0L, MAX_EXTRAPOLATION_MS)
        val v = lastTick + elapsed
        rendered = v
        return v
    }
}

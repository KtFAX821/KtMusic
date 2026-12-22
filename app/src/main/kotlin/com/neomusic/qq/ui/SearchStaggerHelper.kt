package com.neomusic.qq.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.delay

/**
 * Staggered fade + upward-slide entrance animation shared by Search results and Recently Played.
 */
object SearchStaggerHelper {
    private const val STAGGER_STEP_MS = 28L
    private const val MAX_STAGGER_INDEX = 12
    private const val ENTER_WINDOW_MS = 650L
    private const val ANIM_DURATION_MS = 260
    private const val INITIAL_TRANSLATION_Y = 28f

    @Volatile
    private var searchGen: Int = 0

    @Volatile
    private var firstItemGen: Int = -1

    @Volatile
    private var firstItemTimeMs: Long = 0L

    fun bumpGen() {
        searchGen += 1
    }

    private fun computeDelayMs(gen: Int, index: Int): Long {
        val now = SystemClock.uptimeMillis()
        if (firstItemGen != gen) {
            firstItemGen = gen
            firstItemTimeMs = now
        }
        val elapsed = now - firstItemTimeMs
        if (elapsed > ENTER_WINDOW_MS) return 0L
        return minOf(index, MAX_STAGGER_INDEX) * STAGGER_STEP_MS
    }

    @Composable
    fun StaggerItem(
        index: Int,
        content: @Composable () -> Unit,
    ) {
        val gen = remember { searchGen }
        val anim = remember(gen, index) { Animatable(0f) }
        val placed = remember(gen, index) { mutableStateOf(false) }

        LaunchedEffect(gen, index, placed.value) {
            if (!placed.value) return@LaunchedEffect
            val d = computeDelayMs(gen, index)
            if (d > 0L) delay(d)
            anim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = ANIM_DURATION_MS, easing = FastOutSlowInEasing),
            )
        }

        Box(
            modifier = Modifier
                .onGloballyPositioned { placed.value = true }
                .graphicsLayer {
                    val p = anim.value
                    alpha = p
                    translationY = (1f - p) * INITIAL_TRANSLATION_Y
                },
        ) {
            content()
        }
    }
}

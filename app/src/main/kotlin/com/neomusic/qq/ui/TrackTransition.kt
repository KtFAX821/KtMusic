package com.neomusic.qq.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.neomusic.qq.data.qq.Song
import kotlin.math.roundToInt

/**
 * Now Playing track-switching motion spec:
 * Directional horizontal slide + depth scale ("丝滑舒缓" 460ms tuning).
 */
object TrackTransitionConfig {
    const val DURATION_MS = 460
    const val EXIT_DURATION_MS = 330
    const val FADE_IN_MS = 360
    const val FADE_OUT_MS = 285
    const val SLIDE_FRACTION = 0.36f
    const val EXIT_SCALE = 0.87f
    const val ENTER_SCALE = 0.90f

    const val TEXT_DELAY_MS = 45
    const val TEXT_ENTER_MS = 405
    const val TEXT_EXIT_MS = 250
    const val TEXT_SLIDE_FRACTION = 0.14f

    val EnterEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val ExitEasing = CubicBezierEasing(0.32f, 0f, 0.67f, 0f)
    val TextExitEasing = CubicBezierEasing(0.4f, 0f, 1f, 1f)
}

/**
 * Returns +1 for forward/next track transitions (enter from right, exit to left),
 * or -1 for backward/previous track transitions (enter from left, exit to right).
 */
fun computeTrackDirection(prevIndex: Int, nextIndex: Int, queueSize: Int): Int {
    if (prevIndex < 0 || nextIndex < 0 || prevIndex == nextIndex) return 1
    if (queueSize > 1) {
        if (prevIndex == queueSize - 1 && nextIndex == 0) return 1
        if (prevIndex == 0 && nextIndex == queueSize - 1) return -1
    }
    return if (nextIndex > prevIndex) 1 else -1
}

private class TrackDirectionHolder(
    var lastSongId: Long,
    var lastIndex: Int,
    var direction: Int = 1,
)

internal data class TrackTransitionState(
    val song: Song,
    val direction: Int,
)

@Composable
internal fun rememberTrackTransitionState(
    song: Song,
    currentIndex: Int,
    queueSize: Int,
): TrackTransitionState {
    val holder = remember { TrackDirectionHolder(song.id, currentIndex, 1) }
    if (song.id != holder.lastSongId) {
        holder.direction = computeTrackDirection(holder.lastIndex, currentIndex, queueSize)
        holder.lastSongId = song.id
        holder.lastIndex = currentIndex
    } else if (currentIndex >= 0) {
        holder.lastIndex = currentIndex
    }
    return TrackTransitionState(song, holder.direction)
}

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
fun TrackArtworkPanel(
    song: Song,
    viewModel: AppViewModel,
    sharedScope: SharedTransitionScope?,
    animatedScope: AnimatedVisibilityScope?,
    coverScale: Float,
    coverAlpha: Float,
) {
    val transitionState = rememberTrackTransitionState(
        song = song,
        currentIndex = viewModel.currentIndex,
        queueSize = viewModel.queue.size,
    )
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        val side = if (maxHeight.value.isFinite()) minOf(maxWidth, maxHeight) else maxWidth
        Box(
            modifier = Modifier
                .size(side)
                .then(sharedArtworkModifier(sharedScope, animatedScope))
                .graphicsLayer {
                    scaleX = coverScale
                    scaleY = coverScale
                    alpha = coverAlpha
                },
        ) {
            AnimatedContent(
                targetState = transitionState,
                contentKey = { it.song.id },
                transitionSpec = {
                    val dir = targetState.direction
                    val enter = slideInHorizontally(
                        animationSpec = tween(
                            durationMillis = TrackTransitionConfig.DURATION_MS,
                            easing = TrackTransitionConfig.EnterEasing,
                        ),
                        initialOffsetX = { (dir * it * TrackTransitionConfig.SLIDE_FRACTION).roundToInt() },
                    ) + scaleIn(
                        animationSpec = tween(
                            durationMillis = TrackTransitionConfig.DURATION_MS,
                            easing = TrackTransitionConfig.EnterEasing,
                        ),
                        initialScale = TrackTransitionConfig.ENTER_SCALE,
                    ) + fadeIn(
                        animationSpec = tween(durationMillis = TrackTransitionConfig.FADE_IN_MS),
                    )
                    val exit = slideOutHorizontally(
                        animationSpec = tween(
                            durationMillis = TrackTransitionConfig.EXIT_DURATION_MS,
                            easing = TrackTransitionConfig.ExitEasing,
                        ),
                        targetOffsetX = { (-dir * it * TrackTransitionConfig.SLIDE_FRACTION).roundToInt() },
                    ) + scaleOut(
                        animationSpec = tween(
                            durationMillis = TrackTransitionConfig.EXIT_DURATION_MS,
                            easing = TrackTransitionConfig.ExitEasing,
                        ),
                        targetScale = TrackTransitionConfig.EXIT_SCALE,
                    ) + fadeOut(
                        animationSpec = tween(durationMillis = TrackTransitionConfig.FADE_OUT_MS),
                    )
                    (enter togetherWith exit).using(SizeTransform(clip = false))
                },
                label = "trackArtwork",
                modifier = Modifier.fillMaxSize(),
            ) { target ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    AsyncImage(
                        model = target.song.artwork,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
        }
    }
}

@Composable
fun TrackMetaColumn(
    song: Song,
    viewModel: AppViewModel,
    modifier: Modifier = Modifier,
) {
    val transitionState = rememberTrackTransitionState(
        song = song,
        currentIndex = viewModel.currentIndex,
        queueSize = viewModel.queue.size,
    )
    AnimatedContent(
        targetState = transitionState,
        contentKey = { it.song.id },
        transitionSpec = {
            val dir = targetState.direction
            val enter = slideInHorizontally(
                animationSpec = tween(
                    durationMillis = TrackTransitionConfig.TEXT_ENTER_MS,
                    delayMillis = TrackTransitionConfig.TEXT_DELAY_MS,
                    easing = TrackTransitionConfig.EnterEasing,
                ),
                initialOffsetX = { (dir * it * TrackTransitionConfig.TEXT_SLIDE_FRACTION).roundToInt() },
            ) + fadeIn(
                animationSpec = tween(
                    durationMillis = TrackTransitionConfig.TEXT_ENTER_MS,
                    delayMillis = TrackTransitionConfig.TEXT_DELAY_MS,
                ),
            )
            val exit = slideOutHorizontally(
                animationSpec = tween(
                    durationMillis = TrackTransitionConfig.TEXT_EXIT_MS,
                    easing = TrackTransitionConfig.TextExitEasing,
                ),
                targetOffsetX = { (-dir * it * TrackTransitionConfig.TEXT_SLIDE_FRACTION).roundToInt() },
            ) + fadeOut(
                animationSpec = tween(durationMillis = TrackTransitionConfig.TEXT_EXIT_MS),
            )
            (enter togetherWith exit).using(SizeTransform(clip = false))
        },
        label = "trackMeta",
        modifier = modifier.clipToBounds(),
    ) { target ->
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = target.song.title,
                fontSize = 22.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = target.song.artist,
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable {
                    viewModel.openArtist(
                        target.song.artists.firstOrNull()?.mid,
                        target.song.artist,
                    )
                },
            )
        }
    }
}

package com.neomusic.qq.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

/**
 * Sizes and hierarchy follow the iOS NeoMusic screenshots; shared by home, library, detail and player.
 * Sizes and hierarchy follow the iOS NeoMusic screenshots; shared by home, library, detail and player.
 */

/** Brand red for favorites; other accents come from the theme. */
val FavoriteRed = Color(0xFFFA2D48)

val ScreenPadding = 20.dp

/**
 * Liquid Glass（iOS 26）的近似实现：
 * 半透明底 + 顶部镜面高光 + 极细的渐变描边。
 * 真正的背景折射需要 RuntimeShader（API 33+）与离屏抓取，这里用「玻璃的三层特征」换取零依赖与低端机可用。
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(24.dp),
    tint: Color = MaterialTheme.colorScheme.surface,
    alpha: Float = 0.84f,
): Modifier = this
    .clip(shape)
    .background(tint.copy(alpha = alpha))
    .border(
        width = 0.8.dp,
        brush = Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.06f)),
        ),
        shape = shape,
    )
    .drawWithContent {
        drawContent()
        drawLine(
            brush = Brush.horizontalGradient(
                listOf(Color.Transparent, Color.White.copy(alpha = 0.6f), Color.Transparent),
            ),
            start = Offset(size.width * 0.14f, 1f),
            end = Offset(size.width * 0.86f, 1f),
            strokeWidth = 1.6f,
        )
    }

@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
fun SectionHeading(text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Text(
        text = text,
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = ScreenPadding, vertical = 10.dp),
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Brand red for favorites; other accents come from the theme. */
@Composable
fun FeatureCard(
    eyebrow: String,
    title: String,
    subtitle: String?,
    artwork: String?,
    modifier: Modifier = Modifier,
    width: Dp = 232.dp,
    height: Dp = 292.dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = artwork,
            contentDescription = null,
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.35f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.72f),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(16.dp),
        ) {
            Text(eyebrow, color = Color.White.copy(alpha = 0.78f), fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                text = title,
                color = Color.White,
                fontSize = 24.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Brand red for favorites; other accents come from the theme. */
@Composable
fun SquareCard(
    title: String,
    artwork: String?,
    modifier: Modifier = Modifier,
    size: Dp = 108.dp,
    placeholder: (@Composable BoxScope.() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier.width(size).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            // 只有「没有封面」时才用占位。以前是 placeholder 非空就永远画占位，
            // 于是「喜爱歌曲」那张卡即使有 artwork 也一直显示红星。
            if (artwork.isNullOrBlank() && placeholder != null) {
                placeholder()
            } else {
                AsyncImage(
                    model = artwork,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = title,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/** Brand red for favorites; other accents come from the theme. */
@Composable
fun LibraryRow(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
    onClick: () -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = ScreenPadding, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(16.dp))
            Text(title, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .padding(start = ScreenPadding + 38.dp, end = ScreenPadding)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
        }
    }
}

/** Brand red for favorites; other accents come from the theme. */
@Composable
fun SongLine(
    title: String,
    subtitle: String,
    artwork: String?,
    modifier: Modifier = Modifier,
    index: Int? = null,
    playing: Boolean = false,
    showDivider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    /** 这首歌本身：点歌手名时用它兜底解析 singermid。 */
    artistSong: com.neomusic.qq.data.qq.Song? = null,
    /** subtitle 是不是歌手名（歌单行传 false，那里的 subtitle 是创建者）。 */
    subtitleIsArtist: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (pressed) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                    else Color.Transparent,
                )
                .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                .padding(horizontal = ScreenPadding, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (index != null) {
                Text(
                    text = index.toString(),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(22.dp),
                )
            }
            AsyncImage(
                model = artwork,
                contentDescription = null,
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = if (playing) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (playing) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // 点歌手名直接进歌手页（按名字反查 mid，见 LocalArtistNavigator）。
                    modifier = if (subtitleIsArtist) {
                        // 用 pointerInput 而不是 clickable：clickable 即便 indication 传 null，
                        // 在部分 Compose 版本/预览下仍会画出「文字大小的灰底」。pointerInput
                        // 只处理手势、不参与绘制，绝不会出现方块。
                        Modifier.pointerInput(subtitle) {
                            detectTapGestures(onTap = {
                                val song = artistSong
                                if (song != null) ArtistNavigator.openSong?.invoke(song)
                                else ArtistNavigator.open?.invoke(subtitle)
                            })
                        }
                    } else {
                        Modifier
                    },
                )
            }
            if (trailing != null) {
                trailing()
            }
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .padding(start = ScreenPadding + 58.dp, end = ScreenPadding)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
        }
    }
}

/** Brand red for favorites; other accents come from the theme. */
@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
fun CapsuleMiniPlayer(
    title: String,
    subtitle: String,
    artwork: String?,
    isPlaying: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    sharedScope: SharedTransitionScope? = null,
    animatedScope: AnimatedVisibilityScope? = null,
    backdrop: GlassBackdrop? = null,
) {
    GlassPanel(
        backdrop = backdrop,
        // 原版 mini player 是胶囊形，两端半圆。
        shape = CapsuleShape,
        tint = MaterialTheme.colorScheme.surface,
        alpha = glassAlpha(light = 0.90f, dark = 0.95f),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .shadow(10.dp, CapsuleShape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = artwork,
                contentDescription = null,
                modifier = Modifier
                    .then(sharedArtworkModifier(sharedScope, animatedScope))
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggle) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(28.dp),
                )
            }
            IconButton(onClick = onNext) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = "下一首",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

/** Brand red for favorites; other accents come from the theme. */
@Composable
fun RoundActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    size: Dp = 44.dp,
    container: Color = MaterialTheme.colorScheme.surfaceVariant,
    tint: Color = MaterialTheme.colorScheme.onBackground,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(container)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint,
            modifier = Modifier.size(size * 0.45f))
    }
}

/** Brand red for favorites; other accents come from the theme. */
fun formatCount(value: Long): String = when {
    value >= 100_000_000 -> String.format("%.1f亿", value / 100_000_000.0)
    value >= 10_000 -> String.format("%.1f万", value / 10_000.0)
    value > 0 -> value.toString()
    else -> ""
}

/** Brand red for favorites; other accents come from the theme. */
fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

/** Brand red for favorites; other accents come from the theme. */
fun formatRemaining(ms: Long): String = "-" + formatDuration(ms)

fun syncedRemainingMs(durationMs: Long, positionMs: Long): Long {
    if (durationMs <= 0L) return 0L
    val totalSec = durationMs / 1000L
    val elapsedSec = positionMs.coerceAtLeast(0L) / 1000L
    return (totalSec - elapsedSec).coerceAtLeast(0L) * 1000L
}

@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxWidth().padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
    }
}

@Composable
fun ErrorLine(message: String?, modifier: Modifier = Modifier) {
    if (message.isNullOrBlank()) return
    Text(
        text = message,
        modifier = modifier.padding(horizontal = ScreenPadding, vertical = 4.dp),
        color = MaterialTheme.colorScheme.error,
        fontSize = 12.sp,
    )
}

@Composable
fun RowSpacer(width: Dp) {
    Spacer(Modifier.width(width))
}

@Composable
fun VerticalSpacer(height: Dp) {
    Spacer(Modifier.height(height))
}

/** Uses sharedElement when both scopes are available; otherwise a plain Modifier. */
@Composable
fun horizontalRowArrangement(): Arrangement.Horizontal = Arrangement.spacedBy(12.dp)

/** Uses sharedElement when both scopes are available; otherwise a plain Modifier. */
const val NOW_PLAYING_ARTWORK_KEY = "nowPlayingArtwork"

/** Uses sharedElement when both scopes are available; otherwise a plain Modifier. */
@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
internal fun sharedArtworkModifier(
    scope: SharedTransitionScope?,
    animatedScope: AnimatedVisibilityScope?,
): Modifier = if (scope != null && animatedScope != null) {
    with(scope) {
        Modifier.sharedElement(rememberSharedContentState(NOW_PLAYING_ARTWORK_KEY), animatedScope)
    }
} else {
    Modifier
}

/** 底部悬浮玻璃层（tab bar + mini player）的总高度预留，供列表底部留白用。 */
val ContentBottomInset = 152.dp

package com.neomusic.qq.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * iOS 26 Liquid Glass 的 Android 实现。
 *
 * 链路：
 * 1. [glassSource] 每帧把「会被玻璃盖住的内容」录进一张 GraphicsLayer（记录的是 root 坐标）。
 * 2. [GlassPanel] 把这张 layer 等比例缩小到 1/[DOWNSCALE] 录进第二张 layer，再放大画回面板矩形。
 *    缩小再放大等价于一次大面积平均采样 —— 也就是毛玻璃模糊，而且不依赖 RenderEffect。
 *
 * 为什么不用 RenderEffect（iOS 同款做法在 Android 上是 `BlurEffect`）：
 * 实测「带 renderEffect 的渲染节点」无法绘制 GraphicsLayer 的内容（Android 15 / MuMu 上
 * `drawLayer` 在 effect 节点里被丢弃：同节点的 drawRect 会被糊，drawLayer 出来的内容原样不糊）。
 * 用缩放采样绕开这条限制，各版本 Android 都能出效果。
 */
class GlassBackdrop {
    /** 被记录的内容层；由 [glassSource] 写入，由 [GlassPanel] 读取。 */
    internal var layer: GraphicsLayer? = null

    /** 内容层在 root 坐标系里的原点（诊断用）。 */
    internal var origin: Offset by mutableStateOf(Offset.Zero)
}

/** 模糊半径（dp）。作用在源 GraphicsLayer 上，而不是绘制它的节点上。 */
private val BlurRadius = 26.dp

/** 胶囊：半径永远等于高度的一半，和 iOS 的 tab bar / mini player 一致。 */
val CapsuleShape: Shape get() = androidx.compose.foundation.shape.RoundedCornerShape(percent = 50)

/**
 * 玻璃色膜不透明度。
 *
 * 深色底上「薄玻璃」会让人分不清哪层是文字：背后歌曲名和标签叠在一起。
 * 所以暗色给得更厚，浅色保留更透的观感。
 */
@Composable
fun glassAlpha(light: Float, dark: Float): Float =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) dark else light

/** 标记「这块内容会被玻璃覆盖」。必须画在玻璃面板之前（z 序在前）。 */
@Composable
fun Modifier.glassSource(backdrop: GlassBackdrop): Modifier {
    val layer = rememberGraphicsLayer()
    val blurPx = with(androidx.compose.ui.platform.LocalDensity.current) { BlurRadius.toPx() }
    SideEffect {
        backdrop.layer = layer
        // 关键：模糊必须挂在 **源 layer** 上。
        // 挂到「绘制它的渲染节点」上不生效（节点里 drawRect 会糊，drawLayer 出来的内容原样不糊），
        // 而「把 layer 录进另一张 layer 再放大」在这台设备上会录出空内容。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            layer.renderEffect = BlurEffect(blurPx, blurPx)
        }
    }
    return this
        .onGloballyPositioned { backdrop.origin = it.positionInRoot() }
        .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            // 屏幕上的内容必须是清晰的：这里直接画，不用 drawLayer。
            drawContent()
        }
}

/**
 * 液态玻璃容器。
 *
 * @param backdrop 要模糊的背景；为 null 时退化成普通半透明面板。
 * @param alpha    色膜不透明度。有折射时用得很薄（内容透上来），无折射时接近实心。
 */
@Composable
fun GlassPanel(
    backdrop: GlassBackdrop?,
    shape: Shape,
    tint: Color,
    modifier: Modifier = Modifier,
    alpha: Float = 0.44f,
    content: @Composable BoxScope.() -> Unit,
) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val refraction = backdrop != null
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    // 近黑底上，即使只有 8% 的亮色内容透上来也极其刺眼（实测 #17 → #2C，视觉上就是「看得见歌名」）。
    // iOS 的做法是先压暗/压亮底板，再上色膜；这里按主题给一层遮罩。
    val scrimColor = if (darkTheme) Color(0xFF000000) else Color(0xFFFFFFFF)
    val scrimAlpha = if (darkTheme) 0.55f else 0.30f

    Box(
        modifier = modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .clip(shape),
    ) {
        // 1. 背景折射：源 layer 已经带了 BlurEffect，这里只需对齐后 1:1 画出来。
        if (refraction) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawBehind {
                        val source = backdrop?.layer ?: return@drawBehind
                        withTransform({ translate(-origin.x, -origin.y) }) {
                            drawLayer(source)
                        }
                    },
            )
        }

        // 2. 色膜 + 顶边镜面高光。
        Box(
            modifier = Modifier
                .matchParentSize()
                .drawWithContent {
                    if (refraction) {
                        drawRect(scrimColor, alpha = scrimAlpha)
                    }
                    drawRect(tint.copy(alpha = if (refraction) alpha else maxOf(alpha, 0.94f)))
                    drawLine(
                        brush = Brush.horizontalGradient(
                            listOf(
                                Color.Transparent,
                                Color.White.copy(alpha = if (refraction) 0.6f else 0.4f),
                                Color.Transparent,
                            ),
                        ),
                        start = Offset(size.width * 0.12f, 1f),
                        end = Offset(size.width * 0.88f, 1f),
                        strokeWidth = 1.6f,
                    )
                },
        )

        // 3. 渐变描边，做出玻璃的「边缘光」。
        Box(
            modifier = Modifier
                .matchParentSize()
                .border(
                    width = 0.8.dp,
                    brush = Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.50f), Color.White.copy(alpha = 0.05f)),
                    ),
                    shape = shape,
                ),
        )

        content()
    }
}

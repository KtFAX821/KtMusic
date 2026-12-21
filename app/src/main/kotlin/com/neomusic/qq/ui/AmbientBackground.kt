package com.neomusic.qq.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/** 歌词/播放页背景的五个档位，命名与 Lyricify Fusion 的菜单一致。 */
enum class AmbientStyle(val label: String) {
    STATIC("静态"),
    DRIFT("动态"),
    PULSE("动态 (跳动)"),
    ISOLATION("Isolation (Beta)"),
    APPLE("Apple Music");

    val animated: Boolean get() = this != STATIC

    companion object {
        fun of(name: String?): AmbientStyle = entries.firstOrNull { it.name == name } ?: APPLE
    }
}

/**
 * 封面取色的氛围背景 —— 渲染路径对齐 `WXRIW/Lyricify-Backgrounds`：
 * 模糊封面 + pinch 网格变形（AGSL）+ `ApplyClassicPinchMaterial` 材质 + 压暗。
 *
 * 关键教训：**只能用一个全屏四边形**。之前铺三份旋转 1.8× 的副本，
 * 旋转后盖不满屏幕，交界处就出现一条直边亮楔，换材质、加模糊都盖不住。
 * 现在旋转作用在采样坐标上（见 `LyricifyAgsL`），几何上不可能再出直边。
 */
@Composable
fun AmbientBackground(
    palette: List<Int>,
    cover: ImageBitmap?,
    style: AmbientStyle,
    positionMs: State<Long>,
    modifier: Modifier = Modifier,
    bitmap: android.graphics.Bitmap? = null,
    showMesh: Boolean = true,
) {
    val colors = remember(palette) { palette.map { Color(it) } }
    val ready = cover != null || bitmap != null
    val fadeIn by animateFloatAsState(
        targetValue = if (ready) 1f else 0f,
        animationSpec = tween(120),
        label = "ambientFade",
    )
    val layerAlpha by animateFloatAsState(
        targetValue = if (showMesh) 1f else 0f,
        animationSpec = tween(320),
        label = "layerFade",
    )

    val transition = rememberInfiniteTransition(label = "ambient")
    val phaseState = transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(
                when (style) {
                    AmbientStyle.APPLE -> 26_000
                    AmbientStyle.PULSE -> 14_000
                    else -> 22_000
                },
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )
    // 静态档把相位冻结：相机不动，但走的是同一条 pinch 管线。
    val frozen = remember { mutableStateOf(0f) }
    val shaderPhase: State<Float> = if (style == AmbientStyle.STATIC) frozen else phaseState

    // 底色用取色结果而不是纯黑：即使某一帧还没画上背景层，也不会看到黑色一闪。
    val baseColor = colors.firstOrNull()?.copy(alpha = 1f) ?: Color(0xFF101010)
    Box(modifier = modifier.fillMaxSize().background(baseColor)) {
        Box(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = fadeIn * layerAlpha }) {
            if (bitmap != null) {
                val paint = rememberLyricifyShaderPaint(
                    bitmap = bitmap,
                    phase = shaderPhase,
                    cycleSeconds = 26.0,
                    scrim = 0f,
                )
                if (paint != null) {
                    LyricifyShaderLayer(paint)
                } else if (cover != null) {
                    // 无 AGSL（API < 33）时的退化路径：只铺模糊封面。
                    Canvas(Modifier.fillMaxSize()) {
                        drawCoverFitBg(cover, ColorFilter.colorMatrix(LyricifyMaterial.BACKDROP))
                    }
                }
            } else if (cover != null) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCoverFitBg(cover, ColorFilter.colorMatrix(LyricifyMaterial.BACKDROP))
                }
            }

            if (style == AmbientStyle.APPLE && colors.isNotEmpty()) {
                Canvas(Modifier.fillMaxSize()) {
                    val c = colors.first()
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(c.copy(alpha = 0.18f), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.42f),
                            radius = size.maxDimension * 0.9f,
                        ),
                    )
                }
            }
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (style == AmbientStyle.ISOLATION) 0.50f else 0.38f)),
        )
    }
}

/**
 * 材质矩阵，对应 hlsl：
 * - `ApplyClassicSaturation(color, 1.3)`：模糊前的第一次饱和；
 * - `ApplyClassicPinchMaterial`：饱和 2.0 → clamp 0.998047 → ×0.75 → +0.08。
 */
private object LyricifyMaterial {
    val ORDINARY = ColorMatrix().apply { setToSaturation(1.3f) }

    val LYRICS = run {
        val lr = 0.300048828125f
        val lg = 0.58984375f
        val lb = 0.1099853515625f
        val s = 2.0f
        val k = 0.75f
        val bias = 0.08f
        ColorMatrix(
            floatArrayOf(
                (lr * (1f - s) + s) * k, lg * (1f - s) * k, lb * (1f - s) * k, 0f, bias,
                lr * (1f - s) * k, (lg * (1f - s) + s) * k, lb * (1f - s) * k, 0f, bias,
                lr * (1f - s) * k, lg * (1f - s) * k, (lb * (1f - s) + s) * k, 0f, bias,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }

    val BACKDROP: ColorMatrix by lazy { ORDINARY.then(LYRICS) }
}

/** 4×5 颜色矩阵复合：先 this 后 next。 */
private fun ColorMatrix.then(next: ColorMatrix): ColorMatrix {
    val a = this.values
    val b = next.values
    val out = FloatArray(20)
    for (row in 0 until 4) {
        for (col in 0 until 4) {
            var sum = 0f
            for (k in 0 until 4) sum += b[row * 5 + k] * a[k * 5 + col]
            out[row * 5 + col] = sum
        }
        var offset = b[row * 5 + 4]
        for (k in 0 until 4) offset += b[row * 5 + k] * a[k * 5 + 4]
        out[row * 5 + 4] = offset
    }
    out[15] = 0f
    out[16] = 0f
    out[17] = 0f
    out[18] = 1f
    out[19] = 0f
    return ColorMatrix(out)
}

/** 把（已模糊的）封面按 Crop 铺满。 */
private fun DrawScope.drawCoverFitBg(image: ImageBitmap, colorFilter: ColorFilter? = null) {
    val iw = image.width.toFloat()
    val ih = image.height.toFloat()
    if (iw <= 0f || ih <= 0f) return
    val s = maxOf(size.width / iw, size.height / ih)
    val w = iw * s
    val h = ih * s
    drawImage(
        image = image,
        colorFilter = colorFilter,
        dstOffset = IntOffset(((size.width - w) / 2f).toInt(), ((size.height - h) / 2f).toInt()),
        dstSize = IntSize(w.toInt(), h.toInt()),
    )
}

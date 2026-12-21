package com.neomusic.qq.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.neomusic.qq.data.LyricifyPinch
import com.neomusic.qq.data.LyricifyPinchPresets
import kotlin.math.PI

/**
 * 原创 Android 13+ (API 33+) AGSL 动态流体封面背景着色器。
 *
 * 采用单全屏四边形 + 径向衰减旋涡采样 + 程序化 6×6 双线性形变网格 +
 * Rec.709 色彩饱和度增强与柔和高光压暗曲线，保证全屏无接缝且歌词前景对比度充足。
 */
object LyricifyAgsL {

    fun source(): String {
        val from = literals(LyricifyPinchPresets.Preset0From)
        val to = literals(LyricifyPinchPresets.Preset0To)
        return """
uniform shader uImage;
uniform float2 uResolution;
uniform float2 uBitmapSize;
uniform float uAngle;
uniform float uMix;
uniform float uModeMix;
uniform float uScrim;

const int GRID = 6;
const float2 FROM[36] = float2[36]($from);
const float2 TO[36] = float2[36]($to);

float2 sampleGrid(const float2 points[36], float2 p) {
    float2 cell = clamp(p, 0.0, 1.0) * float(GRID - 1);
    int x0 = int(floor(cell.x));
    int y0 = int(floor(cell.y));
    int x1 = min(x0 + 1, GRID - 1);
    int y1 = min(y0 + 1, GRID - 1);
    float fx = cell.x - float(x0);
    float fy = cell.y - float(y0);
    float2 row0 = mix(points[y0 * GRID + x0], points[y0 * GRID + x1], fx);
    float2 row1 = mix(points[y1 * GRID + x0], points[y1 * GRID + x1], fx);
    return mix(row0, row1, fy);
}

half3 adjustSaturation(half3 color, half amount) {
    // 标准 ITU-R BT.709 亮度系数
    const half3 REC709 = half3(0.2126, 0.7152, 0.0722);
    half luma = dot(color, REC709);
    return clamp(mix(half3(luma), color, amount), half3(0.0), half3(1.0));
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(uResolution, float2(1.0));
    float2 centered = uv - 0.5;
    float radius = length(centered) * 2.0;

    // 中心轻度旋转、边缘衰减归零，确保全屏贴边连续无直边裁切
    float radialWeight = smoothstep(1.2, 0.0, radius);
    float theta = uAngle * radialWeight;
    float cs = cos(theta);
    float sn = sin(theta);
    float2 rotated = float2(
        cs * centered.x - sn * centered.y,
        sn * centered.x + cs * centered.y
    ) + 0.5;

    float2 warped = mix(sampleGrid(FROM, rotated), sampleGrid(TO, rotated), uMix);
    half3 baseRgb = uImage.eval(clamp(warped, 0.0, 1.0) * uBitmapSize).rgb;

    // 常规模式与歌词模式色彩层次：提饱和 + 柔和压暗防止高光刺眼
    half3 ordinary = adjustSaturation(baseRgb, 1.25);
    half3 lyric = adjustSaturation(baseRgb, 1.85);
    lyric = lyric / (half3(1.0) + lyric * 0.25);
    lyric = lyric * 0.78 + 0.06;

    half3 rgb = mix(ordinary, lyric, half(uModeMix));
    rgb = rgb * half(1.0 - uScrim);
    return half4(clamp(rgb, half3(0.0), half3(1.0)), 1.0);
}
        """.trimIndent()
    }

    private fun literals(points: FloatArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < points.size) {
            if (sb.isNotEmpty()) sb.append(", ")
            sb.append("float2(${points[i]}, ${points[i + 1]})")
            i += 2
        }
        return sb.toString()
    }

    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
}

/** 复用单个 RuntimeShader 实例：每帧仅更新 uniform，避免触发 Compose 重组。 */
@Composable
fun rememberLyricifyShaderPaint(
    bitmap: Bitmap,
    phase: State<Float>,
    cycleSeconds: Double,
    scrim: Float,
): Paint? {
    if (!LyricifyAgsL.supported()) return null
    val paint = remember(bitmap) {
        runCatching {
            val shader = RuntimeShader(LyricifyAgsL.source())
            shader.setInputShader(
                "uImage",
                BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP),
            )
            shader.setFloatUniform("uBitmapSize", bitmap.width.toFloat(), bitmap.height.toFloat())
            shader.setFloatUniform("uModeMix", 1.0f)
            Paint().apply {
                isAntiAlias = true
                isFilterBitmap = true
                setShader(shader)
            }
        }.getOrNull()
    }
    paint?.let {
        val shader = it.shader as? RuntimeShader ?: return@let
        val seconds = phase.value / (2.0 * PI).toFloat() * cycleSeconds.toFloat()
        shader.setFloatUniform(
            "uAngle",
            LyricifyPinch.rotationAngle(seconds.toDouble(), 0).toFloat(),
        )
        shader.setFloatUniform(
            "uMix",
            LyricifyPinch.pinchMix(LyricifyPinch.phaseAt(seconds.toDouble())).toFloat(),
        )
        shader.setFloatUniform("uScrim", scrim)
    }
    return paint
}

@Composable
fun LyricifyShaderLayer(paint: Paint, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        val shader = paint.shader as? RuntimeShader ?: return@Canvas
        shader.setFloatUniform("uResolution", size.width, size.height)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
        }
    }
}

/**
 * 预热 AGSL 着色器。
 *
 * 在根布局挂载 1dp 透明占位层，提前触发 RenderThread 编译 AGSL 程序，
 * 避免首次打开播放页时出现短暂黑屏闪烁。
 */
@Composable
fun WarmUpLyricifyShader() {
    if (!LyricifyAgsL.supported()) return
    val bitmap = remember {
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
        }
    }
    val phase = remember { mutableFloatStateOf(0f) }
    val paint = rememberLyricifyShaderPaint(bitmap, phase, cycleSeconds = 26.0, scrim = 1f)
    if (paint != null) {
        Canvas(
            modifier = Modifier
                .size(1.dp)
                .graphicsLayer { alpha = 0f },
        ) {
            drawIntoCanvas { canvas ->
                runCatching {
                    (paint.shader as? RuntimeShader)?.setFloatUniform("uResolution", 1f, 1f)
                    canvas.nativeCanvas.drawRect(0f, 0f, 1f, 1f, paint)
                }
            }
        }
    }
}

package com.neomusic.qq.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.neomusic.qq.data.LyricifyPinch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 用 `Canvas.drawVertices` 画 pinch 网格 —— 这是与 Lyricify 几何**逐项对应**的部分。
 *
 * 对应关系：
 * - 顶点位置：`AppleMusicIosClassicBackground.hlsl` 的 `PinchVertex`
 *   （`warpedPosition = lerp(FromPosition, ToPosition, mixValue)`）
 * - 顶点变换：`RotationVertex`（`RotateClockwise` → `*= ModelScale` → `+= ModelTranslation*ModelScale`，
 *   instance 1 再旋转一次）
 * - 纹理坐标：`input.TextureCoordinate * PinchTextureTransform.xy + .zw`（这里用单位变换）
 * - 材质：`ApplyLyricsMaterial` / `ApplyOrdinaryMaterial`（由调用方传入的 4×5 矩阵表达）
 *
 * 用网格而不是「旋转 Compose 图层」的关键理由：网格能覆盖到屏幕外（NDC 1.8 倍），
 * 旋转后不会在四角露出缺口——之前那条斜向黑楔就是图层旋转的缺口。
 */
@Composable
fun AmbientMesh(
    bitmap: Bitmap,
    instance: Int,
    /** 相位以 State 传入，只在绘制阶段读——避免「组合期取值→不重绘」的问题。 */
    phase: androidx.compose.runtime.State<Float>,
    /** 相位走完一圈对应的秒数（DRIFT 26s / PULSE 14s / APPLE 26s）。 */
    cycleSeconds: Double,
    material: ColorMatrix,
    presetIndex: Int = 0,
    subdivisionLevels: Int = 0,
    modifier: Modifier = Modifier,
) {
    val mesh = remember(presetIndex, subdivisionLevels) {
        LyricifyPinch.build(presetIndex, subdivisionLevels)
    }
    val paint = remember(material, bitmap) {
        Paint().apply {
            isAntiAlias = true
            isFilterBitmap = true
            shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            colorFilter = ColorMatrixColorFilter(material.values)
        }
    }

    ComposeCanvas(modifier.fillMaxSize()) {
        // 这里读 State：每帧只触发重绘，不触发重组。
        val timeSec = phase.value / (2.0 * PI) * cycleSeconds
        val mix = LyricifyPinch.pinchMix(LyricifyPinch.phaseAt(timeSec)).toFloat()
        val angle = LyricifyPinch.rotationAngle(timeSec, instance)
        val cosA = cos(angle).toFloat()
        val sinA = sin(angle).toFloat()
        val (tx, ty) = LyricifyPinch.modelTranslation(instance)
        val scale = LyricifyPinch.MODEL_SCALE * LyricifyPinch.IMAGE_SCALE
        val halfW = size.width / 2f
        val halfH = size.height / 2f
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()

        fun place(x: Float, y: Float): Pair<Float, Float> {
            // hlsl: position = RotateClockwise(position, angle); position *= scale; position += translation*scale
            var px = cosA * x + sinA * y
            var py = -sinA * x + cosA * y
            px *= scale
            py *= scale
            px += tx * scale
            py += ty * scale
            if (instance == 1) {
                // 嵌套旋转：RotateClockwise 再来一次
                val nx = cosA * px + sinA * py
                val ny = -sinA * px + cosA * py
                px = nx
                py = ny
            }
            // NDC（y 向上）→ 屏幕像素（y 向下）
            return (px * halfW + halfW) to (halfH - py * halfH)
        }

        val count = mesh.vertices.size
        val verts = FloatArray(count * 2)
        val texs = FloatArray(count * 2)
        mesh.vertices.forEachIndexed { i, v ->
            val (nx, ny) = v.position(mix)
            val (sx, sy) = place(nx, ny)
            verts[i * 2] = sx
            verts[i * 2 + 1] = sy
            texs[i * 2] = v.u * bw
            texs[i * 2 + 1] = (1f - v.v) * bh
        }


        drawIntoCanvas { canvas ->
            val native: Canvas = canvas.nativeCanvas
            native.drawVertices(
                Canvas.VertexMode.TRIANGLES,
                count,
                verts,
                0,
                texs,
                0,
                null,
                0,
                mesh.indices,
                0,
                mesh.indices.size,
                paint,
            )
        }
    }
}

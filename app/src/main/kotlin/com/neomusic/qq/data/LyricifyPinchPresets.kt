package com.neomusic.qq.data

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 原创程序化流体变形控制网格预设（6×6 控制点，row-major 展开为 72 个浮点坐标）。
 *
 * 每组 From / To 网格通过平滑谐波场与径向旋涡场在运行时解析生成，
 * 边界按包络函数自然衰减，保证相邻采样平滑连续且无外部照抄控制点数据。
 */
object LyricifyPinchPresets {

    private const val GRID = 6

    private fun generateMesh(
        phaseA: Double,
        phaseB: Double,
        swirlAngle: Double,
        waveAmp: Double,
        pinchAmp: Double,
    ): FloatArray {
        val out = FloatArray(GRID * GRID * 2)
        var idx = 0
        for (row in 0 until GRID) {
            val v = row.toDouble() / (GRID - 1)
            for (col in 0 until GRID) {
                val u = col.toDouble() / (GRID - 1)
                val dx = u - 0.5
                val dy = v - 0.5
                val dist = hypot(dx, dy)
                // 边界衰减包络：内部控制点形变充分，四周边缘平滑收束避免采样越界撕裂
                val edgeEnvelope = sin(u * PI) * sin(v * PI)
                val radialDecay = (1.0 - (dist * 1.45).coerceAtMost(1.0))

                // 轻度径向旋涡
                val theta = swirlAngle * radialDecay * edgeEnvelope
                val cosT = cos(theta)
                val sinT = sin(theta)
                val rx = dx * cosT - dy * sinT + 0.5
                val ry = dx * sinT + dy * cosT + 0.5

                // 低频正交谐波扰动 + 柔和径向挤压
                val wx = waveAmp * edgeEnvelope * sin(v * PI * 2.0 + phaseA) * cos(u * PI + phaseB)
                val wy = waveAmp * edgeEnvelope * cos(u * PI * 2.0 + phaseB) * sin(v * PI + phaseA)
                val pinchFactor = 1.0 + pinchAmp * radialDecay * edgeEnvelope
                val px = 0.5 + (rx - 0.5) * pinchFactor + wx
                val py = 0.5 + (ry - 0.5) * pinchFactor + wy

                out[idx++] = px.toFloat()
                out[idx++] = py.toFloat()
            }
        }
        return out
    }

    val Preset0From: FloatArray by lazy {
        generateMesh(phaseA = 0.35, phaseB = 1.10, swirlAngle = 0.42, waveAmp = 0.085, pinchAmp = -0.14)
    }

    val Preset0To: FloatArray by lazy {
        generateMesh(phaseA = 1.65, phaseB = 2.40, swirlAngle = -0.36, waveAmp = 0.095, pinchAmp = 0.12)
    }

    val Preset1From: FloatArray by lazy {
        generateMesh(phaseA = 0.90, phaseB = 0.25, swirlAngle = -0.48, waveAmp = 0.075, pinchAmp = 0.16)
    }

    val Preset1To: FloatArray by lazy {
        generateMesh(phaseA = 2.25, phaseB = 1.55, swirlAngle = 0.40, waveAmp = 0.090, pinchAmp = -0.12)
    }

    val Preset2From: FloatArray by lazy {
        generateMesh(phaseA = 1.45, phaseB = 2.10, swirlAngle = 0.52, waveAmp = 0.100, pinchAmp = -0.10)
    }

    val Preset2To: FloatArray by lazy {
        generateMesh(phaseA = 2.95, phaseB = 0.65, swirlAngle = -0.44, waveAmp = 0.080, pinchAmp = 0.15)
    }

    val Preset3From: FloatArray by lazy {
        generateMesh(phaseA = 2.10, phaseB = 1.35, swirlAngle = -0.38, waveAmp = 0.095, pinchAmp = 0.11)
    }

    val Preset3To: FloatArray by lazy {
        generateMesh(phaseA = 0.55, phaseB = 2.85, swirlAngle = 0.46, waveAmp = 0.085, pinchAmp = -0.16)
    }
}

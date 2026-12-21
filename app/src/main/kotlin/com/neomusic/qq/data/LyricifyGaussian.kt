package com.neomusic.qq.data

import android.graphics.Bitmap
import kotlin.math.exp

/**
 * 原创两趟可分离高斯模糊实现（用于播放页动态背景预处理）。
 *
 * 核权重在运行时根据标准正态分布密度 `exp(-0.5 * (x / sigma)^2)` 实时计算并归一化，
 * 采用成对对称采样（中心 1 点 + 两侧各 `TAP_COUNT` 组步进采样），不依赖任何外部硬编码系数表。
 */
object LyricifyGaussian {

    private const val SIGMA = 38.0
    private const val TAP_COUNT = 64
    private const val PAIR_STEP = 2.0

    private val kernel: Pair<Float, Pair<FloatArray, FloatArray>> by lazy {
        buildKernel(sigma = SIGMA, tapCount = TAP_COUNT, pairStep = PAIR_STEP)
    }

    private fun buildKernel(
        sigma: Double,
        tapCount: Int,
        pairStep: Double,
    ): Pair<Float, Pair<FloatArray, FloatArray>> {
        val twoSigmaSq = 2.0 * sigma * sigma
        val rawCenter = 1.0
        val offsets = FloatArray(tapCount)
        val rawWeights = DoubleArray(tapCount)
        var sum = rawCenter

        for (i in 0 until tapCount) {
            // 每对采样合并相邻两个像素的解析权重（质心加权偏移）
            val x0 = i * pairStep + 1.0
            val x1 = x0 + 1.0
            val w0 = exp(-(x0 * x0) / twoSigmaSq)
            val w1 = exp(-(x1 * x1) / twoSigmaSq)
            val wPair = w0 + w1
            offsets[i] = ((x0 * w0 + x1 * w1) / wPair).toFloat()
            rawWeights[i] = wPair
            sum += 2.0 * wPair
        }

        val center = (rawCenter / sum).toFloat()
        val weights = FloatArray(tapCount) { idx -> (rawWeights[idx] / sum).toFloat() }
        return center to (offsets to weights)
    }

    /** 供单测检查：核是否对称、权重之和是否归一化到 1.0。 */
    internal fun kernelTaps(): Pair<Float, List<Pair<Float, Float>>> {
        val (center, pair) = kernel
        val (offsets, weights) = pair
        return center to offsets.indices.map { offsets[it] to weights[it] }
    }

    /**
     * 对输入位图执行两趟可分离高斯模糊（先水平、后垂直）。
     *
     * @param scale 采样偏移缩放系数；在缩略图上模糊时按 `图宽 / 目标基准宽度` 传入即可保持视觉一致。
     */
    fun blur(bitmap: Bitmap, scale: Float = 1f): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 2 || h < 2) return bitmap
        var pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        pixels = pass(pixels, w, h, scale, horizontal = true)
        pixels = pass(pixels, w, h, scale, horizontal = false)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun pass(src: IntArray, w: Int, h: Int, scale: Float, horizontal: Boolean): IntArray {
        val (centerWeight, pair) = kernel
        val (offsets, weights) = pair
        val out = IntArray(src.size)
        val stepX = if (horizontal) 1 else 0
        val stepY = if (horizontal) 0 else 1
        val limit = if (horizontal) w else h
        val outerLimit = if (horizontal) h else w

        for (outer in 0 until outerLimit) {
            for (i in 0 until limit) {
                val cx = if (horizontal) i else outer
                val cy = if (horizontal) outer else i
                val c = sample(src, w, h, cx, cy)
                var r = ((c ushr 16) and 0xFF) * centerWeight
                var g = ((c ushr 8) and 0xFF) * centerWeight
                var b = (c and 0xFF) * centerWeight

                for (t in offsets.indices) {
                    val offset = (offsets[t] * scale).toInt().coerceAtLeast(1)
                    val weight = weights[t]
                    val ca = sample(src, w, h, cx + offset * stepX, cy + offset * stepY)
                    val cb = sample(src, w, h, cx - offset * stepX, cy - offset * stepY)
                    r += (((ca ushr 16) and 0xFF) + ((cb ushr 16) and 0xFF)) * weight
                    g += (((ca ushr 8) and 0xFF) + ((cb ushr 8) and 0xFF)) * weight
                    b += ((ca and 0xFF) + (cb and 0xFF)) * weight
                }

                out[cy * w + cx] =
                    (0xFF shl 24) or
                    (r.toInt().coerceIn(0, 255) shl 16) or
                    (g.toInt().coerceIn(0, 255) shl 8) or
                    b.toInt().coerceIn(0, 255)
            }
        }
        return out
    }

    private fun sample(src: IntArray, w: Int, h: Int, x: Int, y: Int): Int =
        src[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
}

package com.neomusic.qq.data

import kotlin.math.PI
import kotlin.math.cos

/**
 * 原创动态流体网格变形与动画相位计算器。
 *
 * 负责将 6×6 归一化控制网格递归细分并展开为三角形顶点缓冲，
 * 同时提供基于五次 Smootherstep 的往返插值曲线与多图层旋转参数。
 */
object LyricifyPinch {

    /** 单次网格形变往返半周期（秒）。 */
    const val MESH_WARP_TIME_SCALE = 6.0

    /** 将连续时间映射为平滑的 `0..1` 往返相位。 */
    fun phaseAt(timeSec: Double): Double =
        (0.5 - 0.5 * cos(timeSec * PI / MESH_WARP_TIME_SCALE)).coerceIn(0.0, 1.0)

    /**
     * 五次 Smootherstep 缓动曲线：`p^3 * (p * (6p - 15) + 10)`，
     * 在两端点一阶与二阶导数均为 0，切换方向时无速度折点。
     */
    fun pinchMix(phase: Double): Double {
        val p = phase.coerceIn(0.0, 1.0)
        return p * p * p * (p * (p * 6.0 - 15.0) + 10.0)
    }

    /** 各视觉图层的慢速自转周期（秒）。 */
    fun rotationPeriodSec(instance: Int): Double = when (instance) {
        1 -> 84.0
        2 -> 64.0
        else -> 108.0
    }

    /** 各图层的初始 NDC 平移偏移。 */
    fun modelTranslation(instance: Int): Pair<Float, Float> = when (instance) {
        1 -> -0.45f to 0.62f
        2 -> -0.82f to -0.58f
        else -> 0f to 0f
    }

    /** 网格绘制缩放系数。 */
    const val MODEL_SCALE = 1.75f

    /** 纹理默认采样缩放系数。 */
    const val IMAGE_SCALE = 1f

    /** 计算指定时刻与图层的累计旋转角（弧度）。 */
    fun rotationAngle(timeSec: Double, instance: Int, rotationScale: Float = 1f): Double =
        timeSec * rotationScale * 2.0 * PI / rotationPeriodSec(instance)

    /** 控制网格边长（6×6）。 */
    const val CONTROL_POINTS = 6

    /** 默认细分级数。 */
    const val SUBDIVISION_LEVELS = 2

    /**
     * 从指定预设构建可插值的细分网格（From / To / UV 顶点 + 三角形索引）。
     * 顶点输出为 NDC 空间（`-1..1`）。
     */
    fun build(
        presetIndex: Int,
        subdivisionLevels: Int = SUBDIVISION_LEVELS,
    ): Mesh {
        val fromPreset = preset(presetIndex, to = false)
        val toPreset = preset(presetIndex, to = true)
        var from = toGrid(fromPreset)
        var to = toGrid(toPreset)
        repeat(subdivisionLevels) {
            from = subdivide(from)
            to = subdivide(to)
        }
        val rows = from.size
        val columns = from.first().size
        val vertices = ArrayList<Vertex>(rows * columns)
        for (row in 0 until rows) {
            val v = 1f - row / (rows - 1f)
            for (column in 0 until columns) {
                val u = column / (columns - 1f)
                val f = from[row][column]
                val t = to[row][column]
                vertices += Vertex(
                    fromX = f.first * 2f - 1f,
                    fromY = f.second * 2f - 1f,
                    toX = t.first * 2f - 1f,
                    toY = t.second * 2f - 1f,
                    u = u,
                    v = v,
                )
            }
        }
        val indices = ArrayList<Short>((rows - 1) * (columns - 1) * 6)
        for (row in 0 until rows - 1) {
            for (column in 0 until columns - 1) {
                val bottomLeft = (row * columns + column).toShort()
                val bottomRight = (bottomLeft + 1).toShort()
                val topLeft = (bottomLeft + columns).toShort()
                val topRight = (topLeft + 1).toShort()
                indices += bottomLeft
                indices += topLeft
                indices += topRight
                indices += topRight
                indices += bottomRight
                indices += bottomLeft
            }
        }
        return Mesh(vertices, indices.toShortArray(), rows, columns)
    }

    data class Vertex(
        val fromX: Float,
        val fromY: Float,
        val toX: Float,
        val toY: Float,
        val u: Float,
        val v: Float,
    ) {
        /** 按插值因子 [mix] 返回当前 NDC 坐标。 */
        fun position(mix: Float): Pair<Float, Float> =
            (fromX + (toX - fromX) * mix) to (fromY + (toY - fromY) * mix)
    }

    data class Mesh(
        val vertices: List<Vertex>,
        val indices: ShortArray,
        val rows: Int,
        val columns: Int,
    )

    private fun subdivide(source: List<List<Pair<Float, Float>>>): List<List<Pair<Float, Float>>> {
        val rows = source.size
        val columns = source.first().size
        return List(rows * 2 - 1) { r ->
            List(columns * 2 - 1) { c ->
                val sr = r / 2
                val sc = c / 2
                when {
                    r % 2 == 0 && c % 2 == 0 -> source[sr][sc]
                    r % 2 == 0 -> average(source[sr][sc], source[sr][(sc + 1).coerceAtMost(columns - 1)])
                    c % 2 == 0 -> average(source[sr][sc], source[(sr + 1).coerceAtMost(rows - 1)][sc])
                    else -> average4(
                        source[sr][sc],
                        source[sr][(sc + 1).coerceAtMost(columns - 1)],
                        source[(sr + 1).coerceAtMost(rows - 1)][sc],
                        source[(sr + 1).coerceAtMost(rows - 1)][(sc + 1).coerceAtMost(columns - 1)],
                    )
                }
            }
        }
    }

    private fun average(a: Pair<Float, Float>, b: Pair<Float, Float>) =
        (a.first + b.first) * 0.5f to (a.second + b.second) * 0.5f

    private fun average4(
        a: Pair<Float, Float>,
        b: Pair<Float, Float>,
        c: Pair<Float, Float>,
        d: Pair<Float, Float>,
    ) = (a.first + b.first + c.first + d.first) * 0.25f to
        (a.second + b.second + c.second + d.second) * 0.25f

    private fun toGrid(points: FloatArray): List<List<Pair<Float, Float>>> =
        List(CONTROL_POINTS) { row ->
            List(CONTROL_POINTS) { column ->
                val i = (row * CONTROL_POINTS + column) * 2
                points[i] to points[i + 1]
            }
        }

    private fun preset(index: Int, to: Boolean): FloatArray = when (index.coerceIn(0, 3)) {
        0 -> if (to) LyricifyPinchPresets.Preset0To else LyricifyPinchPresets.Preset0From
        1 -> if (to) LyricifyPinchPresets.Preset1To else LyricifyPinchPresets.Preset1From
        2 -> if (to) LyricifyPinchPresets.Preset2To else LyricifyPinchPresets.Preset2From
        else -> if (to) LyricifyPinchPresets.Preset3To else LyricifyPinchPresets.Preset3From
    }
}

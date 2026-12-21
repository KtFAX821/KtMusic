package com.neomusic.qq.data

/**
 * 专辑封面取色：k-means 聚类。
 *
 * 参数对齐 AMLL 的 `bg-render/palette/kmeans.ts`：k 默认 5、最多 **250 次迭代**、以欧氏距离
 * 在 RGB 空间聚类。喂进来的是缩略图的 ARGB 像素数组（不依赖 android.graphics.Bitmap，
 * 这样纯 JVM 单测就能验算法）。
 */
object CoverPalette {

    private fun alpha(c: Int) = (c ushr 24) and 0xFF
    private fun red(c: Int) = (c ushr 16) and 0xFF
    private fun green(c: Int) = (c ushr 8) and 0xFF
    private fun blue(c: Int) = c and 0xFF

    private fun argb(a: Int, r: Int, g: Int, b: Int) =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun luma(c: Int): Int = (299 * red(c) + 587 * green(c) + 114 * blue(c)) / 1000

    private fun dist(a: Int, b: Int): Int {
        val dr = red(a) - red(b)
        val dg = green(a) - green(b)
        val db = blue(a) - blue(b)
        return dr * dr + dg * dg + db * db
    }

    /**
     * @return 按「簇大小」从大到小排列的主色（已去掉过于接近的重复色）。
     *         全黑/全透的图返回空列表，由调用方退回默认色。
     */
    fun extract(pixels: IntArray, k: Int = 5, maxIterations: Int = 250): List<Int> {
        if (pixels.isEmpty()) return emptyList()
        // 丢掉透明像素与接近纯黑/纯白的像素：它们只会把聚类中心拉向灰。
        val usable = pixels.filter { alpha(it) > 200 && luma(it) in 16..236 }
        if (usable.isEmpty()) return emptyList()

        // 像素太多时按步长抽样：聚类只关心分布，不需要全量。
        val sample = if (usable.size > 4096) {
            val step = usable.size / 4096
            List(4096) { usable[it * step] }
        } else {
            usable
        }
        val kk = k.coerceIn(1, sample.size)
        // 初始化用「最远点」而不是均匀取样：均匀取样可能连挑两个同色像素，
        // 导致另一种颜色被吞掉（实测红/绿/蓝三色图会只聚出 2 个簇）。
        val centers = ArrayList<Int>(kk)
        centers += sample[0]
        while (centers.size < kk) {
            var best = sample[0]
            var bestDist = -1
            for (c in sample) {
                val nearest = centers.minOf { dist(c, it) }
                if (nearest > bestDist) {
                    bestDist = nearest
                    best = c
                }
            }
            if (bestDist <= 0) break
            centers += best
        }
        var current = centers.toList()
        val assignment = IntArray(usable.size) { -1 }
        var changed = true
        var iterations = 0
        while (changed && iterations < maxIterations) {
            changed = false
            iterations++
            for (idx in usable.indices) {
                val c = usable[idx]
                var best = 0
                var bestDist = Int.MAX_VALUE
                for (ci in current.indices) {
                    val d = dist(c, current[ci])
                    if (d < bestDist) {
                        bestDist = d
                        best = ci
                    }
                }
                if (assignment[idx] != best) {
                    assignment[idx] = best
                    changed = true
                }
            }
            val sumR = IntArray(kk)
            val sumG = IntArray(kk)
            val sumB = IntArray(kk)
            val counts = IntArray(kk)
            for (idx in usable.indices) {
                val ci = assignment[idx]
                val c = usable[idx]
                sumR[ci] += red(c)
                sumG[ci] += green(c)
                sumB[ci] += blue(c)
                counts[ci]++
            }
            current = current.mapIndexed { ci, old ->
                if (counts[ci] == 0) old
                else argb(0xFF, sumR[ci] / counts[ci], sumG[ci] / counts[ci], sumB[ci] / counts[ci])
            }
        }

        val counts = IntArray(current.size)
        for (a in assignment) if (a >= 0) counts[a]++
        return current.indices
            .sortedByDescending { counts[it] }
            .filter { counts[it] > 0 }
            .map { current[it] }
            .distinctBy { it and 0x00FFFFFF }
    }

    /** 是否偏暗：背景要据此决定压暗程度（AMLL 用 L* 判断，这里用等价的亮度阈值）。 */
    fun isDark(color: Int): Boolean = luma(color) < 132

    /** 取第一个可用色当主题色，没有就返回 null。 */
    fun theme(palette: List<Int>): Int? = palette.firstOrNull()
}

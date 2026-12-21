package com.neomusic.qq.data

import android.graphics.Bitmap

/**
 * 封面模糊。
 *
 * 对齐 Lyricify-Backgrounds 的做法（`AppleMusicIosClassicBackground.hlsl`）：那里是对封面做
 * **77 抽头可分离高斯模糊**，糊到只剩色场，再叠 pinch 变形和压暗——所以 Apple Music 的背景
 * 本质上就是「这张封面，糊得看不出细节」。
 *
 * 之前我用 16×16 放大当模糊，结构信息留得太多，看起来就像一张被拉伸的照片；
 * 这里改成**三次盒式模糊**（三次盒式≈高斯），在 64px 缩略图上算完再让 GPU 放大，
 * 既没有条纹也没有原图结构。
 */
object CoverBlur {

    /** @param bitmap 小尺寸封面（建议 ≤ 96px） @param radius 盒式模糊半径（像素） */
    fun blur(bitmap: Bitmap, radius: Int = 6, passes: Int = 3): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 2 || h < 2) return bitmap
        val src = IntArray(w * h)
        bitmap.getPixels(src, 0, w, 0, 0, w, h)
        var buf = src
        repeat(passes) {
            buf = boxPass(buf, w, h, radius, horizontal = true)
            buf = boxPass(buf, w, h, radius, horizontal = false)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(buf, 0, w, 0, 0, w, h)
        return out
    }

    private fun boxPass(src: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean): IntArray {
        val out = IntArray(src.size)
        val span = radius * 2 + 1
        if (horizontal) {
            for (y in 0 until h) {
                var r = 0; var g = 0; var b = 0; var a = 0
                for (i in -radius..radius) {
                    val x = i.coerceIn(0, w - 1)
                    val c = src[y * w + x]
                    r += (c ushr 16) and 0xFF; g += (c ushr 8) and 0xFF
                    b += c and 0xFF; a += (c ushr 24) and 0xFF
                }
                for (x in 0 until w) {
                    out[y * w + x] = ((a / span) shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                    val addX = (x + radius + 1).coerceAtMost(w - 1)
                    val subX = (x - radius).coerceAtLeast(0)
                    val ca = src[y * w + addX]; val cs = src[y * w + subX]
                    r += ((ca ushr 16) and 0xFF) - ((cs ushr 16) and 0xFF)
                    g += ((ca ushr 8) and 0xFF) - ((cs ushr 8) and 0xFF)
                    b += (ca and 0xFF) - (cs and 0xFF)
                    a += ((ca ushr 24) and 0xFF) - ((cs ushr 24) and 0xFF)
                }
            }
        } else {
            for (x in 0 until w) {
                var r = 0; var g = 0; var b = 0; var a = 0
                for (i in -radius..radius) {
                    val y = i.coerceIn(0, h - 1)
                    val c = src[y * w + x]
                    r += (c ushr 16) and 0xFF; g += (c ushr 8) and 0xFF
                    b += c and 0xFF; a += (c ushr 24) and 0xFF
                }
                for (y in 0 until h) {
                    out[y * w + x] = ((a / span) shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                    val addY = (y + radius + 1).coerceAtMost(h - 1)
                    val subY = (y - radius).coerceAtLeast(0)
                    val ca = src[addY * w + x]; val cs = src[subY * w + x]
                    r += ((ca ushr 16) and 0xFF) - ((cs ushr 16) and 0xFF)
                    g += ((ca ushr 8) and 0xFF) - ((cs ushr 8) and 0xFF)
                    b += (ca and 0xFF) - (cs and 0xFF)
                    a += ((ca ushr 24) and 0xFF) - ((cs ushr 24) and 0xFF)
                }
            }
        }
        return out
    }
}

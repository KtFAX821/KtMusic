package com.neomusic.qq.ui

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 高级歌词效果的参数集合，对应 Lyricify Mobile 的设置项：
 * `AdvancedLyricsEffect / SyllableLyrics / BlurEffect(+BlurRadiusScale) / PlusLighterEffect /
 *  PlusLighterHdrEffect / PullingEffect / ChineseJapaneseEmphasisGlow / WordShineEffect /
 *  AndroidNativeLyricsAnimation`。
 *
 * 关掉 [advanced] 时全部退化到原有表现（零视觉差异）。
 */
data class LyricEffects(
    val advanced: Boolean = false,
    val preferSyllable: Boolean = true,
    val blur: Boolean = true,
    val blurScale: Float = 1f,
    val lighter: Boolean = true,
    val hdr: Boolean = false,
    val pull: Boolean = true,
    val glow: Boolean = true,
    val shine: Boolean = true,
    val nativeScroll: Boolean = true,
) {
    /** 非当前行的模糊半径：距离越远越糊，再乘用户给的缩放。 */
    fun blurRadiusFor(distance: Int): Dp {
        if (!advanced || !blur) return 0.dp
        if (Build.VERSION.SDK_INT < 31) return 0.dp
        val base = when (kotlin.math.abs(distance)) {
            0 -> 0f
            1 -> 0.8f
            2 -> 1.6f
            else -> 2.6f
        }
        return (base * blurScale.coerceIn(0.2f, 3f)).dp
    }

    /** 加亮层：当前行叠一层同色半透明模糊副本，视觉上就是「提亮」。 */
    val lighterAlpha: Float
        get() = if (advanced && lighter) 0.42f else 0f

    /** HDR：再加一层更实的叠层，相当于把亮度往上顶一档。 */
    val hdrAlpha: Float
        get() = if (advanced && hdr) 0.55f else 0f

    /** 中日文发光：只对含中日文的行生效（Lyricify 的 ChineseJapaneseEmphasisGlow）。 */
    fun glowAlpha(text: String): Float {
        if (!advanced || !glow) return 0f
        val hasCjk = text.any { it.code in 0x3040..0x30FF || it.code in 0x4E00..0x9FFF || it.code in 0xAC00..0xD7AF }
        return if (hasCjk) 0.30f else 0f
    }

    val shineEnabled: Boolean get() = advanced && shine
}

/** 中日文发光 / 加亮用的模糊副本半径。 */
internal val GlowBlurRadius: Dp = 6.dp

/** 包一层，避免在不支持的设备上直接调用 blur。 */
@Suppress("unused")
internal fun Modifier.maybeBlur(radius: Dp): Modifier =
    if (Build.VERSION.SDK_INT >= 31 && radius > 0.dp) this.blur(radius) else this

/** 简单的空占位，保持 Box 导入被用到（用于叠层）。 */
@Suppress("unused")
private val effectLayerHost: @androidx.compose.runtime.Composable () -> Unit = { Box(Modifier) }

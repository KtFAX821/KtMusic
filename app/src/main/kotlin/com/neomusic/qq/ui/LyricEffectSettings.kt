package com.neomusic.qq.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 「高级歌词效果」设置分组，逐项对应 Lyricify Mobile 的同名设置。
 *
 * 开关名与源码标识的对应：
 * 高级歌词效果 = AdvancedLyricsEffect，逐字歌词优先 = SyllableLyrics(prefer)，
 * 模糊效果 = BlurEffect，模糊半径缩放 = BlurRadiusScale，加亮效果 = PlusLighterEffect，
 * HDR 加亮 = PlusLighterHdrEffect，拉伸效果 = PullingEffect，
 * 中日文单词发光 = ChineseJapaneseEmphasisGlow，逐词闪光 = WordShineEffect，
 * 原生滚动动画 = AndroidNativeLyricsAnimation。
 */
@Composable
fun LyricEffectSettingsSection(viewModel: AppViewModel) {
    Text(
        "高级歌词效果",
        modifier = Modifier.padding(start = ScreenPadding, end = ScreenPadding, top = 10.dp, bottom = 4.dp),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ToggleRow("高级歌词效果", viewModel.advLyrics) { viewModel.updateAdvLyrics(it) }
    ToggleRow("逐字歌词优先", viewModel.lyricPreferSyllable) { viewModel.updateLyricPreferSyllable(it) }
    ToggleRow("模糊效果", viewModel.lyricBlur) { viewModel.updateLyricBlur(it) }
    // 模糊半径缩放：点一下在 0.5 / 1.0 / 1.5 / 2.0 之间循环，和 Lyricify 的倍率语义一致。
    val scale = viewModel.lyricBlurScale
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                val next = when {
                    scale < 0.75f -> 1.0f
                    scale < 1.25f -> 1.5f
                    scale < 1.75f -> 2.0f
                    else -> 0.5f
                }
                viewModel.updateLyricBlurScale(next)
            }
            .padding(horizontal = ScreenPadding, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("模糊半径缩放", fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(
            "${scale}x",
            fontSize = 12.sp,
            color = if (viewModel.advLyrics) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    ToggleRow("加亮效果", viewModel.lyricLighter) { viewModel.updateLyricLighter(it) }
    ToggleRow("HDR 加亮", viewModel.lyricHdr) { viewModel.updateLyricHdr(it) }
    ToggleRow("拉伸效果", viewModel.lyricPull) { viewModel.updateLyricPull(it) }
    ToggleRow("中日文单词发光", viewModel.lyricGlow) { viewModel.updateLyricGlow(it) }
    ToggleRow("逐词闪光", viewModel.lyricShine) { viewModel.updateLyricShine(it) }
    ToggleRow("原生滚动动画", viewModel.lyricNativeScroll) { viewModel.updateLyricNativeScroll(it) }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle(!checked) }
            .padding(horizontal = ScreenPadding, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(
            if (checked) "已开启" else "已关闭",
            fontSize = 12.sp,
            color = if (checked) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

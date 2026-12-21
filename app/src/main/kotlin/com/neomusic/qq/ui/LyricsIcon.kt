package com.neomusic.qq.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 歌词图标：气泡里两个引号，左下角带一个小尾巴。
 *
 * Material 官方图标库只有裸引号（`FormatQuote`），没有「气泡包引号」这种造型，
 * 所以这里按 iOS 版 NeoMusic 底部那枚手写路径。描边/填充都用黑色，
 * 实际颜色由 `Icon(tint = ...)` 统一染色，所以不需要为深浅色各画一份。
 */
val LyricsBubbleIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "LyricsBubble",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        // 气泡轮廓：圆角矩形，左下角伸出一个尖角当尾巴（只描边）。
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.7f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(7.0f, 4.3f)
            lineTo(17.0f, 4.3f)
            quadTo(20.4f, 4.3f, 20.4f, 7.7f)
            lineTo(20.4f, 13.1f)
            quadTo(20.4f, 16.5f, 17.0f, 16.5f)
            lineTo(11.6f, 16.5f)
            lineTo(8.1f, 20.0f)
            lineTo(8.1f, 16.5f)
            lineTo(7.0f, 16.5f)
            quadTo(3.6f, 16.5f, 3.6f, 13.1f)
            lineTo(3.6f, 7.7f)
            quadTo(3.6f, 4.3f, 7.0f, 4.3f)
            close()
        }

        // 左边那个引号：一个上宽下窄、尾巴往左下勾的实心块。
        path(fill = SolidColor(Color.Black)) {
            moveTo(8.4f, 8.9f)
            lineTo(10.7f, 8.9f)
            lineTo(10.7f, 11.1f)
            curveTo(10.7f, 12.4f, 9.9f, 13.2f, 8.6f, 13.7f)
            lineTo(8.1f, 12.9f)
            curveTo(8.9f, 12.6f, 9.4f, 12.1f, 9.5f, 11.5f)
            lineTo(8.4f, 11.5f)
            close()
        }

        // 右引号：同一形状右移 4.9。
        group(translationX = 4.9f) {
            path(fill = SolidColor(Color.Black)) {
                moveTo(8.4f, 8.9f)
                lineTo(10.7f, 8.9f)
                lineTo(10.7f, 11.1f)
                curveTo(10.7f, 12.4f, 9.9f, 13.2f, 8.6f, 13.7f)
                lineTo(8.1f, 12.9f)
                curveTo(8.9f, 12.6f, 9.4f, 12.1f, 9.5f, 11.5f)
                lineTo(8.4f, 11.5f)
                close()
            }
        }
    }.build()
}

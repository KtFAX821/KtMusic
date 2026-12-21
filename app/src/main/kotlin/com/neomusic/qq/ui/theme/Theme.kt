package com.neomusic.qq.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** QQ 音乐品牌绿。仅在系统不支持动态取色时作为主色使用。 */
private val BrandGreen = Color(0xFF31C27C)

private val LightColors = lightColorScheme(
    primary = BrandGreen,
    onPrimary = Color.White,
    secondary = Color(0xFF1F8A54),
    background = Color(0xFFF7F7F7),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF0F0F0),
)

private val DarkColors = darkColorScheme(
    primary = BrandGreen,
    onPrimary = Color(0xFF07210F),
    secondary = Color(0xFF7BD9A8),
    background = Color(0xFF0E0E0E),
    surface = Color(0xFF181818),
    surfaceVariant = Color(0xFF232323),
)

@Composable
fun NeoMusicTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    // 根节点没有 Surface，`Text` 不写 color 时会退回 LocalContentColor 的默认值（黑色），
    // 于是深色模式下大标题、分区标题全是黑底黑字。这里统一提供 onBackground。
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.material3.LocalContentColor provides colors.onBackground,
    ) {
        MaterialTheme(colorScheme = colors, typography = Typography(), content = content)
    }
}

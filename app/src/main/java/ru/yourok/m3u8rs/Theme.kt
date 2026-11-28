package ru.yourok.m3u8rs

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * miuix 默认深色主题里 surface = 纯黑（顶栏 / 导航栏用它），background 却是 0xFF242424，
 * 于是界面四周会出现一圈纯黑边。这里统一把「底色 / 容器」调成同一族灰阶：
 *   background 22 / 19  >  surfaceContainer 1E1E22  >  surfaceContainerHigh 26262B
 * 顶栏和导航栏用 background 同色，视觉上不再有黑框。
 */
@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) {
        darkColorScheme(
            background = Color(0xFF161618),
            surface = Color(0xFF161618),
            surfaceVariant = Color(0xFF1B1B1E),
            surfaceContainer = Color(0xFF1E1E22),
            surfaceContainerHigh = Color(0xFF26262B),
            surfaceContainerHighest = Color(0xFF2E2E33),
            dividerLine = Color(0xFF2C2C31),
        )
    } else {
        lightColorScheme(
            background = Color(0xFFF2F3F5),
            surface = Color(0xFFF2F3F5),
            surfaceVariant = Color(0xFFF7F8FA),
            surfaceContainer = Color(0xFFFFFFFF),
            surfaceContainerHigh = Color(0xFFE9EAEE),
            surfaceContainerHighest = Color(0xFFDFE1E6),
            dividerLine = Color(0xFFE2E3E8),
        )
    }
    MiuixTheme(colors = colors, content = content)
}

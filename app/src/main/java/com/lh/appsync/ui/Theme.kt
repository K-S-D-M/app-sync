package com.lh.appsync.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

enum class ThemeMode { SYSTEM, LIGHT, DARK }

// 固定色板（不再跟随壁纸动态取色）：浅色模式使用柔和灰白而非纯白，深色模式降低表面亮度，避免在早晚环境中过于刺眼
private val LightColors = lightColorScheme(
    primary = Color(0xFF2E62D9),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE5FF),
    onPrimaryContainer = Color(0xFF0B2B6B),
    secondary = Color(0xFF565E71),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6EAF4),
    onSecondaryContainer = Color(0xFF131A2A),
    tertiary = Color(0xFF6B5778),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF3E0FF),
    onTertiaryContainer = Color(0xFF281432),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF4F5FA),
    onBackground = Color(0xFF1A1C20),
    surface = Color(0xFFF8F9FC),
    onSurface = Color(0xFF1A1C20),
    surfaceVariant = Color(0xFFE3E7F0),
    onSurfaceVariant = Color(0xFF44474F),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C7D0),
    inverseSurface = Color(0xFF2F3033),
    inverseOnSurface = Color(0xFFF1F0F4),
    inversePrimary = Color(0xFFAFC6FF),
    surfaceDim = Color(0xFFD8D9DF),
    surfaceBright = Color(0xFFF8F9FC),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F2F8),
    surfaceContainer = Color(0xFFEBECF2),
    surfaceContainerHigh = Color(0xFFE5E6EC),
    surfaceContainerHighest = Color(0xFFDFE0E6)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFAFC6FF),
    onPrimary = Color(0xFF0A2554),
    primaryContainer = Color(0xFF1E3A78),
    onPrimaryContainer = Color(0xFFDCE5FF),
    secondary = Color(0xFFBEC6DC),
    onSecondary = Color(0xFF283040),
    secondaryContainer = Color(0xFF2A3040),
    onSecondaryContainer = Color(0xFFDAE2F9),
    tertiary = Color(0xFFD6BEE4),
    onTertiary = Color(0xFF3B2948),
    tertiaryContainer = Color(0xFF3A2A45),
    onTertiaryContainer = Color(0xFFF3DAFF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0D0F13),
    onBackground = Color(0xFFD5D8E0),
    surface = Color(0xFF12141A),
    onSurface = Color(0xFFD5D8E0),
    surfaceVariant = Color(0xFF272A33),
    onSurfaceVariant = Color(0xFFAEB2BF),
    outline = Color(0xFF8A8D99),
    outlineVariant = Color(0xFF3C3F49),
    inverseSurface = Color(0xFFE2E3E8),
    inverseOnSurface = Color(0xFF2B2C31),
    inversePrimary = Color(0xFF2E62D9),
    surfaceDim = Color(0xFF0D0F13),
    surfaceBright = Color(0xFF34363D),
    surfaceContainerLowest = Color(0xFF08090D),
    surfaceContainerLow = Color(0xFF14161B),
    surfaceContainer = Color(0xFF191B21),
    surfaceContainerHigh = Color(0xFF21232A),
    surfaceContainerHighest = Color(0xFF2A2C34)
)

@Suppress("DEPRECATION")
@Composable
private fun SystemBars(dark: Boolean) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
            window.statusBarColor = Color.Transparent.toArgb()
            window.navigationBarColor = Color.Transparent.toArgb()
        }
    }
}

@Composable
fun AppSyncTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    SystemBars(dark)
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
}

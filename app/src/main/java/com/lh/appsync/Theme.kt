package com.lh.appsync

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

enum class ThemeMode { SYSTEM, LIGHT, DARK }

private val LightColors = lightColorScheme(
    primary = Color(0xFF2E6BE6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE5FF),
    onPrimaryContainer = Color(0xFF0B2B6B),
    secondaryContainer = Color(0xFFE4E9F5),
    background = Color(0xFFF7F8FC),
    surface = Color(0xFFFBFCFE),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFAFC6FF),
    onPrimary = Color(0xFF0A2554),
    primaryContainer = Color(0xFF1E3A78),
    onPrimaryContainer = Color(0xFFDCE5FF),
    background = Color(0xFF111318),
    surface = Color(0xFF17191F),
    surfaceContainer = Color(0xFF1D2027),
)

@Composable
fun AppSyncTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        else -> if (dark) DarkColors else LightColors
    }
    androidx.compose.material3.MaterialTheme(colorScheme = scheme, content = content)
}

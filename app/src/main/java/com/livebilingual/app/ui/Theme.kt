package com.livebilingual.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.livebilingual.app.model.ThemeMode

private val LightColors = lightColorScheme(
    primary = Color(0xFF285F42),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD8F3B6),
    onPrimaryContainer = Color(0xFF152822),
    secondary = Color(0xFF38564B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE5EADF),
    onSecondaryContainer = Color(0xFF152822),
    background = Color(0xFFF6F7EF),
    onBackground = Color(0xFF152822),
    surface = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFE7EDE2),
    onSurface = Color(0xFF152822),
    surfaceVariant = Color(0xFFE7EDE2),
    onSurfaceVariant = Color(0xFF526158),
    outline = Color(0xFFAAB9AF),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFC0F881),
    onPrimary = Color(0xFF152822),
    primaryContainer = Color(0xFF274C36),
    onPrimaryContainer = Color(0xFFD8F3B6),
    secondary = Color(0xFFAAB9AF),
    onSecondary = Color(0xFF152822),
    secondaryContainer = Color(0xFF26372F),
    onSecondaryContainer = Color(0xFFF4F4F5),
    background = Color(0xFF101813),
    onBackground = Color(0xFFF4F4F5),
    surface = Color(0xFF18231E),
    surfaceContainer = Color(0xFF24312A),
    onSurface = Color(0xFFF4F4F5),
    surfaceVariant = Color(0xFF24312A),
    onSurfaceVariant = Color(0xFFB2C1B7),
    outline = Color(0xFF3F3F46),
    error = Color(0xFFEF4444),
    onError = Color(0xFFFFFFFF)
)

@Composable
fun LiveBilingualTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colorScheme = if (darkTheme) DarkColors else LightColors

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

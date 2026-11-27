package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = TelemetryCyan,
    onPrimary = Color(0xFF001E2F),
    primaryContainer = Color(0xFF07314A),
    onPrimaryContainer = Color(0xFFBDE9FF),
    secondary = OperatorYettelGreenLight,
    onSecondary = Color(0xFF00210B),
    secondaryContainer = Color(0xFF0F381E),
    onSecondaryContainer = Color(0xFFBBF7D0),
    tertiary = OperatorVivacomOrangeLight,
    background = BgDarkBackground,
    onBackground = BgDarkOnSurface,
    surface = BgDarkSurface,
    onSurface = BgDarkOnSurface,
    surfaceVariant = BgDarkSurfaceVariant,
    onSurfaceVariant = BgDarkOnSurfaceSecondary,
    outline = BgDarkBorder,
    outlineVariant = Color(0xFF1E293B)
)

private val LightColorScheme = lightColorScheme(
    primary = TelemetryCyanDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF0369A1),
    secondary = OperatorYettelGreen,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCFCE7),
    onSecondaryContainer = Color(0xFF15803D),
    tertiary = OperatorVivacomOrange,
    background = BgLightBackground,
    onBackground = BgLightOnSurface,
    surface = BgLightSurface,
    onSurface = BgLightOnSurface,
    surfaceVariant = BgLightSurfaceVariant,
    onSurfaceVariant = BgLightOnSurfaceSecondary,
    outline = BgLightBorder,
    outlineVariant = Color(0xFFE2E8F0)
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

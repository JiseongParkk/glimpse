package com.example.glimpse.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

// Fixed dark scheme. Dynamic color is intentionally off so the brand look is
// identical on every device and wallpaper.
private val GlimpseColors = darkColorScheme(
    primary = Violet,
    // Dark text on the violet accent: 5.2:1 contrast (light text was only 3.2:1).
    onPrimary = Ink0,
    primaryContainer = VioletContainer,
    onPrimaryContainer = VioletLight,
    secondary = TextMuted,
    onSecondary = Ink0,
    secondaryContainer = Ink3,
    onSecondaryContainer = TextPrimary,
    tertiary = VioletLight,
    onTertiary = Ink0,
    background = Ink1,
    onBackground = TextPrimary,
    surface = Ink2,
    onSurface = TextPrimary,
    surfaceVariant = Ink3,
    onSurfaceVariant = TextMuted,
    outline = Outline,
    outlineVariant = Ink3,
    error = Danger,
    onError = Ink0,
)

@Composable
fun GlimpseTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = GlimpseColors,
        typography = Typography,
        content = content
    )
}

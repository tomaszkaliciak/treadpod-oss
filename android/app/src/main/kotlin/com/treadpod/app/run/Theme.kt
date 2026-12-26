package com.treadpod.app.run

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle

/**
 * High-contrast OLED-first sports instrument palette.
 * Neutral charcoal surfaces + single volt-lime accent + crisp hairline dividers.
 */
private val DarkColors = darkColorScheme(
    primary = Color(0xFFC8FF00),
    onPrimary = Color(0xFF0A0D00),
    primaryContainer = Color(0xFF222B00),
    onPrimaryContainer = Color(0xFFDFFF66),
    secondary = Color(0xFFE4E4E7),
    onSecondary = Color(0xFF09090B),
    secondaryContainer = Color(0xFF27272A),
    onSecondaryContainer = Color(0xFFFAFAFA),
    tertiary = Color(0xFFFF9F1C),
    onTertiary = Color(0xFF1A0F00),
    background = Color(0xFF000000),
    surface = Color(0xFF101012),
    surfaceVariant = Color(0xFF1C1C20),
    onBackground = Color(0xFFFAFAFA),
    onSurface = Color(0xFFFAFAFA),
    onSurfaceVariant = Color(0xFF8E8E93),
    outline = Color(0xFF26262B),
    error = Color(0xFFFF453A)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF111113),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE4E4E7),
    onPrimaryContainer = Color(0xFF09090B),
    secondary = Color(0xFF27272A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF4F4F5),
    onSecondaryContainer = Color(0xFF18181B),
    tertiary = Color(0xFFD97706),
    onTertiary = Color.White,
    background = Color(0xFFF4F4F5),
    surface = Color.White,
    surfaceVariant = Color(0xFFE4E4E7),
    onBackground = Color(0xFF09090B),
    onSurface = Color(0xFF09090B),
    onSurfaceVariant = Color(0xFF52525B),
    outline = Color(0xFFD4D4D8),
    error = Color(0xFFDC2626)
)

object TreadPodColors {
    val StatusConnected = Color(0xFF32D74B)
    val StatusAdvertising = Color(0xFF64D2FF)
    val StatusWarning = Color(0xFFFF9F0A)
    val StatusError = Color(0xFFFF453A)
    val HeartRate = Color(0xFFFF375F)

    /** Single source of truth for HR zone hues (Z1..Z5) across Compose UI and overlays. */
    val HrZoneColors: List<Color> = listOf(
        Color(0xFF64D2FF),
        Color(0xFF32D74B),
        Color(0xFFC8FF00),
        Color(0xFFFF9F0A),
        Color(0xFFFF375F)
    )

    fun hrZoneColor(index: Int): Color =
        HrZoneColors[index.coerceIn(0, HrZoneColors.lastIndex)]
}

/** Ensures live numeric readouts don't jitter horizontally when digits change. */
val TextStyle.tabular: TextStyle
    get() = copy(fontFeatureSettings = "tnum")

@Composable
fun TreadPodTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}

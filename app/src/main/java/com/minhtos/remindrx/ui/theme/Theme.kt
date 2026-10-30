package com.minhtos.remindrx.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Design tokens. Views use these, never raw hex or dp literals (mirrors the iOS app's Theme rule). */
object Tokens {
    /** Primary brand colour, shared with remindrx-ios. */
    val Primary = Color(0xFF0066CC)
    val OnPrimary = Color(0xFFFFFFFF)
    val Background = Color(0xFFFFFFFF)
    val OnBackground = Color(0xFF1A1A1A)

    /** Minimum touch target (Material accessibility guidance). */
    val MinTouchTarget = 48.dp
    val ScreenPadding = 24.dp
    val Gap = 8.dp
    val GapLarge = 16.dp
    val StateIconSize = 24.dp
    val PanoramaPreviewHeight = 96.dp
    val PanoramaViewerHeight = 200.dp
    val PlainBorder = 1.dp
    val SelectedBorder = 3.dp
}

private val LightColors = lightColorScheme(
    primary = Tokens.Primary,
    onPrimary = Tokens.OnPrimary,
    background = Tokens.Background,
    onBackground = Tokens.OnBackground,
    surface = Tokens.Background,
    onSurface = Tokens.OnBackground,
)

@Composable
fun RemindRxTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = LightColors, content = content)
}

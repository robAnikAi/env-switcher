package dev.veux.envswitcher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF0B1B33),
    primaryContainer = Color(0xFF1F3A5F),
    onPrimaryContainer = Color(0xFFD7E3FF),
    secondary = Color(0xFF9FD0A8),
    tertiary = Color(0xFFE0B778),
    background = Color(0xFF0D0F12),
    onBackground = Color(0xFFE3E5E8),
    surface = Color(0xFF15181C),
    onSurface = Color(0xFFE3E5E8),
    surfaceVariant = Color(0xFF23272D),
    onSurfaceVariant = Color(0xFFB8BEC7),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3A0A08),
)

@Composable
fun EnvSwitcherTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkScheme, content = content)
}

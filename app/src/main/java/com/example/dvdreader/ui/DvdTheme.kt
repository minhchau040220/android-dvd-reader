package com.example.dvdreader.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DvdDarkColorScheme = darkColorScheme(
    primary = Color(0xFF56B8FF),
    onPrimary = Color(0xFF00263F),
    primaryContainer = Color(0xFF0D4468),
    onPrimaryContainer = Color(0xFFCDE9FF),
    secondary = Color(0xFF8CD3E5),
    onSecondary = Color(0xFF003542),
    secondaryContainer = Color(0xFF1E4C5A),
    onSecondaryContainer = Color(0xFFCCF2FC),
    tertiary = Color(0xFFFFB86C),
    background = Color(0xFF0E1319),
    onBackground = Color(0xFFE3EAF2),
    surface = Color(0xFF141B23),
    onSurface = Color(0xFFE3EAF2),
    surfaceVariant = Color(0xFF1E2834),
    onSurfaceVariant = Color(0xFF9FB0C3),
    outline = Color(0xFF334252),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF420000)
)

@Composable
fun DvdReaderTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DvdDarkColorScheme,
        content = content
    )
}

package com.velvet.app.app.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val VelvetPink = Color(0xFFFF5C8A)
val VelvetPlum = Color(0xFF8E2DE2)
val Night = Color(0xFF0F0B14)
val Surface1 = Color(0xFF1A1421)
val Surface2 = Color(0xFF241B2E)

private val scheme = darkColorScheme(
    primary = VelvetPink,
    onPrimary = Color.White,
    secondary = VelvetPlum,
    onSecondary = Color.White,
    background = Night,
    onBackground = Color(0xFFF2E9F5),
    surface = Surface1,
    onSurface = Color(0xFFF2E9F5),
    surfaceVariant = Surface2,
    onSurfaceVariant = Color(0xFFCBB9D6),
    surfaceContainer = Surface1,
    surfaceContainerHigh = Surface2,
    surfaceContainerHighest = Color(0xFF2E2339),
    outline = Color(0xFF4A3B57),
    error = Color(0xFFFF6B6B),
)

@Composable
fun VelvetTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = Typography(), content = content)
}

fun accentColor(argb: Long) = Color(argb)

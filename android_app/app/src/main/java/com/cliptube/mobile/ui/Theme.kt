package com.cliptube.mobile.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object CtColors {
    val Bg = Color(0xFF0F1115)
    val Card = Color(0xFF171A21)
    val CardAlt = Color(0xFF1E222B)
    val Border = Color(0xFF282D39)
    val Text = Color(0xFFF3F4F6)
    val Muted = Color(0xFF9CA3AF)
    val BrandRed = Color(0xFFFF4655)
    val BrandCoral = Color(0xFFFF6B4A)
    val Green = Color(0xFF22C55E)
    val Amber = Color(0xFFF59E0B)
    val Cyan = Color(0xFF38BDF8)
    val Error = Color(0xFFEF4444)
}

private val DarkScheme = darkColorScheme(
    primary = CtColors.BrandRed,
    onPrimary = Color.White,
    secondary = CtColors.BrandCoral,
    onSecondary = Color.White,
    background = CtColors.Bg,
    onBackground = CtColors.Text,
    surface = CtColors.Card,
    onSurface = CtColors.Text,
    surfaceVariant = CtColors.CardAlt,
    onSurfaceVariant = CtColors.Muted,
    outline = CtColors.Border,
    error = CtColors.Error
)

@Composable
fun ClipTubeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        content = content
    )
}

package com.dovgro.dovscratchpad.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Accent = Color(0xFF2B5278)

@Composable
fun DovScratchpadTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFF5288C1), onPrimary = Color.White,
        background = Color(0xFF0E1621), onBackground = Color(0xFFE8ECF0),
        surface = Color(0xFF182533), onSurface = Color(0xFFE8ECF0),
        surfaceVariant = Color(0xFF243447), onSurfaceVariant = Color(0xFF8A99A8),
    ) else lightColorScheme(
        primary = Accent, onPrimary = Color.White,
        background = Color(0xFFF3F4F6), onBackground = Color(0xFF1B1F23),
        surface = Color.White, onSurface = Color(0xFF1B1F23),
        surfaceVariant = Color(0xFFE6E9ED), onSurfaceVariant = Color(0xFF6B7280),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

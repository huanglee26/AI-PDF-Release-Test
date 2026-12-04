package com.makitian.aipdf

import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle

/** AI-PDF colors: obsidian-slate dark with a single seafoam-mint accent; plus Light and Gray. */
object AppTheme {
    val Mint = Color(0xFF4FD1C5)

    val Dark = darkColorScheme(
        primary = Mint, onPrimary = Color(0xFF0F1115),
        primaryContainer = Color(0xFF173A37), onPrimaryContainer = Color(0xFFCFF5F0),
        secondary = Color(0xFF94A3B8), onSecondary = Color(0xFF0F1115),
        secondaryContainer = Color(0xFF232830), onSecondaryContainer = Color(0xFFF1F5F9),
        tertiaryContainer = Color(0xFF3A3320), onTertiaryContainer = Color(0xFFFFF1C2),
        background = Color(0xFF0F1115), onBackground = Color(0xFFF1F5F9),
        surface = Color(0xFF0F1115), onSurface = Color(0xFFF1F5F9),
        surfaceVariant = Color(0xFF181B20), onSurfaceVariant = Color(0xFF94A3B8),
        surfaceContainerLowest = Color(0xFF0B0D10), surfaceContainerLow = Color(0xFF14171B),
        surfaceContainer = Color(0xFF181B20), surfaceContainerHigh = Color(0xFF1E2228), surfaceContainerHighest = Color(0xFF252A31),
        outline = Color(0x29FFFFFF), outlineVariant = Color(0x14FFFFFF),
        error = Color(0xFFF87171),
    )

    val Gray = darkColorScheme(
        primary = Color(0xFF9FD3CC), onPrimary = Color(0xFF1F2A28), primaryContainer = Color(0xFF3E5552), onPrimaryContainer = Color(0xFFE0F2EF),
        secondaryContainer = Color(0xFF44474B), onSecondaryContainer = Color(0xFFE3E3E3),
        background = Color(0xFF2B2D30), onBackground = Color(0xFFE3E3E3), surface = Color(0xFF2B2D30), onSurface = Color(0xFFE3E3E3),
        surfaceVariant = Color(0xFF3A3D41), onSurfaceVariant = Color(0xFFC4C7C5), tertiaryContainer = Color(0xFF5A4A2A),
        surfaceContainerLowest = Color(0xFF26282B), surfaceContainerLow = Color(0xFF2F3134), surfaceContainer = Color(0xFF33363A),
        surfaceContainerHigh = Color(0xFF3A3D41), surfaceContainerHighest = Color(0xFF44474B),
        outline = Color(0x33FFFFFF), outlineVariant = Color(0x1AFFFFFF),
    )

    val Light = lightColorScheme(
        primary = Color(0xFF0F766E), onPrimary = Color.White, primaryContainer = Color(0xFFD5F3EF), onPrimaryContainer = Color(0xFF053B37),
        secondaryContainer = Color(0xFFE7ECF1), onSecondaryContainer = Color(0xFF1E293B),
        background = Color(0xFFF8FAFC), surface = Color(0xFFF8FAFC), onSurface = Color(0xFF0F172A), onSurfaceVariant = Color(0xFF64748B),
        surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFF1F5F9), surfaceContainerLow = Color(0xFFFFFFFF),
        outline = Color(0x290F172A), outlineVariant = Color(0x140F172A),
    )

    /** Tabular numerals everywhere, so page numbers and counters don't jump around. */
    val Type: Typography = Typography().let { t ->
        fun TextStyle.tnum() = copy(fontFeatureSettings = "tnum")
        t.copy(
            displayLarge = t.displayLarge.tnum(), displayMedium = t.displayMedium.tnum(), displaySmall = t.displaySmall.tnum(),
            headlineLarge = t.headlineLarge.tnum(), headlineMedium = t.headlineMedium.tnum(), headlineSmall = t.headlineSmall.tnum(),
            titleLarge = t.titleLarge.tnum(), titleMedium = t.titleMedium.tnum(), titleSmall = t.titleSmall.tnum(),
            bodyLarge = t.bodyLarge.tnum(), bodyMedium = t.bodyMedium.tnum(), bodySmall = t.bodySmall.tnum(),
            labelLarge = t.labelLarge.tnum(), labelMedium = t.labelMedium.tnum(), labelSmall = t.labelSmall.tnum(),
        )
    }
}

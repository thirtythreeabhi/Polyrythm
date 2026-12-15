package com.polyrythm.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.polyrythm.engine.ColorMode

@Immutable
data class PolyPalette(
    val isDark: Boolean,
    val paperBg: Color,
    val paperSurface: Color,
    val ink: Color,
    val inkMuted: Color,
    val gridTick: Color,
    val ringAccents: List<Color>
)

val LightPolyPalette = PolyPalette(
    isDark = false,
    paperBg = Color(0xFFF4F1EA),
    paperSurface = Color(0xFFECE8DF),
    ink = Color(0xFF1A1A1A),
    inkMuted = Color(0xFF6B6860),
    gridTick = Color(0x141A1A1A),
    ringAccents = listOf(
        Color(0xFFD9534F), // Terracotta
        Color(0xFF2B59C3), // Cobalt
        Color(0xFFD4A017), // Ochre
        Color(0xFF2E6F40), // Forest
        Color(0xFF7D4E7D), // Plum
        Color(0xFF4A6B82)  // Slate
    )
)

val DarkPolyPalette = PolyPalette(
    isDark = true,
    paperBg = Color(0xFF121417),
    paperSurface = Color(0xFF1B1E23),
    ink = Color(0xFFEDE9DF),
    inkMuted = Color(0xFF9A968C),
    gridTick = Color(0x14EDE9DF),
    ringAccents = listOf(
        Color(0xFFF07167), // Luminous Terracotta
        Color(0xFF5C8DFF), // Luminous Cobalt
        Color(0xFFF2C14E), // Luminous Ochre
        Color(0xFF52B788), // Luminous Forest
        Color(0xFFB583B5), // Luminous Plum
        Color(0xFF7EB0D5)  // Luminous Slate
    )
)

val LocalPolyPalette = staticCompositionLocalOf { LightPolyPalette }

object PolyColors {
    val palette: PolyPalette
        @Composable get() = LocalPolyPalette.current
}

private fun buildColorScheme(p: PolyPalette) = if (p.isDark) {
    darkColorScheme(
        primary = p.ink,
        onPrimary = p.paperBg,
        secondary = p.ringAccents[1],
        onSecondary = p.paperBg,
        background = p.paperBg,
        onBackground = p.ink,
        surface = p.paperSurface,
        onSurface = p.ink,
        surfaceVariant = Color(0xFF252930),
        onSurfaceVariant = p.inkMuted
    )
} else {
    lightColorScheme(
        primary = p.ink,
        onPrimary = p.paperBg,
        secondary = p.ringAccents[1],
        onSecondary = p.paperBg,
        background = p.paperBg,
        onBackground = p.ink,
        surface = p.paperSurface,
        onSurface = p.ink,
        surfaceVariant = Color(0xFFE3DEC9),
        onSurfaceVariant = p.inkMuted
    )
}

val PolyTypography = Typography(
    titleMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 15.sp,
        fontFeatureSettings = "tnum"
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun PolyrythmTheme(
    colorMode: ColorMode = ColorMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val isDark = when (colorMode) {
        ColorMode.SYSTEM -> isSystemInDarkTheme()
        ColorMode.LIGHT -> false
        ColorMode.DARK -> true
    }
    val palette = if (isDark) DarkPolyPalette else LightPolyPalette

    CompositionLocalProvider(
        LocalPolyPalette provides palette,
        LocalContentColor provides palette.ink
    ) {
        MaterialTheme(
            colorScheme = buildColorScheme(palette),
            typography = PolyTypography,
            content = content
        )
    }
}

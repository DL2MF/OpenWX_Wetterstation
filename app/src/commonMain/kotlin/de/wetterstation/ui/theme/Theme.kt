package de.wetterstation.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Colour tokens of PhoenixSDR / the OpenWX app family (navy rail, card tiles, teal accent),
 * with the weather colours of the dashboard (temperature, humidity, wind, rain, sun).
 */
@Immutable
data class WxColors(
    val bg: Color, val card: Color, val card2: Color, val line: Color, val line2: Color,
    val text: Color, val muted: Color, val faint: Color,
    val accent: Color, val accent2: Color, val accentBg: Color,
    val top: Color, val topText: Color, val topMuted: Color,
    val ok: Color, val warn: Color, val bad: Color, val off: Color,
    val grid: Color, val plotBg: Color, val trace: Color,
    val dark: Boolean,
    val heroTop: Color, val heroBottom: Color,
) {
    val brand = Color(0xFF29BDE3)
    val temp = Color(0xFFFF7A45)
    val cold = Color(0xFF4C8DF6)
    val humidity = Color(0xFF2BB3C9)
    val wind = Color(0xFF7C6CF2)
    val rain = Color(0xFF3D7EEA)
    val sun = Color(0xFFF5B700)
    val pressure = Color(0xFF26A69A)
}

val LightWx = WxColors(
    bg = Color(0xFFEEF2F6), card = Color.White, card2 = Color(0xFFF6F8FA), line = Color(0xFFE1E6EB), line2 = Color(0xFFEEF1F4),
    text = Color(0xFF223039), muted = Color(0xFF6B7A84), faint = Color(0xFF9AA6AE),
    accent = Color(0xFF00A0C6), accent2 = Color(0xFF007A99), accentBg = Color(0xFFE4F5FA),
    top = Color(0xFF12313F), topText = Color(0xFFE9F4F8), topMuted = Color(0xFF8FB2C1),
    ok = Color(0xFF28A745), warn = Color(0xFFF0A400), bad = Color(0xFFD9363E), off = Color(0xFFB9C2C8),
    grid = Color(0x1A000000), plotBg = Color(0xFFF8FAFC), trace = Color(0xFF00A0C6),
    dark = false,
    heroTop = Color(0xFF3AA6E0), heroBottom = Color(0xFF1F6FB8),
)

val DarkWx = WxColors(
    bg = Color(0xFF0D161C), card = Color(0xFF15222A), card2 = Color(0xFF1A2932), line = Color(0xFF263843), line2 = Color(0xFF1F303A),
    text = Color(0xFFDDE7EC), muted = Color(0xFF93A6B1), faint = Color(0xFF6A7F8B),
    accent = Color(0xFF29BDE3), accent2 = Color(0xFF6FD6F0), accentBg = Color(0xFF12394A),
    top = Color(0xFF0A1419), topText = Color(0xFFE9F4F8), topMuted = Color(0xFF7F9FAE),
    ok = Color(0xFF34C759), warn = Color(0xFFF0A400), bad = Color(0xFFE5484D), off = Color(0xFF3E4F59),
    grid = Color(0x22FFFFFF), plotBg = Color(0xFF111D24), trace = Color(0xFF6FD6F0),
    dark = true,
    heroTop = Color(0xFF173B57), heroBottom = Color(0xFF0E2233),
)

val LocalWx = staticCompositionLocalOf { DarkWx }

/** [theme]: light (day) | dark (night) | system. */
@Composable
fun WxTheme(theme: String, content: @Composable () -> Unit) {
    val dark = when (theme) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val c = if (dark) DarkWx else LightWx
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.accent, onPrimary = Color.White, secondary = c.accent2, tertiary = c.temp,
        background = c.bg, onBackground = c.text, surface = c.card, onSurface = c.text,
        surfaceVariant = c.card2, onSurfaceVariant = c.muted, outline = c.line, outlineVariant = c.line2, error = c.bad,
        surfaceContainer = c.card, surfaceContainerLow = c.card, surfaceContainerHigh = c.card2,
        surfaceContainerHighest = c.card2, surfaceContainerLowest = c.card,
    )
    CompositionLocalProvider(LocalWx provides c) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

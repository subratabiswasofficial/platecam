package com.platecam.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** One set for day and one for night; the phone's own theme picks. Orange marks only the main action. */
class Palette(
    val night: Boolean,
    val bg: Color, val field: Color, val line: Color, val hair: Color, val ink: Color, val mute: Color,
    val ok: Color, val bad: Color, val badBg: Color, val solid: Color, val onSolid: Color,
)

val Accent = Color(0xFFF26100)
val OnAccent = Color(0xFF1A0B00)

// The viewfinder is black in both themes.
val Finder = Color(0xFF101514)
val FinderMute = Color(0xFFC9D1CF)
val FinderLine = Color(0xFF3A4442)
val FinderWarn = Color(0xFFFFB4A9)
val LiveDot = Color(0xFF6FD89F)

private val Day = Palette(
    night = false,
    bg = Color(0xFFFFFFFF), field = Color(0xFFE9EDEC), line = Color(0xFF737D7A), hair = Color(0xFFD3D9D7),
    ink = Color(0xFF141A19), mute = Color(0xFF4C5654), ok = Color(0xFF0A6B3B), bad = Color(0xFFB3261E),
    badBg = Color(0xFFFBE6E3), solid = Color(0xFF141A19), onSolid = Color(0xFFFFFFFF),
)
private val Night = Palette(
    night = true,
    bg = Color(0xFF171B1A), field = Color(0xFF29302E), line = Color(0xFF8B9692), hair = Color(0xFF39423F),
    ink = Color(0xFFF1F4F3), mute = Color(0xFFB3BDBA), ok = Color(0xFF6FD89F), bad = Color(0xFFFFB4A9),
    badBg = Color(0xFF46201B), solid = Color(0xFFF1F4F3), onSolid = Color(0xFF141A19),
)

val LocalPalette = staticCompositionLocalOf { Day }
val pal: Palette @Composable get() = LocalPalette.current

val Sans: FontFamily = FontFamily.SansSerif
val Mono: FontFamily = FontFamily.Monospace

private fun style(size: Int, line: Float, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = Sans, fontSize = size.sp, lineHeight = (size * line).sp, fontWeight = weight)

val Tiny = style(13, 1.3f)
val Small = style(14, 1.4f)
val Body = style(16, 1.4f)
val Strong = style(16, 1.4f, FontWeight.Bold)
val Large = style(20, 1.3f, FontWeight.Bold)
val Title = style(28, 1.2f, FontWeight.Bold)
val Giant = style(72, 1.2f, FontWeight.Bold)

@Composable
fun PlateCamTheme(content: @Composable () -> Unit) {
    val p = if (isSystemInDarkTheme()) Night else Day
    val scheme = (if (p.night) darkColorScheme() else lightColorScheme()).copy(
        primary = p.ink, onPrimary = p.bg, background = p.bg, onBackground = p.ink,
        surface = p.bg, onSurface = p.ink, onSurfaceVariant = p.mute, outline = p.line, error = p.bad,
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalPalette provides p,
            LocalContentColor provides p.ink,
            LocalTextStyle provides Body,
            LocalTextSelectionColors provides TextSelectionColors(p.ink, p.ink.copy(alpha = 0.25f)),
            content = content,
        )
    }
}

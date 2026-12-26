package com.platecam.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Ink = Color(0xFF0B0C10)
val Surface1 = Color(0xFF14161B)
val Surface2 = Color(0xFF1D2027)
val Stroke = Color(0xFF2A2E37)
val Ember = Color(0xFFFF7A1A)
val EmberDeep = Color(0xFFFF4D1A)
val EmberSoft = Color(0xFFFFB37A)
val Mint = Color(0xFF34D399)
val Rose = Color(0xFFFF4D6D)
val Amber = Color(0xFFFBBF24)
val Sky = Color(0xFF60A5FA)
val TextHi = Color(0xFFF2F3F5)
val TextLo = Color(0xFF9AA0AB)
val TextDim = Color(0xFF5C626E)

val Mono = FontFamily.Monospace

private val scheme = darkColorScheme(
    primary = Ember,
    onPrimary = Color.Black,
    secondary = Mint,
    background = Ink,
    onBackground = TextHi,
    surface = Surface1,
    onSurface = TextHi,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextLo,
    outline = Stroke,
    error = Rose,
)

private val type = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.2.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp),
)

@Composable
fun PlateCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = type, content = content)
}

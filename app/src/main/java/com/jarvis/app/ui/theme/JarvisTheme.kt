package com.jarvis.app.ui.theme

import android.graphics.Typeface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The JARVIS palette: a dark glass cockpit with a single cold-cyan accent. */
object JarvisColors {
    val Void = Color(0xFF05070D)
    val Deep = Color(0xFF0A0F1A)
    val Panel = Color(0xFF0F1626)
    val PanelHigh = Color(0xFF16203A)
    val Cyan = Color(0xFF4FD8FF)
    val Ice = Color(0xFFD9F6FF)
    val Amber = Color(0xFFFFB347)
    val Mint = Color(0xFF5EF2C0)
    val Rose = Color(0xFFFF6B8A)
    val TextHigh = Color(0xFFEAF6FF)
    val TextMid = Color(0xFF9FB4C7)
    val TextLow = Color(0xFF62768A)
    /** Hairline used for glass borders. */
    val Stroke = Color(0x2E7FD8FF)
    val GlassFill = Color(0x1A8FD8FF)
}

/**
 * Typefaces come from the system so no font file is bundled or downloaded.
 * Swap a licensed font in here and every screen follows.
 */
object JarvisFonts {
    val Display: FontFamily = FontFamily(Typeface.create("sans-serif-light", Typeface.NORMAL))
    val Body: FontFamily = FontFamily(Typeface.create("sans-serif", Typeface.NORMAL))
    val Label: FontFamily = FontFamily(Typeface.create("sans-serif-medium", Typeface.NORMAL))
    val Condensed: FontFamily = FontFamily(Typeface.create("sans-serif-condensed", Typeface.NORMAL))
    val Mono: FontFamily = FontFamily.Monospace
}

private val JarvisTypography = Typography(
    headlineLarge = TextStyle(fontFamily = JarvisFonts.Display, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = 0.5.sp),
    headlineMedium = TextStyle(fontFamily = JarvisFonts.Display, fontSize = 28.sp, lineHeight = 34.sp),
    titleLarge = TextStyle(fontFamily = JarvisFonts.Label, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = JarvisFonts.Label, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = JarvisFonts.Label, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = JarvisFonts.Body, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = JarvisFonts.Body, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = JarvisFonts.Body, fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = JarvisFonts.Label, fontSize = 14.sp, letterSpacing = 0.4.sp),
    labelMedium = TextStyle(fontFamily = JarvisFonts.Condensed, fontSize = 12.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontFamily = JarvisFonts.Condensed, fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Medium)
)

private val JarvisShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp)
)

private val JarvisColorScheme = darkColorScheme(
    primary = JarvisColors.Cyan,
    onPrimary = JarvisColors.Void,
    secondary = JarvisColors.Mint,
    tertiary = JarvisColors.Amber,
    background = JarvisColors.Void,
    onBackground = JarvisColors.TextHigh,
    surface = JarvisColors.Deep,
    onSurface = JarvisColors.TextHigh,
    surfaceVariant = JarvisColors.Panel,
    onSurfaceVariant = JarvisColors.TextMid,
    outline = JarvisColors.Stroke,
    error = JarvisColors.Rose
)

/** JARVIS is always dark; the device theme is deliberately ignored. */
@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = JarvisColorScheme, typography = JarvisTypography, shapes = JarvisShapes, content = content)
}

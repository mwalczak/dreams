package com.mwalczak.dreams.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwalczak.dreams.R

// The palette as agreed. Sage and amber are too pale for letters on sand (about 3:1), so they fill shapes, and their
// darker relatives below are used for text and buttons. A test keeps every pair readable.
val Sand = Color(0xFFF5F1E9)
val Sage = Color(0xFF7D9280)
val Plum = Color(0xFF74617F)
val Amber = Color(0xFFB99558)
val Graphite = Color(0xFF293231)

val LightColors = lightColorScheme(
    primary = Color(0xFF4A5F50), onPrimary = Color(0xFFFCFAF5), primaryContainer = Color(0xFFDCE4DA), onPrimaryContainer = Color(0xFF26332A),
    secondary = Color(0xFF6A5775), onSecondary = Color(0xFFFCFAF5), secondaryContainer = Color(0xFFE7DEEA), onSecondaryContainer = Color(0xFF3D3046),
    tertiary = Color(0xFF775823), onTertiary = Color(0xFFFCFAF5), tertiaryContainer = Color(0xFFF0E3C8), onTertiaryContainer = Color(0xFF4A3510),
    error = Color(0xFF94412F), onError = Color(0xFFFCFAF5), errorContainer = Color(0xFFF5DCD4), onErrorContainer = Color(0xFF56200F),
    background = Sand, onBackground = Graphite, surface = Sand, onSurface = Graphite, surfaceVariant = Color(0xFFE9E3D7), onSurfaceVariant = Color(0xFF56605D),
    outline = Color(0xFF7C847C), outlineVariant = Color(0xFFD6D0C2), surfaceTint = Sand,
    surfaceContainerLowest = Color(0xFFFCFAF5), surfaceContainerLow = Color(0xFFFAF7F0), surfaceContainer = Color(0xFFEFEADF),
    surfaceContainerHigh = Color(0xFFFAF7F0), surfaceContainerHighest = Color(0xFFE9E3D7),
    inverseSurface = Graphite, inverseOnSurface = Sand, inversePrimary = Color(0xFFAFC2B2),
)

/** For the middle of the night: no pure white, and nothing that glares. */
val DarkColors = darkColorScheme(
    primary = Color(0xFFAFC2B2), onPrimary = Color(0xFF223027), primaryContainer = Color(0xFF3B4B40), onPrimaryContainer = Color(0xFFDCE6DC),
    secondary = Color(0xFFC6B4D0), onSecondary = Color(0xFF342A3B), secondaryContainer = Color(0xFF4D4055), onSecondaryContainer = Color(0xFFEBE0EF),
    tertiary = Color(0xFFD9BC86), onTertiary = Color(0xFF3B2B0D), tertiaryContainer = Color(0xFF52421F), onTertiaryContainer = Color(0xFFF2E2C1),
    error = Color(0xFFE6A898), onError = Color(0xFF4A1A0E), errorContainer = Color(0xFF6A3022), onErrorContainer = Color(0xFFF8DDD5),
    background = Color(0xFF1A201F), onBackground = Color(0xFFE6E0D4), surface = Color(0xFF1A201F), onSurface = Color(0xFFE6E0D4),
    surfaceVariant = Color(0xFF353F3D), onSurfaceVariant = Color(0xFFB3B8B0),
    outline = Color(0xFF87908A), outlineVariant = Color(0xFF3C4644), surfaceTint = Color(0xFF1A201F),
    surfaceContainerLowest = Color(0xFF151A19), surfaceContainerLow = Color(0xFF222928), surfaceContainer = Color(0xFF222928),
    surfaceContainerHigh = Graphite, surfaceContainerHighest = Color(0xFF353F3D),
    inverseSurface = Color(0xFFE6E0D4), inverseOnSurface = Graphite, inversePrimary = Color(0xFF4A5F50),
)

@OptIn(ExperimentalTextApi::class)
private fun lora(weight: Int) = Font(R.font.lora, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
/** For titles and for the dreams themselves, which are read like a book. */
val Lora = FontFamily(lora(400), lora(500))
/** For everything that is used rather than read. */
private val Inter = FontFamily(Font(R.font.inter, FontWeight.Normal), Font(R.font.inter_bold, FontWeight.Bold))

private fun title(size: Int, line: Int) = TextStyle(fontFamily = Lora, fontWeight = FontWeight.Medium, fontSize = size.sp, lineHeight = line.sp)
private fun text(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(fontFamily = Inter, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp)

/** The text of a dream. */
val DreamText = TextStyle(fontFamily = Lora, fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 29.sp)

private val Type = Typography(
    displayLarge = title(40, 48), displayMedium = title(36, 44), displaySmall = title(32, 40),
    headlineLarge = title(30, 38), headlineMedium = title(28, 36), headlineSmall = title(24, 32),
    titleLarge = title(20, 28), titleMedium = title(18, 25), titleSmall = text(14, 20, FontWeight.Bold),
    bodyLarge = text(16, 24), bodyMedium = text(14, 21), bodySmall = text(13, 18),
    labelLarge = text(15, 20, FontWeight.Bold), labelMedium = text(12, 16), labelSmall = text(12, 16),
)

/** Within one thing, between things, between groups, and between sections. */
val NEAR = 4.dp
val BESIDE = 8.dp
val GROUPS = 16.dp
val APART = 32.dp
/** From the edge of the screen. */
val EDGE = 24.dp

/** Like a pebble: no two corners beside each other are the same. */
val Pebble = RoundedCornerShape(topStart = 32.dp, topEnd = 20.dp, bottomEnd = 36.dp, bottomStart = 24.dp)

@Composable
fun DreamsTheme(dark: Boolean, content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (dark) DarkColors else LightColors,
    shapes = Shapes(extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(14.dp), medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomEnd = 28.dp, bottomStart = 28.dp)),
    typography = Type,
    content = content,
)

/** Pairs of letters and what is under them; see the test. */
fun ColorScheme.readable() = listOf(
    onBackground to background, onSurfaceVariant to background, primary to background, secondary to background, tertiary to background, error to background,
    onPrimary to primary, onPrimaryContainer to primaryContainer, onSecondaryContainer to secondaryContainer, onTertiaryContainer to tertiaryContainer,
    onSurface to surfaceContainerHigh, onSurfaceVariant to surfaceContainerHigh, onSurfaceVariant to surfaceContainer, primary to surfaceContainerHigh,
)

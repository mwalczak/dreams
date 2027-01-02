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

// The palette as agreed: a ripe plum on warm ivory, with old gold for dates and numbers. A test keeps every pair readable.
val Ivory = Color(0xFFFCF8F1)
val Plum = Color(0xFF653453)
val DeepPlum = Color(0xFF392435)
val Mauve = Color(0xFF976382)
val Powder = Color(0xFFF0DFE9)
val OldGold = Color(0xFF805A2A)
val Graphite = Color(0xFF332C31)

val LightColors = lightColorScheme(
    primary = Plum, onPrimary = Ivory, primaryContainer = Powder, onPrimaryContainer = DeepPlum,
    secondary = Color(0xFF7A4B69), onSecondary = Ivory, secondaryContainer = Powder, onSecondaryContainer = DeepPlum,
    tertiary = OldGold, onTertiary = Ivory, tertiaryContainer = Color(0xFFF3E6CF), onTertiaryContainer = Color(0xFF4A3212),
    error = Color(0xFF9A3526), onError = Ivory, errorContainer = Color(0xFFF7DCD5), onErrorContainer = Color(0xFF56200F),
    background = Ivory, onBackground = Graphite, surface = Ivory, onSurface = Graphite, surfaceVariant = Color(0xFFF2E9E6), onSurfaceVariant = Color(0xFF6A5A65),
    outline = Mauve, outlineVariant = Color(0xFFE6D8DD), surfaceTint = Ivory,
    surfaceContainerLowest = Color(0xFFFFFDF9), surfaceContainerLow = Color(0xFFFFFCF7), surfaceContainer = Color(0xFFF6EFE8),
    surfaceContainerHigh = Color(0xFFFFFCF7), surfaceContainerHighest = Color(0xFFF2E9E6),
    inverseSurface = DeepPlum, inverseOnSurface = Ivory, inversePrimary = Color(0xFFDDB2CB),
)

/** A plum of the deep night: no pure white, and nothing that glares. */
val DarkColors = darkColorScheme(
    primary = Color(0xFFDDB2CB), onPrimary = Color(0xFF43213A), primaryContainer = Color(0xFF573248), onPrimaryContainer = Color(0xFFF5DFEB),
    secondary = Color(0xFFCFA9C0), onSecondary = Color(0xFF3F2336), secondaryContainer = Color(0xFF573248), onSecondaryContainer = Color(0xFFF5DFEB),
    tertiary = Color(0xFFD9BC86), onTertiary = Color(0xFF3B2B0D), tertiaryContainer = Color(0xFF52401F), onTertiaryContainer = Color(0xFFF2E2C1),
    error = Color(0xFFE9A898), onError = Color(0xFF4A1A0E), errorContainer = Color(0xFF6A3022), onErrorContainer = Color(0xFFF8DDD5),
    background = Color(0xFF1F151C), onBackground = Color(0xFFEAE0DF), surface = Color(0xFF1F151C), onSurface = Color(0xFFEAE0DF),
    surfaceVariant = Color(0xFF3F2F3A), onSurfaceVariant = Color(0xFFBFAFB9),
    outline = Color(0xFF9C7F91), outlineVariant = Color(0xFF46343F), surfaceTint = Color(0xFF1F151C),
    surfaceContainerLowest = Color(0xFF181015), surfaceContainerLow = Color(0xFF281C25), surfaceContainer = Color(0xFF281C25),
    surfaceContainerHigh = Color(0xFF30222C), surfaceContainerHighest = Color(0xFF3F2F3A),
    inverseSurface = Color(0xFFEAE0DF), inverseOnSurface = DeepPlum, inversePrimary = Plum,
)

@OptIn(ExperimentalTextApi::class)
private fun lora(weight: Int) = Font(R.font.lora, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
/** For titles and for the dreams themselves, which are read like a book. */
val Lora = FontFamily(lora(400), lora(500))
/** For everything that is used rather than read. */
private val Inter = FontFamily(Font(R.font.inter, FontWeight.Normal), Font(R.font.inter_bold, FontWeight.Bold))

private fun title(size: Int, line: Int, color: Color) = TextStyle(color = color, fontFamily = Lora, fontWeight = FontWeight.Medium, fontSize = size.sp, lineHeight = line.sp)
private fun text(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(fontFamily = Inter, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp)

/** The text of a dream. */
val DreamText = TextStyle(fontFamily = Lora, fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 29.sp)

/** Titles have a colour of their own, darker than the rest. */
private fun type(titles: Color) = Typography(
    displayLarge = title(40, 48, titles), displayMedium = title(36, 44, titles), displaySmall = title(32, 40, titles),
    headlineLarge = title(30, 38, titles), headlineMedium = title(28, 36, titles), headlineSmall = title(24, 32, titles),
    titleLarge = title(20, 28, titles), titleMedium = title(18, 25, titles), titleSmall = text(14, 20, FontWeight.Bold),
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

private val LightType = type(DeepPlum)
private val DarkType = type(Color(0xFFF1E3EA))

@Composable
fun DreamsTheme(dark: Boolean, content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (dark) DarkColors else LightColors,
    shapes = Shapes(extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(14.dp), medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomEnd = 28.dp, bottomStart = 28.dp)),
    typography = if (dark) DarkType else LightType,
    content = content,
)

/** Pairs of letters and what is under them; see the test. */
fun ColorScheme.readable() = listOf(
    onBackground to background, onSurfaceVariant to background, primary to background, secondary to background, tertiary to background, error to background,
    onPrimary to primary, onPrimaryContainer to primaryContainer, onSecondaryContainer to secondaryContainer, onTertiaryContainer to tertiaryContainer,
    onSurface to surfaceContainerHigh, onSurfaceVariant to surfaceContainerHigh, onSurfaceVariant to surfaceContainer, primary to surfaceContainerHigh,
)

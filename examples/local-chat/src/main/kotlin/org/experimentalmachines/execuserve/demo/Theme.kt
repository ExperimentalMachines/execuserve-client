package org.experimentalmachines.execuserve.demo

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/*
 * ExecuServe's own palette (its ui/Theme.kt), so an app built on it reads as part of the same
 * family: paper and ink for the ground, ember only for a selection or the one main action,
 * and a state shown as a coloured light and word: green serving, blue working, amber needs a
 * look, crimson failed.
 */
private val Light = lightColorScheme(
    primary = Color(0xFFB83012), onPrimary = Color.White,
    primaryContainer = Color(0xFFFCE4DE), onPrimaryContainer = Color(0xFF5C1405),
    secondary = Color(0xFF5B5F67), onSecondary = Color.White,
    secondaryContainer = Color(0xFFECEDF1), onSecondaryContainer = Color(0xFF262626),
    tertiary = Color(0xFF855400), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE8C2), onTertiaryContainer = Color(0xFF3D2800),
    error = Color(0xFFB01652), onError = Color.White,
    errorContainer = Color(0xFFFBDCE7), onErrorContainer = Color(0xFF5E0A2B),
    background = Color(0xFFF3F4F7), onBackground = Color(0xFF262626),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF262626),
    surfaceVariant = Color(0xFFECEDF1), onSurfaceVariant = Color(0xFF5B5F67),
    surfaceContainer = Color(0xFFF3F4F7), surfaceContainerHigh = Color(0xFFECEDF1),
    surfaceContainerLow = Color(0xFFFFFFFF), surfaceContainerLowest = Color(0xFFFFFFFF),
    outline = Color(0xFF868D9A), outlineVariant = Color(0xFFE2E4E9),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFAC6BB), onPrimary = Color(0xFF2B0A03),
    primaryContainer = Color(0xFF6A2413), onPrimaryContainer = Color(0xFFFFDAD2),
    secondary = Color(0xFFCCCED2), onSecondary = Color(0xFF1C1C1E),
    secondaryContainer = Color(0xFF2A2A2D), onSecondaryContainer = Color(0xFFECECEC),
    tertiary = Color(0xFFFFC45E), onTertiary = Color(0xFF2A1B00),
    tertiaryContainer = Color(0xFF4A3300), onTertiaryContainer = Color(0xFFFFE3B0),
    error = Color(0xFFF7BFD5), onError = Color(0xFF3E0619),
    errorContainer = Color(0xFF5A1330), onErrorContainer = Color(0xFFFFD9E6),
    background = Color(0xFF121212), onBackground = Color(0xFFECECEC),
    surface = Color(0xFF1C1C1E), onSurface = Color(0xFFECECEC),
    surfaceVariant = Color(0xFF2A2A2D), onSurfaceVariant = Color(0xFFCCCED2),
    surfaceContainer = Color(0xFF242427), surfaceContainerHigh = Color(0xFF2A2A2D),
    surfaceContainerLow = Color(0xFF1C1C1E), surfaceContainerLowest = Color(0xFF121212),
    outline = Color(0xFF747A84), outlineVariant = Color(0xFF3A3A40),
)

/** A state's colour, and the tint behind it where one is used. */
@Immutable
data class Tone(val color: Color, val container: Color)

@Immutable
data class Tones(val good: Tone, val working: Tone, val attention: Tone, val failed: Tone, val idle: Tone)

private val LightTones = Tones(
    good = Tone(Color(0xFF176C3C), Color(0xFFD7F2E1)),
    working = Tone(Color(0xFF2B57BF), Color(0xFFDDE5FA)),
    attention = Tone(Color(0xFF855400), Color(0xFFFFE8C2)),
    failed = Tone(Color(0xFFB01652), Color(0xFFFBDCE7)),
    idle = Tone(Color(0xFF5B5F67), Color(0xFFECEDF1)),
)

private val DarkTones = Tones(
    good = Tone(Color(0xFF79E3A7), Color(0xFF123D26)),
    working = Tone(Color(0xFFC0CEF1), Color(0xFF1D2F5C)),
    attention = Tone(Color(0xFFFFC45E), Color(0xFF4A3300)),
    failed = Tone(Color(0xFFF7BFD5), Color(0xFF5A1330)),
    idle = Tone(Color(0xFFCCCED2), Color(0xFF2A2A2D)),
)

val LocalTones = staticCompositionLocalOf { LightTones }

@OptIn(ExperimentalTextApi::class)
private fun plexSans(weight: Int) =
    Font(R.font.ibm_plex_sans, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

private val PlexSans = FontFamily(plexSans(400), plexSans(500), plexSans(600))
private val PlexMono = FontFamily(
    Font(R.font.ibm_plex_mono_regular, FontWeight.Normal),
    Font(R.font.ibm_plex_mono_medium, FontWeight.Medium),
)

/** Tabular digits, so figures line up and do not jitter while they update. */
private const val TABULAR = "tnum"

private val Type = Typography().let { base ->
    fun TextStyle.sans(weight: FontWeight = FontWeight.Normal) = copy(fontFamily = PlexSans, fontWeight = weight, fontFeatureSettings = TABULAR)
    base.copy(
        headlineSmall = base.headlineSmall.sans(FontWeight.SemiBold).copy(fontSize = 24.sp, letterSpacing = (-0.2).sp),
        titleLarge = base.titleLarge.sans(FontWeight.SemiBold).copy(fontSize = 20.sp),
        titleMedium = base.titleMedium.sans(FontWeight.SemiBold).copy(fontSize = 17.sp),
        titleSmall = base.titleSmall.sans(FontWeight.SemiBold).copy(fontSize = 15.sp),
        bodyLarge = base.bodyLarge.sans().copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodyMedium = base.bodyMedium.sans(),
        bodySmall = base.bodySmall.sans().copy(fontSize = 13.sp),
        labelLarge = base.labelLarge.sans(FontWeight.Medium),
        labelMedium = base.labelMedium.sans(FontWeight.Medium).copy(fontSize = 12.sp),
        labelSmall = base.labelSmall.sans(FontWeight.SemiBold).copy(fontSize = 12.sp),
    )
}

/** Model ids, addresses and keys: what a person copies or compares character by character. */
val Mono = TextStyle(fontFamily = PlexMono, fontSize = 13.sp, lineHeight = 19.sp)

@Composable
fun LocalChatTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalTones provides if (dark) DarkTones else LightTones) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Type, content = content)
    }
}

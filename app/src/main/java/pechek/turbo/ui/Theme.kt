package pechek.turbo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Ink = Color(0xFF111111)
val Panel = Color(0xFF202020)
val Muted = Color(0xFFAAAAAA)
val Paper = Color(0xFFF8F8F5)

@Composable
fun PechekTheme(light: Boolean = false, content: @Composable () -> Unit) {
    val lightColors = lightColorScheme(
        primary = Ink, onPrimary = Paper, primaryContainer = Color(0xFFE9E9E4), onPrimaryContainer = Ink,
        secondary = Color(0xFF555550), onSecondary = Paper,
        secondaryContainer = Color(0xFFE6E6DE), onSecondaryContainer = Ink,
        background = Paper, onBackground = Ink, surface = Paper, onSurface = Ink,
        surfaceVariant = Color(0xFFE2E2DC), onSurfaceVariant = Color(0xFF50504C),
    )
    MaterialTheme(colorScheme = if (light) lightColors else darkColorScheme(
        primary = Paper, onPrimary = Ink,
        primaryContainer = Color(0xFF303030), onPrimaryContainer = Paper,
        secondary = Color(0xFFD0D0CC), onSecondary = Ink,
        secondaryContainer = Color(0xFF383838), onSecondaryContainer = Paper,
        tertiary = Paper, onTertiary = Ink,
        tertiaryContainer = Color(0xFF303030), onTertiaryContainer = Paper,
        background = Ink, onBackground = Paper,
        surface = Ink, onSurface = Paper,
        surfaceVariant = Panel, onSurfaceVariant = Muted,
        surfaceDim = Ink, surfaceBright = Color(0xFF383838),
        surfaceContainerLowest = Color(0xFF0B0B0B), surfaceContainerLow = Color(0xFF171717),
        surfaceContainer = Panel, surfaceContainerHigh = Color(0xFF282828),
        surfaceContainerHighest = Color(0xFF333333),
        inverseSurface = Paper, inverseOnSurface = Ink, inversePrimary = Ink,
        outline = Color(0xFF484848), outlineVariant = Color(0xFF333333),
    ), content = content)
}

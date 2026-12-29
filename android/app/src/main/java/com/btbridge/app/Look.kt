package com.btbridge.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

// The colors of the app, the same blue family as the program on the computer. All of them are given here: a color that is
// left out comes in the library's own purple.

private val Light = lightColorScheme(
    primary = Color(0xFF2563EB), onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE), onPrimaryContainer = Color(0xFF17337A),
    inversePrimary = Color(0xFF8AB8FF),
    secondary = Color(0xFF475569), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE7F7), onSecondaryContainer = Color(0xFF172B4D),
    tertiary = Color(0xFF0F766E), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCCF0EB), onTertiaryContainer = Color(0xFF0B4A45),
    background = Color(0xFFF8FAFC), onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF8FAFC), onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE3E9F1), onSurfaceVariant = Color(0xFF4B5869),
    surfaceTint = Color(0xFF2563EB),
    inverseSurface = Color(0xFF1E293B), inverseOnSurface = Color(0xFFF1F5F9),
    error = Color(0xFFB91C1C), onError = Color.White, errorContainer = Color(0xFFFEE2E2), onErrorContainer = Color(0xFF7F1D1D),
    outline = Color(0xFF718096), outlineVariant = Color(0xFFD3DAE4), scrim = Color.Black,
    surfaceBright = Color(0xFFF8FAFC), surfaceDim = Color(0xFFD8DFE8),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF1F5F9), surfaceContainer = Color(0xFFECF1F7),
    surfaceContainerHigh = Color(0xFFE8EEF5), surfaceContainerHighest = Color(0xFFE1E8F1),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8AB8FF), onPrimary = Color(0xFF0B2A5B),
    primaryContainer = Color(0xFF1E3F78), onPrimaryContainer = Color(0xFFDBEAFE),
    inversePrimary = Color(0xFF2563EB),
    secondary = Color(0xFFB6C4D9), onSecondary = Color(0xFF1F2D42),
    secondaryContainer = Color(0xFF2B3B55), onSecondaryContainer = Color(0xFFDCE7F7),
    tertiary = Color(0xFF7DD8CC), onTertiary = Color(0xFF06382F),
    tertiaryContainer = Color(0xFF155E56), onTertiaryContainer = Color(0xFFCCF0EB),
    background = Color(0xFF0F1621), onBackground = Color(0xFFE5E9F0),
    surface = Color(0xFF0F1621), onSurface = Color(0xFFE5E9F0),
    surfaceVariant = Color(0xFF2A3546), onSurfaceVariant = Color(0xFFB0BBCB),
    surfaceTint = Color(0xFF8AB8FF),
    inverseSurface = Color(0xFFE5E9F0), inverseOnSurface = Color(0xFF1B2433),
    error = Color(0xFFFCA5A5), onError = Color(0xFF5F1414), errorContainer = Color(0xFF7F1D1D), onErrorContainer = Color(0xFFFEE2E2),
    outline = Color(0xFF8391A5), outlineVariant = Color(0xFF354256), scrim = Color.Black,
    surfaceBright = Color(0xFF323E52), surfaceDim = Color(0xFF0F1621),
    surfaceContainerLowest = Color(0xFF0A101A), surfaceContainerLow = Color(0xFF151E2B), surfaceContainer = Color(0xFF1A2433),
    surfaceContainerHigh = Color(0xFF222D3E), surfaceContainerHighest = Color(0xFF2B374A),
)

/** "Connected", "allowed": a green that reads well on this background. */
val ColorScheme.success: Color get() = if (surface.luminance() > 0.5f) Color(0xFF15803D) else Color(0xFF4ADE80)

/** A document of Word is on white paper here too, in the dark as well: its own colors were chosen for that. */
val Paper = Color.White
val Ink = Color(0xFF111827)
val PaperLine = Color(0xFF9AA5B4)
/** The paragraph that is being changed. */
val PaperMark = Color(0xFFEFF5FF)

/** For letters in a document, RRGGBB. Null: the color that they have by themselves. */
val LetterColors = listOf("רגיל" to null, "אדום" to 0xC00000, "כתום" to 0xC55A11, "ירוק" to 0x2E7D32, "כחול" to 0x1F4E9E, "סגול" to 0x7030A0, "אפור" to 0x7F7F7F)

/**
 * What is marked by the arrows of a phone with keys, clearer than the library's (.1). The other three are the library's own.
 * Nothing is marked while a finger is used, so without keys it is never seen.
 */
@OptIn(ExperimentalMaterial3Api::class)
private val Marks = RippleConfiguration(rippleAlpha = RippleAlpha(draggedAlpha = .16f, focusedAlpha = .3f, hoveredAlpha = .08f, pressedAlpha = .1f))

/** The colors and the direction (right to left) of every window of the app. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BridgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, LocalRippleConfiguration provides Marks) { content() }
    }
}

package de.kontoklar.app

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

internal class Palette(
    val ink: Color, val muted: Color, val forest: Color, val onForest: Color, val mint: Color,
    val canvas: Color, val paper: Color, val line: Color, val late: Color, val spent: Color
)

internal val DayPalette = Palette(
    ink = Color(0xFF172823), muted = Color(0xFF5B6762), forest = Color(0xFF176B52), onForest = Color.White, mint = Color(0xFFE7F3EC),
    canvas = Color(0xFFF7F8F5), paper = Color.White, line = Color(0xFFDCE5E0), late = Color(0xFF9B3D24), spent = Color(0xFFBC6A33)
)

internal val NightPalette = Palette(
    ink = Color(0xFFE6EDE9), muted = Color(0xFF9DABA5), forest = Color(0xFF7CCBAC), onForest = Color(0xFF0B2A20), mint = Color(0xFF1F3A30),
    canvas = Color(0xFF0F1614), paper = Color(0xFF182220), line = Color(0xFF2B3834), late = Color(0xFFF0A288), spent = Color(0xFFE0A06F)
)

internal val LocalPalette = staticCompositionLocalOf { DayPalette }

internal val Ink: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink
internal val Muted: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.muted
internal val Forest: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.forest
internal val OnForest: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.onForest
internal val Mint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.mint
internal val Canvas: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.canvas
internal val Paper: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.paper
internal val Hairline: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.line
internal val Late: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.late
internal val Spent: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.spent

internal fun Palette.colorScheme(dark: Boolean): ColorScheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = forest, onPrimary = onForest, primaryContainer = mint, onPrimaryContainer = ink,
    secondary = forest, onSecondary = onForest, secondaryContainer = mint, onSecondaryContainer = ink,
    background = canvas, onBackground = ink, surface = paper, onSurface = ink, surfaceVariant = mint, onSurfaceVariant = muted, surfaceTint = paper,
    surfaceContainerLowest = paper, surfaceContainerLow = paper, surfaceContainer = paper, surfaceContainerHigh = paper, surfaceContainerHighest = mint,
    outline = muted, outlineVariant = line, error = late, onError = canvas
)

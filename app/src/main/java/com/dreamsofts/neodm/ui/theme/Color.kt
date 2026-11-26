package com.dreamsofts.neodm.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * NeoDM color tokens from design-tokens.md. Every slot is token-derived —
 * no Material default (purple) survives anywhere.
 *
 * Mapping notes (the tokens define fewer slots than Material 3):
 * - `pri` (#F2501B) is primary, and also the closest token to an error hue
 *   (vivid orange-red), so it serves as `error`.
 * - `ok` (#1E8E5A) is the only other accent, so it serves as `secondary`
 *   (Done / success).
 * - `tone` / `tone2` are the only light tints besides `bg`/`card`, so they
 *   serve as the higher surface containers in light mode; in dark mode the
 *   container steps are bg → card → pan → line → pri-t.
 * - Text on an accent fill is `pant` (warm cream #F5F1EA) in both modes.
 * - The dark hero panel (`pan`) is `surfaceContainerHighest` in dark mode;
 *   in light mode the panel is ink, i.e. `inverseSurface`.
 */

// Shared accents (identical in light and dark).
val Pri = Color(0xFFF2501B)
val Ok = Color(0xFF1E8E5A)
val OnAccent = Color(0xFFF5F1EA)

// Light tokens.
val BgLight = Color(0xFFF5F1EA)
val CardLight = Color(0xFFFFFDF8)
val InkLight = Color(0xFF15110F)
val MuteLight = Color(0xFF7C7468)
val LineLight = Color(0xFFE4DDD0)
val PriTintLight = Color(0xFFFCE4DA)
val ToneLight = Color(0xFFF8E3DA)
val Tone2Light = Color(0xFFF1CDBF)
val PanelLight = Color(0xFF15110F)
val PanelTextLight = Color(0xFFF5F1EA)

// Dark tokens.
val BgDark = Color(0xFF12100E)
val CardDark = Color(0xFF1D1915)
val InkDark = Color(0xFFF5F1EA)
val MuteDark = Color(0xFFA0978A)
val LineDark = Color(0xFF322C25)
val PriTintDark = Color(0xFF3E2217)
val ToneDark = Color(0xFF2B1E19)
val Tone2Dark = Color(0xFF43291F)
val PanelDark = Color(0xFF2A241E)

val LightColorScheme = lightColorScheme(
    primary = Pri,
    onPrimary = OnAccent,
    primaryContainer = PriTintLight,
    onPrimaryContainer = InkLight,
    secondary = Ok,
    onSecondary = OnAccent,
    secondaryContainer = ToneLight,
    onSecondaryContainer = InkLight,
    tertiary = Tone2Light,
    onTertiary = InkLight,
    tertiaryContainer = Tone2Light,
    onTertiaryContainer = InkLight,
    error = Pri,
    onError = OnAccent,
    errorContainer = PriTintLight,
    onErrorContainer = InkLight,
    background = BgLight,
    onBackground = InkLight,
    surface = CardLight,
    onSurface = InkLight,
    surfaceVariant = ToneLight,
    onSurfaceVariant = MuteLight,
    surfaceTint = Pri,
    inverseSurface = PanelLight,
    inverseOnSurface = PanelTextLight,
    inversePrimary = Pri,
    outline = LineLight,
    outlineVariant = LineLight,
    scrim = Color.Black,
    surfaceBright = CardLight,
    surfaceDim = BgLight,
    surfaceContainerLowest = CardLight,
    surfaceContainerLow = BgLight,
    surfaceContainer = BgLight,
    surfaceContainerHigh = ToneLight,
    surfaceContainerHighest = Tone2Light,
)

val DarkColorScheme = darkColorScheme(
    primary = Pri,
    onPrimary = OnAccent,
    primaryContainer = PriTintDark,
    onPrimaryContainer = InkDark,
    secondary = Ok,
    onSecondary = OnAccent,
    secondaryContainer = ToneDark,
    onSecondaryContainer = InkDark,
    tertiary = Tone2Dark,
    onTertiary = InkDark,
    tertiaryContainer = Tone2Dark,
    onTertiaryContainer = InkDark,
    error = Pri,
    onError = OnAccent,
    errorContainer = PriTintDark,
    onErrorContainer = InkDark,
    background = BgDark,
    onBackground = InkDark,
    surface = CardDark,
    onSurface = InkDark,
    surfaceVariant = ToneDark,
    onSurfaceVariant = MuteDark,
    surfaceTint = Pri,
    inverseSurface = InkDark,
    inverseOnSurface = BgDark,
    inversePrimary = Pri,
    outline = LineDark,
    outlineVariant = LineDark,
    scrim = Color.Black,
    surfaceBright = CardDark,
    surfaceDim = BgDark,
    surfaceContainerLowest = BgDark,
    surfaceContainerLow = CardDark,
    surfaceContainer = CardDark,
    surfaceContainerHigh = PanelDark,
    surfaceContainerHighest = PanelDark,
)

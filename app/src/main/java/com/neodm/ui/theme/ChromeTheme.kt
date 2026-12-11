package com.neodm.ui.theme

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

/**
 * Chrome-parity browser theme (Lane G4).
 *
 * The browser — and ONLY the browser — wears Chrome's neutral
 * palette and typeface, per the owner-approved preview
 * (`chrome-parity-browser-preview`, approved 2026-12-11). Downloads,
 * Settings and every other app screen keep the NeoDM tokens
 * (cream/orange/Geist) from [LightNeoColors]/[DarkNeoColors].
 *
 * Values are the preview's exact CSS variables:
 * dark bg #202124 / surface #35363A / omnibox #303134 / text #E8EAED /
 * secondary #9AA0A6 / accent #8AB4F8 / red #F28B82; light bg #FFFFFF /
 * surface #F1F3F4 / text #202124 / secondary #5F6368 / accent #1A73E8 /
 * red #D93025.
 *
 * The palette is expressed as a [NeoColors] instance so every existing
 * browser composable keeps working unchanged — `c.pri`, `c.tone`,
 * `c.card` etc. just resolve to Chrome values inside the browser
 * subtree. The dark/light choice follows the outer [NeoTheme]'s
 * resolved mode (`Neo.colors.isDark`), so the user's Light/Dark/Auto
 * setting is honoured.
 *
 * Typeface: [FontFamily.Default] — Roboto IS Android's system sans,
 * so the browser renders in Roboto on the device with nothing to
 * bundle (the preview's Google Fonts link failed in its capture
 * sandbox; the app does not need it). Geist Mono stays available
 * through `mono()` for the few mono usages the browser keeps.
 */
val ChromeDarkColors = NeoColors(
    bg = Color(0xFF202124), card = Color(0xFF35363A), ink = Color(0xFFE8EAED),
    mute = Color(0xFF9AA0A6), line = Color(0xFF3C4043), pri = Color(0xFF8AB4F8),
    priTint = Color(0xFF3C4043), ok = Color(0xFF81C995), panel = Color(0xFF202124),
    onPanel = Color(0xFFE8EAED), tone = Color(0xFF303134), tone2 = Color(0xFF3C4043),
    isDark = true,
)

val ChromeLightColors = NeoColors(
    bg = Color(0xFFFFFFFF), card = Color(0xFFFFFFFF), ink = Color(0xFF202124),
    mute = Color(0xFF5F6368), line = Color(0xFFE8EAED), pri = Color(0xFF1A73E8),
    priTint = Color(0xFFE8F0FE), ok = Color(0xFF188038), panel = Color(0xFF202124),
    onPanel = Color(0xFFE8EAED), tone = Color(0xFFF1F3F4), tone2 = Color(0xFFE8EAED),
    isDark = false,
)

/** Chrome's red for the omnibox URL / error text (preview `--p-red`). */
val ChromeRedDark = Color(0xFFF28B82)
val ChromeRedLight = Color(0xFFD93025)

/** Wraps a subtree in the Chrome browser theme (palette + Roboto). */
@Composable
fun ChromeTheme(content: @Composable () -> Unit) {
    val c = if (Neo.colors.isDark) ChromeDarkColors else ChromeLightColors
    CompositionLocalProvider(
        LocalNeoColors provides c,
        LocalTextStyle provides TextStyle(fontFamily = FontFamily.Default, fontSize = 14.5.sp, color = c.ink),
        content = content,
    )
}

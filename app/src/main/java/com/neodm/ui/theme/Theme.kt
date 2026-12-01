package com.neodm.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.R

enum class ThemeMode { Light, Auto, Dark }

@Immutable
data class NeoColors(
    val bg: Color, val card: Color, val ink: Color, val mute: Color, val line: Color,
    val pri: Color, val priTint: Color, val ok: Color, val panel: Color, val onPanel: Color,
    val tone: Color, val tone2: Color, val isDark: Boolean,
)

val LightNeoColors = NeoColors(
    bg = Color(0xFFF5F1EA), card = Color(0xFFFFFDF8), ink = Color(0xFF15110F),
    mute = Color(0xFF7C7468), line = Color(0xFFE4DDD0), pri = Color(0xFFF2501B),
    priTint = Color(0xFFFCE4DA), ok = Color(0xFF1E8E5A), panel = Color(0xFF15110F),
    onPanel = Color(0xFFF5F1EA), tone = Color(0xFFF8E3DA), tone2 = Color(0xFFF1CDBF),
    isDark = false,
)

val DarkNeoColors = NeoColors(
    bg = Color(0xFF12100E), card = Color(0xFF1D1915), ink = Color(0xFFF5F1EA),
    mute = Color(0xFFA0978A), line = Color(0xFF322C25), pri = Color(0xFFF2501B),
    priTint = Color(0xFF3E2217), ok = Color(0xFF1E8E5A), panel = Color(0xFF2A241E),
    onPanel = Color(0xFFF5F1EA), tone = Color(0xFF2B1E19), tone2 = Color(0xFF43291F),
    isDark = true,
)

/**
 * Geist / Geist Mono — the app's bundled fonts (same as the app's
 * Type.kt). The UI's package is com.neodm.ui, so the app's R is
 * imported explicitly.
 */
object NeoFonts {
    val Sans: FontFamily = FontFamily(
        Font(R.font.geist_regular, FontWeight.Normal),
        Font(R.font.geist_medium, FontWeight.Medium),
        Font(R.font.geist_semibold, FontWeight.SemiBold),
        Font(R.font.geist_bold, FontWeight.Bold),
        Font(R.font.geist_extrabold, FontWeight.ExtraBold),
    )
    val Mono: FontFamily = FontFamily(
        Font(R.font.geist_mono_medium, FontWeight.Medium),
        Font(R.font.geist_mono_semibold, FontWeight.SemiBold),
        Font(R.font.geist_mono_bold, FontWeight.Bold),
    )
}

val LocalNeoColors = staticCompositionLocalOf { LightNeoColors }

object Neo {
    val colors: NeoColors
        @Composable get() = LocalNeoColors.current
}

@Composable
fun NeoTheme(mode: ThemeMode = ThemeMode.Auto, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
        ThemeMode.Auto -> isSystemInDarkTheme()
    }
    val c = if (dark) DarkNeoColors else LightNeoColors
    val scheme = if (dark) {
        darkColorScheme(primary = c.pri, background = c.bg, surface = c.card, onBackground = c.ink, onSurface = c.ink)
    } else {
        lightColorScheme(primary = c.pri, background = c.bg, surface = c.card, onBackground = c.ink, onSurface = c.ink)
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalNeoColors provides c,
            LocalTextStyle provides TextStyle(fontFamily = NeoFonts.Sans, fontSize = 14.5.sp, color = c.ink),
            content = content,
        )
    }
}

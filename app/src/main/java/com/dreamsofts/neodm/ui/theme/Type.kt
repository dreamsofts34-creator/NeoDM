package com.dreamsofts.neodm.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.R

/**
 * Type scale from design-tokens.md. Geist (sans, 400–800) for headings and
 * body; Geist Mono (500–700) for every number and metadata label.
 * Letter-spacing values are the token values, expressed in sp.
 * Line heights are intentionally left to the font metrics — the tokens
 * specify no line heights.
 */
val Geist = FontFamily(
    Font(R.font.geist_regular, FontWeight.Normal),
    Font(R.font.geist_medium, FontWeight.Medium),
    Font(R.font.geist_semibold, FontWeight.SemiBold),
    Font(R.font.geist_bold, FontWeight.Bold),
    Font(R.font.geist_extrabold, FontWeight.ExtraBold),
)

val GeistMono = FontFamily(
    Font(R.font.geist_mono_medium, FontWeight.Medium),
    Font(R.font.geist_mono_semibold, FontWeight.SemiBold),
    Font(R.font.geist_mono_bold, FontWeight.Bold),
)

val Typography = Typography(
    // Logo: 56sp / 800 / -3.4.
    displayLarge = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 56.sp,
        letterSpacing = (-3.4).sp,
    ),
    // Hero speed: 46sp / 700 / -3 (mono).
    displayMedium = TextStyle(
        fontFamily = GeistMono,
        fontWeight = FontWeight.Bold,
        fontSize = 46.sp,
        letterSpacing = (-3).sp,
    ),
    // h1: 32sp / 700 / -1.2.
    headlineLarge = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        letterSpacing = (-1.2).sp,
    ),
    // Section titles: 25sp / 500 / -0.8.
    headlineMedium = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 25.sp,
        letterSpacing = (-0.8).sp,
    ),
    // Body: 14.5sp.
    bodyLarge = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 14.5.sp,
    ),
    // Secondary body: 13.5sp.
    bodyMedium = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
    ),
    // Secondary body, small: 12.5sp.
    bodySmall = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
    ),
    // Tags / codes / panel labels: 12sp mono.
    labelLarge = TextStyle(
        fontFamily = GeistMono,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
    ),
    // Meta rows: 11.5sp mono.
    labelMedium = TextStyle(
        fontFamily = GeistMono,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
    ),
    // Smallest labels: 11sp mono.
    labelSmall = TextStyle(
        fontFamily = GeistMono,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
    ),
)

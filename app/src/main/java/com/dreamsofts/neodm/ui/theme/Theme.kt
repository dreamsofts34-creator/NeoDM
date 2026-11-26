package com.dreamsofts.neodm.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/**
 * NeoDM theme. Follows the system (Auto) by default; the Light / Dark
 * override in Settings (Phase 3) passes `darkTheme` explicitly.
 * No parameters beyond the scheme — the tokens are the law.
 */
@Composable
fun NeoDMTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = NeoDMShapes,
        content = content,
    )
}

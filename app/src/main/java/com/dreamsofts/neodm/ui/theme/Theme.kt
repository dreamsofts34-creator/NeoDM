package com.dreamsofts.neodm.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * Theme modes (Phase 3.13, FR-3.13-01/03, contracts §13.1, T086).
 *
 * The Settings choice is stored as the `theme_mode` EngineSettings
 * key: null = Auto (follow the system), "light", "dark", "amoled"
 * (pure black), "material_you" (wallpaper-derived dynamic color).
 * The choice applies without a restart — [NeoDMTheme] reads the
 * setting and recomposes on change.
 */
enum class ThemeMode {
    AUTO,
    LIGHT,
    DARK,
    AMOLED,
    MATERIAL_YOU,
    ;

    companion object {
        fun fromSetting(mode: String?): ThemeMode = when (mode) {
            "light" -> LIGHT
            "dark" -> DARK
            "amoled" -> AMOLED
            "material_you" -> MATERIAL_YOU
            else -> AUTO
        }
    }
}

object ThemeSchemes {
    /**
     * AMOLED: the dark tokens with pure-black surfaces — every
     * pixel off on an OLED panel. Background, surface and all
     * surface containers are exactly [Color.Black].
     */
    fun amoled(): ColorScheme = DarkColorScheme.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceVariant = Color.Black,
        surfaceDim = Color.Black,
        surfaceBright = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color.Black,
        surfaceContainer = Color.Black,
        surfaceContainerHigh = Color.Black,
        surfaceContainerHighest = Color.Black,
    )

    fun resolve(mode: ThemeMode, darkTheme: Boolean, context: Context): ColorScheme {
        return when (mode) {
            ThemeMode.LIGHT -> LightColorScheme
            ThemeMode.DARK -> DarkColorScheme
            ThemeMode.AMOLED -> amoled()
            ThemeMode.MATERIAL_YOU -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                } else if (darkTheme) {
                    DarkColorScheme
                } else {
                    LightColorScheme
                }
            }
            ThemeMode.AUTO -> if (darkTheme) DarkColorScheme else LightColorScheme
        }
    }
}

/**
 * NeoDM theme. Follows the system (Auto) by default; the Light / Dark /
 * AMOLED / Material You override in Settings passes [themeMode]
 * explicitly (the `theme_mode` setting value, null = Auto). No
 * parameters beyond the scheme — the tokens are the law.
 */
@Composable
fun NeoDMTheme(
    themeMode: String? = null,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = remember(themeMode, darkTheme) {
        ThemeSchemes.resolve(ThemeMode.fromSetting(themeMode), darkTheme, context)
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = NeoDMShapes,
        content = content,
    )
}

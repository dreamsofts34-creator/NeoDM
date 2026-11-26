package com.dreamsofts.neodm

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.dreamsofts.neodm.ui.theme.NeoDMTheme
import dagger.hilt.android.AndroidEntryPoint

/**
 * Single activity of the NeoDM scaffold. Empty shell for now: no screens
 * exist yet (Phase 3). The NeoDM theme is applied here so every future
 * screen inherits it.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NeoDMTheme { }
        }
    }
}

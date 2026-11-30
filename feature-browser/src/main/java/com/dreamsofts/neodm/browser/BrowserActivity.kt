package com.dreamsofts.neodm.browser

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The browser UI host (Phase 4.1, T025, FR-402). Runs in the
 * `:browser` process (manifest `android:process=":browser"`).
 *
 * PLACEHOLDER: the full browser UI (tabs, omnibox, sniffer panel)
 * lands in 4.6–4.10. This shell exists now so the `:browser` process
 * manifest entry (T025) points at a real activity and the
 * `browser` navigation destination (T024) has somewhere to open.
 * It applies no design tokens yet — 4.6 applies the NeoDM theme.
 */
class BrowserActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // T038 (Phase 8.2): edge-to-edge, same as MainActivity. This
        // placeholder has no Scaffold, so the content takes the system
        // bars insets itself (windowInsetsPadding) instead of drawing
        // under the status bar.
        enableEdgeToEdge()
        BrowserProcess.ensureDataDirectorySuffix()
        val url = intent.getStringExtra(EXTRA_URL)
        setContent {
            Column(
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.systemBars)
                    .padding(16.dp),
            ) {
                Text(
                    text = "Browser",
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = "The full browser UI lands in Phase 4.6." +
                        (url?.let { " Requested page: $it" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }

    companion object {
        /** The URL to open (set by `BrowserService.openUrl` / the app). */
        const val EXTRA_URL: String = "url"
    }
}

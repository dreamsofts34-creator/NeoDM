package com.dreamsofts.neodm.widget

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * The active download's state as the widget shows it.
 *
 * [totalBytes] null = unknown length (progress is then indeterminate
 * and the bar is hidden). [isRunning] false = nothing active.
 */
data class WidgetDownloadState(
    val fileName: String,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val isRunning: Boolean,
)

/**
 * Event-driven widget updater (Phase 3.12, FR-3.12-06, contracts §12.4,
 * T084).
 *
 * Updates are triggered by download state changes (the app calls
 * [onStateChanged] from the engine's own list flow — see MainActivity)
 * and coalesced to at most one update per [MIN_INTERVAL_MS]. There is
 * NO periodic job, NO alarm, NO handler: the widget never wakes the
 * device on its own. [doUpdate] writes the state + refreshes the
 * widget; in production it is [updateWidgetState].
 */
class DownloadsWidgetUpdater(private val doUpdate: (WidgetDownloadState) -> Unit) {
    private var lastUpdateMs: Long = Long.MIN_VALUE / 2

    fun onStateChanged(nowMs: Long, state: WidgetDownloadState) {
        if (nowMs - lastUpdateMs >= MIN_INTERVAL_MS) {
            lastUpdateMs = nowMs
            doUpdate(state)
        }
    }

    companion object {
        const val MIN_INTERVAL_MS: Long = 5_000L
    }
}

/**
 * Glance home screen widget (Phase 3.12, FR-3.12-06, contracts §12.4,
 * T084): the active download's file name + progress. State arrives via
 * [updateWidgetState] (Preferences state) — the widget itself reads
 * nothing and polls nothing.
 */
class DownloadsWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val prefs = currentState<Preferences>()
            val fileName = prefs[KEY_FILE_NAME]
            val downloaded = prefs[KEY_DOWNLOADED] ?: 0L
            val total = prefs[KEY_TOTAL]?.takeIf { it > 0 }
            val running = prefs[KEY_RUNNING] ?: false
            Column(
                modifier = GlanceModifier.fillMaxSize().padding(16.dp),
                verticalAlignment = Alignment.Vertical.CenterVertically,
            ) {
                if (!running || fileName.isNullOrBlank()) {
                    Text(
                        text = "No active downloads",
                        style = TextStyle(fontWeight = FontWeight.Medium),
                    )
                } else {
                    Text(text = fileName, style = TextStyle(fontWeight = FontWeight.Bold))
                    if (total != null) {
                        LinearProgressIndicator(progress = downloaded.toFloat() / total.toFloat())
                        Text(text = "${downloaded / 1024} / ${total / 1024} KiB")
                    } else {
                        Text(text = "${downloaded / 1024} KiB downloaded")
                    }
                }
            }
        }
    }

    companion object {
        val KEY_FILE_NAME = stringPreferencesKey("widget_file_name")
        val KEY_DOWNLOADED = longPreferencesKey("widget_downloaded")
        val KEY_TOTAL = longPreferencesKey("widget_total")
        val KEY_RUNNING = booleanPreferencesKey("widget_running")
    }
}

class DownloadsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DownloadsWidget()
}

/** Writes the widget state and refreshes all widget instances. */
suspend fun updateWidgetState(context: Context, state: WidgetDownloadState) {
    // Gate fix 2026-11-28: Glance 1.2.0 has no receiver-class state
    // overload and no updateAll() — state is written per GlanceId and
    // each instance is refreshed with update().
    val widget = DownloadsWidget()
    val glanceIds = GlanceAppWidgetManager(context).getGlanceIds(DownloadsWidget::class.java)
    for (glanceId in glanceIds) {
        // mutablePreferencesOf replaces the whole state (the widget
        // only reads these four keys); no toMutablePreferences call —
        // that symbol does not exist in this DataStore version.
        updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { _ ->
            mutablePreferencesOf(
                DownloadsWidget.KEY_FILE_NAME to state.fileName,
                DownloadsWidget.KEY_DOWNLOADED to state.downloadedBytes,
                DownloadsWidget.KEY_TOTAL to (state.totalBytes ?: 0L),
                DownloadsWidget.KEY_RUNNING to state.isRunning,
            )
        }
        widget.update(context, glanceId)
    }
}

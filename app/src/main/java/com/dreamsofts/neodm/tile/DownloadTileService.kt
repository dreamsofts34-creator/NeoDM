package com.dreamsofts.neodm.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.quickaccess.QuickAccessActions
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Quick Settings tile (Phase 3.12, FR-3.12-04, contracts §12.2, T083).
 *
 * The label reflects the real state ("Pause all" while anything is
 * running, "Resume all" when paused rows wait, "NeoDM" otherwise);
 * a tap pauses all running downloads or resumes all paused ones,
 * through [DownloadCommands]. The tile refreshes its label every
 * time the system shows it ([onStartListening]) — it never polls.
 */
@AndroidEntryPoint
class DownloadTileService : TileService() {

    @Inject
    lateinit var commands: DownloadCommands

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartListening() {
        super.onStartListening()
        scope.launch {
            val summaries = commands.list().first()
            qsTile?.label = QuickAccessActions.tileLabel(summaries)
            qsTile?.state = if (summaries.any { it.status == com.dreamsofts.neodm.data.DownloadStatus.RUNNING }) {
                Tile.STATE_ACTIVE
            } else {
                Tile.STATE_INACTIVE
            }
            qsTile?.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val summaries = commands.list().first()
            QuickAccessActions.toggleAll(commands, summaries)
            val after = commands.list().first()
            qsTile?.label = QuickAccessActions.tileLabel(after)
            qsTile?.state = if (after.any { it.status == com.dreamsofts.neodm.data.DownloadStatus.RUNNING }) {
                Tile.STATE_ACTIVE
            } else {
                Tile.STATE_INACTIVE
            }
            qsTile?.updateTile()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

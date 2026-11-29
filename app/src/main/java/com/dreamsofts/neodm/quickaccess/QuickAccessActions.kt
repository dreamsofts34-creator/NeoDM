package com.dreamsofts.neodm.quickaccess

import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadSummary

/**
 * Tile / shortcut actions (Phase 3.12, FR-3.12-04, contracts §12.2, T083).
 *
 * Pure logic over live summaries, shared by the Quick Settings tile
 * and the "Pause all" shortcut: the label reflects the real state,
 * and a tap pauses every RUNNING download (flipping the label to
 * "Resume all") or resumes every PAUSED one when nothing is running.
 * All mutations go through [DownloadCommands] — the single UI write
 * path (contracts §8.2).
 */
object QuickAccessActions {
    fun tileLabel(summaries: List<DownloadSummary>): String {
        return when {
            summaries.any { it.status == DownloadStatus.RUNNING } -> "Pause all"
            summaries.any { it.status == DownloadStatus.PAUSED } -> "Resume all"
            else -> "NeoDM"
        }
    }

    suspend fun toggleAll(commands: DownloadCommands, summaries: List<DownloadSummary>) {
        val running = summaries.filter { it.status == DownloadStatus.RUNNING }
        if (running.isNotEmpty()) {
            running.forEach { commands.pause(it.id) }
            return
        }
        summaries.filter { it.status == DownloadStatus.PAUSED }
            .forEach { commands.resume(it.id) }
    }

    /** Pause every RUNNING download; never resumes anything (the "Pause all" shortcut). */
    suspend fun pauseAll(commands: DownloadCommands, summaries: List<DownloadSummary>) {
        summaries.filter { it.status == DownloadStatus.RUNNING }
            .forEach { commands.pause(it.id) }
    }
}

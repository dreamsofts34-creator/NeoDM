package com.dreamsofts.neodm.quickaccess

import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog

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
        val running = summaries.filter { it.status == DownloadStatus.RUNNING }
        // Sim run 5 (S02): the pause-all path emitted no log line at
        // all, so the tap time was estimated from Maestro cadence and
        // the hang was invisible in logcat — mirror the single-pause
        // probe (NeoViewModel.pause, "Pause requested id=…") with the
        // id set up front and one result line per id. This is the
        // shared choke point (ViewModel, "More" menu, tile), so every
        // bulk-pause caller is covered by these lines.
        NeoLog.i(LogTags.DOWNLOAD, "Pause-all requested ids=${running.map { it.id }}")
        running.forEach { summary ->
            runCatching { commands.pause(summary.id) }
                .onSuccess { NeoLog.i(LogTags.DOWNLOAD, "Pause-all paused id=${summary.id}") }
                .onFailure { NeoLog.e(LogTags.DOWNLOAD, "Pause-all failed id=${summary.id}: ${it.message}") }
        }
    }
}

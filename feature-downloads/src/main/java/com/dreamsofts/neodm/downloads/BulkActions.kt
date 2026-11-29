package com.dreamsofts.neodm.downloads

/**
 * Bulk actions (Phase 3.8, FR-3.8-04/05/06, contracts §8.4, T060/T061).
 *
 * The batching layer over a command surface: Start all / Pause all /
 * Remove all over a multi-select or a whole branch. The result is
 * always read back from Room by the caller (the UI re-reads the list
 * after the batch) — the batch itself never claims success from its
 * own calls.
 *
 * The command surface is the narrow part of `DownloadCommands` this
 * layer needs (`pause`/`resume`/`remove`); the screen wires it to the
 * real `DownloadCommands` (lane A T006) with a one-line adapter. The
 * engine-side effects (worker pause, file deletion) belong to the
 * command implementation; this layer owns only the batching and the
 * safety rules:
 *
 * - `remove` pauses a running download first (contracts §8.4) — the
 *   command implementation does that; this layer passes the ids
 *   through in the order given.
 * - Files are deleted only on explicit instruction: `deleteFiles`
 *   defaults to false, and the default Remove-all keeps files
 *   (FR-3.8-06).
 */
interface BulkCommandSurface {
    suspend fun pause(id: Long)
    suspend fun resume(id: Long)
    suspend fun remove(id: Long, deleteFiles: Boolean)
}

object BulkActions {
    suspend fun pauseAll(commands: BulkCommandSurface, ids: List<Long>) {
        for (id in ids) commands.pause(id)
    }

    suspend fun resumeAll(commands: BulkCommandSurface, ids: List<Long>) {
        for (id in ids) commands.resume(id)
    }

    /** `deleteFiles = false` by default: Remove-all keeps files (FR-3.8-06). */
    suspend fun removeAll(commands: BulkCommandSurface, ids: List<Long>, deleteFiles: Boolean = false) {
        for (id in ids) commands.remove(id, deleteFiles)
    }
}

/**
 * On-complete actions (FR-3.8-05): notify + open the file. Desktop
 * actions (shutdown/sleep) do not exist on Android and are never
 * offered. The open is a callback — the platform `Intent` lives in
 * the caller, never in this layer.
 */
object OnCompleteActions {
    /**
     * The URI to open for a finished download, or null (not finished,
     * or no file). The published MediaStore URI wins — the finished
     * file lives there (`Download/`); the pre-publish `destination`
     * path is the fallback when the row was never published.
     */
    fun fileToOpen(
        publishedUri: String?,
        destination: String?,
        status: com.dreamsofts.neodm.data.DownloadStatus,
    ): String? =
        if (status == com.dreamsofts.neodm.data.DownloadStatus.COMPLETED) {
            publishedUri ?: destination
        } else {
            null
        }
}

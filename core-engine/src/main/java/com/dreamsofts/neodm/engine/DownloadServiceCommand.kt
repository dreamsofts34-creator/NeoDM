package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore

/**
 * Spec 025 G2 (§11): the service command protocol — 1DM's
 * `DownloadService` intent-action set, re-implemented as an internal
 * command type in NeoDM's own code (not literal intent strings — ours,
 * same semantics). One protocol drives downloads for the UI, the
 * foreground service, and the scheduler, so no caller invents its own
 * start/pause/delete path.
 *
 * Deferred commands are explicit, not silent: torrent actions are
 * plan-only until the owner green-lights torrents (Batch M), the
 * userscript action waits for the userscript engine (Batch J), the
 * merge action waits for the A/V leg downloader below, and the
 * filename-cache action has no NeoDM equivalent (duplicate detection
 * is query-based, not a cache) — the dispatcher answers
 * [CommandResult.Unsupported] with the reason, never a silent no-op.
 */
sealed interface DownloadServiceCommand {

    /** Start the queued downloads (service start / boot auto-start). */
    data object AutoDownload : DownloadServiceCommand

    /** Start the listed downloads now, ignoring the retry backoff. */
    data class ForceDownloadList(val ids: List<Long>) : DownloadServiceCommand

    /** Start the whole download list (every QUEUED row). */
    data object DownloadList : DownloadServiceCommand

    /**
     * Merge the A/V legs of the listed downloads (video + audio into
     * one file). Waits for the A/V leg downloader — see
     * [CommandResult.Unsupported].
     */
    data class MergeFiles(val ids: List<Long>) : DownloadServiceCommand

    /** Pause the listed downloads (checkpoint + pause). */
    data class Pause(val ids: List<Long>) : DownloadServiceCommand

    /** Start / resume one download. */
    data class Download(val id: Long) : DownloadServiceCommand

    /**
     * Start a download captured by a userscript. Waits for the
     * userscript engine (Batch J) — see [CommandResult.Unsupported].
     */
    data class UserscriptDownload(val id: Long) : DownloadServiceCommand

    /** Start one download now, ignoring the retry backoff. */
    data class ForceDownload(val id: Long) : DownloadServiceCommand

    /** Delete the listed downloads (cancel + remove the row). */
    data class DeleteList(val ids: List<Long>) : DownloadServiceCommand

    /** Apply a torrent setting change. Torrent is plan-only (Batch M). */
    data object TorrentApplyChange : DownloadServiceCommand

    /** Drop the non-running torrents. Torrent is plan-only (Batch M). */
    data object RemoveNonRunningTorrents : DownloadServiceCommand

    /**
     * Drop a filename from the duplicate-check cache. NeoDM has no
     * filename cache (duplicate detection is query-based), so there
     * is nothing to drop — see [CommandResult.Unsupported].
     */
    data object RemoveFilenameFromCache : DownloadServiceCommand

    /**
     * A download row was inserted (e.g. by the browser capture) — the
     * service re-evaluates it: a QUEUED row starts through promotion,
     * anything else is left alone.
     */
    data class DownloadRowInserted(val id: Long) : DownloadServiceCommand

    /**
     * The Android DownloadManager finished a system download. The
     * dispatcher resolves the NeoDM row by the system id; the app-side
     * service then imports the file (the dispatcher cannot query
     * DownloadManager — it is engine code, not app code).
     */
    data class SystemDownloadComplete(val systemDownloadId: Long) : DownloadServiceCommand
}

/** The outcome of dispatching a [DownloadServiceCommand]. */
sealed interface CommandResult {
    /** The command ran (the started ids, when the command starts downloads). */
    data class Done(val startedIds: List<Long> = emptyList()) : CommandResult

    /**
     * The command is known but not built yet (torrent, userscripts,
     * A/V merge) or has no NeoDM equivalent (filename cache) — the
     * reason says which, so the caller can log it instead of guessing.
     */
    data class Unsupported(val reason: String) : CommandResult

    /** The command failed (the reason is the engine/repository error). */
    data class Failed(val reason: String) : CommandResult

    /**
     * The system download belongs to a NeoDM row — the app-side
     * service imports the file for this download id.
     */
    data class SystemDownload(val downloadId: Long) : CommandResult
}

/**
 * Dispatches [DownloadServiceCommand]s against the engine and the
 * repository. Every command is best-effort per id: one bad id never
 * blocks the rest of the list.
 */
class DownloadServiceCommandDispatcher(
    private val engine: DownloadEngine,
    private val repository: DownloadRepository,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    /**
     * Spec 025 §9.1 (re-audit R-5, 2026-12-03): the credential store
     * behind the row's session-cookie alias — the service delete path
     * removes the alias with the row, same as [DownloadCommands].
     * Null = no store wired (tests); the rows are still deleted.
     */
    private val credentialStore: CredentialStore? = null,
) {

    suspend fun dispatch(command: DownloadServiceCommand): CommandResult = when (command) {
        is DownloadServiceCommand.AutoDownload -> startQueued()
        is DownloadServiceCommand.DownloadList -> startQueued()
        is DownloadServiceCommand.ForceDownloadList -> forceStart(command.ids)
        is DownloadServiceCommand.ForceDownload -> forceStart(listOf(command.id))
        is DownloadServiceCommand.Download -> startOne(command.id)
        is DownloadServiceCommand.Pause -> pause(command.ids)
        is DownloadServiceCommand.DeleteList -> delete(command.ids)
        is DownloadServiceCommand.DownloadRowInserted -> startOne(command.id)
        is DownloadServiceCommand.SystemDownloadComplete -> systemDownload(command.systemDownloadId)
        is DownloadServiceCommand.MergeFiles -> CommandResult.Unsupported(
            "A/V merge waits for the A/V leg downloader (spec 025 G2) — " +
                "legs are not downloaded yet, so there is nothing to merge.",
        )
        is DownloadServiceCommand.UserscriptDownload -> CommandResult.Unsupported(
            "Userscript downloads wait for the userscript engine (Batch J).",
        )
        is DownloadServiceCommand.TorrentApplyChange -> CommandResult.Unsupported(
            "Torrent is plan-only until the owner green-lights it (Batch M).",
        )
        is DownloadServiceCommand.RemoveNonRunningTorrents -> CommandResult.Unsupported(
            "Torrent is plan-only until the owner green-lights it (Batch M).",
        )
        is DownloadServiceCommand.RemoveFilenameFromCache -> CommandResult.Unsupported(
            "NeoDM has no filename cache — duplicate detection is query-based, so there is nothing to drop.",
        )
    }

    /** Resume every QUEUED row (the auto-start set). */
    private suspend fun startQueued(): CommandResult {
        val started = mutableListOf<Long>()
        for (row in repository.getByStatus(DownloadStatus.QUEUED)) {
            runCatching { engine.resume(row.id) }.onSuccess { started += row.id }
        }
        return CommandResult.Done(started)
    }

    /** Resume one row through promotion (a no-op on terminal rows — see [DownloadEngine.resume]). */
    private suspend fun startOne(id: Long): CommandResult {
        repository.get(id) ?: return CommandResult.Failed("no download $id")
        return runCatching {
            engine.resume(id)
            CommandResult.Done(listOf(id))
        }.getOrElse { CommandResult.Failed(it.message ?: "resume failed for $id") }
    }

    /**
     * Force-start: the retry backoff is cleared first (retry count 0,
     * no next-retry time), then the row resumes. A force start never
     * revives a terminal row — the engine refuses those.
     */
    private suspend fun forceStart(ids: List<Long>): CommandResult {
        val started = mutableListOf<Long>()
        for (id in ids) {
            val row = repository.get(id) ?: continue
            if (DownloadStateMachine.isTerminal(row.status)) continue
            runCatching {
                repository.update(
                    row.copy(retryCount = 0, nextRetryAt = null, updatedAt = nowMs()),
                )
                engine.resume(id)
                started += id
            }
        }
        return CommandResult.Done(started)
    }

    private suspend fun pause(ids: List<Long>): CommandResult {
        for (id in ids) runCatching { engine.pause(id) }
        return CommandResult.Done()
    }

    /**
     * Delete: cancel first (a running worker checkpoints + deletes its
     * `.part`), then remove the row — the repository is the single
     * funnel, so the resume record and the hash-index row are pruned
     * with it.
     */
    private suspend fun delete(ids: List<Long>): CommandResult {
        for (id in ids) {
            // Spec 025 §9.1 (re-audit R-5, 2026-12-03): read the row
            // first — its session-cookie alias dies with it (one
            // `browser-cookie-<uuid>` per row, minted at enqueue; no
            // other row shares it). Best-effort, never fails the
            // delete; FTP / proxy refs are user-owned shared
            // credentials and are left alone.
            val cookieRef = runCatching { repository.get(id) }.getOrNull()?.cookieRef
            runCatching { engine.cancel(id) }
            runCatching { repository.delete(id) }
            cookieRef?.takeIf { it.isNotBlank() }?.let { alias ->
                runCatching { credentialStore?.remove(CredentialRef(alias)) }
            }
        }
        return CommandResult.Done()
    }

    private suspend fun systemDownload(systemDownloadId: Long): CommandResult {
        val row = repository.getBySystemDownloadId(systemDownloadId)
            ?: return CommandResult.Done()
        return CommandResult.SystemDownload(row.id)
    }
}

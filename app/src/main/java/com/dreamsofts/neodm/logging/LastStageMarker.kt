package com.dreamsofts.neodm.logging

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Persistent "last stage" marker (phone verdict #3, Bug A — Lane B).
 *
 * The Debug-logs export after a tab-load crash was empty of the
 * crash context: [NeoLog]'s buffer dies with the process, and the
 * rotating file is only replayed into the buffer at init — but the
 * *stage* the tab was in when the process died was never written
 * anywhere durable at all. This marker closes that half of the gap:
 * Lane A records every tab-load stage here, and the next start can
 * always name the last stage, even if the log replay missed it.
 *
 * Pattern reuse ([SafeMode]): a marker file is the only crash
 * detector that survives the crash itself — an in-memory value
 * would die with the process. Same rules as SafeMode's marker:
 * synchronous file IO on the calling thread, `runCatching`-
 * guarded so a write failure can never throw, no coroutines, no
 * `apply()` (an async write may never land before a native crash
 * or LMK kill).
 *
 * File: `filesDir/logs/neodm-last-stage.txt` — the same dir
 * [NeoLog] uses, so [record] works after `NeoLog.init(context)`
 * with no extra init call. One line, overwritten on every record:
 * `yyyy-MM-dd HH:mm:ss.SSS stage=<stage> tab=<tabId> url=<host>`
 * (host only — never query/path; callers pass
 * [NeoLog.hostOf] of the URL).
 */
object LastStageMarker {
    internal const val MARKER_FILE_NAME = "neodm-last-stage.txt"

    private val lock = Any()
    private val timestampFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    /** The marker file for a [Context] (the `logs/` dir under its filesDir). */
    fun file(context: Context): File = File(File(context.filesDir, "logs"), MARKER_FILE_NAME)

    /** The marker file [NeoLog] was initialised with, or null before init. */
    internal fun currentFile(): File? = NeoLog.logsDir()?.let { File(it, MARKER_FILE_NAME) }

    /**
     * Records the tab-load stage, synchronously overwriting the
     * marker file with a single line. Only the latest stage
     * survives — that is the point: the line names where the tab
     * was when the process died. The write is a
     * `FileOutputStream` + `fd.sync()` under a lock, so the bytes
     * are on disk before this returns; a native crash or LMK kill
     * immediately after cannot lose it. Never throws.
     */
    fun record(stage: String, tabId: Long, host: String) {
        val file = currentFile() ?: return
        val safeStage = stage.replace('\n', ' ').replace('\r', ' ').trim()
        val safeHost = host.replace('\n', ' ').replace('\r', ' ').trim()
        val now = Instant.ofEpochMilli(System.currentTimeMillis())
            .atZone(ZoneId.systemDefault()).format(timestampFormatter)
        val line = "$now stage=$safeStage tab=$tabId url=$safeHost"
        synchronized(lock) {
            runCatching {
                file.parentFile?.mkdirs()
                FileOutputStream(file, false).use { out ->
                    out.write(line.toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
            }
        }
    }

    /**
     * The marker's single line, or null when nothing was ever
     * recorded (or the file is unreadable). Never throws.
     */
    fun readLast(): String? = synchronized(lock) {
        runCatching {
            currentFile()?.takeIf { it.exists() }
                ?.readText(Charsets.UTF_8)
                ?.lines()?.firstOrNull { it.isNotBlank() }?.trim()
        }.getOrNull()
    }
}

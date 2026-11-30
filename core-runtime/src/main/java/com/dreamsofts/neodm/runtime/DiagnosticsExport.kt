package com.dreamsofts.neodm.runtime

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What self-healing cannot do (Phase 2.12, T092/T094, FR-1211,
 * SC-12.5). The honest-limits note shown on the Self-heal activity
 * screen — healing is never presented as able to fix these, and the
 * screen says so plainly instead of pretending.
 *
 * Kept as a constant in `:core-runtime` (not only in the screen) so
 * the unit test can assert the note names every limit the spec lists.
 */
object HonestLimits {
    const val TEXT: String =
        "Self-heal cannot fix everything. It cannot recover downloads after an OS force-stop, " +
            "it cannot run while the phone is in Doze, it cannot repair bad storage hardware, " +
            "and it cannot fix wrong credentials — those need you to act. " +
            "What it does: it retries a stalled download step by step, rebuilds a corrupt " +
            "database from its journal snapshot, and resumes a download when disk space returns."
}

/** One HealLog row, as the diagnostics export carries it (already redacted at write time). */
data class HealLogExportEntry(
    val ts: Long,
    val module: String,
    val event: String,
    val action: String?,
    val outcome: String?,
)

/**
 * Redacted diagnostics export (Phase 2.12, T092/T094, contracts §8.8,
 * FR-1210, SC-12.5).
 *
 * Writes a zip with the HealLog (newest first), module health, the
 * honest-limits note, and caller-supplied app info. Every value is
 * re-redacted with [HealLog.redact] on the way out — the write-time
 * redaction is the mechanism, this is the backstop — so the zip can
 * never contain a URL, credential, token, cookie, or query-token.
 * No cloud upload: the file is written to app-private storage and
 * the user chooses what to do with it.
 */
object DiagnosticsExport {
    const val HEAL_LOG_ENTRY_NAME: String = "heal_log.txt"
    const val MODULES_ENTRY_NAME: String = "modules.txt"
    const val LIMITS_ENTRY_NAME: String = "honest_limits.txt"
    const val APP_INFO_ENTRY_NAME: String = "app_info.txt"

    /**
     * Writes the zip to [outputFile] (overwritten when present) and
     * returns it. [healEntries] must already be newest-first (the
     * screen reads `HealLogDao.observeRecent`); [moduleLines] are
     * `module: health (reason)` lines; [appInfo] is free text about
     * the build (version, device tier — never a secret).
     */
    fun export(
        outputFile: File,
        healEntries: List<HealLogExportEntry>,
        moduleLines: List<String>,
        appInfo: String,
    ): File {
        val healText = buildString {
            for (entry in healEntries) {
                append(HealLog.redact(entry.ts.toString()))
                append(" | ")
                append(HealLog.redact(entry.module))
                append(" | ")
                append(HealLog.redact(entry.event))
                append(" | ")
                append(HealLog.redact(entry.action ?: ""))
                append(" | ")
                append(HealLog.redact(entry.outcome ?: ""))
                append('\n')
            }
        }
        val moduleText = moduleLines.joinToString("\n") { HealLog.redact(it) }
        val entries = mapOf(
            HEAL_LOG_ENTRY_NAME to healText,
            MODULES_ENTRY_NAME to moduleText,
            LIMITS_ENTRY_NAME to HonestLimits.TEXT,
            APP_INFO_ENTRY_NAME to HealLog.redact(appInfo),
        )
        outputFile.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(outputFile)).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return outputFile
    }
}

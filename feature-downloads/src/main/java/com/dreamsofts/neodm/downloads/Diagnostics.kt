package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.HealLogEntity

/**
 * Diagnostics helpers (Phase 3.9, FR-3.9-06, contracts §9.5, T067a/T068a).
 *
 * Pure functions over the HealLog: the latest-rebuild line and the
 * diagnostics export. The Doctor logs a rebuild as
 * `("core-runtime", "DB_REBUILD", "REBUILD_FROM_SNAPSHOT",
 * "RECOVERED: N restored")` — the line parses that count; anything
 * else ("FAILED: …", "SKIPPED: …") is not a rebuild and the line
 * falls back to "No rebuilds" when no successful rebuild exists.
 *
 * The export contains no secret: HealLog columns never hold URLs,
 * tokens, or cookies by the write-path rule (see `HealLogEntity`),
 * and the exporter additionally redacts any `key=value` secret
 * pattern as defense-in-depth.
 */
/**
 * The latest rebuild state from the Doctor/HealLog. The screen
 * formats it via string resources; the export formats it as a plain
 * English log line (diagnostic files are logs, not UI copy).
 */
sealed interface RebuildLine {
    data object None : RebuildLine
    data class Rebuilt(val restored: Int) : RebuildLine
}

object Diagnostics {
    /** The latest rebuild, or [RebuildLine.None]. */
    fun latestRebuildLine(entries: List<HealLogEntity>): RebuildLine {
        val rebuilt = entries
            .filter { it.event == "DB_REBUILD" }
            .maxByOrNull { it.ts }
        val outcome = rebuilt?.outcome
        if (outcome != null && outcome.startsWith("RECOVERED: ")) {
            val count = outcome.removePrefix("RECOVERED: ")
                .substringBefore(" restored").toIntOrNull()
            if (count != null) return RebuildLine.Rebuilt(count)
        }
        return RebuildLine.None
    }

    private val SECRET_PATTERN =
        Regex("""(?i)(password|token|secret|api[_-]?key|credential)\s*=\s*\S+""")

    /** Redacts any secret-looking `key=value` pair in [text]. */
    fun redactSecrets(text: String): String =
        SECRET_PATTERN.replace(text, "$1=[redacted]")

    /**
     * The diagnostics export text: app version, the rebuild line, and
     * the HealLog summary newest first (at most 100 rows). No credential
     * value can appear — the columns never hold one, and the text is
     * redacted before it is returned.
     */
    fun buildExport(appVersion: String, entries: List<HealLogEntity>): String {
        val lines = StringBuilder()
        lines.appendLine("NeoDM diagnostics")
        lines.appendLine("Version: $appVersion")
        when (val line = latestRebuildLine(entries)) {
            is RebuildLine.Rebuilt -> lines.appendLine("Database rebuilt — ${line.restored} downloads restored")
            RebuildLine.None -> lines.appendLine("No rebuilds")
        }
        lines.appendLine("Heal log (newest first):")
        entries.sortedByDescending { it.ts }.take(100).forEach { entry ->
            lines.appendLine(
                "${entry.ts} ${entry.module} ${entry.event} " +
                    "${entry.action ?: "-"} ${entry.outcome ?: "-"}",
            )
        }
        return redactSecrets(lines.toString())
    }
}

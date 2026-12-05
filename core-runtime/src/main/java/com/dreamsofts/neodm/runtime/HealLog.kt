package com.dreamsofts.neodm.runtime

/**
 * Sink for heal-log entries (the Room-backed implementation lives in
 * `:core-data`'s [com.dreamsofts.neodm.data.DataModule]; `:core-runtime`
 * must not depend on `:core-data`). Kept as a `fun interface` so the
 * engine and tests can substitute a recording fake.
 */
fun interface HealLogSink {
    suspend fun write(module: String, event: String, action: String?, outcome: String?)
}

/**
 * Sink for redacted diagnostic lines into the app's exportable log
 * (NeoLog). `:core-runtime` cannot depend on `:app`, so the binding
 * is an Optional following the existing `Optional<HealLogSink>` +
 * `RuntimeOptionalModule @BindsOptionalOf` pattern — `:app`'s
 * `AppModule` provides the sink (`NeoLog.i`), `:core-runtime` only
 * declares it. Engine-power fix 2026-12-05: `logDiagnostic` used to
 * write to logcat ONLY, so the CI-fix-38 A/B/C advanced logs (pause
 * offset, Range/206 vs 200, segment plan, multithreading decision)
 * never reached the owner's Debug export — the phone log proved it
 * (verdict #4: the export had no engine lines at all). The export
 * sink closes that gap: every diagnostic line now lands in NeoLog
 * (buffer + rotating file + export) as well as logcat.
 */
fun interface HealLogExportSink {
    fun export(tag: String, message: String)
}

/**
 * Redacted ring-buffer writer (data-model.md `heal_log`, FR-039,
 * FR-1208, FR-1210).
 *
 * Phase 2.12 (T093): the Room-backed ring buffer is the
 * implementation — the sink is `:core-data`'s [HealLogDao] via
 * [com.dreamsofts.neodm.data.DataModule] (`insertAndPrune`, newest
 * 500 rows kept), and every heal in the chaos set is written here
 * with module, failure, action, and outcome. The `heal_log` table
 * exists since schema v1 (nullable `action`/`outcome`) — the
 * data-model §1.3 premise of a "new table, NOT NULL action/outcome"
 * is wrong, so no migration creates the table; the ring-buffer
 * behaviour is what this phase owns.
 *
 * Redaction is a write-path rule: URLs (and anything that looks like a
 * credential-bearing query string) are scrubbed before the entry reaches
 * the sink, so no URL, token, or cookie can ever land in `heal_log`.
 *
 * CI-fix-30 (F09): [logcat] is the logcat mirror for diagnostics the
 * Room ring buffer cannot prove — the probe/transfer request/response
 * lines (HTTP status + UA presence, never URLs/cookies) that let the
 * next E2E run prove the exact transport status from logcat. It is a
 * plain lambda (not `android.util.Log`) so the engine stays JVM-safe:
 * unit tests pass null and the call no-ops. Production wires it to
 * `Log.i` in [com.dreamsofts.neodm.runtime.RuntimeModule].
 *
 * Engine-power (2026-12-05): [exportLog] is the same lines into the
 * app's exportable log (production `:app` → NeoLog). Logcat alone was
 * not enough — the owner's phone Debug export contains only NeoLog
 * lines, so the CI-fix-38 A/B/C diagnostics never reached him.
 * Same plain-lambda shape, same never-throws contract.
 */
class HealLog(
    /** Null in tests / before the database exists: writes are dropped, never crash. */
    private val sink: HealLogSink?,
    /** Null in tests: diagnostic lines are dropped, never crash. */
    private val logcat: ((tag: String, message: String) -> Unit)? = null,
    /**
     * Null in tests / before the app binds it: diagnostic lines go to
     * logcat only. When bound (`:app` → NeoLog), every diagnostic
     * line is ALSO written to the exportable log. Engine-power fix
     * 2026-12-05.
     */
    private val exportLog: ((tag: String, message: String) -> Unit)? = null,
) {
    suspend fun log(module: String, event: String, action: String?, outcome: String?) {
        val target = sink ?: return
        try {
            target.write(module, redact(event), action?.let { redact(it) }, outcome?.let { redact(it) })
        } catch (_: Exception) {
            // Heal-log writes never throw.
        }
    }

    /**
     * A redacted diagnostic line to logcat AND to the exportable log
     * (when the export sink is bound — production `:app` → NeoLog,
     * so the owner's Debug export carries the engine's pause/resume
     * offsets, Range/206 vs 200, segment plan and multithreading
     * decision). Never Room. Callers must already have redacted the
     * message; this is a second [redact] pass as defence in depth.
     * Each target is guarded separately: a throwing logcat never
     * blocks the export, a throwing export never blocks logcat.
     * Never throws.
     */
    fun logDiagnostic(tag: String, message: String) {
        if (logcat == null && exportLog == null) return
        val safe = redact(message)
        logcat?.let { target ->
            try {
                target(tag, safe)
            } catch (_: Exception) {
                // Diagnostic logging never throws.
            }
        }
        exportLog?.let { target ->
            try {
                target(tag, safe)
            } catch (_: Exception) {
                // Diagnostic logging never throws.
            }
        }
    }

    companion object {
        private val URL_REGEX = Regex("https?://\\S+")
        private val TOKEN_PARAM_REGEX =
            Regex("(?i)(sig|token|key|secret|password|cookie|auth)=[^&\\s]*")

        /** Visible for tests: scrub URLs and credential-bearing parameters. */
        fun redact(text: String): String {
            var out = URL_REGEX.replace(text, "[redacted-url]")
            out = TOKEN_PARAM_REGEX.replace(out, "$1=[redacted]")
            return out
        }
    }
}

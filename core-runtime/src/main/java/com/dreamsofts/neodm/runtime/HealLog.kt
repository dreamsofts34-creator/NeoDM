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
 */
class HealLog(
    /** Null in tests / before the database exists: writes are dropped, never crash. */
    private val sink: HealLogSink?,
    /** Null in tests: diagnostic lines are dropped, never crash. */
    private val logcat: ((tag: String, message: String) -> Unit)? = null,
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
     * A redacted diagnostic line to logcat only (never Room): HTTP
     * status + UA presence, never URLs, cookies, or tokens. Callers
     * must already have redacted the message; this is a second
     * [redact] pass as defence in depth. Never throws.
     */
    fun logDiagnostic(tag: String, message: String) {
        val target = logcat ?: return
        try {
            target(tag, redact(message))
        } catch (_: Exception) {
            // Diagnostic logging never throws.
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

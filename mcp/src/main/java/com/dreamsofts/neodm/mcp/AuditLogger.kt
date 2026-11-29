package com.dreamsofts.neodm.mcp

/**
 * Phase 7 (D7-9, contracts §6.3): the audit-log seam.
 *
 * Every AI action is recorded: tool name, caller id, outcome, and
 * (on failure) the error. The log is implemented by Lane 7B
 * (Chunk 7) as the `audit_log` Room table (500-row ring).
 *
 * v1.2 carries NO arguments in the entry — a deliberate exclusion:
 * argument values can carry URL query tokens (G-15), and the action
 * record (tool + caller + outcome) is what the audit needs. The
 * seam can grow a redacted-args field later if the owner asks.
 *
 * Logging must never break the call (spec §7.8): an implementation
 * MUST NOT throw from [log], and the registry additionally wraps
 * every log call in `runCatching`.
 */
enum class AuditOutcome {
    ALLOWED,
    DENIED,
    FAILED,
}

data class AuditEntry(
    val tool: String,
    val callerId: String,
    val outcome: AuditOutcome,
    val error: String? = null,
    val atMs: Long,
)

fun interface AuditLogger {
    /** Best-effort: must never throw. */
    fun log(entry: AuditEntry)
}

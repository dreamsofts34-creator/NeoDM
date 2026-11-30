package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.data.AuditLogDao
import com.dreamsofts.neodm.data.AuditLogEntity
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Phase 7.8 (T073, spec FR-771/FR-772/FR-776, contracts §13): the
 * audit-log writer — the real implementation behind the [AuditLogger]
 * seam (Chunk 6 bound a no-op placeholder).
 *
 * Every AI action writes one `audit_log` row (tool, redacted args,
 * outcome, timestamp) through [AuditLogDao.insertAndPrune] — the
 * 500-row ring. The write is fire-and-forget on [scope]: [log]
 * never throws and never blocks the call (FR-776). A failed write is
 * counted ([failedWrites], shown in the audit-log screen as "N
 * writes failed"), never thrown — the same rule as HealLog.
 *
 * FR-771 NOTE (args): the Chunk 6 seam ([AuditEntry]) carries NO
 * arguments — a deliberate 7A exclusion (URL query tokens, G-15).
 * This writer therefore stores `argsRedacted = "{}"` today (the
 * entity's documented no-safe-args value). [redactArgs] is the
 * proven, unit-tested redactor for the follow-up: when the registry
 * forwards raw args, the writer stores `redactArgs(args)` instead
 * of `"{}"` — a 3-line change (`AuditEntry.argsRedacted` + the
 * registry's `auditSafe` forwarding args). No second audit store
 * ever (§13.9).
 */
class RoomAuditLogger(
    private val dao: AuditLogDao,
    private val scope: CoroutineScope,
) : AuditLogger {

    private val failedWritesCounter = AtomicInteger(0)

    /** Failed audit writes (counted, never thrown). */
    val failedWrites: Int get() = failedWritesCounter.get()

    override fun log(entry: AuditEntry) {
        scope.launch {
            runCatching {
                dao.insertAndPrune(
                    AuditLogEntity(
                        ts = entry.atMs,
                        callerId = entry.callerId,
                        tool = entry.tool,
                        // No args reach this writer through the v1.2
                        // seam — see the class KDoc (FR-771 note).
                        argsRedacted = "{}",
                        outcome = when (entry.outcome) {
                            AuditOutcome.ALLOWED -> "OK"
                            AuditOutcome.DENIED ->
                                "REFUSED:" + sanitizeReason(entry.error)

                            AuditOutcome.FAILED ->
                                "ERROR:" + sanitizeReason(entry.error)
                        },
                    ),
                )
            }.onFailure { failedWritesCounter.incrementAndGet() }
        }
    }

    companion object {
        private const val MAX_REASON_LENGTH = 200

        /** Keys whose VALUES are credentials and must never be logged. */
        private val CREDENTIAL_KEY_REGEX =
            Regex("(?i)(token|api[_-]?key|secret|pass(word|wd)?|auth|cookie|credential)")

        /**
         * A URL with the path/query/fragment stripped to scheme+host.
         * Group 1 is the safe prefix; everything after it is dropped.
         */
        private val URL_REGEX =
            Regex("((?:https?|ftps?)://[^/\\s?#]+)[^\\s]*")

        /** `token = <value>` / `password: <value>` — mask the value. */
        private val CREDENTIAL_VALUE_REGEX =
            Regex("(?i)(token|api[_-]?key|secret|pass(word|wd)?|auth|cookie)(\\s*[:=]\\s*)[^\\s,;]+")

        /**
         * Redacts call arguments for the audit row (FR-772): the
         * returned JSON keeps safe scalars (ids, counts, plain
         * strings) and drops what must never be logged — credential-
         * named keys become `"[redacted]"`, URLs are reduced to
         * scheme+host, nested objects recurse one level, arrays
         * collapse to `"[N items]"`. Returns `"{}"` when nothing is
         * safe. Pure and unit-tested (McpAuditTest).
         */
        fun redactArgs(args: JsonObject): String {
            val redacted = buildJsonObject {
                for ((key, value) in args) {
                    put(key, redactValue(key, value, depth = 0))
                }
            }
            return Json.encodeToString(JsonObject.serializer(), redacted)
        }

        private fun redactValue(key: String, value: JsonElement, depth: Int): JsonElement {
            if (CREDENTIAL_KEY_REGEX.containsMatchIn(key)) {
                return JsonPrimitive("[redacted]")
            }
            return when (value) {
                is JsonPrimitive -> {
                    if (value.isString) {
                        JsonPrimitive(URL_REGEX.replace(value.content, "$1"))
                    } else {
                        value
                    }
                }

                is JsonObject -> {
                    if (depth >= 1) {
                        JsonPrimitive("[object]")
                    } else {
                        buildJsonObject {
                            for ((nestedKey, nestedValue) in value) {
                                put(nestedKey, redactValue(nestedKey, nestedValue, depth + 1))
                            }
                        }
                    }
                }

                is JsonArray -> JsonPrimitive("[${value.size} items]")
                else -> JsonNull
            }
        }

        /**
         * Sanitizes a refusal/error reason for the outcome column:
         * single line, URLs reduced to scheme+host, credential
         * values masked, capped at [MAX_REASON_LENGTH]. A blank
         * reason becomes `"unknown"`.
         */
        fun sanitizeReason(reason: String?): String {
            if (reason.isNullOrBlank()) return "unknown"
            var text = reason.replace(Regex("\\s+"), " ").trim()
            text = URL_REGEX.replace(text, "$1")
            text = CREDENTIAL_VALUE_REGEX.replace(text, "$1$2$3[redacted]")
            return text.take(MAX_REASON_LENGTH)
        }
    }
}

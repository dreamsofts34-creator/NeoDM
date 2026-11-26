package com.dreamsofts.neodm.harness

import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * One request-log entry (FR-005, data-model.md §4). One entry per HTTP
 * request received, including `__harness` requests and aborted/partial
 * responses (`bytesServed` is the bytes actually written).
 */
data class LogEntry(
    val sequence: Long,
    val timestamp: Instant,
    val method: String,
    /** Path + query, verbatim except the `sig` value, which is redacted. */
    val path: String,
    val range: String?,
    val status: Int,
    val bytesServed: Long,
    /** Scenario name, or null for `__harness` / unknown paths. */
    val scenario: String?,
)

/**
 * In-memory request log (research.md Decision 10): a
 * `ConcurrentLinkedQueue` capped at 100,000 entries (oldest dropped first,
 * so a long soak run cannot grow memory unboundedly) with a monotonic
 * `sequence` from 1 (`AtomicLong`). Read paths: `GET /__harness/log`
 * (JSON array) and the in-process `logSnapshot()` — same data, same order.
 * No reset endpoint: tests slice by sequence number / path.
 */
class RequestLog {

    companion object {
        const val MAX_ENTRIES = 100_000

        /** The `sig` query value of signed URLs is redacted before logging. */
        fun redactSig(path: String): String =
            path.replace(Regex("([?&]sig=)[^&]*"), "$1<redacted>")

        fun jsonString(value: String): String {
            val sb = StringBuilder(value.length + 2)
            sb.append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    '\b' -> sb.append("\\b")
                    '' -> sb.append("\\f")
                    else -> {
                        if (ch.code < 0x20) sb.append("\\u%04x".format(ch.code))
                        else sb.append(ch)
                    }
                }
            }
            sb.append('"')
            return sb.toString()
        }
    }

    private val queue = ConcurrentLinkedQueue<LogEntry>()
    private val sequence = AtomicLong(0)

    fun add(
        method: String,
        path: String,
        range: String?,
        status: Int,
        bytesServed: Long,
        scenario: String?,
    ): LogEntry {
        val entry = LogEntry(
            sequence = sequence.incrementAndGet(),
            timestamp = Instant.now(),
            method = method,
            path = redactSig(path),
            range = range,
            status = status,
            bytesServed = bytesServed,
            scenario = scenario,
        )
        queue.add(entry)
        while (queue.size > MAX_ENTRIES) queue.poll()
        return entry
    }

    /** Entries in sequence order. */
    fun snapshot(): List<LogEntry> = queue.toList()

    /** JSON array of entries, in sequence order (contracts/http-api.md §2). */
    fun toJson(entries: List<LogEntry> = snapshot()): String {
        val sb = StringBuilder()
        sb.append('[')
        for ((index, e) in entries.withIndex()) {
            if (index > 0) sb.append(',')
            sb.append('{')
            sb.append("\"sequence\":").append(e.sequence).append(',')
            sb.append("\"timestamp\":").append(jsonString(e.timestamp.toString())).append(',')
            sb.append("\"method\":").append(jsonString(e.method)).append(',')
            sb.append("\"path\":").append(jsonString(e.path)).append(',')
            sb.append("\"range\":").append(e.range?.let { jsonString(it) } ?: "null").append(',')
            sb.append("\"status\":").append(e.status).append(',')
            sb.append("\"bytesServed\":").append(e.bytesServed).append(',')
            sb.append("\"scenario\":").append(e.scenario?.let { jsonString(it) } ?: "null")
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }
}

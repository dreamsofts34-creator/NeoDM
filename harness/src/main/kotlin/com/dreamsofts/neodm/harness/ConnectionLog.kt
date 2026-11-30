package com.dreamsofts.neodm.harness

import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * One TCP-accept entry (FR-030, contract `harness-connection-log`):
 * distinct remote ports == distinct TCP connections, which is what
 * SC-003 counts. The negotiated protocol is deliberately NOT recorded
 * (the N+1 + RequestLog cross-check proves the probe instead — see the
 * contract); the listener label is what tests slice on.
 */
data class ConnectionEntry(
    val sequence: Long,
    val acceptedAt: Instant,
    /** Remote (client) TCP port — distinct ports == distinct connections. */
    val remotePort: Int,
    /** Which listener accepted it: "http" | "https" | "h2" | "tls-both". */
    val listener: String,
)

/**
 * In-memory connection log: same pattern as [RequestLog] — a
 * `ConcurrentLinkedQueue` capped at 100,000 entries (oldest dropped first,
 * so a long soak run cannot grow memory unboundedly) with a monotonic
 * `sequence` from 1 (`AtomicLong`). Read paths: `GET
 * /__harness/connections` (JSON array) and the in-process
 * `connectionsSnapshot()` — same data, same order. No reset endpoint:
 * tests slice by sequence number.
 *
 * Raw-Netty listeners record in `ChannelInitializer.initChannel`,
 * before ALPN — so connections that die in the handshake are still
 * counted. The Ktor listeners (http/https) expose no accept hook, so
 * they record at the first request on each connection instead (channel
 * attribute dedupes keep-alive requests) — see `HarnessServer`.
 */
class ConnectionLog {

    companion object {
        const val MAX_ENTRIES = 100_000
    }

    private val queue = ConcurrentLinkedQueue<ConnectionEntry>()
    private val sequence = AtomicLong(0)

    fun add(remotePort: Int, listener: String): ConnectionEntry {
        val entry = ConnectionEntry(
            sequence = sequence.incrementAndGet(),
            acceptedAt = Instant.now(),
            remotePort = remotePort,
            listener = listener,
        )
        queue.add(entry)
        while (queue.size > MAX_ENTRIES) queue.poll()
        return entry
    }

    /** Entries in sequence order. */
    fun snapshot(): List<ConnectionEntry> = queue.toList()

    /** JSON array of entries, in sequence order (contracts/http-api.md §2 style). */
    fun toJson(entries: List<ConnectionEntry> = snapshot()): String {
        val sb = StringBuilder()
        sb.append('[')
        for ((index, e) in entries.withIndex()) {
            if (index > 0) sb.append(',')
            sb.append('{')
            sb.append("\"sequence\":").append(e.sequence).append(',')
            sb.append("\"acceptedAt\":").append(RequestLog.jsonString(e.acceptedAt.toString())).append(',')
            sb.append("\"remotePort\":").append(e.remotePort).append(',')
            sb.append("\"listener\":").append(RequestLog.jsonString(e.listener))
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }
}

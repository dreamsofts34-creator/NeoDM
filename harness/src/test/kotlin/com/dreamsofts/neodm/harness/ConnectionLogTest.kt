package com.dreamsofts.neodm.harness

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Connection-log test (T011, FR-030, contract `harness-connection-log`):
 * `ConnectionLog` records TCP accepts with listener + remote port +
 * sequence, in sequence order, and `toJson` emits the same fields;
 * `GET /__harness/connections` returns the same data as the in-process
 * `connectionsSnapshot()`.
 *
 * Listener labels: "http" | "https" | "h2" (h2-only) | "tls-both".
 * Distinct remote ports == distinct TCP connections — this is the
 * SC-003 proof instrument.
 */
class ConnectionLogTest : HarnessTestBase() {

    @Test
    fun `connection log records accepts in sequence order with listener and remote port`() {
        val log = ConnectionLog()
        val first = log.add(remotePort = 54321, listener = "http")
        val second = log.add(remotePort = 54322, listener = "tls-both")

        assertEquals(1L, first.sequence)
        assertEquals("http", first.listener)
        assertEquals(54321, first.remotePort)
        assertEquals(2L, second.sequence)
        assertEquals("tls-both", second.listener)
        assertEquals(54322, second.remotePort)

        val snapshot = log.snapshot()
        assertEquals(listOf(first, second), snapshot)

        val json = log.toJson()
        for (field in listOf("sequence", "acceptedAt", "remotePort", "listener")) {
            assertTrue("connection JSON is missing field $field", json.contains("\"$field\""))
        }
        assertTrue(json.contains("\"sequence\":1"))
        assertTrue(json.contains("\"listener\":\"http\""))
        assertTrue(json.contains("\"remotePort\":54321"))
        assertTrue(json.contains("\"listener\":\"tls-both\""))
    }

    @Test
    fun `connection log caps at 100000 entries dropping the oldest first`() {
        val log = ConnectionLog()
        for (port in 1..(ConnectionLog.MAX_ENTRIES + 1)) {
            log.add(remotePort = port, listener = "http")
        }
        val snapshot = log.snapshot()
        assertEquals(ConnectionLog.MAX_ENTRIES, snapshot.size)
        // The oldest entry (sequence 1) was dropped; the newest is kept.
        assertEquals(2L, snapshot.first().sequence)
        assertEquals(ConnectionLog.MAX_ENTRIES + 1L, snapshot.last().sequence)
        assertEquals(2, snapshot.first().remotePort)
    }

    @Test
    fun `connections endpoint returns the accepts of the cleartext listener`() {
        // One real request over the cleartext listener: its TCP accept
        // must be recorded before the response is served.
        httpClient.newCall(Request.Builder().url(httpUrl("/range-ok/file.bin")).build())
            .execute().use { it.body.bytes() }

        val json = httpClient.newCall(
            Request.Builder().url(httpUrl("/__harness/connections")).build(),
        ).execute().use { response ->
            assertEquals(200, response.code)
            response.body.string()
        }

        for (field in listOf("sequence", "acceptedAt", "remotePort", "listener")) {
            assertTrue("connections JSON is missing field $field", json.contains("\"$field\""))
        }
        assertTrue(json.contains("\"listener\":\"http\""))

        // The in-process snapshot holds the same data in the same order.
        // Accepts are recorded at TCP-accept time, so the entry exists by
        // the time the client read the body — poll defensively anyway.
        val snapshot = awaitConnectionEntries(1)
        assertTrue(snapshot.isNotEmpty())
        assertEquals(1L, snapshot.first().sequence)
        assertEquals("http", snapshot.first().listener)
        assertTrue(snapshot.first().remotePort > 0)
        assertEquals(
            Regex("\"sequence\":\\s*(\\d+)").findAll(json).map { it.groupValues[1].toLong() }.toList(),
            snapshot.map { it.sequence },
        )
    }

    /** Waits until the in-process connection log holds at least [count] entries. */
    private fun awaitConnectionEntries(count: Int, timeoutMs: Long = 5000): List<ConnectionEntry> {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val snapshot = server.connectionsSnapshot()
            if (snapshot.size >= count) return snapshot
            if (System.nanoTime() > deadline) return snapshot
            Thread.sleep(25)
        }
    }
}

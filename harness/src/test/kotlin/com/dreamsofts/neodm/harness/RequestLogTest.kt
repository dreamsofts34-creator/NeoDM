package com.dreamsofts.neodm.harness

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Log-API test (T031, FR-005): `GET /__harness/log` returns a JSON array
 * in sequence order with all fields from data-model.md §4; the in-process
 * `logSnapshot()` returns the same data in the same order; `sig` values
 * are redacted; every request is logged, including failed/partial ones.
 */
class RequestLogTest : HarnessTestBase() {

    private fun extractJsonString(body: String, key: String): String? =
        Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)

    @Test
    fun `log endpoint returns every request in sequence order with all fields`() {
        httpClient.newCall(Request.Builder().url(httpUrl("/range-ok/file.bin")).build())
            .execute().use { it.body.bytes() }
        httpClient.newCall(
            Request.Builder().url(httpUrl("/range-ok/file.bin"))
                .header("Range", "bytes=0-99").build(),
        ).execute().use { it.body.bytes() }
        httpClient.newCall(Request.Builder().url(httpUrl("/no-such-scenario/file.bin")).build())
            .execute().use { it.body.bytes() }
        httpClient.newCall(
            Request.Builder().url(httpUrl("/dropped-connection/file.bin")).build(),
        ).execute().use {
            try {
                it.body.bytes()
            } catch (_: java.io.IOException) {
                // The drop itself: partial response, still logged.
            }
        }

        val json = httpClient.newCall(
            Request.Builder().url(httpUrl("/__harness/log")).build(),
        ).execute().use { response ->
            assertEquals(200, response.code)
            response.body.string()
        }

        // All fields from data-model.md §4 are present.
        for (field in listOf("sequence", "timestamp", "method", "path", "range", "status", "bytesServed", "scenario")) {
            assertTrue("log JSON is missing field $field", json.contains("\"$field\""))
        }
        // Sequence numbers are monotonic from 1, in order.
        val sequences = Regex("\"sequence\":\\s*(\\d+)").findAll(json)
            .map { it.groupValues[1].toLong() }.toList()
        assertEquals(sequences.sorted(), sequences)
        assertEquals(1L, sequences.first())
        // Four requests were made before this log read; the log read's own
        // entry is appended after its JSON response is generated, so the
        // JSON holds 4 entries.
        assertEquals(4, sequences.size)
        // The failed (404) and partial (dropped) requests are logged too.
        assertTrue(json.contains("\"status\":404"))
        assertTrue(json.contains("\"scenario\":\"dropped-connection\""))
        assertTrue(json.contains("\"bytesServed\":5242880"))
        assertTrue(json.contains("\"range\":\"bytes=0-99\""))

        // The in-process API returns the same data in the same order, plus
        // the log read's own entry appended afterwards.
        val snapshot = awaitLogEntries(5)
        assertEquals(5, snapshot.size)
        assertEquals("/__harness/log", snapshot.last().path)
        assertEquals(sequences, snapshot.take(sequences.size).map { it.sequence })
        assertEquals("/range-ok/file.bin", snapshot[0].path)
        assertEquals("bytes=0-99", snapshot[1].range)
        assertEquals(404, snapshot[2].status)
    }

    @Test
    fun `sig values are redacted in the log`() {
        val signedUrl = httpClient.newCall(
            Request.Builder()
                .url(httpUrl("/__harness/sign?scenario=signed-url-expiry&file=file.bin"))
                .build(),
        ).execute().use { response ->
            assertEquals(200, response.code)
            extractJsonString(response.body.string(), "url")
                ?: error("sign response has no url")
        }
        val sig = signedUrl.substringAfter("sig=")
        assertTrue(sig.isNotEmpty())
        httpClient.newCall(Request.Builder().url(signedUrl).build())
            .execute().use { it.body.bytes() }

        val json = httpClient.newCall(
            Request.Builder().url(httpUrl("/__harness/log")).build(),
        ).execute().use { it.body.string() }
        assertFalse("log must not contain the real sig value", json.contains(sig))
        assertTrue(json.contains("sig=<redacted>"))
    }
}

package com.dreamsofts.neodm.harness

import com.dreamsofts.neodm.harness.scenarios.FaultScenarios
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract tests for the Phase 2.2 `slow-range` scenario (T009,
 * contract `dynamic-resplitting.md` §3, research Decision 9).
 *
 * Handler-level tests assert the throttle decision directly on the
 * `ServeResult` (fast, deterministic); one wire-level test proves the
 * throttle is actually applied by the server end to end.
 */
class SlowRangeScenarioTest : HarnessTestBase() {

    private val size = 10L * 1024 * 1024
    private val defaultSlowStart = size - size / 4 // 7.5 MiB
    private val defaultSlowRate = 4L * 1024 * 1024 // 4 MiB/s

    private fun ctx() = ServeContext(
        config = HarnessConfig(fileSize = size),
        log = RequestLog(),
        registry = ScenarioRegistry.build(),
    )

    private fun req(
        range: String?,
        query: Map<String, String> = emptyMap(),
    ) = HarnessRequest(
        method = "GET",
        path = "/slow-range/file.bin",
        query = query,
        rawQuery = null,
        range = range,
        ifRange = null,
        scheme = "http",
        host = "127.0.0.1",
        localPort = 18080,
    )

    private fun decide(range: String?, query: Map<String, String> = emptyMap()): ServeResult =
        FaultScenarios.slowRange().handler(ctx(), req(range, query))

    @Test
    fun `request with Range start equal to slowStart is throttled to slowRate`() {
        val result = decide(
            range = "bytes=$defaultSlowStart-${size - 1}",
            query = mapOf(
                "slowStart" to defaultSlowStart.toString(),
                "slowRate" to defaultSlowRate.toString(),
            ),
        )
        assertEquals(206, result.status)
        assertEquals(defaultSlowRate, result.throttleBytesPerSecond)
    }

    @Test
    fun `request with any other Range start is not throttled`() {
        val result = decide(
            range = "bytes=0-1048575",
            query = mapOf(
                "slowStart" to defaultSlowStart.toString(),
                "slowRate" to defaultSlowRate.toString(),
            ),
        )
        assertEquals(206, result.status)
        assertNull(result.throttleBytesPerSecond)
    }

    @Test
    fun `the probe range bytes 0-0 is not throttled`() {
        val result = decide(
            range = "bytes=0-0",
            query = mapOf(
                "slowStart" to defaultSlowStart.toString(),
                "slowRate" to defaultSlowRate.toString(),
            ),
        )
        assertEquals(206, result.status)
        assertNull(result.throttleBytesPerSecond)
    }

    @Test
    fun `a thief range starting at a split point is not throttled`() {
        // A thief stealing the second half of the slow segment starts at
        // the split point (here 8.5 MiB), never at slowStart.
        val splitPoint = defaultSlowStart + 1024 * 1024
        val result = decide(
            range = "bytes=$splitPoint-${size - 1}",
            query = mapOf(
                "slowStart" to defaultSlowStart.toString(),
                "slowRate" to defaultSlowRate.toString(),
            ),
        )
        assertEquals(206, result.status)
        assertNull(result.throttleBytesPerSecond)
    }

    @Test
    fun `defaults apply when no query parameters are given`() {
        val result = decide(range = "bytes=$defaultSlowStart-${size - 1}")
        assertEquals(206, result.status)
        assertEquals(defaultSlowRate, result.throttleBytesPerSecond)
        // A range starting at 0 is not the default slow start.
        assertNull(decide(range = "bytes=0-1048575").throttleBytesPerSecond)
    }

    @Test
    fun `non-numeric or negative query values fall back to the defaults`() {
        for (badQuery in listOf(
            mapOf("slowStart" to "abc", "slowRate" to "xyz"),
            mapOf("slowStart" to "-1", "slowRate" to "-100"),
            mapOf("slowStart" to "", "slowRate" to ""),
        )) {
            val result = decide(range = "bytes=$defaultSlowStart-${size - 1}", query = badQuery)
            assertEquals("query $badQuery must fall back to defaults", 206, result.status)
            assertEquals(
                "query $badQuery must fall back to the default slowRate",
                defaultSlowRate, result.throttleBytesPerSecond,
            )
            // And a request at the BAD slowStart value is not throttled
            // (the default slowStart still governs).
            assertNull(
                "query $badQuery must not throttle an unrelated start",
                decide(range = "bytes=0-1048575", query = badQuery).throttleBytesPerSecond,
            )
        }
    }

    @Test
    fun `a request with no Range is not throttled`() {
        val result = decide(range = null)
        assertEquals(200, result.status)
        assertNull(result.throttleBytesPerSecond)
    }

    @Test
    fun `an out-of-range request is not throttled`() {
        val result = decide(range = "bytes=$size-${size + 100}")
        assertEquals(416, result.status)
        assertNull(result.throttleBytesPerSecond)
    }

    @Test
    fun `slow-range is registered next to slow`() {
        val names = ScenarioRegistry.build().knownNames()
        assertTrue(names.contains("slow-range"))
        assertTrue(names.indexOf("slow-range") == names.indexOf("slow") + 1)
        assertEquals(28, names.size)
    }

    // ---- Wire-level: the throttle is actually applied by the server ----

    @Test
    fun `wire - a request at slowStart downloads measurably slower than any other start`() {
        // 1 MiB at 512 KiB/s takes ~2 s throttled; the same 1 MiB
        // unthrottled on localhost takes well under a second. Bounds are
        // generous (60% of nominal vs 1 s) so a loaded VM cannot flip
        // the assertion either way.
        val slowStart = defaultSlowStart
        val slowRate = 512L * 1024
        val range = "bytes=$slowStart-${slowStart + 1024 * 1024 - 1}"
        val throttledMs = timedGet(
            "/slow-range/file.bin?slowStart=$slowStart&slowRate=$slowRate",
            range,
        )
        val fastMs = timedGet("/slow-range/file.bin?slowStart=$slowStart&slowRate=$slowRate", "bytes=0-1048575")
        assertTrue("throttled 1 MiB at 512 KiB/s must take >= 1200 ms, took $throttledMs ms", throttledMs >= 1200)
        assertTrue("unthrottled 1 MiB must take < 1000 ms, took $fastMs ms", fastMs < 1000)
    }

    private fun timedGet(path: String, range: String): Long {
        val request = Request.Builder()
            .url(httpUrl(path))
            .header("Range", range)
            .build()
        val startNs = System.nanoTime()
        httpClient.newCall(request).execute().use { response ->
            assertEquals(206, response.code)
            response.body.bytes()
        }
        return (System.nanoTime() - startNs) / 1_000_000
    }
}

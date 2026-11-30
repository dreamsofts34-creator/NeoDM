package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.downloads.BatchProber.Companion.MAX_CONCURRENT
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Batch-add tests (Phase 3.8, SC-3.8.1, T058).
 *
 * Plain-JVM tests over the [BatchProber] coordinator with a fake probe:
 * 100 links → 100 results, at most 4 concurrent, failures listed with
 * reasons and never blocking the batch, progress reported live so the
 * list stays responsive while probing.
 */
class BatchAddTest {

    @Test
    fun `100 links probe to 100 results, at most 4 at a time`() = runBlocking {
        val current = AtomicInteger(0)
        val maxSeen = AtomicInteger(0)
        val prober = BatchProber(
            probe = { url ->
                val now = current.incrementAndGet()
                maxSeen.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                delay(5)
                current.decrementAndGet()
                BatchProbeResult(url, success = true, fileName = "file.bin", sizeBytes = 1024)
            },
        )
        val urls = (1..100).map { "https://example.com/file$it.bin" }
        val results = prober.probeAll(urls)
        assertEquals(100, results.size)
        assertEquals(urls, results.map { it.url }) // input order kept
        assertTrue("all 100 must succeed", results.all { it.success })
        assertTrue("at most $MAX_CONCURRENT concurrent, saw ${maxSeen.get()}", maxSeen.get() <= MAX_CONCURRENT)
        assertTrue("concurrency actually used", maxSeen.get() > 1)
    }

    @Test
    fun `failures are listed with reasons and never block the batch`() = runBlocking {
        val prober = BatchProber(
            probe = { url ->
                when {
                    url.contains("bad-host") -> BatchProbeResult(url, false, reason = "HOST_UNREACHABLE")
                    url.contains("gone") -> throw IllegalStateException("HTTP 404")
                    else -> BatchProbeResult(url, true, fileName = "ok.bin")
                }
            },
        )
        val urls = listOf(
            "https://example.com/ok1.bin",
            "https://bad-host.invalid/x.bin",
            "https://example.com/ok2.bin",
            "https://example.com/gone.bin",
            "https://example.com/ok3.bin",
        )
        val results = prober.probeAll(urls)
        assertEquals(5, results.size)
        assertEquals(listOf(true, false, true, false, true), results.map { it.success })
        assertEquals("HOST_UNREACHABLE", results[1].reason)
        assertEquals("HTTP 404", results[3].reason)
        assertTrue("failures carry a reason", results.filter { !it.success }.all { it.reason != null })
    }

    @Test
    fun `progress is reported live during probing`() = runBlocking {
        val seen = mutableListOf<Int>()
        val prober = BatchProber(
            probe = { url ->
                delay(2)
                BatchProbeResult(url, true)
            },
        )
        val urls = (1..20).map { "https://example.com/f$it.bin" }
        prober.probeAll(urls) { probed, total ->
            seen += probed
            assertEquals(20, total)
        }
        assertEquals(20, seen.size)
        assertEquals(20, seen.last())
        assertTrue("progress must rise monotonically", seen.zipWithNext().all { (a, b) -> b == a + 1 })
    }
}

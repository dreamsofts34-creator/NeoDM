package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2.7 checksum verification + publish harness tests (T039, T041;
 * spec FR-701–FR-703, SC-7.1–SC-7.2).
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set. The `corrupted-byte`
 * scenario serves the deterministic file with exactly one byte flipped
 * at `size / 2` while keeping the generation-1 ETag and Content-Length,
 * so the engine downloads it as a normal file and only verification
 * catches it. The enqueue carries the TRUE expected hash
 * (`srv().expectedHash(1)` for SHA-256, or the matching MD5/SHA-1
 * digest of the same deterministic bytes).
 *
 * No test suite is executed during the build (owner workflow 2026-11-27);
 * these tests are written now and run once in the combined Phase 2
 * verification pass.
 */
class VerifyHarnessTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        start()
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    // ---- setup helpers ----

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun newServer(size: Long): ScenarioServer =
        if (isRealHarness()) HarnessEnv.create() else FakeHarness(size)

    private fun start(size: Long = 1L * 1024 * 1024) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        kit = EngineTestKit(s)
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 120_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /** Collects [DownloadEvent]s for [id] from now on; cancel the job when done. */
    private fun collectEvents(id: Long): Pair<MutableList<DownloadEvent>, Job> {
        val events = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        // CI-fix-33: UNDISPATCHED — the subscription must be live
        // synchronously at the call site, or a fast download's early
        // events are missed (replay=0 shared flow).
        val job = k().scope.launch(start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { events.add(it) }
        }
        return events to job
    }

    /**
     * CI-fix-33: waits for a collected event matching [predicate].
     * The engine writes the row before it emits the matching event
     * (`failRow` updates the repository, then emits; `transition`
     * sets the status, then emits), so asserting on the list
     * immediately after `awaitStatus` races the delivery — the row
     * can read FAILED while the event is still in flight to the
     * collector. Polling the list with a timeout closes that race.
     */
    private suspend fun awaitEvent(
        events: List<DownloadEvent>,
        timeoutMs: Long = 30_000,
        predicate: (DownloadEvent) -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                if (events.any(predicate)) return@withTimeout
                delay(10)
            }
        }
    }

    /**
     * Digest of the deterministic file (byte at offset `i` is
     * `(i + generation - 1) mod 256`) without downloading it — the same
     * bytes both harnesses serve. Generation 1 is the true file;
     * generation 2 is the same file shifted by one, i.e. a digest that
     * is guaranteed not to match.
     */
    private fun deterministicDigest(algorithm: String, size: Long, generation: Int = 1): String {
        val digest = MessageDigest.getInstance(algorithm)
        val chunk = ByteArray(64 * 1024)
        var remaining = size
        var offset = 0L
        while (remaining > 0) {
            val n = minOf(chunk.size.toLong(), remaining).toInt()
            for (i in 0 until n) chunk[i] = ((offset + i + generation - 1) % 256).toByte()
            digest.update(chunk, 0, n)
            offset += n
            remaining -= n
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // ---- T039 (US-7.1): corrupted download fails verification ----

    @Test
    fun `corrupted-byte download enters VERIFYING and fails HASH_MISMATCH with nothing published`() =
        runBlocking {
            // CI-fix-33 (CI-13 pattern): the collector MUST subscribe
            // BEFORE enqueue — the 1 MiB download finishes in ms on
            // the fake, so a collector launched after enqueue misses
            // events (replay=0 shared flow) or is never scheduled
            // before the download completes, and the test then fails
            // with "no VERIFYING/Failed event observed" even though
            // the row reached FAILED/HASH_MISMATCH (3 consecutive
            // full-suite failures). The kit is fresh per test, so the
            // first enqueue is id 1; observe(1) with UNDISPATCHED +
            // a 50 ms settle, then enqueue and assert the id.
            val (events, job) = collectEvents(1)
            delay(50)
            val id = k().engine.enqueue(
                EnqueueRequest(
                    srv().url("corrupted-byte"),
                    expectedHash = srv().expectedHash(1),
                ),
            )
            assertEquals(1, id)
            try {
                awaitStatus(id, DownloadStatus.FAILED)
                val row = k().repository.get(id)!!
                assertEquals(DownloadStatus.FAILED, row.status)
                assertEquals("HASH_MISMATCH", row.errorReason)
                // The pending entry is deleted and nothing is published:
                // no file in the published dir, and the row carries no
                // dangling pending-entry reference (T040).
                assertTrue(k().publishedDir.listFiles().isNullOrEmpty())
                assertEquals(com.dreamsofts.neodm.data.PublishState.NONE, row.publishState)
                assertNull(row.publishedUri)
                // No hash is recorded on a failed verification.
                assertNull(row.actualHash)
                // The download entered VERIFYING before failing.
                // Await the events (see awaitEvent): the row reads
                // FAILED before the Failed event is delivered.
                awaitEvent(events) {
                    it is DownloadEvent.StateChanged &&
                        it.status == DownloadStatus.VERIFYING
                }
                awaitEvent(events) {
                    it is DownloadEvent.Failed && it.reason == "HASH_MISMATCH"
                }
                // A verification failure never auto-retries the same bytes
                // (FR-707): the FAILED row is terminal — no new request
                // after the failure, and the row stays FAILED. Count
                // scenario requests only (gate fix): the harness logs
                // its own `GET /__harness/log` fetches, so the raw log
                // size grows by exactly 1 per log() call and the
                // unfiltered count always reads one extra request.
                fun scenarioRequests() = srv().log().count { it.path.contains("corrupted-byte") }
                val logSizeAtFailure = scenarioRequests()
                delay(1_500)
                assertEquals(DownloadStatus.FAILED, k().repository.get(id)!!.status)
                assertEquals(
                    "requests kept arriving after a terminal verification failure",
                    logSizeAtFailure,
                    scenarioRequests(),
                )
            } finally {
                job.cancel()
            }
        }

    @Test
    fun `short part file with no expected hash fails SIZE_MISMATCH at publish`() = runBlocking {
        // No harness scenario can deliver a short `.part` to publishStep:
        // the transfer layer fails a truncated body first (retry), so a
        // short file never reaches verification through the wire. This leg
        // pins the publisher rule the engine calls instead — copyWithHash
        // with no expected hash and copied != totalBytes throws
        // SIZE_MISMATCH, and the pending output is deleted.
        val partFile = File(k().partDir, "short.part").apply {
            writeBytes(ByteArray(512) { (it % 256).toByte() })
        }
        val thrown = runCatching {
            k().publisher.publish(
                partFile = partFile,
                fileName = "short.bin",
                mimeType = null,
                totalBytes = 1024,
                expectedHash = null,
            )
        }.exceptionOrNull()
        assertTrue("expected PublishException, got $thrown", thrown is PublishException)
        assertEquals("SIZE_MISMATCH", (thrown as PublishException).reason)
        assertTrue(k().publishedDir.listFiles().isNullOrEmpty())
    }

    // ---- T041 (US-7.2): MD5 and SHA-1 work for compatibility ----

    @Test
    fun `MD5 expected hash passes when correct and fails HASH_MISMATCH when wrong`() = runBlocking {
        val size = srv().fileSize()
        // Correct MD5: the download completes and the computed SHA-256 is
        // persisted as actualHash (FR-703/FR-704).
        val goodId = k().engine.enqueue(
            EnqueueRequest(
                srv().url("range-ok"),
                expectedHash = deterministicDigest("MD5", size),
            ),
        )
        awaitStatus(goodId, DownloadStatus.COMPLETED)
        val goodRow = k().repository.get(goodId)!!
        assertEquals(DownloadStatus.COMPLETED, goodRow.status)
        assertEquals(srv().expectedHash(1), goodRow.actualHash)
        assertTrue(File(k().publishedDir, goodRow.fileName).exists())

        // Wrong MD5 (digest of the shifted generation): HASH_MISMATCH.
        val badId = k().engine.enqueue(
            EnqueueRequest(
                srv().url("range-ok"),
                expectedHash = deterministicDigest("MD5", size, generation = 2),
            ),
        )
        awaitStatus(badId, DownloadStatus.FAILED)
        val badRow = k().repository.get(badId)!!
        assertEquals("HASH_MISMATCH", badRow.errorReason)
        assertNull(badRow.actualHash)
    }

    @Test
    fun `SHA-1 expected hash passes when correct and fails HASH_MISMATCH when wrong`() = runBlocking {
        val size = srv().fileSize()
        val goodId = k().engine.enqueue(
            EnqueueRequest(
                srv().url("range-ok"),
                expectedHash = deterministicDigest("SHA-1", size),
            ),
        )
        awaitStatus(goodId, DownloadStatus.COMPLETED)
        val goodRow = k().repository.get(goodId)!!
        assertEquals(DownloadStatus.COMPLETED, goodRow.status)
        assertEquals(srv().expectedHash(1), goodRow.actualHash)

        val badId = k().engine.enqueue(
            EnqueueRequest(
                srv().url("range-ok"),
                expectedHash = deterministicDigest("SHA-1", size, generation = 2),
            ),
        )
        awaitStatus(badId, DownloadStatus.FAILED)
        assertEquals("HASH_MISMATCH", k().repository.get(badId)!!.errorReason)
    }

    @Test
    fun `malformed expected hashes are rejected at enqueue`() = runBlocking {
        val url = srv().url("range-ok")
        for (bad in listOf(
            "abc", // wrong length
            "g".repeat(32), // non-hex, MD5 length
            "a".repeat(33), // wrong length
            "A".repeat(40), // uppercase, SHA-1 length
            "z".repeat(64), // non-hex, SHA-256 length
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    k().engine.enqueue(EnqueueRequest(url, expectedHash = bad))
                }
            }
        }
    }
}

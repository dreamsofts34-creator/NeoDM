package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B13 (CP-ENG-4) — the engine trusts the server's word: four cheap
 * guards, no redesign (the frequency of (a) and (b) in the wild is
 * UNVERIFIED — U-ENG-1, U-ENG-2 — so each leg pins the guard, not a
 * redesign):
 *
 * (a) P1-ENG-7 — a range-ignoring host with a parallel plan: the
 *     second segment to get 200 must fall the whole download back
 *     to single-stream resume-by-skip (~2× the file, not ~N×).
 * (b) P1-ENG-9 — a 206 without Content-Range on a resumed request
 *     is an offset mismatch: restart, never splice.
 * (c) P2-ENG-1 — an unknown-total EOF must honour a Content-Length
 *     that arrives late on the transfer itself.
 * (d) P2-ENG-8 — the audio leg carries its OWN validators; a host
 *     that swaps the audio content at the same length between runs
 *     restarts the leg from 0 instead of splicing.
 */
class TransferIntegrityTest {

    private var kit: EngineTestKit? = null
    private var server: ScenarioServer? = null

    private val MiB = 1024L * 1024L
    private val lastModified = "Wed, 01 Jan 2025 00:00:00 GMT"

    @Before
    fun setUp() {
        val s = FakeHarness(1 * MiB)
        s.reset()
        server = s
        kit = EngineTestKit(s)
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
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

    /** Closed `bytes=<start>-<end>` ranges only (no open-ended `bytes=<start>-`). */
    private fun closedRange(range: String?): Pair<Long, Long>? {
        val match = Regex("""bytes=(\d+)-(\d+)""").matchEntire(range ?: return null) ?: return null
        return match.groupValues[1].toLong() to match.groupValues[2].toLong()
    }

    // ---- (a) P1-ENG-7: collapse the slice fetches ----

    @Test
    fun `range-ignoring host with a parallel plan transfers about twice the file, not N times`() = runBlocking {
        // 8 MiB splits (MID plans 8 × 1 MiB); a 1 MiB file would never
        // split (MIN_SPLIT_BYTES = 2 MiB) and could not show the N× shape.
        val big = FakeHarness(8 * MiB)
        big.reset()
        server?.close()
        server = big
        kit?.close()
        kit = EngineTestKit(big)
        k().engine.awaitReady()
        val size = srv().fileSize()
        val logBefore = srv().log().size
        val id = k().engine.enqueue(EnqueueRequest(srv().url("range-200-after-probe")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(size, row.downloadedBytes)
        assertEquals(srv().expectedHash(1), row.actualHash)
        val entries = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/range-200-after-probe/file.bin") }
        // The consumed whole-file fetches: exactly ONE slice GET plus
        // exactly ONE resume-by-skip fetch — ~2× the file. Before the
        // fix each of the 8 segments sliced independently (~8×). The
        // log's bytesServed is NOT summed here: a segment 200 is
        // closed unread, but the fake logs the full body size it was
        // about to serve — only the request counts above measure what
        // the engine actually consumed.
        // The skip fetch starts at the true durable PREFIX: 1 MiB
        // when the slice winner was segment 0 (a ranged GET
        // `bytes=<1 MiB>-<total-1>`), or 0 when it was a middle
        // segment (its slice is not a prefix, so the fallback resets
        // it and the skip is a plain GET — downloadAttempt sends no
        // Range for offset 0). Gate fix 2026-12-12: the old
        // assertion pinned the skip to exactly `bytes=1 MiB-…`,
        // which only holds when segment 0 wins the claim — a middle
        // winner made the test fail even though the fallback was
        // correct. What is pinned is the count: one slice + one
        // skip, whichever shape the prefix takes.
        val plainGets = entries.filter { it.method == "GET" && it.range == null && it.status == 200 }
        val skipGets = entries.filter {
            it.method == "GET" && it.status == 200 && closedRange(it.range) == (MiB to size - 1)
        }
        assertEquals("exactly one slice GET plus one skip fetch", 2, plainGets.size + skipGets.size)
        if (skipGets.size == 1) {
            assertEquals("one whole-file slice GET when the skip is ranged", 1, plainGets.size)
        } else {
            assertEquals("no ranged skip means the skip was a plain GET", 0, skipGets.size)
            assertEquals("two plain GETs when the skip starts at 0", 2, plainGets.size)
        }
        // At least two segments hit 200 (the slicer + the one that
        // triggered the fallback); the exact fan-out count is
        // cap-dependent, so it is not pinned. The probe (bytes=0-0)
        // and the skip GET above are excluded.
        val segment200s = entries.filter {
            it.method == "GET" && it.status == 200 && closedRange(it.range) != null &&
                it.range != "bytes=0-0" && closedRange(it.range) != (MiB to size - 1)
        }
        assertTrue("at least two segments must have hit 200, got ${segment200s.size}", segment200s.size >= 2)
        // The segment table closes to match the published file (the
        // skip wrote every range contiguously).
        val segments = k().repository.getSegments(id)
        assertTrue("all planned segments must be DONE", segments.all { it.state == SegmentState.DONE })
        assertEquals(size, segments.sumOf { it.downloadedBytes })
    }

    // ---- (b) P1-ENG-9: 206 without Content-Range ----

    /**
     * Seeds a PAUSED single-segment row with [durableBytes] of the
     * file on disk, carrying the fake's generation-1 validators so
     * the resume re-probe passes and asks by range.
     */
    private suspend fun seedPausedRow(scenario: String, durableBytes: Long): Long {
        k().engine.awaitReady()
        val total = srv().fileSize()
        val url = srv().url(scenario)
        val now = System.currentTimeMillis()
        val id = k().repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                etag = "\"$total-1\"",
                lastModified = lastModified,
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = durableBytes,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(k().partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(total, 1).copyOf(durableBytes.toInt()),
        )
        k().repository.update(k().repository.get(id)!!.copy(partPath = partFile.absolutePath))
        k().repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = total - 1,
                downloadedBytes = durableBytes,
                state = SegmentState.PENDING,
            ),
        )
        return id
    }

    @Test
    fun `resumed 206 with a correct Content-Range resumes normally`() = runBlocking {
        val size = srv().fileSize()
        val id = seedPausedRow("range-ok", size / 2)
        k().engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(size, row.downloadedBytes)
        assertEquals(srv().expectedHash(1), row.actualHash)
    }

    @Test
    fun `transient 206 without Content-Range restarts and completes with the correct hash`() = runBlocking {
        val size = srv().fileSize()
        val half = size / 2
        val id = seedPausedRow("206-no-cr-once", half)
        val logBefore = srv().log().size
        k().engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(size, row.downloadedBytes)
        assertEquals(srv().expectedHash(1), row.actualHash)
        // The malformed 206 triggered a restart (never a splice):
        // the ranged resume was followed by a fresh plain GET that
        // re-downloaded from zero and completed with the right hash.
        val entries = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/206-no-cr-once/file.bin") }
        assertTrue(
            "the ranged resume must have been attempted",
            entries.any { it.range == "bytes=$half-${size - 1}" && it.status == 206 },
        )
        assertTrue(
            "the restart must have re-requested from zero",
            entries.any { it.method == "GET" && it.range == null && it.status == 200 },
        )
    }

    @Test
    fun `transient 206 without Content-Range restarts one parallel segment and completes`() = runBlocking {
        val big = FakeHarness(8 * MiB)
        big.reset()
        server?.close()
        server = big
        kit?.close()
        kit = EngineTestKit(big)
        k().engine.awaitReady()
        val size = srv().fileSize()
        val logBefore = srv().log().size
        val id = k().engine.enqueue(EnqueueRequest(srv().url("206-no-cr-once")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(size, row.downloadedBytes)
        assertEquals(srv().expectedHash(1), row.actualHash)
        // Exactly one segment range was requested twice (the
        // malformed 206 + the restart's re-request); every other
        // segment range was requested once. The probe (bytes=0-0)
        // is excluded — it always carries a Content-Range.
        val ranges = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/206-no-cr-once/file.bin") }
            .mapNotNull { closedRange(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }
        val doubled = ranges.groupingBy { it }.eachCount().filterValues { it == 2 }
        assertEquals("exactly one segment range must have been requested twice, got $doubled", 1, doubled.size)
        assertTrue("no range may be requested more than twice", ranges.groupingBy { it }.eachCount().values.all { it <= 2 })
    }

    @Test
    fun `permanent 206 without Content-Range fails bounded instead of splicing`() = runBlocking {
        val big = FakeHarness(8 * MiB)
        big.reset()
        server?.close()
        server = big
        kit?.close()
        kit = EngineTestKit(big)
        k().engine.awaitReady()
        val id = k().engine.enqueue(EnqueueRequest(srv().url("206-no-cr")))
        awaitStatus(id, DownloadStatus.FAILED)
        val row = k().repository.get(id)!!
        assertEquals("OFFSET_REJECTED", row.errorReason)
        assertNull("nothing may be published", row.publishedUri)
        // Gate fix 2026-12-12 (B13 gate): the old "part file must be
        // empty" is wrong for a parallel download — segment 0
        // (offset 0) legitimately streams a CR-less 206 (fresh path,
        // Content-Range irrelevant per the map's must-not-change
        // list), so its slice lands. Every other segment returns
        // before streaming and restarts boundedly. The proof of "no
        // splice" is that the part holds segment 0's slice and
        // nothing else.
        // CI fix 2026-12-12 (build-17 CI): B19 fail-fast cancels
        // segment 0 mid-stream when a sibling goes Terminal, so the
        // landed slice is segment 0's checkpointed prefix — up to
        // 1 MiB, not exactly 1 MiB (CI observed 1,007,616 bytes;
        // locally segment 0 usually wins the race and lands the
        // full MiB). The invariant is the bound + accounting
        // agreement, not the exact length.
        val partFile = File(k().partDir, "$id.part")
        assertTrue(
            "segment 0 must have streamed, part=${partFile.length()}",
            partFile.length() > 0,
        )
        assertTrue(
            "only the offset-0 segment may have landed, part=${partFile.length()}",
            partFile.length() <= 1L * 1024 * 1024,
        )
        assertEquals("downloadedBytes must agree with the part", partFile.length(), row.downloadedBytes)
    }

    // ---- (c) P2-ENG-1: unknown-total EOF with a late Content-Length ----

    @Test
    fun `chunked host that closes at half the declared length does not complete as success`() = runBlocking {
        val size = srv().fileSize()
        val half = size / 2
        val id = k().engine.enqueue(EnqueueRequest(srv().url("chunked-declared")))
        // The episode exhausts (5 attempts, ~30 s of backoff) and the
        // row is re-queued — never COMPLETED. Awaiting FAILED would
        // take ~3 re-queue cycles (~3 min); the first exhaustion
        // (queueRetryCount 1 + TRUNCATED_BODY) already proves the
        // guard: the clean EOF at half the declared length did not
        // complete the download.
        withTimeout(120_000) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.queueRetryCount >= 1 && row.errorReason == "TRUNCATED_BODY") break
                delay(50)
            }
        }
        val row = k().repository.get(id)!!
        // Gate fix 2026-12-12 (B13 gate): the old QUEUED assertion
        // is racy by construction — the kit's delayMs is a no-op
        // ({ delays.add(it) }), so the 30 s queue-restart delay
        // fires instantly in real time and the row cycles QUEUED →
        // RUNNING faster than the 50 ms poll can observe it resting
        // (seen in the gate: QUEUED expected, RUNNING observed).
        // The re-queue itself is proven by queueRetryCount >= 1
        // (only handleEpisodeExhausted increments it) + TRUNCATED_BODY.
        assertTrue("the episode must have exhausted at least once", row.queueRetryCount >= 1)
        assertEquals("TRUNCATED_BODY", row.errorReason)
        assertEquals(half, row.downloadedBytes)
        assertNull("nothing may be published", row.publishedUri)
        val partFile = File(k().partDir, "$id.part")
        assertTrue("only the half that arrived may be on disk", partFile.exists() && partFile.length() == half)
    }

    // ---- (d) P2-ENG-8: audio-leg validators ----

    /**
     * Seeds a PAUSED A/V-split row: the video leg is complete, the
     * audio leg holds [audioBytes] of generation-1 bytes and carries
     * the generation-1 ETag, so a probe that returns a different
     * ETag proves the audio file changed at the same length.
     */
    private suspend fun seedAudioRow(audioBytes: Long, audioScenario: String): Long {
        k().engine.awaitReady()
        val total = srv().fileSize()
        val audioUri = srv().url(audioScenario)
        val id = k().repository.insert(
            DownloadEntity(
                url = srv().url("range-ok"),
                fileName = "file.bin",
                partPath = "",
                totalBytes = total,
                downloadedBytes = total,
                status = DownloadStatus.PAUSED,
                audioUri = audioUri,
                avAudioFinished = audioBytes,
                avAudioLength = total,
                avAudioAcceptRanges = audioBytes > 0,
                avAudioEtag = "\"$total-1\"",
                avAudioLastModified = lastModified,
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        val partFile = File(k().partDir, "$id.part")
        partFile.writeBytes(FakeHarness.deterministicBytes(total, 1))
        val audioFile = File(k().partDir, "$id.part.audio")
        if (audioBytes > 0) {
            audioFile.writeBytes(
                FakeHarness.deterministicBytes(total, 1).copyOf(audioBytes.toInt()),
            )
        }
        k().repository.update(k().repository.get(id)!!.copy(partPath = partFile.absolutePath))
        k().repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = total - 1,
                downloadedBytes = total,
                state = SegmentState.DONE,
            ),
        )
        return id
    }

    @Test
    fun `audio leg resumes from its durable offset when the validators match`() = runBlocking {
        val size = srv().fileSize()
        val half = size / 2
        val id = seedAudioRow(audioBytes = half, audioScenario = "range-ok")
        val logBefore = srv().log().size
        k().engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(size, row.avAudioFinished)
        assertEquals("\"$size-1\"", row.avAudioEtag)
        assertEquals(
            FakeHarness.deterministicBytes(size, 1).toList(),
            File(k().partDir, "$id.part.audio").readBytes().toList(),
        )
        // The audio leg resumed by range from its durable offset —
        // the first half was NOT re-downloaded.
        val ranges = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .mapNotNull { it.range }
        assertTrue(
            "the audio leg must resume from its durable offset, got $ranges",
            ranges.any { it == "bytes=$half-${size - 1}" },
        )
    }

    @Test
    fun `audio host swapping content at the same length restarts the leg from zero`() = runBlocking {
        val size = srv().fileSize()
        val half = size / 2
        val id = seedAudioRow(audioBytes = half, audioScenario = "audio-v2")
        val logBefore = srv().log().size
        k().engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(size, row.avAudioFinished)
        // The new file's validators were adopted for the next resume.
        assertEquals("\"$size-2\"", row.avAudioEtag)
        // No splice: the leg file is generation-2 bytes end to end —
        // the generation-1 prefix was deleted with the restart, never
        // kept under the new bytes. (The JVM remux degrades, so the
        // muxed-output half of the map guard is the leg file itself
        // here; conversionNeeded flags the FFmpeg pass, as in AvLegTest.)
        assertEquals(
            FakeHarness.deterministicBytes(size, 2).toList(),
            File(k().partDir, "$id.part.audio").readBytes().toList(),
        )
        assertTrue(row.conversionNeeded)
        // The leg fetched from 0 — it never asked for the durable
        // offset of the old file.
        val ranges = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/audio-v2/file.bin") }
            .mapNotNull { it.range }
        assertTrue(
            "the audio leg must restart from zero, got $ranges",
            ranges.any { it == "bytes=0-${size - 1}" },
        )
        assertFalse(
            "the audio leg must never resume from the old file's offset, got $ranges",
            ranges.any { it == "bytes=$half-${size - 1}" },
        )
        assertNotNull(row.publishedUri)
    }
}

package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import java.io.File
import java.net.URI
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B21 (build-16 phone verdict): a manual retry of a FAILED row
 * resumes the SAME row. The old contract — resume() no-ops on
 * FAILED and the UI fresh-enqueues from `row.url` — duplicated the
 * row and, for a playlist row, downloaded the `.m3u8` manifest as a
 * plain file (0 MB "Done") while the DONE segments sat orphaned.
 *
 * These legs seed the exact phone shape: a FAILED playlist row with
 * DONE segment temps and one segment missing, and a FAILED direct
 * row with a durable part. Resume must fetch only what is missing,
 * create no new row, and clear the failure episode. COMPLETED and
 * CANCELLED stay no-op for both resume and forceStart.
 */
class FailedRowRetryTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    private suspend fun awaitStatus(
        k: EngineTestKit,
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /**
     * Seeds a FAILED playlist row: segments 0 and 1 DONE with temps
     * on disk, segment 2 never fetched, failure episode exhausted.
     * Returns the row id.
     */
    private suspend fun seedFailedPlaylistRow(k: EngineTestKit): Long {
        // Drain the kit engine's startup reconcile before seeding so
        // it cannot land inside the seeding window (the B16 lesson).
        k.engine.awaitReady()
        val now = 1_700_000_000_000L
        val id = k.repository.insert(
            DownloadEntity(
                url = "https://example.com/master.m3u8",
                finalUrl = "https://example.com/master.m3u8",
                fileName = "playlist.ts",
                partPath = "",
                totalBytes = null,
                downloadedBytes = 7,
                status = DownloadStatus.FAILED,
                transferKind = TransferKind.PLAYLIST,
                errorReason = "TLS_ERROR",
                retryCount = 5,
                queueRetryCount = 3,
                nextRetryAt = now + 3_600_000,
                retriedInSession = true,
                retryRequested = true,
                forceStopped = true,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(k.partDir, "$id.part")
        k.repository.update(k.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        val bodies = listOf("ZERO", "ONE", "TWO")
        k.playlistSegmentDao.insertAll(
            bodies.mapIndexed { index, body ->
                val tempFile = File(k.partDir, "$id.seg$index.tmp")
                if (index < 2) tempFile.writeBytes(body.toByteArray())
                PlaylistSegmentEntity(
                    downloadId = id,
                    segmentIndex = index,
                    url = "https://example.com/seg$index.ts",
                    tempFile = tempFile.absolutePath,
                    state = if (index < 2) SegmentState.DONE else SegmentState.PENDING,
                )
            },
        )
        return id
    }

    private fun playlistKit(): Pair<EngineTestKit, PlaylistCallFactory> {
        server = FakeHarness()
        val bodies = mapOf(
            "https://example.com/seg0.ts" to "ZERO".toByteArray(),
            "https://example.com/seg1.ts" to "ONE".toByteArray(),
            "https://example.com/seg2.ts" to "TWO".toByteArray(),
        )
        val factory = PlaylistCallFactory(bodies)
        kit = EngineTestKit(server!!, downloadClientOverride = factory)
        return kit!! to factory
    }

    @Test
    fun `resume of a FAILED playlist row fetches only the missing segment and creates no new row`() =
        runBlocking {
            val (k, factory) = playlistKit()
            val id = seedFailedPlaylistRow(k)

            k.engine.resume(id)
            awaitStatus(k, id, DownloadStatus.COMPLETED)

            assertEquals(
                "no duplicate row may be created",
                1,
                k.repository.observeAll().first().size,
            )
            assertEquals("DONE segment 0 is never re-fetched", 0, factory.requestCount("https://example.com/seg0.ts"))
            assertEquals("DONE segment 1 is never re-fetched", 0, factory.requestCount("https://example.com/seg1.ts"))
            assertEquals("only the missing segment is fetched", 1, factory.requestCount("https://example.com/seg2.ts"))
            val row = k.repository.get(id)!!
            assertEquals("ZEROONETWO", File(URI(row.publishedUri!!)).readText())
            assertNull("the failure reason is cleared", row.errorReason)
            assertEquals("the episode counter is reset", 0, row.retryCount)
            assertEquals("the queue retry counter is reset", 0, row.queueRetryCount)
            assertNull("no retry wait lingers", row.nextRetryAt)
            assertFalse(row.retriedInSession)
            assertFalse(row.retryRequested)
            assertFalse(row.forceStopped)
        }

    @Test
    fun `forceStart of a FAILED playlist row retries the same row`() = runBlocking {
        val (k, factory) = playlistKit()
        val id = seedFailedPlaylistRow(k)

        k.engine.forceStart(id)
        awaitStatus(k, id, DownloadStatus.COMPLETED)

        assertEquals(1, k.repository.observeAll().first().size)
        assertEquals(0, factory.requestCount("https://example.com/seg0.ts"))
        assertEquals(1, factory.requestCount("https://example.com/seg2.ts"))
        assertEquals(
            "ZEROONETWO",
            File(URI(k.repository.get(id)!!.publishedUri!!)).readText(),
        )
    }

    @Test
    fun `resume of a FAILED direct row continues from the durable part`() = runBlocking {
        server = HarnessEnv.create()
        server!!.reset()
        kit = EngineTestKit(server!!)
        val k = kit!!
        k.engine.awaitReady()
        val total = server!!.fileSize()
        val half = total / 2
        val url = server!!.url("range-ok")
        val now = System.currentTimeMillis()
        val id = k.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                etag = "\"$total-1\"",
                lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.FAILED,
                partPath = "",
                downloadedBytes = half,
                errorReason = "TLS_ERROR",
                retryCount = 5,
                queueRetryCount = 3,
                nextRetryAt = now + 3_600_000,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(k.partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(total, 1).copyOf(half.toInt()),
        )
        k.repository.update(k.repository.get(id)!!.copy(partPath = partFile.absolutePath))

        val logBefore = server!!.log().size
        k.engine.resume(id)
        awaitStatus(k, id, DownloadStatus.COMPLETED)

        assertEquals(
            "no duplicate row may be created",
            1,
            k.repository.observeAll().first().size,
        )
        val row = k.repository.get(id)!!
        assertEquals(server!!.expectedHash(1), row.actualHash)
        assertEquals(total, row.downloadedBytes)
        assertNull(row.errorReason)
        assertEquals(0, row.retryCount)
        assertEquals(0, row.queueRetryCount)
        assertNull(row.nextRetryAt)
        // The transfer resumed at the durable offset — a fresh
        // enqueue would have re-fetched from zero.
        val ranges = server!!.log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .mapNotNull { it.range }
        assertTrue(
            "the resume must request from the durable offset, got $ranges",
            ranges.any { it.startsWith("bytes=$half-") || it.startsWith("bytes=$half") },
        )
    }

    @Test
    fun `resume and forceStart stay no-op on COMPLETED and CANCELLED rows`() = runBlocking {
        server = FakeHarness()
        kit = EngineTestKit(server!!)
        val k = kit!!
        k.engine.awaitReady()
        val now = 1_700_000_000_000L
        suspend fun seed(status: DownloadStatus): Long = k.repository.insert(
            DownloadEntity(
                url = "https://example.com/file.bin",
                fileName = "file.bin",
                partPath = File(k.partDir, "seed-${status.name}.part").absolutePath,
                status = status,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val completedId = seed(DownloadStatus.COMPLETED)
        val cancelledId = seed(DownloadStatus.CANCELLED)

        k.engine.resume(completedId)
        k.engine.forceStart(completedId)
        k.engine.resume(cancelledId)
        k.engine.forceStart(cancelledId)
        delay(300)

        assertEquals(DownloadStatus.COMPLETED, k.repository.get(completedId)!!.status)
        assertEquals(DownloadStatus.CANCELLED, k.repository.get(cancelledId)!!.status)
        assertFalse(k.engine.hasLiveWorker(completedId))
        assertFalse(k.engine.hasLiveWorker(cancelledId))
    }
}

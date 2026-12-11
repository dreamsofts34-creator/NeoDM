package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Space + publish tests (backend stability audit §8, 2026-12-08):
 * the start check demands 2× totalBytes (file + publish copy), and a
 * publish that finds the space gone mid-transfer pauses with
 * OUT_OF_SPACE instead of failing the download at 100%.
 *
 * Build 14 phone verdict, Bug 2 (2026-12-11): the B-7 2×
 * `reserve()` is GONE — it grew the `.part` file itself to
 * 2× totalBytes, so `partFile.length()` read 2× the file size from
 * the first pause on. The part length must equal the downloaded
 * bytes; the start check + the publish-time re-check are the
 * space safety net now (see the first test below).
 *
 * The space is driven through the kit's [FakeSpacePreflight]:
 * `availableBytes` is plenty at start, then dropped to zero
 * mid-transfer. Nothing else reads it mid-transfer (the transfer
 * writes real bytes to the temp dir), so a pause that lands with
 * `downloadedBytes == totalBytes` can only be the publish-time
 * re-check.
 */
class SpaceReservePublishTest {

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
        kit = EngineTestKit(
            s,
            deviceProfile = DeviceProfile(DeviceTier.MID, 100),
        )
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(10)
            }
        }
    }

    private suspend fun awaitRowAtLeast(id: Long, bytes: Long, timeoutMs: Long = 60_000) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.downloadedBytes >= bytes) return@withTimeout
                delay(10)
            }
        }
    }

    private suspend fun awaitCompleted(id: Long, timeoutMs: Long = 120_000) {
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = timeoutMs)
    }

    private fun partFile(id: Long): File = File(k().partDir, "$id.part")

    @Test
    fun `part file length equals downloaded bytes after a pause, never twice the file size`() =
        runBlocking {
            val totalBytes = 1L * 1024 * 1024
            // "slow", not "range-ok": a 1 MiB fast download can complete
            // between the 10 ms status polls, so RUNNING would never be
            // observed and the await would time out.
            val id = k().engine.enqueue(EnqueueRequest(srv().url("slow")))
            awaitStatus(id, DownloadStatus.RUNNING)
            awaitRowAtLeast(id, 1)
            k().engine.pause(id)
            awaitStatus(id, DownloadStatus.PAUSED)
            val row = k().repository.get(id)!!
            // Build 14 phone verdict, Bug 2 (2026-12-11): the B-7 2×
            // reserve grew the `.part` to 2× totalBytes on the first
            // worker start, so the pause log read partLen=2× total
            // from the first pause on. The writer is positional, so
            // the part length must be exactly the bytes that landed.
            assertEquals(
                "the .part length must be the downloaded bytes, not a preallocation",
                row.downloadedBytes,
                partFile(id).length(),
            )
            assertTrue(
                "the .part must never be twice the file size",
                partFile(id).length() < totalBytes * 2,
            )
            // The pause is clean: resume completes and publishes.
            k().engine.resume(id)
            awaitCompleted(id)
        }

    @Test
    fun `publish with no free space pauses with OUT_OF_SPACE instead of failing`() =
        runBlocking {
            val totalBytes = 1L * 1024 * 1024
            val id = k().engine.enqueue(EnqueueRequest(srv().url("slow")))
            awaitStatus(id, DownloadStatus.RUNNING)
            awaitRowAtLeast(id, 1)
            // The disk "fills up" mid-transfer: plenty of real space
            // in the temp dir, but the preflight now reports none.
            k().spacePreflight.availableBytes = 0

            awaitStatus(id, DownloadStatus.PAUSED)
            val row = k().repository.get(id)!!
            assertEquals("OUT_OF_SPACE", row.errorReason)
            // The pause landed at publish time, not mid-transfer: the
            // whole file is on disk and the .part is intact for the
            // retry — a failure would have ended the download here.
            assertEquals(totalBytes, row.downloadedBytes)
            assertTrue(partFile(id).exists())
            assertFalse(File(k().publishedDir, row.fileName).exists())

            // Space returns: the same row resumes and publishes.
            k().spacePreflight.availableBytes = Long.MAX_VALUE
            k().engine.resume(id)
            awaitCompleted(id)
        }
}

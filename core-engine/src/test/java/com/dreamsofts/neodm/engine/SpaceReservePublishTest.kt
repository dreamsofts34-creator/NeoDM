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
 * B-7 regression tests (backend stability audit §8, 2026-12-08):
 * the start check demands 2× totalBytes (file + publish copy), so
 * the reservation must hold 2× too — and a publish that finds the
 * space gone mid-transfer pauses with OUT_OF_SPACE instead of
 * failing the download at 100%.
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
    fun `start reserves twice the file size for the publish copy`() = runBlocking {
        val totalBytes = 1L * 1024 * 1024
        // "slow", not "range-ok": a 1 MiB fast download can complete
        // between the 10 ms status polls, so RUNNING would never be
        // observed and the await would time out.
        val id = k().engine.enqueue(EnqueueRequest(srv().url("slow")))
        awaitStatus(id, DownloadStatus.RUNNING)
        val reserved = k().spacePreflight.reservedBytes
        assertTrue(
            "reserve must hold 2x totalBytes ($totalBytes): $reserved",
            reserved.contains(totalBytes * 2),
        )
        assertFalse(
            "the old 1x reserve must be gone: $reserved",
            reserved.contains(totalBytes),
        )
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

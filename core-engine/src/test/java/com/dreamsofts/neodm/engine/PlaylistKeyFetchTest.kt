package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.TransportConnection
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.BufferedSource
import okio.Source
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B-6 (backend stability audit §3/§8): the HLS AES key fetch —
 * cancellable pre-open handle.
 *
 * Before the fix `fetchKey` was a plain blocking GET with no
 * `onAttemptStarted`: a pause during a stalled key fetch waited for
 * the response (or the pause-join timeout) instead of cancelling
 * immediately. These legs drive [PlaylistDownloader] directly with a
 * stalling key source and prove the fetch's attempt is registered
 * with the host (so a pause can cancel it) and the run ends promptly
 * — as Paused when a pause cancelled it, not as a failure.
 *
 * Downloader-level, not engine-level: the playlist harness legs are
 * real-harness-only (the embedded fake serves no manifest scenarios),
 * and the seam under test is the downloader's `decryptStream` →
 * `fetchKey` call, which needs no server at all.
 */
class PlaylistKeyFetchTest {

    private lateinit var tempDir: File
    private lateinit var host: FakePlaylistHost
    private lateinit var source: StallingKeySource
    private lateinit var downloader: PlaylistDownloader
    private lateinit var dao: InMemoryPlaylistSegmentDao

    /** The host side of the playlist seam: records the registered open attempt. */
    private class FakePlaylistHost : PlaylistHost {
        @Volatile var paused: Boolean = false
        @Volatile var cancelled: Boolean = false
        @Volatile var lastAttempt: OpenAttemptHandle? = null

        override fun throttled(source: Source, downloadId: Long): BufferedSource = source.buffer()
        override suspend fun headersFor(row: DownloadEntity): Map<String, String> = emptyMap()
        override fun isPaused(downloadId: Long): Boolean = paused
        override fun isCancelled(downloadId: Long): Boolean = cancelled
        override fun isNetworkWait(downloadId: Long): Boolean = false
        override fun networkWaitReason(downloadId: Long): NetworkWaitReason? = null
        override fun noteBytes(downloadId: Long) {}
        override suspend fun emit(downloadId: Long, event: DownloadEvent) {}
        override suspend fun noteHostLimitEvidence(downloadId: Long, host: String, signal: String) {}
        override fun registerOpenAttempt(downloadId: Long, attempt: OpenAttemptHandle?) {
            lastAttempt = attempt
        }
    }

    /** A segment source whose key fetch stalls until its attempt is cancelled. */
    private class StallingKeySource : PlaylistSegmentSource {
        @Volatile var keyFetchEntered: Boolean = false
        private val keyCancelled = AtomicBoolean(false)

        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection = object : TransportConnection {
            override val status: Int = 200
            override fun header(name: String): String? = null
            override val body: InputStream = ByteArrayInputStream(ByteArray(0))
            override fun cancel() {}
            override fun close() {}
        }

        override suspend fun fetchKey(
            keyUri: String,
            row: DownloadEntity,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): ByteArray? {
            keyFetchEntered = true
            // A stalled key fetch: no bytes arrive until the attempt
            // is cancelled — the real transport's Call.cancel()
            // unblocks the same way.
            onAttemptStarted?.invoke(OpenAttemptHandle { keyCancelled.set(true) })
            while (!keyCancelled.get()) {
                delay(50)
            }
            return null
        }
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-key-fetch-test").toFile()
        dao = InMemoryPlaylistSegmentDao()
        host = FakePlaylistHost()
        source = StallingKeySource()
        val profile = DeviceProfile(DeviceTier.MID, 2_000)
        downloader = PlaylistDownloader(
            playlistDao = dao,
            partDir = tempDir,
            deviceProfile = profile,
            spacePreflight = FakeSpacePreflight(),
            bufferPool = BufferPool(profile.bufferSizeBytes, profile.maxConcurrentWorkers + 2),
            source = source,
            host = host,
        )
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    /** One encrypted segment (key + manifest IV) on a RUNNING row. */
    private suspend fun seedEncryptedRow(): DownloadEntity {
        val row = DownloadEntity(
            id = 1,
            url = "http://127.0.0.1/playlist.m3u8",
            fileName = "aes.ts",
            partPath = File(tempDir, "1.part").absolutePath,
            status = DownloadStatus.RUNNING,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L,
        )
        dao.insertAll(
            listOf(
                PlaylistSegmentEntity(
                    downloadId = 1,
                    segmentIndex = 0,
                    url = "http://127.0.0.1/seg0.ts",
                    byteRange = null,
                    keyRef = PlaylistSegmentCodec.encodeKey(
                        "http://127.0.0.1/key1.bin",
                        "00000000000000000000000000000000",
                    ),
                    tempFile = File(tempDir, "seg0.tmp").absolutePath,
                    state = SegmentState.PENDING,
                ),
            ),
        )
        return row
    }

    /** Waits for the key fetch's attempt to be registered with the host. */
    private suspend fun awaitKeyAttempt(): OpenAttemptHandle {
        return withTimeout(10_000) {
            var attempt: OpenAttemptHandle? = null
            while (attempt == null) {
                attempt = host.lastAttempt
                if (attempt == null) delay(25)
            }
            attempt
        }
    }

    @Test
    fun `stalled key fetch is cancelled through the registered attempt and the run ends promptly`() = runBlocking {
        val row = seedEncryptedRow()
        val runJob = async { downloader.run(row) }
        // Without the B-6 threading the attempt is never delivered,
        // so this wait times out: the test cannot cancel what was
        // never registered.
        val attempt = awaitKeyAttempt()
        assertTrue("the key fetch must have been entered", source.keyFetchEntered)
        assertNotNull("the key fetch attempt must be registered", attempt)
        attempt.cancel()
        val outcome = withTimeout(10_000) { runJob.await() }
        assertTrue(
            "a cancelled key fetch must end the run promptly, got $outcome",
            outcome is PlaylistOutcome.Failed,
        )
        assertEquals("DECRYPT_FAILED", (outcome as PlaylistOutcome.Failed).reason)
    }

    @Test
    fun `key fetch cancelled by a pause lands as Paused not Failed`() = runBlocking {
        val row = seedEncryptedRow()
        val runJob = async { downloader.run(row) }
        val attempt = awaitKeyAttempt()
        // pause() sets the flag BEFORE cancelling the attempt —
        // mirror that order: the decrypt failure must land as the
        // user's pause, never as a DECRYPT_FAILED on a paused row.
        host.paused = true
        attempt.cancel()
        val outcome = withTimeout(10_000) { runJob.await() }
        assertTrue(
            "a pause-cancelled key fetch must pause, got $outcome",
            outcome is PlaylistOutcome.Paused,
        )
    }
}

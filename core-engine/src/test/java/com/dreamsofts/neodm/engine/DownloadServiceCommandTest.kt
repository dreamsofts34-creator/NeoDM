package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Spec 025 G2 (§11): the service command protocol — one test per
 * action. The engine is a recording fake (the dispatcher only drives
 * the [DownloadEngine] interface); the repository is the in-memory
 * one, so the row writes are real.
 */
class DownloadServiceCommandTest {

    private class RecordingEngine : DownloadEngine {
        val resumed = mutableListOf<Long>()
        val paused = mutableListOf<Long>()
        val cancelled = mutableListOf<Long>()

        override suspend fun enqueue(request: EnqueueRequest): Long = error("not used")
        override suspend fun probe(
            url: String,
            proxyOverride: ProxyOverride?,
            ftpCredentialRef: CredentialRef?,
        ): ProbeResult = error("not used")

        override suspend fun pause(id: Long) {
            paused += id
        }

        override suspend fun resume(id: Long) {
            resumed += id
        }

        override suspend fun cancel(id: Long) {
            cancelled += id
        }

        override suspend fun forceStart(id: Long) {
            resumed += id
        }

        override suspend fun removeLeftoverParts(): Int = 0

        override suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?) = Unit
        override suspend fun resumeIfSpaceAvailable() = Unit
        override suspend fun restartModule() = Unit
        override suspend fun awaitReady() = Unit
        override fun observe(id: Long): Flow<DownloadEvent> = emptyFlow()
        override fun observeAll(): Flow<List<DownloadSummary>> = emptyFlow()
    }

    private lateinit var repository: InMemoryRepository
    private lateinit var engine: RecordingEngine
    private lateinit var dispatcher: DownloadServiceCommandDispatcher

    @Before
    fun setUp() {
        repository = InMemoryRepository()
        engine = RecordingEngine()
        dispatcher = DownloadServiceCommandDispatcher(engine, repository)
    }

    private suspend fun seed(
        status: DownloadStatus = DownloadStatus.QUEUED,
        retryCount: Int = 0,
        nextRetryAt: Long? = null,
        systemDownloadId: Long? = null,
        cookieRef: String? = null,
    ): Long = repository.insert(
        DownloadEntity(
            url = "http://127.0.0.1/file.bin",
            fileName = "file.bin",
            partPath = "/tmp/file.bin.part",
            totalBytes = 1024,
            downloadedBytes = 0,
            status = status,
            retryCount = retryCount,
            nextRetryAt = nextRetryAt,
            systemDownloadId = systemDownloadId,
            cookieRef = cookieRef,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L,
        ),
    )

    @Test
    fun `auto download resumes every queued row`() = runBlocking {
        val a = seed()
        val b = seed()
        seed(status = DownloadStatus.PAUSED)
        val result = dispatcher.dispatch(DownloadServiceCommand.AutoDownload)
        assertEquals(CommandResult.Done(listOf(a, b)), result)
        assertEquals(listOf(a, b), engine.resumed)
    }

    @Test
    fun `download list resumes every queued row`() = runBlocking {
        val a = seed()
        val result = dispatcher.dispatch(DownloadServiceCommand.DownloadList)
        assertEquals(CommandResult.Done(listOf(a)), result)
        assertEquals(listOf(a), engine.resumed)
    }

    @Test
    fun `force download list clears the retry backoff then resumes`() = runBlocking {
        val id = seed(status = DownloadStatus.PAUSED, retryCount = 3, nextRetryAt = 9_999_999L)
        val result = dispatcher.dispatch(DownloadServiceCommand.ForceDownloadList(listOf(id)))
        assertEquals(CommandResult.Done(listOf(id)), result)
        val row = repository.get(id)!!
        assertEquals(0, row.retryCount)
        assertNull(row.nextRetryAt)
        assertEquals(listOf(id), engine.resumed)
    }

    @Test
    fun `download resumes one row and fails on an unknown id`() = runBlocking {
        val id = seed(status = DownloadStatus.PAUSED)
        assertEquals(CommandResult.Done(listOf(id)), dispatcher.dispatch(DownloadServiceCommand.Download(id)))
        assertEquals(listOf(id), engine.resumed)
        assertTrue(dispatcher.dispatch(DownloadServiceCommand.Download(999)) is CommandResult.Failed)
    }

    @Test
    fun `pause pauses the listed rows`() = runBlocking {
        val a = seed()
        val b = seed()
        assertEquals(CommandResult.Done(), dispatcher.dispatch(DownloadServiceCommand.Pause(listOf(a, b))))
        assertEquals(listOf(a, b), engine.paused)
    }

    @Test
    fun `delete list cancels then removes the rows`() = runBlocking {
        val a = seed()
        val b = seed(status = DownloadStatus.PAUSED)
        assertEquals(CommandResult.Done(), dispatcher.dispatch(DownloadServiceCommand.DeleteList(listOf(a, b))))
        assertEquals(listOf(a, b), engine.cancelled)
        assertNull(repository.get(a))
        assertNull(repository.get(b))
    }

    @Test
    fun `delete list removes the rows session-cookie aliases`() = runBlocking {
        val store = InMemoryCredentialStore()
        val aliasA = "browser-cookie-00000000-0000-0000-0000-000000000011"
        val aliasB = "browser-cookie-00000000-0000-0000-0000-000000000012"
        store.store(CredentialRef(aliasA), "session=aaa".toCharArray())
        store.store(CredentialRef(aliasB), "session=bbb".toCharArray())
        val a = seed(cookieRef = aliasA)
        val b = seed(status = DownloadStatus.PAUSED, cookieRef = aliasB)
        // The service path (ACTION_DELETE_LIST) removes aliases the
        // same as the UI path — the alias must not survive a delete
        // that bypasses DownloadCommands.
        val withStore = DownloadServiceCommandDispatcher(engine, repository, credentialStore = store)
        assertEquals(CommandResult.Done(), withStore.dispatch(DownloadServiceCommand.DeleteList(listOf(a, b))))
        assertEquals(listOf(a, b), engine.cancelled)
        assertNull(repository.get(a))
        assertNull(repository.get(b))
        assertNull("row a's alias must die with the row", store.resolve(CredentialRef(aliasA)))
        assertNull("row b's alias must die with the row", store.resolve(CredentialRef(aliasB)))
    }

    @Test
    fun `download row inserted resumes a queued row`() = runBlocking {
        val id = seed()
        assertEquals(CommandResult.Done(listOf(id)), dispatcher.dispatch(DownloadServiceCommand.DownloadRowInserted(id)))
        assertEquals(listOf(id), engine.resumed)
    }

    @Test
    fun `system download complete resolves the row by its system id`() = runBlocking {
        val id = seed(systemDownloadId = 42L)
        assertEquals(
            CommandResult.SystemDownload(id),
            dispatcher.dispatch(DownloadServiceCommand.SystemDownloadComplete(42L)),
        )
        // An unknown system id is not ours — nothing to do.
        assertEquals(
            CommandResult.Done(),
            dispatcher.dispatch(DownloadServiceCommand.SystemDownloadComplete(43L)),
        )
    }

    @Test
    fun `merge files is unsupported until the A V leg downloader lands`() = runBlocking {
        val result = dispatcher.dispatch(DownloadServiceCommand.MergeFiles(listOf(seed())))
        assertTrue(result is CommandResult.Unsupported)
        assertTrue(engine.resumed.isEmpty())
    }

    @Test
    fun `userscript download is unsupported until Batch J`() = runBlocking {
        val result = dispatcher.dispatch(DownloadServiceCommand.UserscriptDownload(seed()))
        assertTrue(result is CommandResult.Unsupported)
        assertTrue(engine.resumed.isEmpty())
    }

    @Test
    fun `torrent apply change is unsupported while torrent is plan-only`() = runBlocking {
        assertTrue(
            dispatcher.dispatch(DownloadServiceCommand.TorrentApplyChange) is CommandResult.Unsupported,
        )
    }

    @Test
    fun `remove non-running torrents is unsupported while torrent is plan-only`() = runBlocking {
        assertTrue(
            dispatcher.dispatch(DownloadServiceCommand.RemoveNonRunningTorrents) is CommandResult.Unsupported,
        )
    }

    @Test
    fun `remove filename from cache is unsupported - NeoDM has no filename cache`() = runBlocking {
        assertTrue(
            dispatcher.dispatch(DownloadServiceCommand.RemoveFilenameFromCache) is CommandResult.Unsupported,
        )
    }

    @Test
    fun `force download never revives a terminal row`() = runBlocking {
        val id = seed(status = DownloadStatus.COMPLETED)
        assertEquals(CommandResult.Done(emptyList()), dispatcher.dispatch(DownloadServiceCommand.ForceDownload(id)))
        assertTrue(engine.resumed.isEmpty())
    }
}

package com.dreamsofts.neodm.automation

import com.dreamsofts.neodm.data.BranchQueryBuilder
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PromotionSnapshot
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadEvent
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 3 (T006, contracts §8): `DownloadCommands` is the single write
 * path — the tests pin its contract, not the engine's: no settings
 * access (there is no settings object here at all — the test would not
 * compile if one were added), unknown ids no-op, `remove` pauses first
 * and deletes files only on explicit instruction, `startQueue` resumes
 * the snapshot's QUEUED rows in order, `stopQueue` pauses only the
 * active rows of that queue.
 */
class DownloadCommandsTest {

    private fun row(id: Long, status: DownloadStatus, queueId: Long? = null) =
        DownloadEntity(
            id = id,
            url = "https://127.0.0.1/$id.bin",
            fileName = "$id.bin",
            partPath = "/tmp/$id.part",
            status = status,
            queueId = queueId,
            createdAt = 1000,
            updatedAt = 1000,
        )

    @Test
    fun `probe delegates to the engine and creates no row`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(engine, repo)
        val result = commands.probe("https://127.0.0.1/file.bin")
        assertEquals("https://127.0.0.1/file.bin", result.finalUrl)
        assertEquals(1024L, result.totalBytes)
        assertTrue(engine.probed.isNotEmpty())
        assertTrue(repo.rows.isEmpty())
    }

    @Test
    fun `add enqueues the request and returns the engine id`() = runTest {
        val engine = FakeDownloadEngine()
        val commands = DefaultDownloadCommands(engine, FakeDownloadRepository())
        val id = commands.add(EnqueueRequest(url = "https://127.0.0.1/a.bin", startNow = false))
        assertEquals(1L, id)
        assertEquals(1, engine.enqueued.size)
        assertEquals(false, engine.enqueued[0].startNow)
    }

    @Test
    fun `remove on an unknown id is a no-op`() = runTest {
        val engine = FakeDownloadEngine()
        val commands = DefaultDownloadCommands(engine, FakeDownloadRepository())
        commands.remove(999L)
        commands.remove(999L, deleteFiles = true)
        assertTrue(engine.paused.isEmpty())
        assertTrue(engine.cancelled.isEmpty())
    }

    @Test
    fun `remove pauses first, cancels, deletes the row, and keeps files by default`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val deletedUris = mutableListOf<String>()
        val commands = DefaultDownloadCommands(engine, repo) { uri -> deletedUris += uri }
        val id = repo.insert(
            row(0, DownloadStatus.RUNNING).copy(publishedUri = "content://media/1"),
        )
        commands.remove(id)
        assertEquals(listOf(id), engine.paused)
        assertEquals(listOf(id), engine.cancelled)
        assertNull(repo.get(id))
        assertTrue(deletedUris.isEmpty())
    }

    @Test
    fun `remove with deleteFiles deletes the published file`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val deletedUris = mutableListOf<String>()
        val commands = DefaultDownloadCommands(engine, repo) { uri -> deletedUris += uri }
        val id = repo.insert(
            row(0, DownloadStatus.COMPLETED).copy(publishedUri = "content://media/7"),
        )
        commands.remove(id, deleteFiles = true)
        assertEquals(listOf("content://media/7"), deletedUris)
        assertNull(repo.get(id))
    }

    @Test
    fun `startQueue resumes the snapshot QUEUED rows in order`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        repo.insert(row(0, DownloadStatus.QUEUED, queueId = 5L))
        repo.insert(row(0, DownloadStatus.QUEUED, queueId = 5L))
        repo.insert(row(0, DownloadStatus.RUNNING, queueId = 5L))
        repo.insert(row(0, DownloadStatus.QUEUED, queueId = 6L))
        val commands = DefaultDownloadCommands(engine, repo)
        commands.startQueue(5L)
        // Only queue 5's QUEUED rows, in id order; the RUNNING row and
        // queue 6's row are untouched.
        assertEquals(listOf(1L, 2L), engine.resumed)
    }

    @Test
    fun `stopQueue pauses only the active rows of that queue`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        repo.insert(row(0, DownloadStatus.RUNNING, queueId = 5L))
        repo.insert(row(0, DownloadStatus.RETRY_WAIT, queueId = 5L))
        repo.insert(row(0, DownloadStatus.WAITING_NETWORK, queueId = 5L))
        repo.insert(row(0, DownloadStatus.PAUSED, queueId = 5L))
        repo.insert(row(0, DownloadStatus.QUEUED, queueId = 5L))
        repo.insert(row(0, DownloadStatus.RUNNING, queueId = 6L))
        val commands = DefaultDownloadCommands(engine, repo)
        commands.stopQueue(5L)
        assertEquals(listOf(1L, 2L, 3L), engine.paused)
    }

    @Test
    fun `list returns the engine summaries`() = runTest {
        val engine = FakeDownloadEngine()
        engine.summaries.value = listOf(
            DownloadSummary(1L, "a.bin", DownloadStatus.RUNNING, 10, 100),
        )
        val commands = DefaultDownloadCommands(engine, FakeDownloadRepository())
        val listed = commands.list().first()
        assertEquals(1, listed.size)
        assertEquals("a.bin", listed[0].fileName)
    }

    // ---- Phase 7.1 (T046, FR-702/FR-704/FR-706, SC-7.1) ----
    //
    // The schema legs prove the registry's contract: validation runs
    // before any engine call, and a schema change without a code
    // change is impossible by construction (the schema is generated
    // from the arg DTOs — see CommandSchemaTest legs below). The gate
    // legs prove the external path closes when the master switch is
    // OFF, while the UI's local path (DefaultDownloadCommands) is
    // never gated.

    @Test
    fun `schema is generated from the DTO with url the only required add field`() {
        val schema = CommandSchema.schemaFor(McpTool.ADD_DOWNLOAD)
        assertEquals("object", schema["type"]?.jsonPrimitive?.content)
        assertEquals(false, schema["additionalProperties"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals(
            listOf("url"),
            schema["required"]?.jsonArray?.map { it.jsonPrimitive.content },
        )
        val properties = schema["properties"]?.jsonObject
        assertTrue(properties?.containsKey("url") == true)
        assertTrue(properties?.containsKey("checksum") == true)
        assertTrue(properties?.containsKey("fileName") == true)
        assertEquals("string", properties?.get("url")?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertEquals("integer", properties?.get("queueId")?.jsonObject?.get("type")?.jsonPrimitive?.content)
        val ids = CommandSchema.schemaFor(McpTool.PAUSE_DOWNLOADS)["properties"]
            ?.jsonObject?.get("ids")?.jsonObject
        assertEquals("array", ids?.get("type")?.jsonPrimitive?.content)
        assertEquals(
            "integer",
            ids?.get("items")?.jsonObject?.get("type")?.jsonPrimitive?.content,
        )
    }

    @Test
    fun `schema rejects a malformed URL and a bad checksum`() {
        assertThrows(CommandValidationException::class.java) {
            CommandSchema.validate(
                McpTool.ADD_DOWNLOAD,
                kotlinx.serialization.json.buildJsonObject {
                    put("url", "not a url")
                },
            )
        }
        assertThrows(CommandValidationException::class.java) {
            CommandSchema.validate(
                McpTool.ADD_DOWNLOAD,
                kotlinx.serialization.json.buildJsonObject {
                    put("url", "https://127.0.0.1/a.bin")
                    put("checksum", "ZZZ")
                },
            )
        }
        // Unknown keys are rejected (additionalProperties: false).
        assertThrows(CommandValidationException::class.java) {
            CommandSchema.validate(
                McpTool.ADD_DOWNLOAD,
                kotlinx.serialization.json.buildJsonObject {
                    put("url", "https://127.0.0.1/a.bin")
                    put("cookie", "session=abc")
                },
            )
        }
    }

    @Test
    fun `schema rejects magnet and torrent with support nahi`() {
        val magnet = assertThrows(CommandValidationException::class.java) {
            CommandSchema.validate(
                McpTool.ADD_DOWNLOAD,
                kotlinx.serialization.json.buildJsonObject {
                    put("url", "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567")
                },
            )
        }
        assertEquals("support nahi", magnet.message)
        val torrent = assertThrows(CommandValidationException::class.java) {
            CommandSchema.validate(
                McpTool.ADD_DOWNLOAD,
                kotlinx.serialization.json.buildJsonObject {
                    put("url", "https://127.0.0.1/files/ubuntu.torrent")
                },
            )
        }
        assertEquals("support nahi", torrent.message)
    }

    @Test
    fun `schema accepts a valid add and maps it to the engine request`() {
        val args = AddDownloadArgs(
            url = "https://127.0.0.1/a.bin",
            startNow = false,
            queueId = 5L,
            folder = "Videos",
            fileName = "a.bin",
            categoryId = 2L,
            checksum = "a".repeat(64),
            referer = "https://127.0.0.1/",
            userAgent = "NeoDM/1.0",
        )
        CommandSchema.validate(
            McpTool.ADD_DOWNLOAD,
            kotlinx.serialization.json.Json.encodeToJsonElement(AddDownloadArgs.serializer(), args).jsonObject,
        )
        val request = CommandSchema.toEnqueueRequest(args)
        assertEquals("https://127.0.0.1/a.bin", request.url)
        assertEquals("a.bin", request.fileNameOverride)
        assertEquals("a".repeat(64), request.expectedHash)
        assertEquals(false, request.startNow)
        assertEquals(5L, request.queueId)
        assertEquals(2L, request.categoryId)
        assertEquals("Videos", request.destination)
        assertEquals("https://127.0.0.1/", request.referrer)
        assertEquals("NeoDM/1.0", request.userAgent)
        assertEquals(SourceType.MCP, request.sourceType)
    }

    @Test
    fun `schema rejects empty ids and an unknown list status`() {
        assertThrows(CommandValidationException::class.java) {
            CommandSchema.validate(
                McpTool.PAUSE_DOWNLOADS,
                kotlinx.serialization.json.buildJsonObject {
                    put(
                        "ids",
                        kotlinx.serialization.json.buildJsonArray {},
                    )
                },
            )
        }
        assertThrows(CommandValidationException::class.java) {
            CommandSchema.validate(
                McpTool.LIST_DOWNLOADS,
                kotlinx.serialization.json.buildJsonObject {
                    put("status", "BOGUS")
                },
            )
        }
        // A valid status filter passes.
        CommandSchema.validate(
            McpTool.LIST_DOWNLOADS,
            kotlinx.serialization.json.buildJsonObject {
                put("status", "RUNNING")
                put("query", "mp4")
            },
        )
    }

    @Test
    fun `gate OFF refuses every command and the engine sees nothing`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val gated = AutomationGate(
            mcpEnabled = flowOf(false),
            commands = DefaultDownloadCommands(engine, repo),
        )
        assertRefused { gated.add(EnqueueRequest(url = "https://127.0.0.1/a.bin")) }
        assertRefused { gated.pause(1L) }
        assertRefused { gated.resume(1L) }
        assertRefused { gated.remove(1L) }
        assertRefused { gated.startQueue(5L) }
        assertRefused { gated.stopQueue(5L) }
        assertRefused { gated.probe("https://127.0.0.1/a.bin") }
        assertRefused { gated.list().first() }
        assertRefused {
            gated.observeBranch(null, DownloadSort.DATE, groupByQueue = false).first()
        }
        assertTrue(engine.probed.isEmpty())
        assertTrue(engine.enqueued.isEmpty())
        assertTrue(engine.paused.isEmpty())
        assertTrue(engine.resumed.isEmpty())
        assertTrue(engine.cancelled.isEmpty())
        assertTrue(repo.rows.isEmpty())
    }

    @Test
    fun `gate ON delegates every command`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val gated = AutomationGate(
            mcpEnabled = flowOf(true),
            commands = DefaultDownloadCommands(engine, repo),
        )
        assertEquals(1L, gated.add(EnqueueRequest(url = "https://127.0.0.1/a.bin")))
        gated.pause(1L)
        gated.resume(1L)
        assertEquals(listOf(1L), engine.paused)
        assertEquals(listOf(1L), engine.resumed)
        assertEquals(1024L, gated.probe("https://127.0.0.1/a.bin").totalBytes)
        assertTrue(gated.list().first().isEmpty())
    }

    private suspend fun assertRefused(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: AutomationGateClosedException) {
            return
        }
        fail("expected AutomationGateClosedException")
    }
}

/** Records engine calls; never touches a database or the network. */
private class FakeDownloadEngine : DownloadEngine {
    val probed = mutableListOf<String>()
    val enqueued = mutableListOf<EnqueueRequest>()
    val paused = mutableListOf<Long>()
    val resumed = mutableListOf<Long>()
    val cancelled = mutableListOf<Long>()
    val summaries = MutableStateFlow<List<DownloadSummary>>(emptyList())
    private var nextId = 1L

    override suspend fun enqueue(request: EnqueueRequest): Long {
        enqueued += request
        return nextId++
    }

    override suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride?,
        ftpCredentialRef: CredentialRef?,
    ): ProbeResult {
        probed += url
        return ProbeResult(
            finalUrl = url,
            redirectTrail = emptyList(),
            totalBytes = 1024,
            rangeSupported = true,
            etag = null,
            etagWeak = null,
            lastModified = null,
            fileName = "file.bin",
            mimeType = "application/octet-stream",
            isTrap = false,
            failureReason = null,
        )
    }

    override suspend fun pause(id: Long) {
        paused += id
    }

    override suspend fun resume(id: Long) {
        resumed += id
    }

    override suspend fun cancel(id: Long) {
        cancelled += id
    }

    override suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?) = Unit
    override suspend fun resumeIfSpaceAvailable() = Unit
    override suspend fun restartModule() = Unit
    override fun observe(id: Long): Flow<DownloadEvent> = flowOf()
    override fun observeAll(): Flow<List<DownloadSummary>> = summaries
}

/** Minimal in-memory [DownloadRepository]: rows only, no segments. */
private class FakeDownloadRepository : DownloadRepository {
    val rows = mutableMapOf<Long, DownloadEntity>()
    private var nextId = 1L
    private val allFlow = MutableStateFlow<List<DownloadEntity>>(emptyList())

    private fun refresh() {
        allFlow.value = rows.values.sortedByDescending { it.createdAt }
    }

    override fun observe(id: Long): Flow<DownloadEntity?> =
        allFlow.map { list -> list.firstOrNull { it.id == id } }

    override suspend fun get(id: Long): DownloadEntity? = rows[id]

    override fun observeAll(): Flow<List<DownloadEntity>> = allFlow

    override fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
    ): Flow<List<DownloadEntity>> =
        allFlow.map { BranchQueryBuilder.applyInMemory(it, statuses, sort, groupByQueue) }

    override suspend fun getBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
    ): List<DownloadEntity> =
        BranchQueryBuilder.applyInMemory(rows.values.toList(), statuses, sort, groupByQueue)

    override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
        rows.values.filter { it.status == status }

    override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
        rows.values.filter { it.status in statuses }

    override suspend fun getHistoryByStatuses(
        statuses: List<DownloadStatus>,
    ): List<DownloadEntity> = getByStatuses(statuses)

    override suspend fun getByQueueAndStatuses(
        queueId: Long?,
        statuses: List<DownloadStatus>,
    ): List<DownloadEntity> =
        rows.values.filter { it.queueId == queueId && it.status in statuses }

    override suspend fun getPromotionSnapshot(queueId: Long?): PromotionSnapshot {
        val queued = rows.values
            .filter { it.status == DownloadStatus.QUEUED && it.queueId == queueId }
            .sortedWith(
                compareByDescending<DownloadEntity> { it.priority }.thenBy { it.createdAt },
            )
        val running = rows.values.count {
            it.status == DownloadStatus.RUNNING && it.queueId == queueId
        }
        return PromotionSnapshot(queued, running)
    }

    override suspend fun insert(download: DownloadEntity): Long {
        val id = nextId++
        rows[id] = download.copy(id = id)
        refresh()
        return id
    }

    override suspend fun update(download: DownloadEntity) {
        rows[download.id] = download
        refresh()
    }

    override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long) = Unit

    override suspend fun setPriority(id: Long, priority: Int, nowMs: Long) {
        rows[id]?.let { rows[id] = it.copy(priority = priority, updatedAt = nowMs) }
        refresh()
    }

    override suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, nowMs: Long) {
        rows[id]?.let { rows[id] = it.copy(nextRetryAt = nextRetryAt, updatedAt = nowMs) }
        refresh()
    }

    override suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long) {
        rows[id]?.let { rows[id] = it.copy(status = status, updatedAt = nowMs) }
        refresh()
    }

    override suspend fun insertSegment(segment: SegmentEntity): Long = 0
    override suspend fun getSegments(downloadId: Long): List<SegmentEntity> = emptyList()
    override suspend fun updateSegment(segment: SegmentEntity) = Unit
    override suspend fun checkpoint(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) = Unit
    override suspend fun checkpointSegments(downloadId: Long, checkpoints: Map<Long, Long>, now: Long) = Unit
    override suspend fun splitSegment(
        downloadId: Long,
        victimId: Long,
        splitPoint: Long,
        newSegmentIndex: Int,
        now: Long,
    ): Long? = null

    override suspend fun completeSegment(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) = Unit

    override suspend fun replaceSegments(downloadId: Long, segments: List<SegmentEntity>, now: Long) = Unit

    override suspend fun delete(id: Long) {
        rows.remove(id)
        refresh()
    }
}

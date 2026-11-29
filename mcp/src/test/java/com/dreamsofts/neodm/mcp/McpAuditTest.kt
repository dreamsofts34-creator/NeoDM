package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.automation.McpTool
import com.dreamsofts.neodm.data.AuditLogDao
import com.dreamsofts.neodm.data.AuditLogEntity
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 7.8 (T069, SC-7.8): the audit log.
 *
 * Drives the real [McpToolRegistry] + the real [RoomAuditLogger]
 * over an in-memory [AuditLogDao] fake that implements the 500-row
 * ring exactly like the Room DAO (insert + prune to the newest
 * [keep] by id). The logger is async (fire-and-forget on a scope),
 * so the tests pass the [runTest] scope and [advanceUntilIdle]
 * before reading rows.
 *
 * The manifest leg reads the real `:app` manifest from the module
 * directory (the `ModuleSetTest` file-read precedent) and asserts
 * `android:allowBackup="false"` (FR-773).
 */
class McpAuditTest {

    private class FakeAuditLogDao : AuditLogDao {
        private val rows = mutableListOf<AuditLogEntity>()
        private var nextId = 1L
        private val flow = MutableStateFlow<List<AuditLogEntity>>(emptyList())

        private fun emit() {
            flow.value = rows.sortedByDescending { it.ts }
        }

        override suspend fun insertRaw(entity: AuditLogEntity): Long {
            val row = entity.copy(id = nextId++)
            rows += row
            emit()
            return row.id
        }

        override suspend fun insertAndPrune(entity: AuditLogEntity, keep: Int) {
            insertRaw(entity)
            prune(keep)
        }

        override suspend fun prune(keep: Int) {
            val idsToKeep = rows.sortedByDescending { it.id }.take(keep).map { it.id }.toSet()
            rows.removeAll { it.id !in idsToKeep }
            emit()
        }

        override suspend fun recent(limit: Int): List<AuditLogEntity> =
            rows.sortedByDescending { it.ts }.take(limit)

        override fun observeRecent(limit: Int): Flow<List<AuditLogEntity>> = flow

        override suspend fun count(): Int = rows.size

        fun allRows(): List<AuditLogEntity> = rows.toList()
    }

    /** A DAO whose writes always fail (the FR-776 leg). */
    private class ThrowingAuditLogDao(private val delegate: FakeAuditLogDao) : AuditLogDao by delegate {
        override suspend fun insertRaw(entity: AuditLogEntity): Long =
            throw IllegalStateException("disk full (test)")

        override suspend fun insertAndPrune(entity: AuditLogEntity, keep: Int) {
            throw IllegalStateException("disk full (test)")
        }
    }

    private class Harness(
        downloads: Boolean = true,
        queue: Boolean = true,
        dao: AuditLogDao = FakeAuditLogDao(),
    ) {
        val dao = dao
        val commands = FakeMcpCommands()
        val gate = SettingsPermissionGate(
            MutableStateFlow(downloads),
            MutableStateFlow(queue),
            MutableStateFlow(false),
        )
        var nowMs = 1_000_000L
        lateinit var logger: RoomAuditLogger
        lateinit var registry: McpToolRegistry
    }

    /** Builds the logger + registry inside runTest so the logger can use the test scope. */
    private fun Harness.build(scope: kotlinx.coroutines.CoroutineScope) {
        logger = RoomAuditLogger(dao, scope)
        registry = McpToolRegistry(
            commands = commands,
            permissionGate = gate,
            audit = logger,
            freeDiskBytes = { 12345L },
            clockMs = { nowMs },
        )
    }

    private fun addArgs(url: String): JsonObject = buildJsonObject {
        put("url", url)
    }

    private fun idsArgs(): JsonObject = buildJsonObject {
        putJsonArray("ids") { add(1L) }
    }

    @Test
    fun `every action writes one row with tool outcome and timestamp`() = runTest {
        val h = Harness()
        h.build(this)

        h.registry.call(McpTool.LIST_DOWNLOADS, buildJsonObject {}, "device-1")
        advanceUntilIdle()
        h.registry.call(McpTool.PAUSE_DOWNLOADS, idsArgs(), "device-1")
        advanceUntilIdle()
        // A refused call (queue OFF for this harness) writes a row too.
        val deniedHarness = Harness(downloads = true, queue = false)
        deniedHarness.build(this)
        runCatching {
            deniedHarness.registry.call(McpTool.START_QUEUE, buildJsonObject {}, "device-1")
        }
        advanceUntilIdle()

        val rows = (h.dao as FakeAuditLogDao).allRows()
        assertEquals(2, rows.size)
        assertEquals("list_downloads", rows[0].tool)
        assertEquals("OK", rows[0].outcome)
        assertEquals("device-1", rows[0].callerId)
        assertEquals(1_000_000L, rows[0].ts)
        assertEquals("{}", rows[0].argsRedacted)
        assertEquals("pause_downloads", rows[1].tool)
        assertEquals("OK", rows[1].outcome)

        val deniedRows = (deniedHarness.dao as FakeAuditLogDao).allRows()
        assertEquals(1, deniedRows.size)
        assertEquals("start_queue", deniedRows[0].tool)
        assertTrue(deniedRows[0].outcome.startsWith("REFUSED:"))
        assertTrue(deniedRows[0].outcome.contains("OFF"))
    }

    @Test
    fun `a failed call writes an ERROR row`() = runTest {
        val h = Harness()
        h.build(this)

        // Malformed URL fails schema validation before any engine call.
        runCatching {
            h.registry.call(McpTool.ADD_DOWNLOAD, addArgs("not-a-url"), "device-1")
        }
        advanceUntilIdle()

        val rows = (h.dao as FakeAuditLogDao).allRows()
        assertEquals(1, rows.size)
        assertEquals("add_download", rows[0].tool)
        assertTrue(rows[0].outcome.startsWith("ERROR:"))
        assertTrue(h.commands.added.isEmpty())
    }

    @Test
    fun `credential-bearing args never appear in a row`() = runTest {
        val h = Harness()
        h.build(this)
        val secret = "SECRET123"

        // A URL carrying a token in its query — whether validation
        // accepts it (allowed leg) or rejects it (failed leg), no row
        // may ever contain the token.
        runCatching {
            h.registry.call(
                McpTool.ADD_DOWNLOAD,
                addArgs("https://example.com/file.bin?token=$secret"),
                "device-1",
            )
        }
        advanceUntilIdle()

        val rows = (h.dao as FakeAuditLogDao).allRows()
        assertEquals(1, rows.size)
        for (row in rows) {
            assertFalse(row.tool.contains(secret))
            assertFalse(row.callerId.contains(secret))
            assertFalse(row.argsRedacted.contains(secret))
            assertFalse(row.outcome.contains(secret))
        }
    }

    @Test
    fun `redactArgs keeps safe args and drops credentials and token URLs`() {
        val redacted = RoomAuditLogger.redactArgs(
            buildJsonObject {
                put("url", "https://example.com/file.bin?token=SECRET123")
                put("token", "SECRET123")
                put("queueId", 7)
                put("startNow", true)
                putJsonArray("ids") { add(1L); add(2L) }
                put("checksum", "abc123")
            },
        )

        assertFalse(redacted.contains("SECRET123"))
        assertTrue(redacted.contains("https://example.com"))
        assertFalse(redacted.contains("file.bin?token"))
        assertTrue(redacted.contains("\"queueId\":7"))
        assertTrue(redacted.contains("\"startNow\":true"))
        assertTrue(redacted.contains("\"token\":\"[redacted]\""))
        assertTrue(redacted.contains("\"ids\":\"[2 items]\""))
        assertTrue(redacted.contains("\"checksum\":\"abc123\""))
    }

    @Test
    fun `sanitizeReason strips token URLs and masks credential values`() {
        val cleaned = RoomAuditLogger.sanitizeReason(
            "invalid URL https://example.com/f.bin?token=SECRET123 (token = SECRET123)",
        )
        assertFalse(cleaned.contains("SECRET123"))
        assertFalse(cleaned.contains("?token="))
        assertTrue(cleaned.contains("https://example.com"))
        assertTrue(cleaned.contains("token = [redacted]"))
        assertEquals("unknown", RoomAuditLogger.sanitizeReason(null))
        assertEquals("unknown", RoomAuditLogger.sanitizeReason("   "))
    }

    @Test
    fun `more than 500 actions prune to 500`() = runTest {
        val h = Harness()
        h.build(this)

        repeat(505) { i ->
            h.nowMs = 1_000_000L + i
            h.logger.log(
                AuditEntry("list_downloads", "device-1", AuditOutcome.ALLOWED, null, h.nowMs),
            )
        }
        advanceUntilIdle()

        val dao = h.dao as FakeAuditLogDao
        assertEquals(500, dao.count())
        val oldestKept = dao.allRows().minOf { it.ts }
        assertEquals(1_000_000L + 5, oldestKept)
    }

    @Test
    fun `audit-write failure never breaks the tool call`() = runTest {
        val throwingDao = ThrowingAuditLogDao(FakeAuditLogDao())
        val h = Harness(dao = throwingDao)
        h.build(this)

        val result = h.registry.call(McpTool.LIST_DOWNLOADS, buildJsonObject {}, "device-1")
        advanceUntilIdle()

        assertTrue(result.containsKey("downloads"))
        assertEquals(1, h.logger.failedWrites)
    }

    @Test
    fun `app manifest sets allowBackup false`() {
        val candidates = listOf(
            File("../app/src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        )
        val manifest = candidates.firstOrNull { it.exists() }
            ?: error("AndroidManifest.xml not found at any of: $candidates")
        assertTrue(
            "allowBackup must be false (FR-773)",
            manifest.readText().contains("android:allowBackup=\"false\""),
        )
    }
}

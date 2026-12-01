package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.automation.McpTool
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 7.7 (T068, SC-7.7): the permission matrix.
 *
 * Drives the real [McpToolRegistry] with the real
 * [SettingsPermissionGate] over [MutableStateFlow] toggles and the
 * [FakeMcpCommands] from McpTestFakes — no engine, no Room. Every
 * call runs validate → gate → command → audit, so a refusal here
 * proves the gate (not the schema) stopped it: the args below are
 * all schema-valid.
 *
 * The Browser category has no registry tool yet (the 4 browser tools
 * land in Chunk 8), so its leg tests the gate directly. "Server ON"
 * is not a registry input — the registry cannot see the server, so
 * the all-OFF leg IS the §12.6 case (server state changes nothing).
 */
class McpPermissionsTest {

    private class Harness(
        downloads: Boolean = false,
        queue: Boolean = false,
        browser: Boolean = false,
        askBeforeRemove: Boolean = false,
    ) {
        val downloadsFlow = MutableStateFlow(downloads)
        val queueFlow = MutableStateFlow(queue)
        val browserFlow = MutableStateFlow(browser)
        val gate = SettingsPermissionGate(downloadsFlow, queueFlow, browserFlow)
        val commands = FakeMcpCommands()
        val audit = RecordingAuditLogger()
        val registry = McpToolRegistry(
            commands = commands,
            permissionGate = gate,
            audit = audit,
            freeDiskBytes = { 12345L },
            clockMs = { 1_000_000L },
            askBeforeRemove = { askBeforeRemove },
        )
    }

    private fun listArgs(): JsonObject = buildJsonObject {}

    private fun addArgs(): JsonObject = buildJsonObject {
        put("url", "https://example.com/file.bin")
    }

    private fun idsArgs(): JsonObject = buildJsonObject {
        putJsonArray("ids") { add(1L) }
    }

    private fun queueArgs(): JsonObject = buildJsonObject {}

    private suspend fun Harness.callAll(): Map<McpTool, Result<JsonObject>> =
        McpTool.entries.associateWith { tool ->
            runCatching {
                registry.call(
                    tool,
                    when (tool) {
                        McpTool.LIST_DOWNLOADS -> listArgs()
                        McpTool.ADD_DOWNLOAD -> addArgs()
                        McpTool.PAUSE_DOWNLOADS,
                        McpTool.RESUME_DOWNLOADS,
                        McpTool.REMOVE_DOWNLOADS -> idsArgs()

                        McpTool.START_QUEUE, McpTool.STOP_QUEUE -> queueArgs()
                    },
                    "test-caller",
                )
            }
        }

    @Test
    fun `all categories OFF refuses every tool with a reason, audit-logged`() = runTest {
        val h = Harness()
        val results = h.callAll()

        assertEquals(7, results.size)
        for ((tool, result) in results) {
            assertTrue("$tool must be refused", result.isFailure)
            val message = result.exceptionOrNull()?.message ?: ""
            assertTrue("$tool refusal must carry a permission reason", message.contains("OFF"))
        }
        // Nothing reached the engine.
        assertTrue(h.commands.added.isEmpty())
        assertTrue(h.commands.paused.isEmpty())
        assertTrue(h.commands.resumed.isEmpty())
        assertTrue(h.commands.removed.isEmpty())
        assertTrue(h.commands.startedQueues.isEmpty())
        assertTrue(h.commands.stoppedQueues.isEmpty())
        // Every refusal was audit-logged as DENIED.
        assertEquals(7, h.audit.entries.size)
        assertTrue(h.audit.entries.all { it.outcome == AuditOutcome.DENIED })
        assertTrue(h.audit.entries.all { it.error?.contains("OFF") == true })
    }

    @Test
    fun `Downloads ON allows download tools, queue tools still refused`() = runTest {
        val h = Harness(downloads = true)
        val results = h.callAll()

        for (tool in listOf(
            McpTool.LIST_DOWNLOADS,
            McpTool.ADD_DOWNLOAD,
            McpTool.PAUSE_DOWNLOADS,
            McpTool.RESUME_DOWNLOADS,
            McpTool.REMOVE_DOWNLOADS,
        )) {
            assertTrue("$tool must be allowed", results.getValue(tool).isSuccess)
        }
        for (tool in listOf(McpTool.START_QUEUE, McpTool.STOP_QUEUE)) {
            assertTrue("$tool must be refused", results.getValue(tool).isFailure)
        }
        assertEquals(1, h.commands.added.size)
        assertEquals(listOf(1L), h.commands.paused)
        assertEquals(2, h.audit.entries.count { it.outcome == AuditOutcome.DENIED })
        assertEquals(5, h.audit.entries.count { it.outcome == AuditOutcome.ALLOWED })
    }

    @Test
    fun `Queue ON allows queue tools`() = runTest {
        val h = Harness(queue = true)
        val results = h.callAll()

        assertTrue(results.getValue(McpTool.START_QUEUE).isSuccess)
        assertTrue(results.getValue(McpTool.STOP_QUEUE).isSuccess)
        assertEquals(listOf<Long?>(null), h.commands.startedQueues)
        assertEquals(listOf<Long?>(null), h.commands.stoppedQueues)
        for (tool in listOf(
            McpTool.LIST_DOWNLOADS,
            McpTool.ADD_DOWNLOAD,
            McpTool.PAUSE_DOWNLOADS,
            McpTool.RESUME_DOWNLOADS,
            McpTool.REMOVE_DOWNLOADS,
        )) {
            assertTrue("$tool must be refused", results.getValue(tool).isFailure)
        }
    }

    @Test
    fun `Browser toggle is enforced at the gate`() = runTest {
        val h = Harness(browser = false)
        try {
            h.gate.require(McpPermissionCategory.BROWSER)
            fail("BROWSER OFF must refuse")
        } catch (e: PermissionDeniedException) {
            assertEquals(McpPermissionCategory.BROWSER, e.category)
            assertTrue(e.message?.contains("Browser") == true)
            assertTrue(e.message?.contains("OFF") == true)
        }
        h.browserFlow.value = true
        h.gate.require(McpPermissionCategory.BROWSER)
    }

    @Test
    fun `category flipped OFF mid-session stops the next call`() = runTest {
        val h = Harness(downloads = true)

        assertTrue(h.registry.call(McpTool.LIST_DOWNLOADS, listArgs(), "c").isNotEmpty())
        h.downloadsFlow.value = false
        val refused = runCatching {
            h.registry.call(McpTool.LIST_DOWNLOADS, listArgs(), "c")
        }
        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull()?.message?.contains("OFF") == true)
        assertEquals(
            listOf(AuditOutcome.ALLOWED, AuditOutcome.DENIED),
            h.audit.entries.map { it.outcome },
        )
    }

    @Test
    fun `no settings tool exists in the registry`() {
        val h = Harness()
        val tools = h.registry.registeredTools().map { it.tool.toolName }

        assertEquals(
            listOf(
                "list_downloads",
                "add_download",
                "pause_downloads",
                "resume_downloads",
                "remove_downloads",
                "start_queue",
                "stop_queue",
            ),
            tools,
        )
        assertFalse(tools.any { it.contains("setting", ignoreCase = true) })
    }

    @Test
    fun `gate reads the toggle on every call, never a cached value`() = runTest {
        val h = Harness(downloads = true)
        // Flip OFF and back ON between calls — each call must see the
        // current value, not the value from the previous call.
        h.registry.call(McpTool.LIST_DOWNLOADS, listArgs(), "c")
        h.downloadsFlow.value = false
        assertTrue(
            runCatching { h.registry.call(McpTool.LIST_DOWNLOADS, listArgs(), "c") }.isFailure,
        )
        h.downloadsFlow.value = true
        h.registry.call(McpTool.LIST_DOWNLOADS, listArgs(), "c")
        assertEquals(3, h.audit.entries.size)
    }

    @Test
    fun `ask-before-remove ON refuses remove_downloads, other download tools still allowed`() = runTest {
        val h = Harness(downloads = true, askBeforeRemove = true)

        val removed = runCatching {
            h.registry.call(McpTool.REMOVE_DOWNLOADS, idsArgs(), "c")
        }
        assertTrue(removed.isFailure)
        assertTrue(
            removed.exceptionOrNull()?.message?.contains("confirmation in the app") == true,
        )
        // Nothing was removed.
        assertTrue(h.commands.removed.isEmpty())
        // The other download tools are unaffected.
        for (tool in listOf(
            McpTool.LIST_DOWNLOADS,
            McpTool.ADD_DOWNLOAD,
            McpTool.PAUSE_DOWNLOADS,
            McpTool.RESUME_DOWNLOADS,
        )) {
            assertTrue("$tool must still be allowed", runCatching {
                h.registry.call(
                    tool,
                    when (tool) {
                        McpTool.LIST_DOWNLOADS -> listArgs()
                        McpTool.ADD_DOWNLOAD -> addArgs()
                        else -> idsArgs()
                    },
                    "c",
                )
            }.isSuccess)
        }
    }

    @Test
    fun `ask-before-remove OFF lets remove_downloads through`() = runTest {
        val h = Harness(downloads = true, askBeforeRemove = false)

        h.registry.call(McpTool.REMOVE_DOWNLOADS, idsArgs(), "c")
        // FakeMcpCommands records (id, deleteFiles) pairs.
        assertEquals(listOf(1L to false), h.commands.removed)
    }
}

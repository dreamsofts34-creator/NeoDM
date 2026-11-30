package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.data.PairedDeviceDao
import com.dreamsofts.neodm.data.PairedDeviceEntity
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 7.9 (T087, SC-7.9): the OAuth bridge MUST NOT change the phone.
 *
 * The bridge lives entirely in the relay (`relay/src/oauth.ts` — the
 * relay is the authorization server, FR-786). This test is the
 * regression net on the phone side: after the bridge lands, the tool
 * surface is still exactly the 11 tools the relay exposes, every
 * category is still OFF by default and refuses every tool, and
 * pairing is still key-gated. If any of these moves, the bridge
 * changed something it must not touch (FR-783).
 *
 * The registry is built exactly as [McpModule] builds it — including
 * `BrowserTools(engine = null)` (T085: no app-process engine exists
 * to inject, so browser tools refuse "browser not ready" at runtime;
 * with every category OFF the gate refuses first, so the null engine
 * is never reached here).
 */
class OAuthBridgeTest {

    private class FakePairedDeviceDao : PairedDeviceDao {
        private val rows = LinkedHashMap<String, PairedDeviceEntity>()
        private val flow = MutableStateFlow<List<PairedDeviceEntity>>(emptyList())

        private fun emit() {
            flow.value = rows.values.sortedBy { it.createdAt }
        }

        override suspend fun get(id: String): PairedDeviceEntity? = rows[id]

        override suspend fun getAll(): List<PairedDeviceEntity> =
            rows.values.sortedBy { it.createdAt }

        override fun observeAll(): Flow<List<PairedDeviceEntity>> = flow

        override suspend fun upsert(entity: PairedDeviceEntity) {
            rows[entity.id] = entity
            emit()
        }

        override suspend fun delete(id: String) {
            rows.remove(id)
            emit()
        }

        override suspend fun revokeAll() {
            rows.clear()
            emit()
        }
    }

    private class Harness {
        val downloadsFlow = MutableStateFlow(false)
        val queueFlow = MutableStateFlow(false)
        val browserFlow = MutableStateFlow(false)
        val gate = SettingsPermissionGate(downloadsFlow, queueFlow, browserFlow)
        val commands = FakeMcpCommands()
        val audit = RecordingAuditLogger()
        val registry = McpToolRegistry(
            commands = commands,
            permissionGate = gate,
            audit = audit,
            freeDiskBytes = { 12345L },
            clockMs = { 1_000_000L },
            extraTools = BrowserTools(engine = null),
        )

        val dao = FakePairedDeviceDao()
        val store = InMemoryCredentialStore()
        var nowMs = 1_000_000L
        val pairedAt = mutableListOf<Long>()
        val pairing = PairingManager(
            devices = dao,
            credentials = store,
            onPaired = { pairedAt += it },
            clockMs = { nowMs },
        )
    }

    /** The 11 tool names the relay exposes (`relay/src/tools.ts`). */
    private val expectedNames = listOf(
        "list_downloads", "add_download", "pause_downloads",
        "resume_downloads", "remove_downloads", "start_queue",
        "stop_queue", "browser_open", "browser_navigate",
        "browser_extract_links", "browser_extract_media",
    )

    private fun argsFor(toolName: String): JsonObject = when (toolName) {
        "add_download", "browser_open", "browser_navigate" -> buildJsonObject {
            put("url", "https://example.com/file.bin")
        }
        "pause_downloads", "resume_downloads", "remove_downloads" -> buildJsonObject {
            putJsonArray("ids") { add(1L) }
        }
        else -> buildJsonObject {}
    }

    @Test
    fun `bridge changes no tool surface - still exactly 11 tools`() {
        val h = Harness()
        val names = h.registry.registeredTools().map { it.tool.toolName } +
            h.registry.registeredExtraTools().map { it.toolName }
        assertEquals(expectedNames, names)
    }

    @Test
    fun `all categories OFF refuse all 11 tools with a reason, audit-logged`() = runTest {
        val h = Harness()
        val results = expectedNames.associateWith { name ->
            runCatching { h.registry.callByName(name, argsFor(name), "test-caller") }
        }

        assertEquals(11, results.size)
        for ((tool, result) in results) {
            assertTrue("$tool must be refused", result.isFailure)
            val message = result.exceptionOrNull()?.message ?: ""
            assertTrue("$tool refusal must carry a permission reason", message.contains("OFF"))
        }
        // Nothing reached the engine or the browser.
        assertTrue(h.commands.added.isEmpty())
        assertTrue(h.commands.paused.isEmpty())
        assertTrue(h.commands.resumed.isEmpty())
        assertTrue(h.commands.removed.isEmpty())
        assertTrue(h.commands.startedQueues.isEmpty())
        assertTrue(h.commands.stoppedQueues.isEmpty())
        // Every refusal was audit-logged as DENIED.
        assertEquals(11, h.audit.entries.size)
        assertTrue(h.audit.entries.all { it.outcome == AuditOutcome.DENIED })
        assertTrue(h.audit.entries.all { it.error?.contains("OFF") == true })
    }

    @Test
    fun `pairing is still key-gated - wrong key rejected, no row`() = runTest {
        val h = Harness()
        h.pairing.startPairing("https://192.168.1.10:3000")

        assertNull(h.pairing.completePairing("bogus-key", "Muse", "LAN"))
        assertTrue(h.pairing.pairedDevices().isEmpty())
        assertTrue(h.pairedAt.isEmpty())
    }
}

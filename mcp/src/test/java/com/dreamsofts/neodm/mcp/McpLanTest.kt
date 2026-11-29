package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.automation.McpTool
import java.net.InetAddress
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 7.2 (T054, FR-711–FR-717, SC-7.2): the LAN transport binds
 * private addresses only, on a trusted network only; remote
 * capabilities are exactly the 7 tools + total speed + free disk;
 * `ACCESS_LOCAL_NETWORK` denied fails closed.
 *
 * The trusted-network rule (design note, owner-delegated): bind iff
 * Wi-Fi transport + RFC1918 private IPv4 + NOT a captive portal.
 * Known limitation, recorded in the Chunk 6 log: an open cafe Wi-Fi
 * without a portal cannot be distinguished from home Wi-Fi at
 * targetSdk 36 — the portal check is the only signal available.
 */
class McpLanTest {

    private fun snapshot(
        wifi: Boolean = true,
        portal: Boolean = false,
        vararg hosts: String,
    ) = NetworkSnapshot(
        wifiTransport = wifi,
        captivePortal = portal,
        addresses = hosts.map { InetAddress.getByName(it) },
    )

    // ---- Private-address rule ----

    @Test
    fun `private RFC1918 addresses are LAN addresses`() {
        assertTrue(LanTransport.isPrivateLanAddress(InetAddress.getByName("192.168.1.5")))
        assertTrue(LanTransport.isPrivateLanAddress(InetAddress.getByName("10.0.0.9")))
        assertTrue(LanTransport.isPrivateLanAddress(InetAddress.getByName("172.16.5.4")))
        assertTrue(LanTransport.isPrivateLanAddress(InetAddress.getByName("172.31.255.255")))
    }

    @Test
    fun `public loopback and IPv6 addresses are not LAN addresses`() {
        assertFalse(LanTransport.isPrivateLanAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(LanTransport.isPrivateLanAddress(InetAddress.getByName("1.2.3.4")))
        assertFalse(LanTransport.isPrivateLanAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(LanTransport.isPrivateLanAddress(InetAddress.getByName("::1")))
        assertFalse(LanTransport.isPrivateLanAddress(InetAddress.getByName("172.32.0.1")))
        assertFalse(LanTransport.isPrivateLanAddress(InetAddress.getByName("172.15.255.255")))
    }

    // ---- Bind-address selection (trusted-network rule) ----

    @Test
    fun `Wi-Fi plus a private address selects that address`() {
        val transport = LanTransport(
            keystoreFile = java.io.File("unused.jks"),
            snapshotProvider = FakeSnapshotProvider(snapshot()),
            localNetworkAccess = FakeLocalNetworkAccess(),
        )
        assertEquals(
            "192.168.1.5",
            transport.selectBindAddress(snapshot(hosts = arrayOf("192.168.1.5")))?.hostAddress,
        )
        assertEquals(
            "10.0.0.9",
            transport.selectBindAddress(snapshot(hosts = arrayOf("10.0.0.9", "192.168.1.5")))?.hostAddress,
        )
    }

    @Test
    fun `a public address never binds`() {
        val transport = LanTransport(
            keystoreFile = java.io.File("unused.jks"),
            snapshotProvider = FakeSnapshotProvider(snapshot()),
            localNetworkAccess = FakeLocalNetworkAccess(),
        )
        assertNull(transport.selectBindAddress(snapshot(hosts = arrayOf("8.8.8.8"))))
        assertNull(transport.selectBindAddress(snapshot(hosts = arrayOf("203.0.113.7"))))
        // A public address next to a private one still picks the private one.
        assertEquals(
            "192.168.1.5",
            transport.selectBindAddress(snapshot(hosts = arrayOf("8.8.8.8", "192.168.1.5")))?.hostAddress,
        )
    }

    @Test
    fun `cellular or a captive portal never binds`() {
        val transport = LanTransport(
            keystoreFile = java.io.File("unused.jks"),
            snapshotProvider = FakeSnapshotProvider(snapshot()),
            localNetworkAccess = FakeLocalNetworkAccess(),
        )
        // Cellular transport, even with a private-looking address.
        assertNull(
            transport.selectBindAddress(snapshot(wifi = false, hosts = arrayOf("192.168.1.5"))),
        )
        // Cafe/public Wi-Fi behind a captive portal.
        assertNull(
            transport.selectBindAddress(snapshot(portal = true, hosts = arrayOf("192.168.1.5"))),
        )
        // No addresses at all.
        assertNull(transport.selectBindAddress(snapshot()))
        // Loopback only.
        assertNull(transport.selectBindAddress(snapshot(hosts = arrayOf("127.0.0.1"))))
    }

    // ---- ACCESS_LOCAL_NETWORK fail-closed (FR-717) ----
    //
    // At targetSdk 36 the permission does not exist yet (spec line
    // 554: designed now, enforced at the targetSdk 37 bump) — the
    // real `LocalNetworkAccess` always allows, and this leg proves the
    // fail-closed path exists through the seam, not the permission
    // itself (plan §8 Q7).

    @Test
    fun `local network denied fails closed with a clear explanation`() = runTest {
        val transport = LanTransport(
            keystoreFile = java.io.File("unused.jks"),
            snapshotProvider = FakeSnapshotProvider(snapshot(hosts = arrayOf("192.168.1.5"))),
            localNetworkAccess = FakeLocalNetworkAccess(allowed = false),
        )
        try {
            transport.start(InetAddress.getByName("192.168.1.5")) {}
            fail("expected LocalNetworkDeniedException")
        } catch (e: LocalNetworkDeniedException) {
            assertTrue(e.message?.contains("Local network") == true)
            assertTrue(e.message?.contains("relay") == true)
        }
    }

    // ---- Remote capabilities: exactly 7 tools + speed + disk ----

    private fun registry(
        gate: FakePermissionGate = FakePermissionGate(allowed = true),
        audit: RecordingAuditLogger = RecordingAuditLogger(),
    ) = McpToolRegistry(
        commands = FakeMcpCommands(listOf(runningSummary(), runningSummary(id = 2L, bytesPerSecond = 256L))),
        permissionGate = gate,
        audit = audit,
        freeDiskBytes = { 123_456_789L },
    )

    @Test
    fun `remote capabilities are exactly the 7 tools`() {
        val tools = registry().registeredTools().map { it.tool }
        assertEquals(
            listOf(
                McpTool.LIST_DOWNLOADS,
                McpTool.ADD_DOWNLOAD,
                McpTool.PAUSE_DOWNLOADS,
                McpTool.RESUME_DOWNLOADS,
                McpTool.REMOVE_DOWNLOADS,
                McpTool.START_QUEUE,
                McpTool.STOP_QUEUE,
            ),
            tools,
        )
        val names = tools.map { it.toolName }
        assertFalse(names.any { it.contains("setting", ignoreCase = true) })
        assertFalse(names.any { it.contains("file", ignoreCase = true) })
        assertFalse(names.any { it.contains("path", ignoreCase = true) })
    }

    @Test
    fun `list carries total speed and free disk and no file paths`() = runTest {
        val result = registry().call(McpTool.LIST_DOWNLOADS, JsonObject(emptyMap()), "lan")
        assertEquals(768L, result["totalSpeedBps"]?.jsonPrimitive?.long)
        assertEquals(123_456_789L, result["freeDiskBytes"]?.jsonPrimitive?.long)
        val downloads = result["downloads"]?.jsonArray
        assertEquals(2, downloads?.size)
        val first = downloads?.get(0)?.jsonObject
        assertEquals("a.bin", first?.get("fileName")?.jsonPrimitive?.content)
        assertEquals(512L, first?.get("bytesPerSecond")?.jsonPrimitive?.long)
        // No file-path exposure (FR-716 / contracts §7.6).
        assertFalse(first?.containsKey("partPath") == true)
        assertFalse(first?.containsKey("publishedUri") == true)
        assertFalse(first?.containsKey("path") == true)
        assertFalse(result.toString().contains("partPath"))
    }

    @Test
    fun `an unpaired device sees no list`() = runTest {
        val audit = RecordingAuditLogger()
        val denied = McpToolRegistry(
            commands = FakeMcpCommands(listOf(runningSummary())),
            permissionGate = FakePermissionGate(allowed = false),
            audit = audit,
            freeDiskBytes = { 0L },
        )
        try {
            denied.call(McpTool.LIST_DOWNLOADS, JsonObject(emptyMap()), "unpaired-device")
            fail("expected ToolCallException")
        } catch (e: ToolCallException) {
            assertTrue(e.message?.contains("OFF") == true)
        }
        assertEquals(1, audit.entries.size)
        assertEquals(AuditOutcome.DENIED, audit.entries[0].outcome)
        assertEquals("list_downloads", audit.entries[0].tool)
    }

    @Test
    fun `a denied queue call is audited and never reaches the commands`() = runTest {
        val commands = FakeMcpCommands()
        val audit = RecordingAuditLogger()
        val denied = McpToolRegistry(
            commands = commands,
            permissionGate = FakePermissionGate(allowed = false),
            audit = audit,
            freeDiskBytes = { 0L },
        )
        try {
            denied.call(
                McpTool.START_QUEUE,
                buildJsonObject { put("queueId", 5L) },
                "unpaired-device",
            )
            fail("expected ToolCallException")
        } catch (_: ToolCallException) {
            // Expected.
        }
        assertTrue(commands.startedQueues.isEmpty())
        assertEquals(AuditOutcome.DENIED, audit.entries.single().outcome)
    }
}

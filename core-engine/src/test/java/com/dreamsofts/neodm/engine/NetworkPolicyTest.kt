package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure rule-matrix tests for the 2.11 network policy (spec 008 T063/T065/
 * T069; contracts §7.4, FR-1103–FR-1105; research Decisions 2.11-1/2.11-3).
 *
 * No engine, no harness — [evaluateNetworkPolicy] is a pure function of
 * the row, the two global flags, and the snapshot, so the whole rule
 * table is provable here. The harness tests (NetworkPolicyHarnessTest)
 * prove the wiring (entry/exit, resume, notification); this file proves
 * the rules themselves. Written now; executed in the combined Phase 2
 * gate (compile-check only in this chunk).
 */
class NetworkPolicyTest {

    private val wifiUnmetered = ConnectivitySnapshot(
        isConnected = true,
        isWifi = true,
        isMetered = false,
        isCaptivePortal = false,
    )
    private val mobileMetered = ConnectivitySnapshot(
        isConnected = true,
        isWifi = false,
        isMetered = true,
        isCaptivePortal = false,
    )
    private val mobileRoaming = ConnectivitySnapshot(
        isConnected = true,
        isWifi = false,
        isMetered = true,
        isCaptivePortal = false,
        isRoaming = true,
    )
    private val wifiRoaming = ConnectivitySnapshot(
        isConnected = true,
        isWifi = true,
        isMetered = false,
        isCaptivePortal = false,
        isRoaming = true,
    )
    private val noNetwork = ConnectivitySnapshot(
        isConnected = false,
        isWifi = false,
        isMetered = false,
        isCaptivePortal = false,
    )
    private val portalWifi = ConnectivitySnapshot(
        isConnected = true,
        isWifi = true,
        isMetered = false,
        isCaptivePortal = true,
    )

    private fun row(
        wifiOnly: Boolean = false,
        allowMetered: Boolean? = null,
    ): DownloadEntity = DownloadEntity(
        url = "http://127.0.0.1:18080/range-ok/file.bin",
        fileName = "file.bin",
        partPath = "/tmp/x.part",
        wifiOnly = wifiOnly,
        allowMetered = allowMetered,
        createdAt = 0,
        updatedAt = 0,
    )

    private fun assertAllowed(
        row: DownloadEntity,
        wifiOnlyGlobal: Boolean = false,
        allowMeteredGlobal: Boolean = true,
        snapshot: ConnectivitySnapshot = wifiUnmetered,
        stopOnRoaming: Boolean = true,
    ) {
        assertEquals(
            NetworkDecision.Allowed,
            evaluateNetworkPolicy(row, wifiOnlyGlobal, allowMeteredGlobal, snapshot, stopOnRoaming),
        )
    }

    private fun assertWait(
        expected: NetworkWaitReason?,
        row: DownloadEntity,
        wifiOnlyGlobal: Boolean = false,
        allowMeteredGlobal: Boolean = true,
        snapshot: ConnectivitySnapshot = wifiUnmetered,
        stopOnRoaming: Boolean = true,
    ) {
        assertEquals(
            NetworkDecision.Wait(expected),
            evaluateNetworkPolicy(row, wifiOnlyGlobal, allowMeteredGlobal, snapshot, stopOnRoaming),
        )
    }

    @Test
    fun `plain download on unmetered wifi is allowed`() {
        assertAllowed(row())
    }

    @Test
    fun `no network waits with a null reason (plain loss)`() {
        assertWait(null, row(), snapshot = noNetwork)
    }

    @Test
    fun `loss beats every rule (wifi-only download on a lost network waits for loss, not wifi)`() {
        // Precedence (contracts §7.4): loss first — the reason is null,
        // not WIFI_ONLY, so the UI reports "waiting for network", not
        // "waiting for Wi-Fi".
        assertWait(
            null,
            row(wifiOnly = true),
            wifiOnlyGlobal = true,
            snapshot = noNetwork,
        )
    }

    @Test
    fun `captive portal waits with CAPTIVE_PORTAL even on wifi`() {
        assertWait(NetworkWaitReason.CAPTIVE_PORTAL, row(), snapshot = portalWifi)
    }

    @Test
    fun `portal beats the wifi-only rule (portal is about this network, not the transport)`() {
        assertWait(
            NetworkWaitReason.CAPTIVE_PORTAL,
            row(wifiOnly = true),
            snapshot = portalWifi,
        )
    }

    // ---- Beta: engine-level roaming policy (Settings-lane follow-up) ----

    @Test
    fun `roaming network waits with ROAMING when stop-on-roaming is ON`() {
        assertWait(NetworkWaitReason.ROAMING, row(), snapshot = mobileRoaming)
    }

    @Test
    fun `roaming network is allowed when stop-on-roaming is OFF`() {
        assertAllowed(row(), snapshot = mobileRoaming, stopOnRoaming = false)
    }

    @Test
    fun `roaming beats the wifi-only rule (the cost rule names the wait)`() {
        // A roaming cellular network would otherwise wait as WIFI_ONLY
        // for a wifi-only download; ROAMING is the specific reason.
        assertWait(
            NetworkWaitReason.ROAMING,
            row(wifiOnly = true),
            snapshot = mobileRoaming,
        )
    }

    @Test
    fun `roaming beats the metered rule (the cost rule names the wait)`() {
        assertWait(
            NetworkWaitReason.ROAMING,
            row(allowMetered = false),
            snapshot = mobileRoaming,
        )
    }

    @Test
    fun `portal beats roaming (a portal blocks transfer before any cost rule)`() {
        assertWait(
            NetworkWaitReason.CAPTIVE_PORTAL,
            row(),
            snapshot = mobileRoaming.copy(isCaptivePortal = true),
        )
    }

    @Test
    fun `loss beats roaming (no network waits for loss, not roaming)`() {
        assertWait(
            null,
            row(),
            snapshot = mobileRoaming.copy(isConnected = false),
        )
    }

    @Test
    fun `roaming applies regardless of transport (a roaming wifi still waits)`() {
        // The snapshot's isRoaming is the signal, not the transport —
        // a (contradictory) roaming Wi-Fi still parks with ROAMING.
        assertWait(NetworkWaitReason.ROAMING, row(), snapshot = wifiRoaming)
    }

    @Test
    fun `per-download wifi-only waits on mobile data`() {
        assertWait(
            NetworkWaitReason.WIFI_ONLY,
            row(wifiOnly = true),
            snapshot = mobileMetered,
        )
    }

    @Test
    fun `global wifi-only waits on mobile data`() {
        assertWait(
            NetworkWaitReason.WIFI_ONLY,
            row(),
            wifiOnlyGlobal = true,
            snapshot = mobileMetered,
        )
    }

    @Test
    fun `wifi-only download runs on wifi`() {
        assertAllowed(row(wifiOnly = true), wifiOnlyGlobal = true, snapshot = wifiUnmetered)
    }

    @Test
    fun `metered disallowed per-download waits on a metered network`() {
        assertWait(
            NetworkWaitReason.METERED_NOT_ALLOWED,
            row(allowMetered = false),
            snapshot = mobileMetered,
        )
    }

    @Test
    fun `metered disallowed globally waits when the row inherits (null)`() {
        assertWait(
            NetworkWaitReason.METERED_NOT_ALLOWED,
            row(allowMetered = null),
            allowMeteredGlobal = false,
            snapshot = mobileMetered,
        )
    }

    @Test
    fun `per-download allow overrides a disallowing global rule`() {
        // FR-1104 "only where set": a non-null row flag wins over the
        // global rule — the global disallow is unreachable otherwise
        // (analyze round 1, research Decision 2.11-3).
        assertAllowed(
            row(allowMetered = true),
            allowMeteredGlobal = false,
            snapshot = mobileMetered,
        )
    }

    @Test
    fun `per-download disallow overrides an allowing global rule`() {
        assertWait(
            NetworkWaitReason.METERED_NOT_ALLOWED,
            row(allowMetered = false),
            allowMeteredGlobal = true,
            snapshot = mobileMetered,
        )
    }

    @Test
    fun `metered-disallowed download runs on unmetered wifi`() {
        assertAllowed(
            row(allowMetered = false),
            allowMeteredGlobal = false,
            snapshot = wifiUnmetered,
        )
    }

    @Test
    fun `wifi-only beats metered in precedence (both disallow on mobile)`() {
        // A Wi-Fi-only download that also disallows metered waits for
        // Wi-Fi, not for "unmetered" — the more specific transport rule
        // wins, so the UI names the network to wait for.
        assertWait(
            NetworkWaitReason.WIFI_ONLY,
            row(wifiOnly = true, allowMetered = false),
            snapshot = mobileMetered,
        )
    }

    @Test
    fun `meteredness comes from the snapshot, never from the transport`() {
        // A metered Wi-Fi (snapshot says metered) waits a
        // metered-disallowed download even though the transport is Wi-Fi
        // — the Android rule (NET_CAPABILITY_NOT_METERED absence), not a
        // transport guess (research Decision 2.11-1).
        val meteredWifi = ConnectivitySnapshot(
            isConnected = true,
            isWifi = true,
            isMetered = true,
            isCaptivePortal = false,
        )
        assertWait(
            NetworkWaitReason.METERED_NOT_ALLOWED,
            row(allowMetered = false),
            snapshot = meteredWifi,
        )
        // And a free cellular connection (unmetered, not Wi-Fi) runs it.
        val freeCellular = ConnectivitySnapshot(
            isConnected = true,
            isWifi = false,
            isMetered = false,
            isCaptivePortal = false,
        )
        assertAllowed(row(allowMetered = false), snapshot = freeCellular)
    }

    // ---- HTML-expected exemption (contracts §7.5) ----

    @Test
    fun `html file by extension is expected html`() {
        assertTrue(isHtmlFileName("page.html"))
        assertTrue(isHtmlFileName("PAGE.HTM"))
        assertTrue(isHtmlFileName("dir/page.html"))
        assertFalse(isHtmlFileName("file.bin"))
        assertFalse(isHtmlFileName("archive.zip"))
        assertFalse(isHtmlFileName(null))
        // A name that merely contains "html" is not an HTML file.
        assertFalse(isHtmlFileName("html-manual.pdf"))
    }

    @Test
    fun `a row whose probe said text-html is a genuine html download`() {
        assertTrue(isHtmlExpected(row().copy(fileName = "file.bin", mimeType = "text/html")))
        assertTrue(isHtmlExpected(row().copy(fileName = "page.html", mimeType = "application/octet-stream")))
        assertFalse(isHtmlExpected(row().copy(fileName = "file.bin", mimeType = "application/octet-stream")))
        assertFalse(isHtmlExpected(row().copy(fileName = "file.bin", mimeType = null)))
    }
}

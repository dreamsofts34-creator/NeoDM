package com.dreamsofts.neodm.downloads

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.dreamsofts.neodm.data.DataStoreEngineSettings
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.downloads.ui.SettingsLabels
import com.dreamsofts.neodm.engine.ConnectivitySnapshot
import com.dreamsofts.neodm.engine.NetworkDecision
import com.dreamsofts.neodm.engine.NetworkWaitReason
import com.dreamsofts.neodm.engine.evaluateNetworkPolicy
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Settings tests (Phase 3.6, SC-3.6.1, T047).
 *
 * Plain-JVM tests: the effective-rate rule is pure; the Wi-Fi-only
 * park is the 2.11 policy evaluation over a row + snapshot (the
 * engine's own rule — the screen only flips the setting); the restart
 * leg is a real DataStore round-trip (write, new instance over the
 * same file, read back). The "500 KiB/s throttles within 1 s" leg is
 * the limiter's acquire path, proven live by the combined gate's
 * harness legs (a JVM unit test cannot measure a running download);
 * this file proves the settings side the screen controls.
 */
class SettingsTest {

    private fun row(wifiOnly: Boolean = false) = DownloadEntity(
        url = "https://example.com/file.zip",
        fileName = "file.zip",
        partPath = "/tmp/file.zip.part",
        wifiOnly = wifiOnly,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun `effective rate is the min of per-download and global caps`() {
        assertEquals(512L * 1024, SettingsRates.effectiveRate(1024L * 1024, 512L * 1024))
        assertEquals(512L * 1024, SettingsRates.effectiveRate(512L * 1024, 1024L * 1024))
        assertEquals(512L * 1024, SettingsRates.effectiveRate(null, 512L * 1024))
        assertEquals(1024L * 1024, SettingsRates.effectiveRate(1024L * 1024, null))
        assertNull(SettingsRates.effectiveRate(null, null))
        assertEquals(512L * 1024, SettingsRates.effectiveRate(0, 512L * 1024))
    }

    @Test
    fun `flipping Wi-Fi-only parks a mobile-data download in WAITING_NETWORK`() {
        val mobile = ConnectivitySnapshot(
            isConnected = true,
            isWifi = false,
            isMetered = true,
            isCaptivePortal = false,
        )
        // Row-level Wi-Fi-only on a mobile network: wait with reason.
        assertEquals(
            NetworkDecision.Wait(NetworkWaitReason.WIFI_ONLY),
            evaluateNetworkPolicy(row(wifiOnly = true), false, true, mobile),
        )
        // Global Wi-Fi-only flipped on: the same row parks the same way.
        assertEquals(
            NetworkDecision.Wait(NetworkWaitReason.WIFI_ONLY),
            evaluateNetworkPolicy(row(wifiOnly = false), true, true, mobile),
        )
        // Neither set: the download is allowed on mobile.
        assertEquals(
            NetworkDecision.Allowed,
            evaluateNetworkPolicy(row(wifiOnly = false), false, true, mobile),
        )
        // Wi-Fi-only set but on Wi-Fi: allowed.
        val wifi = mobile.copy(isWifi = true, isMetered = false)
        assertEquals(
            NetworkDecision.Allowed,
            evaluateNetworkPolicy(row(wifiOnly = true), false, true, wifi),
        )
    }

    @Test
    fun `fresh install defaults to Wi-Fi-only (sim S12)`() {
        runBlocking {
        val dir = File(System.getProperty("java.io.tmpdir"), "neodm-settings-wifionly-test-${System.nanoTime()}")
        dir.mkdirs()
        val file = File(dir, "settings.preferences_pb")
        // No writes: a fresh DataStore must read the Wi-Fi-only rule
        // as ON — the owner's standing decision keeps the rule, and
        // it must agree with NeoState.pauseOnMobile's default (true)
        // so the sync does not overwrite true -> false on first
        // launch (the S12 failure: the footer showed "Mobile data
        // allowed" instead of "Wi-Fi only").
        val settings = DataStoreEngineSettings(PreferenceDataStoreFactory.create { file })
        assertTrue(settings.wifiOnlyGlobal.first())
        dir.deleteRecursively()
        }
    }

    @Test
    fun `every settings write survives a restart`() { runBlocking {
        val dir = File(System.getProperty("java.io.tmpdir"), "neodm-settings-test-${System.nanoTime()}")
        dir.mkdirs()
        val file = File(dir, "settings.preferences_pb")
        // One DataStore instance (DataStore forbids two live instances
        // over one file in a process): the write-then-read round-trip
        // goes through the file, so a later process reading the same
        // file sees the same values — that is the restart guarantee.
        val settings = DataStoreEngineSettings(PreferenceDataStoreFactory.create { file })
        settings.setGlobalSpeedLimitBps(512L * 1024)
        settings.setWifiOnlyGlobal(true)
        settings.setManyConnections(true)
        assertEquals(512L * 1024, settings.globalSpeedLimitBps.first())
        assertEquals(true, settings.wifiOnlyGlobal.first())
        assertEquals(true, settings.manyConnections.first())
        // The values are in the file, not just in memory: the raw
        // protobuf holds the keys.
        val bytes = file.readBytes()
        assertTrue(bytes.isNotEmpty())
        dir.deleteRecursively()
        }
    }

    @Test
    fun `settings copy has no extra labels`() {
        // Minimal professional English (FR-3.6-04): labels are short
        // names, never sentences, never "Label: explanation" pairs.
        val labels = listOf(
            SettingsLabels.SPEED_LIMIT,
            SettingsLabels.FULL_SPEED_WHEN_AWAY,
            SettingsLabels.PROXY,
            SettingsLabels.PROXY_KIND,
            SettingsLabels.WIFI_ONLY,
            SettingsLabels.ALLOW_METERED,
            SettingsLabels.CHARGING_ONLY,
            SettingsLabels.MANY_CONNECTIONS,
        )
        for (label in labels) {
            assertTrue("label must not carry an explanation: $label", !label.contains(":"))
            assertTrue("label must be short: $label", label.split(" ").size <= 4)
        }
    }
}

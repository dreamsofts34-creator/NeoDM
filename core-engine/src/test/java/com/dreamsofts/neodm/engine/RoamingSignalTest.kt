package com.dreamsofts.neodm.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Beta Bug 3: the roaming signal must be fail-open.
 *
 * The engine (and the UI) derived "roaming" from the ABSENCE of the
 * `NET_CAPABILITY_NOT_ROAMING` attestation — so a home 4G network
 * that simply does not report the capability (several carriers / OEM
 * ROMs, VPN transports, transient states) parked every mobile
 * download in WAITING_NETWORK with ROAMING, and the row mislabelled
 * it "Waiting for Wi-Fi". Nothing downloaded, and nothing said why.
 *
 * The desired rule: roaming blocks only on positive evidence. This
 * API provides none, so absence — including unknown capabilities —
 * is NOT roaming.
 */
class RoamingSignalTest {

    @Test
    fun `network that declares NOT_ROAMING is not roaming`() {
        assertFalse(resolveRoaming(notRoamingDeclared = true))
    }

    @Test
    fun `network that does not declare NOT_ROAMING is not roaming either`() {
        // The Bug 3 case: a home 4G network whose carrier / OEM ROM
        // does not report the attestation must still download.
        assertFalse(resolveRoaming(notRoamingDeclared = false))
    }

    @Test
    fun `unknown capabilities are not roaming`() {
        assertFalse(resolveRoaming(notRoamingDeclared = null))
    }

    @Test
    fun `a positively reported roaming network is roaming`() {
        assertTrue(resolveRoaming(notRoamingDeclared = false, roamingPositivelyReported = true))
    }

    @Test
    fun `positive roaming wins over the attestation`() {
        assertTrue(resolveRoaming(notRoamingDeclared = true, roamingPositivelyReported = true))
    }
}

package com.dreamsofts.neodm.fulguris

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 H (§15): the WebRTC leak guard applies only when the
 * site opts in AND WebRTC is enabled globally. The guard itself is
 * injected by the document-start script (Batch D).
 */
class WebRtcLeakGuardTest {

    @Test
    fun `guard applies when the site opts in and webrtc is on`() {
        assertTrue(shouldApplyWebRtcLeakGuard(blockWebRTCLeak = true, webRtcEnabled = true))
    }

    @Test
    fun `guard does not apply when the site does not opt in`() {
        assertFalse(shouldApplyWebRtcLeakGuard(blockWebRTCLeak = false, webRtcEnabled = true))
    }

    @Test
    fun `guard does not apply when webrtc is off globally`() {
        assertFalse(shouldApplyWebRtcLeakGuard(blockWebRTCLeak = true, webRtcEnabled = false))
    }
}

package com.neodm.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Build-13 phone crash (2026-12-11): the QR scanner's NPE inside ML
 * Kit (`ImageAnalysisAbstractAnalyzer` lambda →
 * `com.google.mlkit.vision.barcode.internal.zzg.zzb`) came from the
 * analyzer outliving the screen — the scanner was never `close()`d,
 * the camera never unbound, and the async `process()` result
 * navigated after close. [QrScanGuard] is the seam that stops that:
 * no frame is submitted and no result navigates once the screen is
 * closed. These tests pin the guard's contract on the JVM (Robolectric
 * cannot run CameraX / ML Kit).
 */
class QrScanGuardTest {

    @Test
    fun `frames accepted while open`() {
        val guard = QrScanGuard()
        assertFalse(guard.isClosed())
        assertTrue(guard.tryAcceptFrame())
        assertTrue(guard.tryAcceptFrame())
    }

    @Test
    fun `no frame accepted after close`() {
        val guard = QrScanGuard()
        assertTrue(guard.tryAcceptFrame())
        guard.close()
        assertTrue(guard.isClosed())
        assertFalse(guard.tryAcceptFrame())
    }

    @Test
    fun `result delivered exactly once`() {
        val guard = QrScanGuard()
        assertTrue(guard.tryDeliver())
        assertFalse(guard.tryDeliver())
    }

    @Test
    fun `no result delivered after close`() {
        val guard = QrScanGuard()
        guard.close()
        assertFalse(guard.tryDeliver())
    }

    @Test
    fun `no frame accepted after delivery`() {
        val guard = QrScanGuard()
        assertTrue(guard.tryDeliver())
        assertFalse(guard.tryAcceptFrame())
    }

    @Test
    fun `close is idempotent`() {
        val guard = QrScanGuard()
        guard.close()
        guard.close()
        assertTrue(guard.isClosed())
        assertFalse(guard.tryAcceptFrame())
        assertFalse(guard.tryDeliver())
    }
}

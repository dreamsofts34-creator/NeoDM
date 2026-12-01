package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.engine.EnqueueRequest
import com.neodm.ui.model.NeoEngine
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Beta Bug 3: storage permission at download time (Fulguris shape).
 * API 29–32 request WRITE_EXTERNAL_STORAGE before starting a
 * download; API 33+ (Tiramisu+) needs none — the MediaStore path.
 */
class StoragePermissionGateTest {

    @Test
    fun `API 30 without the permission needs a request`() {
        assertTrue(StoragePermissionGate.needsRequest(apiLevel = 30, granted = false))
    }

    @Test
    fun `API 29 without the permission needs a request`() {
        assertTrue(StoragePermissionGate.needsRequest(apiLevel = 29, granted = false))
    }

    @Test
    fun `API 32 with the permission granted needs no request`() {
        assertFalse(StoragePermissionGate.needsRequest(apiLevel = 32, granted = true))
    }

    @Test
    fun `API 33 never needs a request`() {
        assertFalse(StoragePermissionGate.needsRequest(apiLevel = 33, granted = false))
    }

    @Test
    fun `API 36 never needs a request`() {
        assertFalse(StoragePermissionGate.needsRequest(apiLevel = 36, granted = false))
    }

    @Test
    fun `unknown API level never needs a request`() {
        // Plain unit tests (Build.VERSION.SDK_INT is the stub, 0)
        // must not trip the gate — the editor tests start downloads
        // without a host, and a request there would strand them.
        assertFalse(StoragePermissionGate.needsRequest(apiLevel = 0, granted = false))
    }

    @Test
    fun `below the minSdk never needs a request`() {
        assertFalse(StoragePermissionGate.needsRequest(apiLevel = 28, granted = false))
    }

    @Test
    fun `the requested permission is WRITE_EXTERNAL_STORAGE`() {
        assertTrue(StoragePermissionGate.PERMISSION.contains("WRITE_EXTERNAL_STORAGE"))
    }

    // ---- The gate at the state level ----

    private class FakeEngine : NeoEngine {
        val started = mutableListOf<String>()
        override fun start(url: String) {
            started += url
        }

        override fun pause(id: Long) {}
        override fun resume(id: Long) {}
    }

    @Test
    fun `a start on API 30 without the permission is held for the request`() {
        val engine = FakeEngine()
        val state = NeoState(engine = engine)
        state.deviceApiLevel = 30
        state.storageGranted = false
        state.startDownload("https://download.test/file.zip")
        assertEquals("https://download.test/file.zip", state.pendingStorageUrl)
        assertEquals(1, state.storageLaunchRequest)
        assertTrue(engine.started.isEmpty())
    }

    @Test
    fun `granting the permission resumes the held start`() {
        val engine = FakeEngine()
        val state = NeoState(engine = engine)
        state.deviceApiLevel = 30
        state.storageGranted = false
        state.activeIsWifi = true // skip the warn gate: the start must reach the engine
        state.startDownload("https://download.test/file.zip")
        state.onStoragePermissionResult(granted = true, permanentlyDenied = false)
        assertNull(state.pendingStorageUrl)
        assertEquals(listOf("https://download.test/file.zip"), engine.started)
    }

    @Test
    fun `denying once shows the rationale, denying again opens Settings`() {
        val state = NeoState()
        state.deviceApiLevel = 30
        state.onStoragePermissionResult(granted = false, permanentlyDenied = false)
        assertTrue(state.storageRationaleVisible)
        assertFalse(state.storageSettingsVisible)
        state.onStoragePermissionResult(granted = false, permanentlyDenied = false)
        assertFalse(state.storageRationaleVisible)
        assertTrue(state.storageSettingsVisible)
    }

    @Test
    fun `a permanent denial opens Settings at once`() {
        val state = NeoState()
        state.deviceApiLevel = 30
        state.onStoragePermissionResult(granted = false, permanentlyDenied = true)
        assertFalse(state.storageRationaleVisible)
        assertTrue(state.storageSettingsVisible)
    }

    @Test
    fun `a capture on API 30 without the permission is held too`() {
        val engine = FakeEngine()
        val state = NeoState(engine = engine)
        state.deviceApiLevel = 30
        state.storageGranted = false
        val request = EnqueueRequest(url = "https://download.test/clip.mp4")
        state.startCapture(request)
        assertEquals(request, state.pendingStorageCapture)
        assertEquals(1, state.storageLaunchRequest)
        assertTrue(engine.started.isEmpty())
    }
}

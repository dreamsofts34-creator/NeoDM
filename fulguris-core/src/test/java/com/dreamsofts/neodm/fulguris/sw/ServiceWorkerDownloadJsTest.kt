package com.dreamsofts.neodm.fulguris.sw

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Delta tests for the page-side script (spec 025 Batch E, §4 —
 * `ServiceWorkerDownloadJs`): the markers, the operation set, the
 * 32 KiB chunking, the base64 + binary paths, the lifecycle hooks,
 * and the placeholder substitution. Syntax + the DOM-stub smoke
 * test run in Node (see proof-batch-e.md — `/tmp/jscheck/`).
 *
 * Plain JUnit (no Robolectric): the script is a Kotlin string.
 */
@RunWith(JUnit4::class)
class ServiceWorkerDownloadJsTest {

    private val script = ServiceWorkerDownloadJs.withNames("__ndmWorker_test", "__ndmWorkerCmd_test")

    @Test
    fun `placeholders are replaced and the markers are present`() {
        assertFalse(ServiceWorkerDownloadJs.MESSAGE_PLACEHOLDER in script)
        assertFalse(ServiceWorkerDownloadJs.COMMAND_PLACEHOLDER in script)
        assertTrue("__ndmWorker_test" in script)
        assertTrue("__ndmWorkerCmd_test" in script)
        assertTrue(ServiceWorkerDownloadJs.META_NAME in script)
        assertEqualsMetaName()
    }

    private fun assertEqualsMetaName() {
        assertTrue("ndm-worker-context" in script)
    }

    @Test
    fun `the script installs the bridge on the top window only`() {
        assertTrue("window.top !== window" in script || "window !== window.top" in script)
        // The bridge is reached through the injected message object
        // (`window[MESSAGE]`) and the command function
        // (`Object.defineProperty(window, COMMAND, …)`), not through
        // Batch D's `_ndmBridge` — this script has its own channel.
        assertTrue("window[MESSAGE]" in script)
        assertTrue("Object.defineProperty(window, COMMAND" in script)
    }

    @Test
    fun `the script handles every operation the bridge sends`() {
        for (op in listOf("prepare", "scope", "pull", "release")) {
            assertTrue("'$op'" in script)
        }
    }

    @Test
    fun `the script posts every message kind the bridge reads`() {
        for (kind in listOf("hello", "scope", "gone", "ready", "context", "fallback", "error", "chunk")) {
            assertTrue("'$kind'" in script)
        }
    }

    @Test
    fun `the script fetches through the worker in 32 KiB slices`() {
        assertTrue("32768" in script)
        assertTrue("fetch(" in script)
        assertTrue("ReadableStream" in script)
    }

    @Test
    fun `the script sends text base64 and binary ArrayBuffer chunks`() {
        assertTrue("btoa" in script)
        // Binary chunks are built as a Uint8Array whose `.buffer`
        // (an ArrayBuffer) is posted — the 4-byte big-endian header
        // length is written with a DataView.
        assertTrue("postBinary" in script)
        assertTrue("DataView" in script)
        assertTrue("setUint32" in script)
        // The end chunk is always text (a binary message must carry
        // a non-empty payload — see the bridge's binary parser).
        assertTrue("end" in script)
    }

    @Test
    fun `the script watches the worker lifecycle`() {
        assertTrue("controllerchange" in script)
        assertTrue("pageshow" in script)
        assertTrue("pagehide" in script)
    }

    @Test
    fun `the document id is four random Uint32s`() {
        assertTrue("Uint32" in script)
        assertTrue("crypto.getRandomValues" in script)
    }

    @Test
    fun `the prepare fetch checks the response before reporting ready`() {
        assertTrue("redirected" in script)
        assertTrue("Content-Length" in script || "content-length" in script)
        // A 418 means the worker cannot serve this — the fetch's
        // generic `status !== 200` check reports `fallback` for it
        // (the 418 is the native side's probe answer, not a page error).
        assertTrue("resp.status !== 200" in script)
        assertTrue("resp.url !== e.url" in script)
    }

    @Test
    fun `the command object is non-writable and non-configurable`() {
        assertTrue("Object.defineProperty" in script)
        assertTrue("writable: false" in script || "writable:false" in script)
        assertTrue("configurable: false" in script || "configurable:false" in script)
    }

    @Test
    fun `withNames on the raw script keeps the placeholders for the bridge to fill`() {
        // The raw SCRIPT still carries the placeholders (the bridge
        // substitutes its per-install names at install time).
        assertTrue(ServiceWorkerDownloadJs.MESSAGE_PLACEHOLDER in ServiceWorkerDownloadJs.SCRIPT)
        assertTrue(ServiceWorkerDownloadJs.COMMAND_PLACEHOLDER in ServiceWorkerDownloadJs.SCRIPT)
    }
}

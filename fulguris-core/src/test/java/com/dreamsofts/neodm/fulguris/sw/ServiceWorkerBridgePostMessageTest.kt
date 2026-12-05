package com.dreamsofts.neodm.fulguris.sw

import android.net.Uri
import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat.WebMessageListener
import androidx.webkit.WebViewOutcomeReceiver
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the phone crash (spec 025, 2026-12-05):
 * `IllegalStateException: Wrong data accessor type detected.
 * String expected, but got ArrayBuffer` on the main thread, twice,
 * when Google's page posted an `ArrayBuffer` message to the bridge's
 * `WebMessageListener` (Poco M3, Android 12 API 31, WebView 157 —
 * `phone-crash-log-20261205-1007.txt`).
 *
 * Root cause: the `install()` listener read BOTH accessors
 * unconditionally —
 * `onPostMessage(message.data, message.arrayBuffer, ...)` — and
 * `WebMessageCompat` (androidx.webkit 1.18.0) throws on the wrong
 * accessor: `getData()` throws for `TYPE_ARRAY_BUFFER`, and
 * `getArrayBuffer()` throws for `TYPE_STRING` (verified against the
 * AAR bytecode: `checkType` throws `IllegalStateException("Wrong
 * data accessor type detected. …")` on a type mismatch). The fix
 * reads only the accessor matching `message.type` and never lets
 * the listener throw.
 *
 * These tests drive REAL `WebMessageCompat` objects through the
 * listener lambda `install()` registers — captured via the
 * `addWebMessageListener` deps seam (`SwBridgeDeps.copy(...)`) —
 * so they exercise the exact crash path, not just the
 * `onPostMessage(data, arrayBuffer, …)` handler below it.
 * `WebMessageCompat` is pure-Java (no framework calls in its
 * accessors), so the real-message path works under Robolectric.
 *
 * Pre-fix / post-fix (by code reading — subagents cannot run
 * Gradle; the parent runs these under `:core-engine`):
 * - Test 1 FAILS pre-fix: the listener evaluates `message.data`
 *   first, which throws the exact phone exception for an
 *   `ArrayBuffer` message. It PASSES post-fix: only
 *   `message.arrayBuffer` is read, the chunk routes, and the
 *   bridge stays alive for the next message.
 * - Test 2 FAILS pre-fix too, for the mirror-image reason: a
 *   `String` message reads `message.data` fine, then
 *   `message.arrayBuffer` throws `IllegalStateException("Wrong
 *   data accessor type detected. ArrayBuffer expected, but got
 *   String")`. It PASSES post-fix: only `message.data` is read.
 *   (The phone log only shows the `ArrayBuffer` variant because
 *   that is the message Google's page posted first.)
 */
@RunWith(RobolectricTestRunner::class)
class ServiceWorkerBridgePostMessageTest {

    private val installed = mutableListOf<ServiceWorkerDownloadBridge>()

    @After
    fun tearDown() {
        installed.forEach { it.destroy() }
        installed.clear()
        SwProbeRouter.clear()
    }

    /** Installs a bridge and captures the `WebMessageListener` it registers. */
    private class Fixture {
        val platform = TestPlatform()
        val scheduler = ManualScheduler()
        private var n = 0

        /** The listener `install()` registered (null until installed). */
        var listener: WebMessageListener? = null
            private set

        val deps = platform.deps(
            randomUuid = { "uuid${n++}" },
            scheduler = scheduler,
        ).copy(
            addWebMessageListener = { _, name, _, captured ->
                platform.listenerAdded = name
                listener = captured
            },
        )
        val bridge: ServiceWorkerDownloadBridge = installedBridge(platform, deps)

        /** Delivers a real [WebMessageCompat] through the captured listener. */
        fun deliver(
            message: WebMessageCompat,
            sourceOrigin: String = "https://example.com",
            isMainFrame: Boolean = true,
        ) {
            val captured = listener ?: throw AssertionError("listener was not captured at install")
            captured.onPostMessage(
                bridge.installedWebView!!,
                message,
                Uri.parse(sourceOrigin),
                isMainFrame,
                NO_REPLY_PROXY,
            )
        }

        /** The page's `hello`, delivered as a real String message. */
        fun hello(doc: String = "doc-1", origin: String = "https://example.com") {
            deliver(WebMessageCompat(helloJson(doc, origin)))
        }

        /** Prepares a download (install took uuid0, so this takes uuid1, uuid2, …). */
        fun prepare(
            url: String = "https://example.com/file.zip",
            expectedLength: Long = 5L,
        ): ServiceWorkerDownloadBridge.Prepared? {
            bridge.prepare(url, "application/zip", null, expectedLength) {}
            return bridge.preparedById("uuid${n - 1}")
        }
    }

    private fun fixture() = Fixture().also { installed.add(it.bridge) }

    // -- The regression: an ArrayBuffer message must not crash the bridge ------

    @Test
    fun `arrayBuffer message does not crash and the bridge stays alive`() {
        val f = fixture()
        f.hello()
        val prepared = f.prepare()!!
        prepared.waiting.set(true)
        prepared.awaitingSequence.set(0)
        // The exact phone shape: a real ArrayBuffer message, delivered
        // through the captured listener. Pre-fix this throws
        // IllegalStateException("Wrong data accessor type detected.
        // String expected, but got ArrayBuffer") at `message.data`.
        f.deliver(WebMessageCompat(binaryMessage(chunkHeader(prepared.id), "hello".toByteArray())))
        // The binary chunk routed to the waiting download …
        assertEquals(1, prepared.queue.size)
        val chunk = prepared.queue.poll() as SwChunk.Binary
        assertTrue("hello".toByteArray().contentEquals(chunk.bytes))
        assertFalse(chunk.end)
        assertFalse(prepared.closed.get())
        // … and the bridge is still alive: a String message flows after it.
        f.hello(doc = "doc-2")
        assertEquals("doc-2", f.bridge.document)
        assertEquals("https://example.com", f.bridge.origin)
    }

    // -- String messages still flow through the listener ------------------------

    @Test
    fun `string hello and scope flow through the captured listener`() {
        val f = fixture()
        var changed: String? = null
        f.bridge.onDocumentChanged = { changed = it }
        var scoped: String? = null
        f.bridge.contextOwner = object : SwContextOwner {
            override fun onScope(scope: String) {
                scoped = scope
            }
        }
        // Pre-fix the second accessor read (`message.arrayBuffer`)
        // throws for this String message too — see the class KDoc.
        f.hello()
        assertEquals("doc-1", f.bridge.document)
        assertEquals("https://example.com", f.bridge.origin)
        assertTrue(f.bridge.controlled)
        assertEquals("doc-1", changed)
        f.deliver(
            WebMessageCompat(
                """{"kind":"scope","document":"doc-1","scope":"https://example.com/app/"}""",
            ),
        )
        assertEquals("https://example.com/app/", scoped)
    }

    // -- Malformed binary is ignored, never thrown ------------------------------

    @Test
    fun `malformed binary messages are ignored without throwing`() {
        val f = fixture()
        f.hello()
        val prepared = f.prepare()!!
        prepared.waiting.set(true)
        prepared.awaitingSequence.set(0)
        // Every shape `parseBinaryChunk` rejects — each is delivered
        // through the listener and must not throw, and must not touch
        // the waiting download.
        f.deliver(WebMessageCompat("garbage".toByteArray())) // header length is garbage (> 512)
        f.deliver(WebMessageCompat(ByteArray(3))) // too short for a header
        f.deliver(WebMessageCompat(ByteArray(5))) // header length 0
        val overrun = ByteArray(4 + 5)
        overrun[3] = 100 // header length 100, only 5 bytes follow
        f.deliver(WebMessageCompat(overrun))
        val badJson = ByteArray(4 + 5 + 1)
        badJson[3] = 5
        "xxxxx".toByteArray(Charsets.UTF_8).copyInto(badJson, 4)
        f.deliver(WebMessageCompat(badJson)) // header is not JSON
        f.deliver(WebMessageCompat(binaryMessage(chunkHeader(prepared.id), ByteArray(32769)))) // payload > 32768
        // A well-formed chunk for an unknown id is ignored, not an error.
        f.deliver(WebMessageCompat(binaryMessage(chunkHeader("no-such-id"), "hi".toByteArray())))
        assertEquals("doc-1", f.bridge.document)
        assertEquals(0, prepared.queue.size)
        assertFalse(prepared.closed.get())
        assertEquals(1, f.bridge.activeCount())
    }

    // -- Subframe + foreign-origin messages are ignored -------------------------

    @Test
    fun `messages from a subframe or a foreign origin are ignored through the listener`() {
        val f = fixture()
        f.hello()
        val prepared = f.prepare()!!
        prepared.waiting.set(true)
        prepared.awaitingSequence.set(0)
        // A subframe `hello` must not replace the document …
        f.deliver(WebMessageCompat(helloJson("doc-2", "https://example.com")), isMainFrame = false)
        assertEquals("doc-1", f.bridge.document)
        // … a subframe binary chunk must not reach the download …
        f.deliver(
            WebMessageCompat(binaryMessage(chunkHeader(prepared.id), "hello".toByteArray())),
            isMainFrame = false,
        )
        assertEquals(0, prepared.queue.size)
        // … and a main-frame `hello` from another origin must not either.
        f.deliver(WebMessageCompat(helloJson("doc-2", "https://other.com")), sourceOrigin = "https://other.com")
        assertEquals("doc-1", f.bridge.document)
        assertEquals("https://example.com", f.bridge.origin)
        assertFalse(prepared.closed.get())
    }
}

/** A no-op reply proxy: the bridge never replies, the listener just needs a non-null one. */
private val NO_REPLY_PROXY = object : JavaScriptReplyProxy() {
    override fun postMessage(message: String) = Unit
    override fun postMessage(message: ByteArray) = Unit
    override fun executeJavaScript(
        script: String,
        outcomeReceiver: WebViewOutcomeReceiver<String, JavaScriptExecutionException>?,
    ) = Unit
}

private fun helloJson(doc: String, origin: String) =
    """{"kind":"hello","document":"$doc","origin":"$origin","controlled":true}"""

/** The binary wire format (4-byte big-endian header length + JSON header + payload). */
private fun binaryMessage(header: JSONObject, payload: ByteArray): ByteArray {
    val headerBytes = header.toString().toByteArray(Charsets.UTF_8)
    val out = ByteArray(4 + headerBytes.size + payload.size)
    val len = headerBytes.size
    out[0] = (len shr 24).toByte()
    out[1] = (len shr 16).toByte()
    out[2] = (len shr 8).toByte()
    out[3] = len.toByte()
    headerBytes.copyInto(out, 4)
    payload.copyInto(out, 4 + headerBytes.size)
    return out
}

private fun chunkHeader(id: String, doc: String = "doc-1", sequence: Int = 0, end: Boolean = false) =
    JSONObject().apply {
        put("id", id)
        put("document", doc)
        put("sequence", sequence)
        put("end", end)
    }

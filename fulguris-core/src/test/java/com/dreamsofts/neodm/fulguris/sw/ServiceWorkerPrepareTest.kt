package com.dreamsofts.neodm.fulguris.sw

import java.util.Base64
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
 * Delta tests for the SW prepare + receive path (spec 025 Batch E,
 * §4): the origin check, the 4-open budget, the `prepare` command,
 * the 8 s timeout, the `ready` validation matrix, `hello` /
 * `scope` / `gone` / `fallback` / `error` / `context`, the text +
 * binary chunk routing, and the binary chunk parser.
 */
@RunWith(RobolectricTestRunner::class)
class ServiceWorkerPrepareTest {

    private val installed = mutableListOf<ServiceWorkerDownloadBridge>()

    @After
    fun tearDown() {
        installed.forEach { it.destroy() }
        installed.clear()
        SwProbeRouter.clear()
    }

    /** A counting uuid: install takes uuid0, prepares take uuid1, uuid2, … */
    private class Fixture(
        val platform: TestPlatform = TestPlatform(),
        val scheduler: ManualScheduler = ManualScheduler(),
    ) {
        private var n = 0
        val deps = platform.deps(
            randomUuid = { "uuid${n++}" },
            scheduler = scheduler,
        )
        val bridge: ServiceWorkerDownloadBridge = installedBridge(platform, deps)

        init {
            // The page's document (a `hello` the page posted).
            bridge.receiveHello("doc-1", "https://example.com", true)
        }

        fun prepare(
            url: String = "https://example.com/file.zip",
            mime: String? = "application/zip",
            disposition: String? = null,
            expectedLength: Long = 100L,
            onReady: (ServiceWorkerDownloadBridge.Prepared) -> Unit = {},
        ): ServiceWorkerDownloadBridge.Prepared? {
            bridge.prepare(url, mime, disposition, expectedLength, onReady)
            return bridge.preparedById("uuid${n - 1}")
        }
    }

    private fun fixture() = Fixture().also { installed.add(it.bridge) }

    private fun readyJson(
        id: String,
        url: String = "https://example.com/file.zip",
        status: Int = 200,
        redirected: Boolean = false,
        mime: String = "application/zip",
        disposition: String = "",
        length: Long = 100L,
    ) = JSONObject().apply {
        put("kind", "ready")
        put("document", "doc-1")
        put("id", id)
        put("url", url)
        put("status", status)
        put("redirected", redirected)
        put("mime", mime)
        put("disposition", disposition)
        put("length", length)
    }.toString()

    // -- prepare ----------------------------------------------------------------

    @Test
    fun `prepare sends the prepare command with the probe header and posts the 8s timeout`() {
        val f = fixture()
        var ready: ServiceWorkerDownloadBridge.Prepared? = null
        val prepared = f.prepare(onReady = { ready = it })
        assertNotNull(prepared)
        assertNull(ready)
        val script = f.platform.evaluateScripts.single()
        // org.json escapes `/` as `\/` in the rendered command, so
        // parse the payload instead of substring-matching the URL.
        val payload = JSONObject(script.substringAfter("(", "").substringBeforeLast(")"))
        assertEquals("prepare", payload.optString("operation"))
        assertEquals("https://example.com/file.zip", payload.optString("url"))
        assertEquals("X-NDM-SW-uuid0", payload.optString("header"))
        assertEquals(-1, payload.optInt("sequence"))
        assertEquals(true, payload.optBoolean("binary"))
        val pending = f.scheduler.pending()
        assertEquals(1, pending.size)
        assertEquals(8000L, pending.single().delayMs)
    }

    @Test
    fun `prepare refuses a non-http url`() {
        val f = fixture()
        f.bridge.prepare("ftp://example.com/f.zip", null, null, 0L) {}
        assertEquals(0, f.bridge.activeCount())
        assertTrue(f.platform.evaluateScripts.isEmpty())
        assertTrue(f.scheduler.pending().isEmpty())
    }

    @Test
    fun `prepare refuses past the 4-open budget`() {
        val f = fixture()
        repeat(4) { i -> f.prepare(url = "https://example.com/f$i.zip") }
        assertEquals(4, f.bridge.activeCount())
        f.prepare(url = "https://example.com/f4.zip")
        assertEquals(4, f.bridge.activeCount())
        assertEquals(4, f.platform.evaluateScripts.size)
    }

    @Test
    fun `prepare timeout closes the download and never calls onReady`() {
        val f = fixture()
        var readyCalled = false
        val prepared = f.prepare(onReady = { readyCalled = true })
        assertNotNull(prepared)
        f.scheduler.fireAll()
        assertTrue(prepared!!.closed.get())
        assertFalse(readyCalled)
        assertNull(f.bridge.preparedById(prepared.id))
        assertEquals(0, f.bridge.activeCount())
    }

    @Test
    fun `prepare with no document goes to a direct context`() {
        val platform = TestPlatform()
        val scheduler = ManualScheduler()
        var factoryCall: SwPendingPrepare? = null
        val deps = platform.deps(
            scheduler = scheduler,
            directContextFactory = { _, pending ->
                factoryCall = pending
                // A fake context: records the call, never starts a
                // WebView (null context → `start()` closes it).
                DirectContext(
                    ServiceWorkerDownloadBridge(platform.deps()),
                    pending,
                    platform.deps(),
                    DirectContextDeps(context = null, userAgent = null, thirdPartyCookies = true),
                )
            },
        )
        val bridge = installedBridge(platform, deps).also { installed.add(it) }
        // No `hello` yet — no document.
        bridge.prepare("https://example.com/file.zip", "application/zip", null, 100L) {}
        assertNotNull(factoryCall)
        assertEquals("https://example.com/file.zip", factoryCall!!.url)
        assertEquals(100L, factoryCall!!.expectedLength)
    }

    // -- ready ------------------------------------------------------------------

    @Test
    fun `valid ready fires onReady with the length and cancels the timeout`() {
        val f = fixture()
        var ready: ServiceWorkerDownloadBridge.Prepared? = null
        val prepared = f.prepare(onReady = { ready = it })
        assertNotNull(prepared)
        f.bridge.receiveText(readyJson(prepared!!.id))
        assertEquals(prepared, ready)
        assertEquals(100L, prepared.responseLength.get())
        assertTrue(f.scheduler.pending().isEmpty())
        assertFalse(prepared.closed.get())
    }

    @Test
    fun `ready with an unknown expected length accepts any length`() {
        val f = fixture()
        var readyLength = -1L
        val prepared = f.prepare(expectedLength = 0L, onReady = { readyLength = it.responseLength.get() })
        f.bridge.receiveText(readyJson(prepared!!.id, length = 12345L))
        assertEquals(12345L, readyLength)
    }

    @Test
    fun `ready validation matrix closes the download`() {
        val cases = listOf(
            "wrong url" to { id: String -> readyJson(id, url = "https://example.com/other.zip") },
            "non-200 status" to { id: String -> readyJson(id, status = 404) },
            "redirected" to { id: String -> readyJson(id, redirected = true) },
            "mime mismatch" to { id: String -> readyJson(id, mime = "text/html") },
            "disposition mismatch" to { id: String -> readyJson(id, disposition = "attachment; filename=x") },
            "length mismatch" to { id: String -> readyJson(id, length = 50L) },
        )
        for ((name, json) in cases) {
            val f = fixture()
            var readyCalled = false
            // The disposition case needs an expected disposition to mismatch against.
            val prepared = f.prepare(
                disposition = if (name == "disposition mismatch") "attachment" else null,
                onReady = { readyCalled = true },
            )
            assertNotNull("$name: prepared", prepared)
            f.bridge.receiveText(json(prepared!!.id))
            assertTrue("$name: closed", prepared.closed.get())
            assertFalse("$name: onReady not called", readyCalled)
            assertNull("$name: forgotten", f.bridge.preparedById(prepared.id))
            installed.remove(f.bridge)
            f.bridge.destroy()
        }
    }

    @Test
    fun `ready for an unknown id is ignored`() {
        val f = fixture()
        f.bridge.receiveText(readyJson("no-such-id"))
        assertEquals(0, f.bridge.activeCount())
    }

    // -- hello / gone / scope / fallback / error / context ----------------------

    @Test
    fun `hello sets document origin and controlled and fires onDocumentChanged`() {
        val platform = TestPlatform()
        val bridge = ServiceWorkerDownloadBridge(platform.deps())
        var changed: String? = null
        bridge.onDocumentChanged = { changed = it }
        bridge.receiveText(
            """{"kind":"hello","document":"doc-9","origin":"https://example.com","controlled":true}""",
        )
        assertEquals("doc-9", bridge.document)
        assertEquals("https://example.com", bridge.origin)
        assertTrue(bridge.controlled)
        assertEquals("doc-9", changed)
    }

    @Test
    fun `hello with an oversized document is ignored`() {
        val platform = TestPlatform()
        val bridge = ServiceWorkerDownloadBridge(platform.deps())
        bridge.receiveText(
            """{"kind":"hello","document":"${"x".repeat(129)}","origin":"https://example.com","controlled":true}""",
        )
        assertNull(bridge.document)
    }

    @Test
    fun `hello from a subframe or a foreign origin is ignored`() {
        val f = fixture()
        val before = f.bridge.document
        f.bridge.onPostMessage(
            """{"kind":"hello","document":"doc-2","origin":"https://example.com","controlled":true}""",
            null, "https://example.com", false,
        )
        assertEquals(before, f.bridge.document)
        f.bridge.onPostMessage(
            """{"kind":"hello","document":"doc-2","origin":"https://other.com","controlled":true}""",
            null, "https://other.com", true,
        )
        assertEquals(before, f.bridge.document)
    }

    @Test
    fun `a changed document cancels the context and a gone resets it`() {
        val f = fixture()
        assertEquals("doc-1", f.bridge.document)
        f.bridge.receiveText(
            """{"kind":"hello","document":"doc-2","origin":"https://example.com","controlled":true}""",
        )
        assertEquals("doc-2", f.bridge.document)
        f.bridge.receiveText("""{"kind":"gone","document":"doc-2"}""")
        assertNull(f.bridge.document)
        assertNull(f.bridge.origin)
        assertFalse(f.bridge.controlled)
    }

    @Test
    fun `scope routes to the context owner`() {
        val f = fixture()
        var scoped: String? = null
        f.bridge.contextOwner = object : SwContextOwner {
            override fun onScope(scope: String) {
                scoped = scope
            }
        }
        f.bridge.receiveText(
            """{"kind":"scope","document":"doc-1","scope":"https://example.com/app/"}""",
        )
        assertEquals("https://example.com/app/", scoped)
    }

    @Test
    fun `fallback and error close the prepared download`() {
        for (kind in listOf("fallback", "error")) {
            val f = fixture()
            val prepared = f.prepare()
            assertNotNull(prepared)
            f.bridge.receiveText("""{"kind":"$kind","document":"doc-1","id":"${prepared!!.id}"}""")
            assertTrue("$kind closes", prepared.closed.get())
            installed.remove(f.bridge)
            f.bridge.destroy()
        }
    }

    @Test
    fun `context with no direct context re-issues the prepare in one`() {
        val platform = TestPlatform()
        val scheduler = ManualScheduler()
        var factoryPending: SwPendingPrepare? = null
        val deps = platform.deps(
            scheduler = scheduler,
            directContextFactory = { _, pending ->
                factoryPending = pending
                DirectContext(
                    ServiceWorkerDownloadBridge(platform.deps()),
                    pending,
                    platform.deps(),
                    DirectContextDeps(context = null, userAgent = null, thirdPartyCookies = true),
                )
            },
        )
        val bridge = installedBridge(platform, deps).also { installed.add(it) }
        bridge.receiveHello("doc-1", "https://example.com", false)
        bridge.prepare("https://example.com/file.zip", "application/zip", null, 100L) {}
        // The deps here use the default fixed uuid (not the counting
        // one), so the install and the prepare share "fixeduuid".
        val prepared = bridge.preparedById("fixeduuid")
        assertNotNull(prepared)
        bridge.receiveText("""{"kind":"context","document":"doc-1","id":"${prepared!!.id}"}""")
        assertTrue(prepared.closed.get())
        assertNotNull(factoryPending)
        assertEquals("https://example.com/file.zip", factoryPending!!.url)
    }

    @Test
    fun `malformed and unknown messages are ignored`() {
        val f = fixture()
        f.bridge.receiveText("not json at all")
        f.bridge.receiveText("""{"kind":"nope","document":"doc-1"}""")
        f.bridge.receiveText("""{"kind":"ready","document":""}""")
        assertEquals("doc-1", f.bridge.document)
        assertEquals(0, f.bridge.activeCount())
    }

    // -- chunk routing ----------------------------------------------------------

    @Test
    fun `text chunk routes to the waiting prepared download`() {
        val f = fixture()
        val prepared = f.prepare()!!
        prepared.waiting.set(true)
        prepared.awaitingSequence.set(0)
        val data = Base64.getEncoder().encodeToString("hello".toByteArray())
        f.bridge.receiveText(
            """{"kind":"chunk","document":"doc-1","id":"${prepared.id}","sequence":0,"end":false,"data":"$data"}""",
        )
        assertEquals(1, prepared.queue.size)
        val chunk = prepared.queue.poll() as SwChunk.Text
        assertEquals(data, chunk.base64)
        assertFalse(chunk.end)
        assertFalse(prepared.closed.get())
    }

    @Test
    fun `text chunk with the wrong document or unknown id is ignored`() {
        val f = fixture()
        val prepared = f.prepare()!!
        prepared.waiting.set(true)
        prepared.awaitingSequence.set(0)
        val data = Base64.getEncoder().encodeToString("hello".toByteArray())
        f.bridge.receiveText(
            """{"kind":"chunk","document":"doc-2","id":"${prepared.id}","sequence":0,"end":false,"data":"$data"}""",
        )
        assertEquals(0, prepared.queue.size)
        f.bridge.receiveText(
            """{"kind":"chunk","document":"doc-1","id":"no-such","sequence":0,"end":false,"data":"$data"}""",
        )
        assertEquals(0, prepared.queue.size)
    }

    @Test
    fun `a chunk with the wrong sequence closes the download`() {
        val f = fixture()
        val prepared = f.prepare()!!
        prepared.waiting.set(true)
        prepared.awaitingSequence.set(0)
        val data = Base64.getEncoder().encodeToString("hello".toByteArray())
        f.bridge.receiveText(
            """{"kind":"chunk","document":"doc-1","id":"${prepared.id}","sequence":5,"end":false,"data":"$data"}""",
        )
        assertTrue(prepared.closed.get())
        assertEquals(0, prepared.queue.size)
    }

    // -- binary parsing -----------------------------------------------------------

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

    @Test
    fun `binary chunk parses and routes to the waiting download`() {
        val f = fixture()
        val prepared = f.prepare()!!
        prepared.waiting.set(true)
        prepared.awaitingSequence.set(0)
        val header = JSONObject().apply {
            put("id", prepared.id)
            put("document", "doc-1")
            put("sequence", 0)
            put("end", false)
        }
        val payload = "hello".toByteArray()
        f.bridge.receiveBinary(binaryMessage(header, payload))
        assertEquals(1, prepared.queue.size)
        val chunk = prepared.queue.poll() as SwChunk.Binary
        assertTrue(payload.contentEquals(chunk.bytes))
        assertFalse(chunk.end)
    }

    @Test
    fun `binary parser rejects malformed messages`() {
        val f = fixture()
        val header = JSONObject().apply {
            put("id", "x")
            put("document", "doc-1")
            put("sequence", 0)
            put("end", false)
        }
        // Too short.
        assertNull(f.bridge.parseBinaryChunk(ByteArray(3)))
        // Header length 0.
        val zero = ByteArray(5)
        assertNull(f.bridge.parseBinaryChunk(zero))
        // Header length > 512.
        val big = ByteArray(4 + 600 + 1)
        big[0] = 0; big[1] = 0; big[2] = 2; big[3] = 0x58.toByte()
        assertNull(f.bridge.parseBinaryChunk(big))
        // Total > 33284.
        assertNull(f.bridge.parseBinaryChunk(ByteArray(33285)))
        // Payload > 32768.
        val hugePayload = ByteArray(32769)
        assertNull(f.bridge.parseBinaryChunk(binaryMessage(header, hugePayload)))
        // Bad JSON header.
        val bad = ByteArray(4 + 5 + 1)
        bad[3] = 5
        "xxxxx".toByteArray(Charsets.UTF_8).copyInto(bad, 4)
        assertNull(f.bridge.parseBinaryChunk(bad))
        // A valid one parses.
        val parsed = f.bridge.parseBinaryChunk(binaryMessage(header, "hi".toByteArray()))
        assertNotNull(parsed)
        assertEquals("x", parsed!!.first.optString("id"))
        assertTrue("hi".toByteArray().contentEquals(parsed.second))
    }
}

package com.dreamsofts.neodm.fulguris.sw

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.function.BooleanSupplier
import java.util.function.IntConsumer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the SW chunk stream (spec 025 Batch E, §4 —
 * `Prepared.writeTo`): the main-thread refusal, the single-start
 * guard, the happy path (text + binary chunks), the pull/poll
 * loop, the 10 s chunk timeout, the length-mismatch + invalid-
 * chunk errors, cancel/close mid-stream, the wrong-sequence close,
 * and the oversized-chunk rejection.
 */
@RunWith(RobolectricTestRunner::class)
class ServiceWorkerWriteToTest {

    private val installed = mutableListOf<ServiceWorkerDownloadBridge>()
    private val executor = Executors.newCachedThreadPool()

    @After
    fun tearDown() {
        installed.forEach { it.destroy() }
        installed.clear()
        SwProbeRouter.clear()
        executor.shutdownNow()
    }

    private class Fixture(
        val platform: TestPlatform = TestPlatform(),
        val scheduler: ManualScheduler = ManualScheduler(),
        clock: () -> Long = { 1_000_000L },
    ) {
        private var n = 0
        val deps = platform.deps(
            clock = clock,
            randomUuid = { "uuid${n++}" },
            // writeTo refuses the main thread — tests run it off-thread.
            isMainThread = { false },
            scheduler = scheduler,
        )
        val bridge: ServiceWorkerDownloadBridge = installedBridge(platform, deps)

        init {
            bridge.receiveHello("doc-1", "https://example.com", true)
        }

        /** Prepares + validates `ready`, returning the ready download. */
        fun readyPrepared(expectedLength: Long): ServiceWorkerDownloadBridge.Prepared {
            var ready: ServiceWorkerDownloadBridge.Prepared? = null
            bridge.prepare("https://example.com/file.zip", "application/zip", null, expectedLength) {
                ready = it
            }
            val prepared = bridge.preparedById("uuid${n - 1}")
                ?: throw AssertionError("no prepared download")
            val json = JSONObject().apply {
                put("kind", "ready")
                put("document", "doc-1")
                put("id", prepared.id)
                put("url", "https://example.com/file.zip")
                put("status", 200)
                put("redirected", false)
                put("mime", "application/zip")
                put("disposition", "")
                put("length", expectedLength)
            }.toString()
            bridge.receiveText(json)
            return ready ?: throw AssertionError("ready never fired")
        }
    }

    private fun fixture(clock: () -> Long = { 1_000_000L }) =
        Fixture(clock = clock).also { installed.add(it.bridge) }

    /** Starts `writeTo` on a background thread (the test thread delivers the chunks). */
    private fun startWrite(
        prepared: ServiceWorkerDownloadBridge.Prepared,
        out: ByteArrayOutputStream,
        isCancelled: BooleanSupplier = BooleanSupplier { false },
        progress: MutableList<Int> = mutableListOf(),
    ): Future<Long> = executor.submit<Long> {
        prepared.writeTo(out, isCancelled, IntConsumer { progress.add(it) })
    }

    /** Waits (≤ 5 s) until `writeTo` is waiting for the next chunk, then delivers it. */
    private fun deliverWhenWaiting(
        prepared: ServiceWorkerDownloadBridge.Prepared,
        sequence: Int,
        end: Boolean,
        chunk: SwChunk,
    ) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!prepared.waiting.get()) {
            if (prepared.closed.get()) fail("download closed before sequence $sequence")
            if (System.currentTimeMillis() > deadline) fail("writeTo never waited for sequence $sequence")
            Thread.sleep(10)
        }
        prepared.receiveChunk(sequence, end, chunk)
    }

    private fun textChunk(bytes: ByteArray, end: Boolean = false) =
        SwChunk.Text(Base64.getEncoder().encodeToString(bytes), end)

    // -- Guards -----------------------------------------------------------------

    @Test
    fun `writeTo refuses the main thread and returns 0`() {
        val platform = TestPlatform()
        val scheduler = ManualScheduler()
        var n = 0
        val deps = platform.deps(
            randomUuid = { "uuid${n++}" },
            isMainThread = { true },
            scheduler = scheduler,
        )
        val bridge = installedBridge(platform, deps).also { installed.add(it) }
        bridge.receiveHello("doc-1", "https://example.com", true)
        bridge.prepare("https://example.com/file.zip", "application/zip", null, 10L) {}
        val prepared = bridge.preparedById("uuid1")!!
        val out = ByteArrayOutputStream()
        assertEquals(0L, prepared.writeTo(out, BooleanSupplier { false }, IntConsumer {}))
        assertTrue(prepared.started.get().not())
        assertEquals(0, out.size())
    }

    @Test
    fun `writeTo throws on a second start`() {
        val f = fixture()
        val prepared = f.readyPrepared(10L)
        val out = ByteArrayOutputStream()
        val future = startWrite(prepared, out)
        deliverWhenWaiting(prepared, 0, false, textChunk("0123456789".toByteArray()))
        deliverWhenWaiting(prepared, 1, true, SwChunk.Text("", true))
        assertEquals(10L, future.get(10, TimeUnit.SECONDS))
        assertThrows(IllegalStateException::class.java) {
            prepared.writeTo(ByteArrayOutputStream(), BooleanSupplier { false }, IntConsumer {})
        }
    }

    // -- Happy path ---------------------------------------------------------------

    @Test
    fun `text chunks drain in order and progress reports the running total`() {
        val f = fixture()
        val prepared = f.readyPrepared(10L)
        val out = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        val future = startWrite(prepared, out, progress = progress)
        deliverWhenWaiting(prepared, 0, false, textChunk("012345".toByteArray()))
        deliverWhenWaiting(prepared, 1, false, textChunk("6789".toByteArray()))
        deliverWhenWaiting(prepared, 2, true, SwChunk.Text("", true))
        assertEquals(10L, future.get(10, TimeUnit.SECONDS))
        assertEquals("0123456789", out.toString(Charsets.UTF_8))
        assertEquals(listOf(6, 10), progress)
        assertTrue(prepared.closed.get())
        // One `pull` per sequence (the page is asked for each chunk).
        val pulls = f.platform.evaluateScripts.filter { "\"operation\":\"pull\"" in it }
        assertEquals(3, pulls.size)
        assertTrue("\"sequence\":0" in pulls[0])
        assertTrue("\"sequence\":1" in pulls[1])
        assertTrue("\"sequence\":2" in pulls[2])
    }

    @Test
    fun `binary chunks drain as raw bytes`() {
        val f = fixture()
        val prepared = f.readyPrepared(5L)
        val out = ByteArrayOutputStream()
        val future = startWrite(prepared, out)
        deliverWhenWaiting(prepared, 0, false, SwChunk.Binary("hello".toByteArray(), false))
        deliverWhenWaiting(prepared, 1, true, SwChunk.Binary(ByteArray(0), true))
        assertEquals(5L, future.get(10, TimeUnit.SECONDS))
        assertEquals("hello", out.toString(Charsets.UTF_8))
    }

    @Test
    fun `decodeChunk decodes text and passes binary through`() {
        val f = fixture()
        val prepared = f.readyPrepared(3L)
        val text = SwChunk.Text(Base64.getEncoder().encodeToString("abc".toByteArray()), false)
        assertTrue("abc".toByteArray().contentEquals(prepared.decodeChunk(text)))
        val binary = SwChunk.Binary(byteArrayOf(1, 2, 3), false)
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(prepared.decodeChunk(binary)))
        assertThrows(IOException::class.java) {
            prepared.decodeChunk(SwChunk.Text("!!!not-base64!!!", false))
        }
    }

    // -- Errors -------------------------------------------------------------------

    @Test
    fun `chunk timeout throws IOException after the 10s budget`() {
        // A jumping clock: each read advances 5 s, so the 10 s
        // budget expires after ~2 polls (~500 ms real time) instead
        // of 10 s.
        var t = 0L
        val f = fixture(clock = { t += 5_000L; t })
        val prepared = f.readyPrepared(10L)
        val out = ByteArrayOutputStream()
        val future = startWrite(prepared, out)
        val failure = assertThrows(Exception::class.java) {
            future.get(15, TimeUnit.SECONDS)
        }
        val cause = failure.cause ?: failure
        assertTrue(cause is IOException)
        assertEquals("Browser download timed out", cause.message)
    }

    @Test
    fun `length mismatch at the end chunk throws IOException`() {
        val f = fixture()
        val prepared = f.readyPrepared(10L)
        val out = ByteArrayOutputStream()
        val future = startWrite(prepared, out)
        deliverWhenWaiting(prepared, 0, false, textChunk("012345".toByteArray()))
        deliverWhenWaiting(prepared, 1, true, SwChunk.Text("", true))
        val failure = assertThrows(Exception::class.java) {
            future.get(10, TimeUnit.SECONDS)
        }
        val cause = failure.cause ?: failure
        assertTrue(cause is IOException)
        assertEquals("Browser download ended before the complete file arrived", cause.message)
        assertEquals("012345", out.toString(Charsets.UTF_8))
    }

    @Test
    fun `invalid base64 throws IOException`() {
        val f = fixture()
        val prepared = f.readyPrepared(10L)
        val out = ByteArrayOutputStream()
        val future = startWrite(prepared, out)
        deliverWhenWaiting(prepared, 0, false, SwChunk.Text("!!!not-base64!!!", false))
        val failure = assertThrows(Exception::class.java) {
            future.get(10, TimeUnit.SECONDS)
        }
        val cause = failure.cause ?: failure
        assertTrue(cause is IOException)
        assertEquals("Invalid browser download chunk", cause.message)
    }

    @Test
    fun `cancel before the first chunk throws InterruptedIOException`() {
        val f = fixture()
        val prepared = f.readyPrepared(10L)
        val out = ByteArrayOutputStream()
        val failure = assertThrows(Exception::class.java) {
            startWrite(prepared, out, isCancelled = BooleanSupplier { true }).get(10, TimeUnit.SECONDS)
        }
        val cause = failure.cause ?: failure
        assertTrue(cause is InterruptedIOException)
        assertEquals("Browser download was cancelled or its page closed", cause.message)
    }

    @Test
    fun `closing mid-stream throws InterruptedIOException`() {
        val f = fixture()
        val prepared = f.readyPrepared(10L)
        val out = ByteArrayOutputStream()
        val future = startWrite(prepared, out)
        // Wait until writeTo is waiting, then close the download
        // (the page went away) instead of delivering a chunk.
        val deadline = System.currentTimeMillis() + 5_000L
        while (!prepared.waiting.get()) {
            if (System.currentTimeMillis() > deadline) fail("writeTo never waited")
            Thread.sleep(10)
        }
        prepared.close()
        val failure = assertThrows(Exception::class.java) {
            future.get(10, TimeUnit.SECONDS)
        }
        val cause = failure.cause ?: failure
        assertTrue(cause is InterruptedIOException)
    }

    @Test
    fun `wrong sequence closes the download and writeTo fails`() {
        val f = fixture()
        val prepared = f.readyPrepared(10L)
        val out = ByteArrayOutputStream()
        val future = startWrite(prepared, out)
        deliverWhenWaiting(prepared, 5, false, textChunk("012345".toByteArray()))
        val failure = assertThrows(Exception::class.java) {
            future.get(10, TimeUnit.SECONDS)
        }
        assertTrue(prepared.closed.get())
        val cause = failure.cause ?: failure
        assertTrue(cause is InterruptedIOException)
    }

    @Test
    fun `oversized binary chunk throws IOException`() {
        val f = fixture()
        val prepared = f.readyPrepared(40_000L)
        val out = ByteArrayOutputStream()
        val future = startWrite(prepared, out)
        deliverWhenWaiting(prepared, 0, false, SwChunk.Binary(ByteArray(32769), false))
        val failure = assertThrows(Exception::class.java) {
            future.get(10, TimeUnit.SECONDS)
        }
        val cause = failure.cause ?: failure
        assertTrue(cause is IOException)
        assertEquals("Invalid browser download chunk", cause.message)
    }

    @Test
    fun `a second chunk for one pull closes the download`() {
        val f = fixture()
        val prepared = f.readyPrepared(10L)
        prepared.waiting.set(true)
        prepared.awaitingSequence.set(0)
        prepared.receiveChunk(0, false, textChunk("012345".toByteArray()))
        // The queue holds one chunk; a second offer for the same
        // pull is a protocol violation.
        prepared.waiting.set(true)
        prepared.receiveChunk(0, false, textChunk("6789".toByteArray()))
        assertTrue(prepared.closed.get())
    }
}

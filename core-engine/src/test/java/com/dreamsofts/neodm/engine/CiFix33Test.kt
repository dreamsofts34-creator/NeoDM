package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.readCappedBytes
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * CI-fix-33 (Lane B) — the run-7 crash, proven fixed locally.
 *
 * Run 7 crashed 3× (`NoSuchMethodError: No virtual method
 * readNBytes(I)[B`) at `EngineImpl.readErrorBodyPrefix`, via
 * `logErrorResponse` ← `downloadAttempt`, ~28 ms after each
 * `NeoDM/transfer ... status=403` line. Two defects in one
 * function: (a) `InputStream.readNBytes` is a Java 11 / Android
 * API 33+ API — it compiles against the JDK 17 classpath but does
 * not exist at runtime on API 29–32 (emulator API 29, owner's
 * phone API 29–31); (b) the guard was `catch (Exception)` and
 * `NoSuchMethodError` is an `Error`, so it escaped the fail-open
 * guard and killed the worker — and with it the 403 evidence the
 * logging was added to capture.
 *
 * The fix: the read goes through [readCappedBytes] (a manual
 * `read(byte[], int, int)` loop — API level 1, safe on minSdk 29)
 * and the prefix function catches [Throwable]. The Error-throwing
 * stream tests below are the real regression guard: a plain
 * happy-path test would pass against the OLD code too, because
 * `readNBytes` EXISTS on the JVM test runtime. The
 * `NoSuchMethodError`-throwing stream simulates exactly what the
 * API-29 runtime does (the method itself is missing, so the call
 * site throws the Error), and the old code lets it escape — proved
 * in both directions by the scratch test
 * `CiFix33OldCodeScratchTest` (run once, then deleted; results in
 * `proof-ci-fix-33-lane-b.md`).
 */
class CiFix33Test {

    /** A stream whose reads throw the exact Error run 7 hit. */
    private class ErrorStream(private val error: Throwable) : InputStream() {
        override fun read(): Int = throw error
        override fun read(b: ByteArray, off: Int, len: Int): Int = throw error
    }

    /** A stream that yields "abc" once, then fails. */
    private class PartialStream : InputStream() {
        private var done = false
        override fun read(): Int = throw UnsupportedOperationException("single-byte read unused")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (done) throw IOException("boom")
            done = true
            val bytes = "abc".toByteArray(Charsets.UTF_8)
            val n = minOf(len, bytes.size)
            bytes.copyInto(b, off, 0, n)
            return n
        }
    }

    @Test
    fun `readCappedBytes returns the first 512 bytes and truncates longer bodies`() {
        val body = ByteArray(600) { 'a'.code.toByte() }
        val out = readCappedBytes(ByteArrayInputStream(body), 512)
        assertEquals(512, out.size)
        assertArrayEquals(ByteArray(512) { 'a'.code.toByte() }, out)
    }

    @Test
    fun `readCappedBytes returns short bodies whole`() {
        val out = readCappedBytes(ByteArrayInputStream("hello".toByteArray(Charsets.UTF_8)), 512)
        assertEquals("hello", String(out, Charsets.UTF_8))
    }

    @Test
    fun `readCappedBytes returns empty for zero or negative max`() {
        assertEquals(0, readCappedBytes(ByteArrayInputStream("hello".toByteArray()), 0).size)
        assertEquals(0, readCappedBytes(ByteArrayInputStream("hello".toByteArray()), -1).size)
    }

    @Test
    fun `readCappedBytes returns partial bytes when the stream fails midway`() {
        val out = readCappedBytes(PartialStream(), 512)
        assertEquals("abc", String(out, Charsets.UTF_8))
    }

    @Test
    fun `readCappedBytes never throws for an Error-throwing stream`() {
        // The exact run-7 condition, simulated: the stream's read
        // throws NoSuchMethodError (what a missing readNBytes does
        // on API 29). The reader must return empty, never throw.
        val out = readCappedBytes(
            ErrorStream(NoSuchMethodError("No virtual method readNBytes(I)[B")),
            512,
        )
        assertEquals(0, out.size)
    }

    @Test
    fun `error body prefix returns short and empty bodies`() {
        assertEquals("hello", readErrorBodyPrefixFrom(ByteArrayInputStream("hello".toByteArray())))
        assertEquals("", readErrorBodyPrefixFrom(ByteArrayInputStream(ByteArray(0))))
    }

    @Test
    fun `error body prefix caps at 300 chars`() {
        // 600 bytes in, 512 read, 300 kept after sanitising.
        val body = ByteArray(600) { 'a'.code.toByte() }
        assertEquals(300, readErrorBodyPrefixFrom(ByteArrayInputStream(body)).length)
        val short = ByteArray(200) { 'b'.code.toByte() }
        assertEquals(200, readErrorBodyPrefixFrom(ByteArrayInputStream(short)).length)
    }

    @Test
    fun `error body prefix sanitises control characters and collapses whitespace`() {
        val raw = "a\u0000b\u0001c  \n\n  d\t\te".toByteArray(Charsets.UTF_8)
        assertEquals("a b c d e", readErrorBodyPrefixFrom(ByteArrayInputStream(raw)))
    }

    @Test
    fun `error body prefix swallows NoSuchMethodError from the stream`() {
        // THE regression guard: the old code (readNBytes + catch
        // Exception) let this Error escape and crashed the worker
        // 3× in run 7. The new code must return "" — never throw.
        val out = readErrorBodyPrefixFrom(
            ErrorStream(NoSuchMethodError("No virtual method readNBytes(I)[B")),
        )
        assertEquals("", out)
    }

    @Test
    fun `error body prefix swallows IOException from the stream`() {
        val out = readErrorBodyPrefixFrom(ErrorStream(IOException("reset by peer")))
        assertEquals("", out)
    }
}

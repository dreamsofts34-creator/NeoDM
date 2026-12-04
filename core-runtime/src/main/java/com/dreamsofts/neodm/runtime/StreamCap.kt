package com.dreamsofts.neodm.runtime

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * An API-29-safe capped stream read (CI-fix-33, run-7 crash).
 *
 * `InputStream.readNBytes(int)` / `readAllBytes()` / `transferTo()`
 * are Java 9+ / 11+ APIs that Android exposes only from API 33
 * (`readNBytes` carries `ApiSince=33` in the Android API reference;
 * Java 11 added it — see `InputStream.readNBytes(int)` in the JDK
 * docs, "Since: 11"). They compile fine against the JDK 17
 * classpath, so neither the compiler nor a JVM unit test sees the
 * problem — but at runtime on API 29–32 the method does not exist
 * and the call throws `NoSuchMethodError`. Run 7 crashed 3× on
 * exactly that (`EngineImpl.readErrorBodyPrefix`, which called
 * `readNBytes(512)` on a 403 error body), and the old `catch
 * (Exception)` guard could not catch it — `NoSuchMethodError` is an
 * `Error`, not an `Exception`.
 *
 * This helper uses only `InputStream.read(byte[], int, int)` (API
 * level 1, present on every Android version) in a manual loop, so
 * it is safe on minSdk 29. It NEVER throws: any [Throwable] from
 * the stream — `IOException`, `NoSuchMethodError` from a broken
 * stream, anything else — ends the read and the bytes read so far
 * are returned (empty when the very first read fails). Diagnostic
 * readers (error-body prefixes, page previews) must never fail
 * their caller.
 *
 * @param stream the stream to read; never closed by this call.
 * @param maxBytes the most bytes to return; 0 or negative returns
 *   an empty array.
 */
fun readCappedBytes(stream: InputStream, maxBytes: Int): ByteArray {
    if (maxBytes <= 0) return ByteArray(0)
    val out = ByteArrayOutputStream(minOf(maxBytes, 8192))
    return try {
        val buf = ByteArray(8192)
        var remaining = maxBytes
        while (remaining > 0) {
            val n = try {
                stream.read(buf, 0, minOf(buf.size, remaining))
            } catch (_: Throwable) {
                // A failing read ends the prefix — the bytes read so
                // far are the answer, never an exception.
                break
            }
            // -1 is EOF; 0 with len > 0 never happens on a well-
            // behaved stream, and looping on it would spin forever,
            // so both end the read.
            if (n <= 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        out.toByteArray()
    } catch (_: Throwable) {
        // Even the buffer bookkeeping must not throw out of a
        // diagnostic read — return whatever was captured.
        runCatching { out.toByteArray() }.getOrDefault(ByteArray(0))
    }
}

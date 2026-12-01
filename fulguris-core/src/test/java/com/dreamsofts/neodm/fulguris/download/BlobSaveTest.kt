package com.dreamsofts.neodm.fulguris.download

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64 as JavaBase64

/**
 * Spec 021 A-17: a blob's base64 payload is streamed to disk in
 * chunks — never held as one decoded byte array — and blobs over the
 * guard are refused before any byte is written.
 */
class BlobSaveTest {

    private fun dataUrl(payloadBytes: ByteArray, mime: String = "application/octet-stream"): String {
        val base64 = JavaBase64.getEncoder().encodeToString(payloadBytes)
        return "data:$mime;base64,$base64"
    }

    @Test
    fun `small blob round-trips and reports 100 percent`() {
        val payload = "Hello, blob!".toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        val percents = mutableListOf<Int>()
        val result = writeBlobDataUrl(dataUrl(payload), out) { percents += it }
        assertEquals(BlobSaveResult.Saved(payload.size.toLong()), result)
        assertArrayEquals(payload, out.toByteArray())
        assertTrue(percents.isNotEmpty())
        assertEquals(100, percents.last())
    }

    @Test
    fun `multi-megabyte blob streams with progress and matches byte for byte`() {
        // 5 MB of pseudo-random bytes (not compressible — the decode
        // really moves 5 MB through the 64 KB buffer).
        val payload = ByteArray(5 * 1024 * 1024) { (it * 31 % 251).toByte() }
        val out = ByteArrayOutputStream()
        val percents = mutableListOf<Int>()
        val result = writeBlobDataUrl(dataUrl(payload), out) { percents += it }
        assertEquals(BlobSaveResult.Saved(payload.size.toLong()), result)
        assertArrayEquals(payload, out.toByteArray())
        // Progress climbs through the save (not a single jump to 100).
        assertTrue(percents.size > 10)
        assertTrue(percents.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(100, percents.last())
    }

    @Test
    fun `blob over the guard is refused and nothing is written`() {
        val payload = ByteArray(2048) { 7 }
        val out = ByteArrayOutputStream()
        val result = writeBlobDataUrl(dataUrl(payload), out, maxBytes = 1024) {}
        assertTrue(result is BlobSaveResult.TooLarge)
        assertEquals(2048L, (result as BlobSaveResult.TooLarge).estimatedBytes)
        assertEquals(0, out.size())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `empty payload throws`() {
        writeBlobDataUrl("data:application/octet-stream;base64,", ByteArrayOutputStream())
    }
}

package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.BufferPool
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.13 US-13.2 (T101, FR-1302): `PublishStream.copyWithHash`
 * reads through the buffer pool.
 *
 * Written now; executed in the combined Phase 2 gate (compile-check
 * only in this chunk). Pure JVM — no harness needed.
 */
class PublishStreamTest {

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun deterministic(size: Int): ByteArray =
        ByteArray(size) { i -> (i and 0xFF).toByte() }

    @Test
    fun `copy through the pool reuses the buffer and hashes correctly`() {
        val pool = BufferPool(bufferSizeBytes = 8 * 1024, maxPooled = 4)
        val bytes = deterministic(100 * 1024)
        val out1 = ByteArrayOutputStream()
        val hash1 = PublishStream.copyWithHash(
            ByteArrayInputStream(bytes), out1, bytes.size.toLong(), null, pool,
        )
        assertEquals(sha256(bytes), hash1)
        assertArrayEquals(bytes, out1.toByteArray())
        assertEquals("first copy borrows from an empty pool (one miss)", 1, pool.missCount)
        assertEquals(0, pool.checkedOut)

        val out2 = ByteArrayOutputStream()
        val hash2 = PublishStream.copyWithHash(
            ByteArrayInputStream(bytes), out2, bytes.size.toLong(), null, pool,
        )
        assertEquals(sha256(bytes), hash2)
        assertArrayEquals(bytes, out2.toByteArray())
        assertEquals("second copy must reuse, not miss", 1, pool.missCount)
        assertEquals("second copy must reuse the returned buffer", 1, pool.reuseCount)
        assertEquals(0, pool.checkedOut)
    }

    @Test
    fun `copy without a pool still works through the plain fallback`() {
        val bytes = deterministic(40 * 1024)
        val out = ByteArrayOutputStream()
        val hash = PublishStream.copyWithHash(
            ByteArrayInputStream(bytes), out, bytes.size.toLong(), null, null,
        )
        assertEquals(sha256(bytes), hash)
        assertArrayEquals(bytes, out.toByteArray())
    }

    @Test
    fun `a correct SHA-256 expected hash passes and is the returned hash`() {
        // Gate regression (Phase 2 combined gate): copyWithHash used to
        // call digest() twice on the same MessageDigest when the
        // expected hash was SHA-256, so the comparison digested empty
        // input and every correct SHA-256 hash spuriously failed
        // HASH_MISMATCH. MD5/SHA-1 were unaffected (separate instance).
        val pool = BufferPool(bufferSizeBytes = 8 * 1024, maxPooled = 4)
        val bytes = deterministic(100 * 1024)
        val out = ByteArrayOutputStream()
        val hash = PublishStream.copyWithHash(
            ByteArrayInputStream(bytes), out, bytes.size.toLong(), sha256(bytes), pool,
        )
        assertEquals(sha256(bytes), hash)
        assertArrayEquals(bytes, out.toByteArray())
        assertEquals(0, pool.checkedOut)
    }

    @Test
    fun `a correct MD5 expected hash passes and the returned hash stays SHA-256`() {
        val bytes = deterministic(40 * 1024)
        val md5 = MessageDigest.getInstance("MD5").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        val out = ByteArrayOutputStream()
        val hash = PublishStream.copyWithHash(
            ByteArrayInputStream(bytes), out, bytes.size.toLong(), md5, null,
        )
        assertEquals("persisted actualHash is always SHA-256", sha256(bytes), hash)
        assertArrayEquals(bytes, out.toByteArray())
    }

    @Test
    fun `a hash mismatch still releases the pooled buffer`() {
        val pool = BufferPool(bufferSizeBytes = 8 * 1024, maxPooled = 4)
        val bytes = deterministic(16 * 1024)
        val wrongHash = "0".repeat(64)
        assertThrows(PublishException::class.java) {
            PublishStream.copyWithHash(
                ByteArrayInputStream(bytes),
                ByteArrayOutputStream(),
                bytes.size.toLong(),
                wrongHash,
                pool,
            )
        }
        assertEquals("a failed copy must not leak its buffer", 0, pool.checkedOut)
        assertEquals("the released buffer stays pooled for the next copy", 1, pool.idleCount)
        assertTrue("a mismatch is a real hash failure, not a pool failure", pool.missCount == 1L)
    }
}

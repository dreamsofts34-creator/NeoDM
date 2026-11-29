package com.dreamsofts.neodm.harness

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

/**
 * Deterministic source file (FR-006, data-model.md §3): no file on disk.
 * Byte at offset `i` is `(i and 0xFF).toByte()` for generation 1, and
 * `((i + 1) and 0xFF).toByte()` for generation 2 (the mid-download-change
 * flip). Bytes are streamed in 8 KiB chunks — a 10 MiB file is never
 * allocated in full.
 */
object DeterministicBytes {

    const val CHUNK_SIZE = 8192

    fun byteAt(index: Long, generation: Int = 1): Byte =
        if (generation == 1) (index and 0xFF).toByte() else ((index + 1) and 0xFF).toByte()

    /** One 8 KiB (or smaller, at the end) chunk of generation bytes. */
    fun chunk(start: Long, length: Int, generation: Int = 1): ByteArray {
        val out = ByteArray(length)
        for (i in 0 until length) out[i] = byteAt(start + i, generation)
        return out
    }

    /**
     * Phase 2.7 (T039): one chunk of generation-1 bytes with exactly one
     * byte flipped — the byte at absolute offset [flipAt] (when it falls
     * inside `[start, start + length)`) is incremented by 1 (mod 256).
     * Same length as [chunk], so `Content-Length` and the ETag stay those
     * of the true file.
     */
    fun flippedChunk(start: Long, length: Int, flipAt: Long): ByteArray {
        val out = chunk(start, length, generation = 1)
        val at = (flipAt - start).toInt()
        if (at in 0 until length) out[at] = (out[at] + 1).toByte()
        return out
    }

    /** Chunks covering `[start, endInclusive]` in order. */
    fun chunks(start: Long, endInclusive: Long, generation: Int = 1): Sequence<ByteArray> = sequence {
        var offset = start
        while (offset <= endInclusive) {
            val length = minOf(CHUNK_SIZE.toLong(), endInclusive - offset + 1).toInt()
            yield(chunk(offset, length, generation))
            offset += length
        }
    }

    /** Expected SHA-256 of the file, computed without downloading (FR-006). */
    fun sha256(size: Long, generation: Int = 1): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (c in chunks(0, size - 1, generation)) digest.update(c)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * The gzip stream of the deterministic file, for `gzip-range`
     * (research.md Decision 12 item 9). Deterministic: the gzip header
     * mtime is forced to 0 after compression (GZIPOutputStream writes the
     * current time by default), and DEFLATE output is deterministic for
     * fixed input on a fixed JDK. The CRC covers the uncompressed data, so
     * patching the header mtime does not invalidate the stream.
     */
    fun gzipBytes(size: Long, generation: Int = 1): ByteArray {
        val raw = ByteArrayOutputStream()
        GZIPOutputStream(raw).use { gzip ->
            for (c in chunks(0, size - 1, generation)) gzip.write(c)
        }
        val bytes = raw.toByteArray()        // GZIP header bytes 4..7 are MTIME — force to 0 for determinism.
        bytes[4] = 0
        bytes[5] = 0
        bytes[6] = 0
        bytes[7] = 0
        return bytes
    }
}

package com.dreamsofts.neodm.engine

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Positional `.part` writer (T029, FR-035).
 * Writes bytes at the correct offset via [FileChannel]; durability
 * ordering is: bytes → [force] (fsync) → only then the Room
 * `downloadedBytes` commit. The reverse order must not occur — the engine
 * calls [force] before every checkpoint commit.
 *
 * Methods are `open` so tests can record the force-before-commit ordering
 * with a subclass.
 */
open class SegmentWriter(
    private val file: File,
    /**
     * Phase 2.3 test seam (contract §1.3, §9.1, FR-017): when false,
     * [force] is a no-op and the engine still commits — the no-fsync test
     * variant, used only to prove the ordering rule matters. Constructor-
     * only, default on, never read from Settings/DataStore, never exposed
     * in UI, never flipped in production code.
     */
    private val fsyncEnabled: Boolean = true,
) {
    private var channel: FileChannel? = null

    /** Opens (creating) the `.part` file for random-access writes. */
    open fun open() {
        file.parentFile?.mkdirs()
        channel = FileChannel.open(
            file.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.READ,
            StandardOpenOption.WRITE,
        )
    }

    /** Positional write at [offset]; returns bytes written. */
    open fun write(bytes: ByteArray, length: Int, offset: Long): Int =
        write(bytes, 0, length, offset)

    /**
     * Positional write of `bytes[arrayOffset..arrayOffset+length)` at
     * file [offset]; returns bytes written.
     *
     * Phase 2.13 (FR-1302): the segment read loop writes a slice of its
     * pooled buffer straight through this overload — the old
     * `copyOfRange` per chunk was a per-chunk allocation on the hot path.
     * Subclasses override this method (the 3-arg form delegates here),
     * so recording writers keep seeing every write.
     */
    open fun write(bytes: ByteArray, arrayOffset: Int, length: Int, offset: Long): Int {
        val ch = channel ?: throw IllegalStateException("SegmentWriter not open")
        var written = 0
        val buffer = java.nio.ByteBuffer.wrap(bytes, arrayOffset, length)
        while (buffer.hasRemaining()) {
            val n = ch.write(buffer, offset + written)
            if (n <= 0) break
            written += n
        }
        return written
    }

    /** fsync: flushes file content to disk (`force(false)` — metadata flush is unnecessary; size is re-derived from the file on recovery). No-op when [fsyncEnabled] is false (the 2.3 no-fsync test variant). */
    open fun force() {
        if (!fsyncEnabled) return
        channel?.force(false)
    }

    /** Current file length (the trusted on-disk size at recovery). */
    open fun length(): Long = file.length()

    open fun close() {
        try {
            channel?.close()
        } catch (_: Exception) {
            // Close failures are non-fatal; the checkpoint already fsynced.
        }
        channel = null
    }
}

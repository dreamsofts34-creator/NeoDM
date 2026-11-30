package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.DefaultPresenceProvider
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.5 (spec 008 T006, contracts §1.3/§1.5/§1.7): throttled-source
 * unit tests. The delegate is scripted so a short read is distinguishable
 * from a full one — the post-acquire rule (charge delivered bytes, never
 * requested bytes) is only observable that way.
 *
 * Written now; executed in the combined Phase 2 gate (compile-check
 * only in this chunk).
 */
class ThrottledSourceTest {

    private val kiB = 1024L

    /** A source that returns one queued chunk per read (short reads included). */
    private class ScriptedSource(chunks: List<ByteArray>) : Source {
        private val queue = ArrayDeque(chunks.map { it.copyOf() })
        override fun read(sink: Buffer, byteCount: Long): Long {
            val chunk = queue.pollFirst() ?: return -1
            val n = minOf(chunk.size.toLong(), byteCount).toInt()
            sink.write(chunk, 0, n)
            if (n < chunk.size) queue.addFirst(chunk.copyOfRange(n, chunk.size))
            return n.toLong()
        }
        override fun timeout(): Timeout = Timeout.NONE
        override fun close() {}
    }

    private fun limiterWithRate(downloadId: Long, rateBytesPerSec: Long): SpeedLimiter =
        SpeedLimiter(DefaultPresenceProvider()).also { it.setDownloadRate(downloadId, rateBytesPerSec) }

    @Test
    fun `post-acquire charges delivered bytes not requested bytes`() {
        // 64 KiB/s bucket, starts full (64 KiB). First read asks for
        // 64 KiB but the delegate delivers 100 bytes: a correct source
        // charges 100, so the next 64 KiB read waits only ~1.5 ms for the
        // 100 missing tokens. A source that charged the requested 64 KiB
        // would leave the bucket empty and the next read would wait ~1 s.
        val downloadId = 1L
        val limiter = limiterWithRate(downloadId, 64 * kiB)
        val source = ThrottledSource(
            ScriptedSource(listOf(ByteArray(100), ByteArray((64 * kiB).toInt()))),
            limiter,
            downloadId,
            { true },
        ).buffer()
        val first = ByteArray((64 * kiB).toInt())
        assertEquals(100, source.read(first))
        val second = ByteArray((64 * kiB).toInt())
        val start = System.nanoTime()
        // readFully, not read: BufferedSource.read returns at most
        // one 8 KiB okio segment, so a single read would deliver
        // 8192, not 65536. readFully loops until the array is full
        // (or throws EOFException), which is what this test means.
        source.readFully(second)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("second read must not wait ~1 s for over-charged tokens, took ${elapsedMs}ms", elapsedMs < 500)
    }

    @Test
    fun `wait ends with CancellationException when isActive goes false`() {
        // 64 KiB/s bucket. First read drains it (64 KiB at once); the
        // second read waits ~1 s for a refill — flipping isActive mid-wait
        // must end it within one slice (~100 ms + scheduling).
        val downloadId = 2L
        val limiter = limiterWithRate(downloadId, 64 * kiB)
        val active = AtomicBoolean(true)
        val source = ThrottledSource(
            ScriptedSource(listOf(ByteArray((64 * kiB).toInt()), ByteArray((64 * kiB).toInt()))),
            limiter,
            downloadId,
            { active.get() },
        ).buffer()
        val buf = ByteArray((64 * kiB).toInt())
        // readFully on both reads: a single read delivers at most
        // one 8 KiB segment, so the drain would only acquire 8,192
        // tokens (~125 ms refill) and the background read would
        // complete before the 200 ms cancel, failing differently.
        source.readFully(buf)
        val caught = AtomicReference<Throwable?>(null)
        val done = CountDownLatch(1)
        val thread = Thread {
            try {
                source.readFully(buf)
            } catch (e: Throwable) {
                caught.set(e)
            } finally {
                done.countDown()
            }
        }
        thread.start()
        Thread.sleep(200) // let the read park in its throttle wait
        active.set(false)
        assertTrue("cancelled wait must end promptly", done.await(2, TimeUnit.SECONDS))
        assertTrue(
            "wait must throw CancellationException, threw ${caught.get()}",
            caught.get() is CancellationException,
        )
    }

    @Test
    fun `onWaitSlice fires every wait slice`() {
        // 8 KiB/s bucket, capacity 32 KiB. Drain it, then an 8 KiB read
        // waits ~1 s — at ≤100 ms slices that is ~10 onWaitSlice calls.
        val downloadId = 3L
        val limiter = limiterWithRate(downloadId, 8 * kiB)
        val slices = AtomicInteger(0)
        val source = ThrottledSource(
            ScriptedSource(listOf(ByteArray((32 * kiB).toInt()), ByteArray((8 * kiB).toInt()))),
            limiter,
            downloadId,
            { true },
            onWaitSlice = { slices.incrementAndGet() },
        ).buffer()
        val buf = ByteArray((32 * kiB).toInt())
        // Drain with readFully: a single read delivers at most one
        // 8 KiB segment, so it would not drain the 32 KiB bucket.
        // The second read stays a single read — it is the 8 KiB
        // read whose ~1 s wait fires the slices.
        source.readFully(buf)
        val small = ByteArray((8 * kiB).toInt())
        assertEquals((8 * kiB).toInt(), source.read(small))
        assertTrue("a ~1 s wait must fire several slices, fired ${slices.get()}", slices.get() >= 2)
    }
}

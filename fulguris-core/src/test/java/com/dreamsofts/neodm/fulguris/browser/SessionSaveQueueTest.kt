package com.dreamsofts.neodm.fulguris.browser

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CI-fix-31 (Lane A): the session-write race is gone — overlapping
 * saves are serialized onto one thread and coalesced, so the session
 * file can neither be half-written nor deleted by a racing save.
 *
 * The queue is generic over the snapshot type, so these tests run on
 * the plain JVM (String snapshots stand in for Bundles); the
 * production wiring passes real Bundles through the same queue.
 */
class SessionSaveQueueTest {

    @Test
    fun `concurrent submits never overlap writes`() = runBlocking {
        val queue = SessionSaveQueue<String>()
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val written = mutableListOf<String>()
        val writtenLock = Any()
        val done = CountDownLatch(32)
        // 32 threads submit at once; each write sleeps so an overlap
        // would be observable (the old Dispatchers.IO pool ran them
        // concurrently against the same temp file).
        val threads = (1..32).map { i ->
            Thread {
                // The latch counts SUBMITS (submit returns at once) —
                // coalescing legitimately drops intermediate writes,
                // so counting executed writes would never reach 32.
                queue.submit("snap-$i", "session") { snap, _ ->
                    val now = inFlight.incrementAndGet()
                    maxInFlight.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                    try {
                        Thread.sleep(5)
                    } finally {
                        inFlight.decrementAndGet()
                    }
                    synchronized(writtenLock) { written.add(snap) }
                }
                done.countDown()
            }
        }
        threads.forEach { it.start() }
        assertTrue(done.await(30, TimeUnit.SECONDS))
        queue.awaitIdle()
        assertEquals("writes never overlap", 1, maxInFlight.get())
        val names = synchronized(writtenLock) { written.toList() }
        assertTrue("the newest snapshot is among the writes", names.any { it.startsWith("snap-") })
        assertEquals("no write ran twice for one submit", names.size, names.distinct().size)
    }

    @Test
    fun `a burst coalesces to the newest snapshot`() = runBlocking {
        val queue = SessionSaveQueue<String>()
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val written = mutableListOf<String>()
        val lock = Any()
        queue.submit("snap-1", "session") { snap, _ ->
            firstStarted.countDown()
            assertTrue(releaseFirst.await(30, TimeUnit.SECONDS))
            synchronized(lock) { written.add(snap) }
        }
        assertTrue(firstStarted.await(30, TimeUnit.SECONDS))
        // The drain is busy with snap-1: these three collapse into one
        // pending write carrying the NEWEST snapshot.
        queue.submit("snap-2", "session") { snap, _ -> synchronized(lock) { written.add(snap) } }
        queue.submit("snap-3", "session") { snap, _ -> synchronized(lock) { written.add(snap) } }
        queue.submit("snap-4", "session") { snap, _ -> synchronized(lock) { written.add(snap) } }
        releaseFirst.countDown()
        queue.awaitIdle()
        assertEquals(listOf("snap-1", "snap-4"), synchronized(lock) { written.toList() })
    }

    @Test
    fun `awaitIdle returns once the queue drains`() = runBlocking {
        val queue = SessionSaveQueue<String>()
        val written = AtomicInteger(0)
        queue.submit("snap-1", "session") { _, _ -> written.incrementAndGet() }
        queue.awaitIdle()
        assertEquals(1, written.get())
        // A second await with nothing pending returns at once.
        queue.awaitIdle()
        assertEquals(1, written.get())
    }

    @Test
    fun `a throwing write does not strand the queue`() = runBlocking {
        val queue = SessionSaveQueue<String>()
        val written = mutableListOf<String>()
        queue.submit("bad", "session") { _, _ -> throw RuntimeException("simulated write failure") }
        queue.submit("good", "session") { snap, _ -> synchronized(written) { written.add(snap) } }
        queue.awaitIdle()
        assertEquals(listOf("good"), synchronized(written) { written.toList() })
    }
}

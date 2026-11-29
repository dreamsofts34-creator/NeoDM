package com.dreamsofts.neodm.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2.13 US-13.3 (T103, FR-1305, SC-13.3): fake-signal reactions.
 *
 * Memory pressure shrinks the pools within one trim cycle; thermal ≥
 * moderate reduces connections and stops new starts until the device
 * cools; battery saver drops concurrency; no reaction loses downloaded
 * bytes (a trim never drops a checked-out buffer, and a trimmed pool
 * keeps serving from plain allocations).
 *
 * Written now; executed in the combined Phase 2 gate (compile-check only
 * in this chunk). The engine-level "no bytes lost" leg runs in the
 * combined gate's harness suites (HotPathTest / ChaosTest); this file
 * pins the reaction policy itself.
 */
class PressureReactionTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun setUp() {
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun poolOf(size: Int = 3): BufferPool {
        val pool = BufferPool(bufferSizeBytes = 1024, maxPooled = 8)
        repeat(size) { pool.release(ByteArray(1024)) }
        return pool
    }

    @Test
    fun `memory pressure shrinks the pool within one trim cycle`() {
        val pool = poolOf(size = 3)
        assertEquals(3, pool.idleCount)
        val reactor = PressureReactor(pool, FakeDeviceSignals())
        reactor.onTrimMemory(TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(0, pool.idleCount)
        assertEquals(1, pool.trimCount)
    }

    @Test
    fun `a trim never drops a checked-out buffer or its bytes`() {
        val pool = BufferPool(bufferSizeBytes = 16, maxPooled = 4)
        val held = pool.acquire()
        for (i in held.indices) held[i] = (i + 1).toByte()
        val reactor = PressureReactor(pool, FakeDeviceSignals())
        reactor.onTrimMemory(TRIM_MEMORY_COMPLETE)
        // The held buffer is untouched by the trim: its bytes survive.
        for (i in held.indices) assertEquals((i + 1).toByte(), held[i])
        // And it releases back into a working pool afterwards.
        pool.release(held)
        assertEquals(1, pool.idleCount)
        val again = pool.acquire()
        assertTrue(again === held)
        pool.release(again)
    }

    @Test
    fun `a trimmed pool keeps serving from plain allocations`() {
        val pool = poolOf(size = 2)
        val reactor = PressureReactor(pool, FakeDeviceSignals())
        reactor.onTrimMemory(TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(0, pool.idleCount)
        // A miss never fails a download: the read gets a plain buffer.
        val buf = pool.acquire()
        assertEquals(1024, buf.size)
        assertEquals(1, pool.missCount)
        pool.release(buf)
    }

    @Test
    fun `thermal moderate halves connections and stops new starts`() {
        val reactor = PressureReactor(poolOf(), FakeDeviceSignals())
        assertTrue(reactor.newStartsAllowed)
        assertEquals(8, reactor.connectionCap(8))
        reactor.onThermal(ThermalStatus.MODERATE)
        assertEquals(4, reactor.connectionCap(8))
        assertFalse(reactor.newStartsAllowed)
    }

    @Test
    fun `thermal severe cuts deeper, cooling restores the cap and starts`() {
        val reactor = PressureReactor(poolOf(), FakeDeviceSignals())
        reactor.onThermal(ThermalStatus.SEVERE)
        assertEquals(2, reactor.connectionCap(8))
        assertFalse(reactor.newStartsAllowed)
        reactor.onThermal(ThermalStatus.LIGHT)
        assertEquals(8, reactor.connectionCap(8))
        assertTrue(reactor.newStartsAllowed)
    }

    @Test
    fun `battery saver drops concurrency and restoring it lifts the cap`() {
        val reactor = PressureReactor(poolOf(), FakeDeviceSignals())
        assertEquals(8, reactor.connectionCap(8))
        reactor.onBatterySaver(true)
        assertEquals(4, reactor.connectionCap(8))
        reactor.onBatterySaver(false)
        assertEquals(8, reactor.connectionCap(8))
    }

    @Test
    fun `thermal and battery saver compose, never below one connection`() {
        val reactor = PressureReactor(poolOf(), FakeDeviceSignals())
        reactor.onThermal(ThermalStatus.MODERATE)
        reactor.onBatterySaver(true)
        assertEquals(2, reactor.connectionCap(8))
        assertEquals(1, reactor.connectionCap(1))
    }

    @Test
    fun `signal flows drive the reactor without an explicit call`() = runBlocking {
        val signals = FakeDeviceSignals()
        val reactor = PressureReactor(poolOf(), signals)
        reactor.collectIn(scope)
        signals.setThermal(ThermalStatus.MODERATE)
        withTimeout(2_000) {
            while (reactor.newStartsAllowed) delay(10)
        }
        assertEquals(4, reactor.connectionCap(8))
        signals.setThermal(ThermalStatus.NONE)
        withTimeout(2_000) {
            while (!reactor.newStartsAllowed) delay(10)
        }
        assertEquals(8, reactor.connectionCap(8))
    }

    @Test
    fun `memory pressure flow trims the pool`() = runBlocking {
        val signals = FakeDeviceSignals()
        val pool = poolOf(size = 2)
        val reactor = PressureReactor(pool, signals)
        reactor.collectIn(scope)
        signals.setMemoryPressure(TRIM_MEMORY_RUNNING_LOW)
        withTimeout(2_000) {
            while (pool.idleCount != 0) delay(10)
        }
        assertEquals(1, pool.trimCount)
    }

    companion object {
        /** android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL. */
        const val TRIM_MEMORY_RUNNING_CRITICAL: Int = 15

        /** android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW. */
        const val TRIM_MEMORY_RUNNING_LOW: Int = 10

        /** android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE. */
        const val TRIM_MEMORY_COMPLETE: Int = 80
    }
}

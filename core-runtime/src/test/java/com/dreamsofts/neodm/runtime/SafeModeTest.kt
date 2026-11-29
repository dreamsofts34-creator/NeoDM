package com.dreamsofts.neodm.runtime

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Safe Mode tests (Phase 2.12, T088, contracts §8.6, FR-1207, SC-12.3).
 *
 * The crash loop is driven with a fake clock and a temp dir: each
 * "process start" is one [SafeMode.onProcessStart] call; a crash is a
 * start whose marker is never cleared with [SafeMode.markCleanStartup].
 * Written now; executed in the combined Phase 2 gate.
 */
class SafeModeTest {

    private lateinit var dir: File
    private var nowMs: Long = 1_000_000L

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("neodm-safemode-test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun safeMode() = SafeMode(dir) { nowMs }

    private fun advance(ms: Long) {
        nowMs += ms
    }

    /** One crashed start: the marker survives into the next start. */
    private fun crashStart() = safeMode().onProcessStart()

    @Test
    fun `clean start writes marker, records no crash, stays out of safe mode`() {
        val outcome = safeMode().onProcessStart()
        assertFalse(outcome.crashedLastStart)
        assertEquals(0, outcome.crashesInWindow)
        assertFalse(outcome.safeMode)
        assertFalse(safeMode().isSafeMode())
        assertTrue(File(dir, SafeMode.MARKER_FILE_NAME).exists())
    }

    @Test
    fun `clean startup clears the marker so the next start is not a crash`() {
        val mode = safeMode()
        mode.onProcessStart()
        mode.markCleanStartup()
        assertFalse(File(dir, SafeMode.MARKER_FILE_NAME).exists())
        val next = safeMode().onProcessStart()
        assertFalse(next.crashedLastStart)
        assertEquals(0, next.crashesInWindow)
    }

    @Test
    fun `one crash is recorded but does not enter safe mode`() {
        crashStart() // start 1: marker written, process "dies"
        advance(60_000)
        val outcome = crashStart() // start 2: marker survives -> crash 1
        assertTrue(outcome.crashedLastStart)
        assertEquals(1, outcome.crashesInWindow)
        assertFalse(outcome.safeMode)
        assertFalse(safeMode().isSafeMode())
    }

    @Test
    fun `three crashes in ten minutes enter safe mode on the next start`() {
        crashStart() // start 1
        advance(60_000)
        crashStart() // start 2: crash 1
        advance(60_000)
        val second = crashStart() // start 3: crash 2
        assertFalse(second.safeMode)
        advance(60_000)
        val third = crashStart() // start 4: crash 3 -> threshold
        assertTrue(third.crashedLastStart)
        assertEquals(3, third.crashesInWindow)
        assertTrue(third.safeMode)
        assertTrue(safeMode().isSafeMode())
        assertEquals(nowMs, safeMode().safeModeEnteredAtMs())
    }

    @Test
    fun `two crashes then a clean start do not enter safe mode`() {
        crashStart()
        advance(60_000)
        crashStart()
        advance(60_000)
        val mode = safeMode()
        val outcome = mode.onProcessStart() // crash 2 recorded, still below threshold
        assertEquals(2, outcome.crashesInWindow)
        assertFalse(outcome.safeMode)
        mode.markCleanStartup()
        advance(60_000)
        val next = safeMode().onProcessStart()
        assertFalse(next.crashedLastStart)
        assertEquals(2, next.crashesInWindow)
        assertFalse(next.safeMode)
    }

    @Test
    fun `crashes older than the window do not count`() {
        crashStart()
        advance(60_000)
        crashStart() // crash 1
        advance(11 * 60 * 1000L) // past the 10-minute window
        val outcome = crashStart() // crash 2, but crash 1 is out of the window
        assertEquals(1, outcome.crashesInWindow)
        assertFalse(outcome.safeMode)
    }

    @Test
    fun `ten clean minutes exit safe mode`() {
        crashStart()
        advance(60_000)
        crashStart()
        advance(60_000)
        crashStart()
        advance(60_000)
        val entered = crashStart()
        assertTrue(entered.safeMode)
        // 9 clean minutes: still in Safe Mode.
        advance(9 * 60 * 1000L)
        assertFalse(safeMode().maybeExitAfterCleanRun())
        assertTrue(safeMode().isSafeMode())
        // 10 clean minutes since entry: exits.
        advance(60_000 + 1)
        assertTrue(safeMode().maybeExitAfterCleanRun())
        assertFalse(safeMode().isSafeMode())
    }

    @Test
    fun `a crash after entry restarts the clean clock`() {
        crashStart()
        advance(60_000)
        crashStart()
        advance(60_000)
        crashStart()
        advance(60_000)
        assertTrue(crashStart().safeMode)
        // 9 clean minutes, then a crash (the marker survives into the
        // next start, which records it after entry).
        advance(9 * 60 * 1000L)
        crashStart() // records the post-entry crash
        advance(10 * 60 * 1000L + 1)
        assertFalse(safeMode().maybeExitAfterCleanRun())
        assertTrue(safeMode().isSafeMode())
    }

    @Test
    fun `user action exits safe mode immediately`() {
        crashStart()
        advance(60_000)
        crashStart()
        advance(60_000)
        crashStart()
        advance(60_000)
        assertTrue(crashStart().safeMode)
        assertTrue(safeMode().exitByUser())
        assertFalse(safeMode().isSafeMode())
        // A second exit is a no-op (nothing to clear).
        assertFalse(safeMode().exitByUser())
    }

    @Test
    fun `a start already in safe mode stays in safe mode`() {
        crashStart()
        advance(60_000)
        crashStart()
        advance(60_000)
        crashStart()
        advance(60_000)
        assertTrue(crashStart().safeMode)
        // A clean start (marker cleared) does not by itself exit Safe
        // Mode — exit needs 10 clean minutes or a user action.
        val mode = safeMode()
        mode.onProcessStart()
        mode.markCleanStartup()
        advance(60_000)
        assertTrue(safeMode().onProcessStart().safeMode)
        assertTrue(safeMode().isSafeMode())
    }
}

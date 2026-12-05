package com.dreamsofts.neodm.logging

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phone verdict #3, Bug A diagnostics (Lane C): the trim-level
 * name mapping (every ComponentCallbacks2 constant + unknown ints)
 * and the callback's NeoLog lines. Plain JUnit, following the
 * CrashHandlerTest pattern: the mapper is pure, the callback only
 * touches NeoLog (logcat mirror guarded), and the constants are
 * compile-time ints — no Application instance needed.
 */
class MemoryCallbacksTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("memory-callbacks-test").toFile()
        NeoLog.initForTest(tempDir)
    }

    @After
    fun tearDown() {
        NeoLog.initForTest(null)
        tempDir.deleteRecursively()
    }

    @Test
    fun `trimLevelName maps every ComponentCallbacks2 constant`() {
        assertEquals(
            "TRIM_MEMORY_RUNNING_MODERATE",
            TrimMemoryLevels.name(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE),
        )
        assertEquals(
            "TRIM_MEMORY_RUNNING_LOW",
            TrimMemoryLevels.name(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW),
        )
        assertEquals(
            "TRIM_MEMORY_RUNNING_CRITICAL",
            TrimMemoryLevels.name(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL),
        )
        assertEquals(
            "TRIM_MEMORY_UI_HIDDEN",
            TrimMemoryLevels.name(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN),
        )
        assertEquals(
            "TRIM_MEMORY_BACKGROUND",
            TrimMemoryLevels.name(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND),
        )
        assertEquals(
            "TRIM_MEMORY_MODERATE",
            TrimMemoryLevels.name(ComponentCallbacks2.TRIM_MEMORY_MODERATE),
        )
        assertEquals(
            "TRIM_MEMORY_COMPLETE",
            TrimMemoryLevels.name(ComponentCallbacks2.TRIM_MEMORY_COMPLETE),
        )
    }

    @Test
    fun `trimLevelName maps unknown ints to UNKNOWN(level)`() {
        assertEquals("UNKNOWN(12345)", TrimMemoryLevels.name(12345))
        assertEquals("UNKNOWN(-1)", TrimMemoryLevels.name(-1))
    }

    @Test
    fun `onTrimMemory writes one WARN memory line with level and name`() {
        MemoryCallbacks().onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

        val entries = NeoLog.entries()
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals(LogLevel.WARN, entry.level)
        assertEquals(LogTags.MEMORY, entry.tag)
        assertEquals(
            "onTrimMemory level=${ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW} " +
                "(TRIM_MEMORY_RUNNING_LOW)",
            entry.message,
        )
    }

    @Test
    fun `onTrimMemory with an unknown level logs UNKNOWN(level)`() {
        MemoryCallbacks().onTrimMemory(12345)
        assertEquals(
            "onTrimMemory level=12345 (UNKNOWN(12345))",
            NeoLog.entries().single().message,
        )
    }

    @Test
    fun `onLowMemory writes one WARN memory line`() {
        MemoryCallbacks().onLowMemory()

        val entries = NeoLog.entries()
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals(LogLevel.WARN, entry.level)
        assertEquals(LogTags.MEMORY, entry.tag)
        assertEquals("onLowMemory", entry.message)
    }

    @Test
    fun `onConfigurationChanged is a no-op that writes nothing`() {
        MemoryCallbacks().onConfigurationChanged(Configuration())
        assertTrue(NeoLog.entries().isEmpty())
    }

    @Test
    fun `trim and low-memory lines reach the log file`() {
        val callbacks = MemoryCallbacks()
        callbacks.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        callbacks.onLowMemory()

        val text = File(tempDir, "neodm-log.txt").readText()
        assertTrue(
            text.contains(
                "onTrimMemory level=${ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL} " +
                    "(TRIM_MEMORY_RUNNING_CRITICAL)",
            ),
        )
        assertTrue(text.contains("onLowMemory"))
    }
}

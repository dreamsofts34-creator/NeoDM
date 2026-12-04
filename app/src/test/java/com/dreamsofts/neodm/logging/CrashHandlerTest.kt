package com.dreamsofts.neodm.logging

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phone verdict #3 §D: the uncaught-exception handler tests —
 * synchronous write, chaining to the previous handler, and never
 * throwing. Plain JUnit: the handler never touches Android APIs
 * on this path (NeoLog's logcat mirror is guarded).
 */
class CrashHandlerTest {

    private lateinit var tempDir: File
    private var originalHandler: Thread.UncaughtExceptionHandler? = null

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("crash-handler-test").toFile()
        NeoLog.initForTest(tempDir)
        originalHandler = Thread.getDefaultUncaughtExceptionHandler()
    }

    @After
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(originalHandler)
        NeoLog.initForTest(null)
        tempDir.deleteRecursively()
    }

    @Test
    fun `formatCrash names the thread exception class message and a stack frame`() {
        val throwable = try {
            throw IllegalStateException("boom-message")
        } catch (e: IllegalStateException) {
            e
        }
        val text = CrashHandler.formatCrash(Thread.currentThread(), throwable)
        assertTrue(text.startsWith("CRASH thread=${Thread.currentThread().name} java.lang.IllegalStateException: boom-message"))
        assertTrue(text.contains("CrashHandlerTest"))
    }

    @Test
    fun `installed handler writes the crash synchronously to the buffer and the file`() {
        CrashHandler.install()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        assertNotNull(handler)
        handler!!.uncaughtException(Thread.currentThread(), RuntimeException("sync-crash"))

        val entries = NeoLog.entries()
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals(LogLevel.ERROR, entry.level)
        assertEquals(LogTags.CRASH, entry.tag)
        assertTrue(entry.message.contains("java.lang.RuntimeException: sync-crash"))
        assertTrue(entry.message.contains("CrashHandlerTest"))
        // Synchronous: the file already has it, no flush needed.
        assertTrue(File(tempDir, "neodm-log.txt").readText().contains("sync-crash"))
    }

    @Test
    fun `installed handler chains to the previous handler`() {
        var chainedThread: Thread? = null
        var chainedThrowable: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            chainedThread = thread
            chainedThrowable = throwable
        }
        CrashHandler.install()
        val thrown = RuntimeException("chain-crash")
        val thread = Thread.currentThread()
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(thread, thrown)

        assertEquals(thread, chainedThread)
        assertEquals(thrown, chainedThrowable)
        assertTrue(NeoLog.entries().any { it.message.contains("chain-crash") })
    }

    @Test
    fun `installed handler never throws when the writer throws`() {
        var chained = false
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> chained = true }
        CrashHandler.install(writer = { throw IllegalStateException("writer is broken") })
        // Must not throw — and the chain must still run.
        Thread.getDefaultUncaughtExceptionHandler()!!
            .uncaughtException(Thread.currentThread(), RuntimeException("writer-crash"))
        assertTrue(chained)
        assertTrue(NeoLog.entries().none { it.message.contains("writer-crash") })
    }

    @Test
    fun `formatCrash with an empty stack trace still names the exception`() {
        val throwable = RuntimeException("no-frames").apply { stackTrace = emptyArray() }
        val text = CrashHandler.formatCrash(Thread.currentThread(), throwable)
        assertTrue(text.contains("java.lang.RuntimeException: no-frames"))
        assertFalse(text.contains("    at "))
    }
}

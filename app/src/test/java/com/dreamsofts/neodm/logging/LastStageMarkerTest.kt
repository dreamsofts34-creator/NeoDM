package com.dreamsofts.neodm.logging

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phone verdict #3, Bug A (Lane B): the persistent last-stage
 * marker, the log-file replay at init, and the marker line in the
 * export. Plain JUnit, temp dirs only — never the real filesDir.
 * The logger never touches Android APIs on this path (logcat is
 * guarded, `deviceInfo` is never called — [DeviceInfo] is built
 * directly).
 */
class LastStageMarkerTest {

    private lateinit var tempDir: File

    private fun info() = DeviceInfo("1.0.0-beta.1", 1000003, "11", 30, "Xiaomi M2003J15SC", "arm64-v8a")

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("last-stage-test").toFile()
        NeoLog.initForTest(tempDir)
    }

    @After
    fun tearDown() {
        NeoLog.initForTest(null)
        tempDir.deleteRecursively()
    }

    @Test
    fun `record then readLast round-trips the exact line`() {
        LastStageMarker.record("page-started", 3L, "www.google.com")
        val line = LastStageMarker.readLast()
        assertTrue(
            "marker line wrong: $line",
            line?.matches(
                Regex(
                    "\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} " +
                        "stage=page-started tab=3 url=www.google.com",
                ),
            ) == true,
        )
    }

    @Test
    fun `record overwrites so only the latest stage survives`() {
        LastStageMarker.record("page-started", 1L, "example.com")
        LastStageMarker.record("page-finished", 1L, "example.com")
        val markerFile = File(tempDir, "neodm-last-stage.txt")
        val lines = markerFile.readLines()
        assertEquals(1, lines.size)
        assertTrue(lines[0].contains("stage=page-finished tab=1 url=example.com"))
    }

    @Test
    fun `readLast returns null when nothing was recorded`() {
        assertNull(LastStageMarker.readLast())
    }

    @Test
    fun `record and readLast never throw before init`() {
        NeoLog.initForTest(null)
        LastStageMarker.record("page-started", 1L, "example.com")
        assertNull(LastStageMarker.readLast())
    }

    @Test
    fun `init replays a pre-written log file into the buffer`() {
        File(tempDir, "neodm-log.txt").writeText(
            "07:52:11.204 I/download: first line\n" +
                "07:52:12.000 E/crash: CRASH thread=main boom\n",
        )
        NeoLog.initForTest(tempDir)
        val entries = NeoLog.entries()
        assertEquals(2, entries.size)
        assertEquals("first line", entries[0].message)
        assertEquals(LogLevel.INFO, entries[0].level)
        assertEquals("download", entries[0].tag)
        assertEquals(LogLevel.ERROR, entries[1].level)
        assertEquals("crash", entries[1].tag)
        assertTrue(entries[1].message.contains("CRASH thread=main boom"))
    }

    @Test
    fun `init replay is capped at maxEntries keeping the newest lines oldest first`() {
        val text = buildString {
            repeat(12) { i -> append("07:52:${"%02d".format(i)}.000 I/download: line $i\n") }
        }
        File(tempDir, "neodm-log.txt").writeText(text)
        NeoLog.initForTest(tempDir, maxEntries = 5)
        val entries = NeoLog.entries()
        assertEquals(5, entries.size)
        assertEquals("line 7", entries.first().message)
        assertEquals("line 11", entries.last().message)
    }

    @Test
    fun `init replays the backup file before the current file`() {
        File(tempDir, "neodm-log.1.txt").writeText("07:52:11.000 I/download: older line\n")
        File(tempDir, "neodm-log.txt").writeText("07:52:12.000 I/download: newer line\n")
        NeoLog.initForTest(tempDir)
        val entries = NeoLog.entries()
        assertEquals(2, entries.size)
        assertEquals("older line", entries[0].message)
        assertEquals("newer line", entries[1].message)
    }

    @Test
    fun `init replay re-joins a multi-line crash stack trace into one entry`() {
        File(tempDir, "neodm-log.txt").writeText(
            "07:52:11.204 E/crash: CRASH thread=main java.lang.RuntimeException: boom\n" +
                "\tat com.example.Foo.bar(Foo.kt:10)\n" +
                "\tat com.example.Main.main(Main.kt:5)\n" +
                "07:52:12.000 I/download: after crash\n",
        )
        NeoLog.initForTest(tempDir)
        val entries = NeoLog.entries()
        assertEquals(2, entries.size)
        assertTrue(entries[0].message.contains("CRASH thread=main"))
        assertTrue(entries[0].message.contains("at com.example.Foo.bar(Foo.kt:10)"))
        assertTrue(entries[0].message.contains("at com.example.Main.main(Main.kt:5)"))
        assertEquals("after crash", entries[1].message)
    }

    @Test
    fun `init replay tolerates a corrupt file and keeps only parseable lines`() {
        File(tempDir, "neodm-log.txt").writeText(
            "not a log line\n" +
                "garbage without a header\n" +
                "07:52:11.204 I/download: good line\n",
        )
        NeoLog.initForTest(tempDir)
        val entries = NeoLog.entries()
        assertEquals(1, entries.size)
        assertEquals("good line", entries.single().message)
    }

    @Test
    fun `init replay of a missing file leaves the buffer empty`() {
        NeoLog.initForTest(tempDir)
        assertTrue(NeoLog.entries().isEmpty())
    }

    @Test
    fun `exportText contains the marker line and the replayed crash lines`() {
        File(tempDir, "neodm-log.txt").writeText(
            "07:52:11.204 E/crash: CRASH thread=main boom\n",
        )
        NeoLog.initForTest(tempDir)
        LastStageMarker.record("page-started", 3L, "www.google.com")
        val text = NeoLog.exportText(info())
        assertTrue(text.contains("Last stage: "))
        assertTrue(text.contains("stage=page-started tab=3 url=www.google.com"))
        assertTrue(text.contains("E/crash: CRASH thread=main boom"))
        // The marker line sits after the header, before the entries.
        val markerAt = text.indexOf("Last stage:")
        val crashAt = text.indexOf("CRASH thread=main boom")
        val headerEnd = text.indexOf("---")
        assertTrue(headerEnd in 0 until markerAt)
        assertTrue(markerAt in 0 until crashAt)
    }

    @Test
    fun `exportText says none recorded when no marker exists`() {
        val text = NeoLog.exportText(info())
        assertTrue(text.contains("Last stage: none recorded"))
    }

    @Test
    fun `clear leaves the last-stage marker alone`() {
        LastStageMarker.record("page-started", 1L, "example.com")
        NeoLog.i(LogTags.UI, "something")
        NeoLog.clear()
        assertTrue(NeoLog.entries().isEmpty())
        val line = LastStageMarker.readLast()
        assertTrue(line?.contains("stage=page-started tab=1 url=example.com") == true)
    }

    @Test
    fun `MEMORY tag exists and is in ALL for the Debug screen chips`() {
        assertEquals("memory", LogTags.MEMORY)
        assertTrue(LogTags.ALL.contains(LogTags.MEMORY))
    }
}

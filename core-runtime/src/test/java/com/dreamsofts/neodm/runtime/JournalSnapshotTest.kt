package com.dreamsofts.neodm.runtime

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Journal snapshot tests (Phase 2.12, T087, data-model §1.4,
 * FR-1204, SC-12.2).
 *
 * The snapshot is an atomic JSON file in app-private storage: written
 * on state change (throttled to 5 minutes), read only by the Doctor's
 * rebuild. Written now; executed in the combined Phase 2 gate.
 */
class JournalSnapshotTest {

    private lateinit var dir: File
    private var nowMs: Long = 1_000_000L

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("neodm-snapshot-test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun snapshot() = JournalSnapshot(dir) { nowMs }

    private fun advance(ms: Long) {
        nowMs += ms
    }

    private fun sampleDownloads() = listOf(
        SnapshotDownload(
            id = 42L,
            url = "https://example.test/files/big.bin",
            finalUrl = "https://cdn.example.test/files/big.bin",
            fileName = "big.bin",
            totalBytes = 64L * 1024 * 1024,
            etag = "\"abc123\"",
            lastModified = "Wed, 01 Jan 2026 00:00:00 GMT",
            status = "PAUSED",
            downloadedBytes = 8L * 1024 * 1024,
            segments = listOf(
                SnapshotSegment(0, 0L, 33_554_431L, 8L * 1024 * 1024, "RUNNING"),
                SnapshotSegment(1, 33_554_432L, 67_108_863L, 0L, "PENDING"),
            ),
        ),
    )

    @Test
    fun `missing snapshot reads as null`() {
        assertNull(snapshot().read())
    }

    @Test
    fun `forced write then read round-trips the snapshot`() {
        val downloads = sampleDownloads()
        assertTrue(snapshot().write(downloads, force = true))
        val read = snapshot().read()
        assertEquals(JournalSnapshot.VERSION, read?.version)
        assertEquals(nowMs, read?.writtenAtMs)
        assertEquals(downloads, read?.downloads)
    }

    @Test
    fun `throttled writes land at most once per five minutes`() {
        val snap = snapshot()
        assertTrue(snap.write(sampleDownloads(), force = true))
        // Inside the window: throttled, no write.
        advance(60_000)
        assertFalse(snap.write(sampleDownloads()))
        assertTrue(snap.dueForWrite().not())
        // Past the window: due again.
        advance(4 * 60 * 1000L + 1)
        assertTrue(snap.dueForWrite())
        assertTrue(snap.write(sampleDownloads()))
    }

    @Test
    fun `first write is due (no previous write)`() {
        assertTrue(snapshot().dueForWrite())
    }

    @Test
    fun `a corrupt snapshot file reads as null, never throws`() {
        File(dir, JournalSnapshot.FILE_NAME).writeText("{ this is not json")
        assertNull(snapshot().read())
    }

    @Test
    fun `an unknown future version field is ignored`() {
        // Forward compatibility: the reader ignores unknown keys, so a
        // snapshot written by a newer app version still reads.
        File(dir, JournalSnapshot.FILE_NAME).writeText(
            """{"version":1,"writtenAtMs":1000000,"downloads":[],"futureField":"x"}""",
        )
        val read = snapshot().read()
        assertEquals(1, read?.version)
        assertEquals(emptyList<SnapshotDownload>(), read?.downloads)
    }

    @Test
    fun `the snapshot carries no secrets`() {
        val downloads = sampleDownloads()
        snapshot().write(downloads, force = true)
        val text = File(dir, JournalSnapshot.FILE_NAME).readText()
        // The URL is data the rebuild needs; a credential, token, or
        // cookie must never appear in the file.
        assertFalse(text.contains("password", ignoreCase = true))
        assertFalse(text.contains("token", ignoreCase = true))
        assertFalse(text.contains("cookie", ignoreCase = true))
        assertFalse(text.contains("Authorization", ignoreCase = true))
    }

    @Test
    fun `the write is atomic - a temp file is renamed, never written in place`() {
        snapshot().write(sampleDownloads(), force = true)
        // Only the final file exists after a write; no temp file leaks.
        val names = dir.listFiles().orEmpty().map { it.name }
        assertEquals(listOf(JournalSnapshot.FILE_NAME), names)
        // The content is complete JSON (a torn write would not parse).
        assertEquals(sampleDownloads(), snapshot().read()?.downloads)
    }

    @Test
    fun `a write failure returns false instead of throwing`() {
        // The files dir is a file, not a directory: every write fails.
        val fileAsDir = File(dir, "not-a-dir")
        fileAsDir.writeText("x")
        val snap = JournalSnapshot(fileAsDir) { nowMs }
        assertFalse(snap.write(sampleDownloads(), force = true))
        assertNull(snap.read())
    }
}

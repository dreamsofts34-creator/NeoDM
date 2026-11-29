package com.dreamsofts.neodm.downloads

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.data.DownloadDao
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.NeoDMDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Bulk-actions tests (Phase 3.8, SC-3.8.2, T060).
 *
 * Robolectric (lane A T002 pin 4.18.1): a real in-memory Room database
 * backs the read-back legs, driven through the real [DownloadDao]
 * (the repository constructor is module-internal to `:core-data`, so
 * this module's test uses the DAO directly — the same Room path).
 * The command surface is a recording fake that applies the row-level
 * effect through that DAO — the engine-side effects (worker pause,
 * file deletion) belong to the real `DownloadCommands` implementation
 * and are proven by the engine's suites; this file proves the
 * batching, the DB read-back, and the keep-files rule.
 */
@RunWith(RobolectricTestRunner::class)
class BulkActionsTest {

    private lateinit var db: NeoDMDatabase
    private lateinit var dao: DownloadDao
    private lateinit var filesDir: File

    /** Recording fake: applies the row-level effect via the real DAO. */
    private inner class FakeCommands : BulkCommandSurface {
        val paused = mutableListOf<Long>()
        val resumed = mutableListOf<Long>()
        val removed = mutableListOf<Pair<Long, Boolean>>()

        override suspend fun pause(id: Long) {
            paused += id
            dao.get(id)?.let {
                dao.update(it.copy(status = DownloadStatus.PAUSED, updatedAt = 1L))
            }
        }

        override suspend fun resume(id: Long) {
            resumed += id
            dao.get(id)?.let {
                dao.update(it.copy(status = DownloadStatus.QUEUED, updatedAt = 1L))
            }
        }

        override suspend fun remove(id: Long, deleteFiles: Boolean) {
            removed += id to deleteFiles
            val row = dao.get(id) ?: return
            if (deleteFiles) {
                row.destination?.let { File(it).delete() }
                File(row.partPath).delete()
            }
            dao.delete(id)
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        filesDir = File(context.cacheDir, "neodm-bulk-test-${System.nanoTime()}").also { it.mkdirs() }
        db = Room.inMemoryDatabaseBuilder(context, NeoDMDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.downloadDao()
    }

    @After
    fun tearDown() {
        db.close()
        filesDir.deleteRecursively()
    }

    private fun row(id: Long, status: DownloadStatus) = DownloadEntity(
        id = id,
        url = "https://example.com/f$id.bin",
        fileName = "f$id.bin",
        partPath = File(filesDir, "f$id.bin.part").absolutePath,
        destination = File(filesDir, "f$id.bin").absolutePath,
        status = status,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun `select 10 then Pause all pauses all 10, DB confirms`() = runBlocking {
        val ids = (1L..10L).toList()
        ids.forEach { dao.insert(row(it, DownloadStatus.RUNNING)) }
        val commands = FakeCommands()
        BulkActions.pauseAll(commands, ids)
        assertEquals(ids, commands.paused)
        for (id in ids) {
            assertEquals(DownloadStatus.PAUSED, dao.get(id)?.status)
        }
    }

    @Test
    fun `Remove all with keep files leaves files`() = runBlocking {
        val ids = (1L..5L).toList()
        ids.forEach {
            File(filesDir, "f$it.bin").writeText("data$it")
            File(filesDir, "f$it.bin.part").writeText("part$it")
            dao.insert(row(it, DownloadStatus.PAUSED))
        }
        val commands = FakeCommands()
        BulkActions.removeAll(commands, ids) // deleteFiles defaults to false
        assertTrue(commands.removed.all { !it.second })
        for (id in ids) {
            assertNull(dao.get(id))
            assertTrue("finished file must stay", File(filesDir, "f$id.bin").exists())
            assertTrue("part file must stay", File(filesDir, "f$id.bin.part").exists())
        }
    }

    @Test
    fun `Remove all with delete files removes files`() = runBlocking {
        val ids = listOf(1L, 2L)
        ids.forEach {
            File(filesDir, "f$it.bin").writeText("data$it")
            dao.insert(row(it, DownloadStatus.PAUSED))
        }
        val commands = FakeCommands()
        BulkActions.removeAll(commands, ids, deleteFiles = true)
        assertTrue(commands.removed.all { it.second })
        for (id in ids) {
            assertTrue("finished file must be gone", !File(filesDir, "f$id.bin").exists())
        }
    }

    @Test
    fun `on-complete open file opens the finished file`() {
        val finished = row(1L, DownloadStatus.COMPLETED)
        // The published MediaStore URI wins over the destination path.
        assertEquals(
            "content://media/external/downloads/42",
            OnCompleteActions.fileToOpen(
                "content://media/external/downloads/42",
                finished.destination,
                finished.status,
            ),
        )
        // Unpublished finished row: the destination path is the fallback.
        assertEquals(
            finished.destination,
            OnCompleteActions.fileToOpen(null, finished.destination, finished.status),
        )
        // Not finished: nothing to open.
        assertNull(
            OnCompleteActions.fileToOpen(
                "content://media/external/downloads/42",
                finished.destination,
                DownloadStatus.RUNNING,
            ),
        )
        assertNull(OnCompleteActions.fileToOpen(null, null, DownloadStatus.COMPLETED))
    }
}

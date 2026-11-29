package com.dreamsofts.neodm.data

import androidx.room.Room
import androidx.room.RoomDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Phase 3.4.2 queue tests (T036, SC-3.4.2): a real Room database +
 * [QueueRepository]. Custom queue create/rename/delete; the promotion
 * list order (via T034's query); deleting a queue moves its items to
 * Main without deleting downloads or files.
 *
 * Location note (owner-delegated): the spec's tasks.md T036 names
 * `feature-downloads/src/test/.../downloads/QueueTest.kt`, but a real
 * Room DB on the JVM needs the `BundledDriverOpenHelperFactory` bridge
 * (`JvmRoomBridge.kt`), which is `internal` to `:core-data`'s test
 * sources — it cannot be used from `:feature-downloads` at all, and
 * duplicating the bridge would be a second, unproven copy of a subtle
 * proven-correct piece. The test therefore lives here, where the bridge
 * lives; its content is exactly as specified.
 */
@RunWith(RobolectricTestRunner::class)
class QueueTest {

    private lateinit var dbFile: File
    private lateinit var db: NeoDMDatabase
    private lateinit var queues: QueueRepository
    private lateinit var downloads: DownloadRepository

    @Before
    fun setUp() {
        dbFile = File.createTempFile("neodm-queue-test", ".db")
        db = Room.databaseBuilder(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            NeoDMDatabase::class.java,
            dbFile.absolutePath,
        )
            .openHelperFactory(BundledDriverOpenHelperFactory())
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .allowMainThreadQueries()
            .addCallback(DataModule.synchronousFullCallback)
            .addCallback(DataModule.phase3SeedCallback)
            .build()
        queues = DataModule.provideQueueRepository(db)
        downloads = DataModule.provideRepository(db)
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        dbFile.delete()
        File(dbFile.absolutePath + "-journal").delete()
    }

    private suspend fun mainId(): Long =
        queues.getMain()?.id ?: error("Main queue was not seeded")

    private fun download(
        queueId: Long?,
        priority: Int,
        createdAt: Long,
        fileName: String = "file-$createdAt.bin",
    ) = DownloadEntity(
        url = "https://example.com/$fileName",
        fileName = fileName,
        partPath = "/tmp/$fileName.part",
        totalBytes = 1L * 1024 * 1024,
        status = DownloadStatus.QUEUED,
        queueId = queueId,
        priority = priority,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    @Test
    fun `custom queue create rename delete`() = runBlocking {
        val id = queues.insert(QueueEntity(name = "Night"))
        assertNotNull("created queue is readable", queues.get(id))
        assertEquals("Night", queues.getByName("Night")?.name)

        queues.update(queues.get(id)!!.copy(name = "Evening"))
        assertNull("the old name is gone", queues.getByName("Night"))
        assertEquals("Evening", queues.getByName("Evening")?.name)

        queues.delete(id)
        assertNull("the deleted queue is gone", queues.get(id))
    }

    @Test
    fun `promotion list order is priority then age`() = runBlocking {
        val night = queues.insert(QueueEntity(name = "Night"))
        val ids = listOf(
            downloads.insert(download(night, priority = 0, createdAt = 100)),
            downloads.insert(download(night, priority = 10, createdAt = 300)),
            downloads.insert(download(night, priority = 10, createdAt = 200)),
        )
        // Priority first (10 before 0), oldest first within a priority.
        assertEquals(
            listOf(ids[2], ids[1], ids[0]),
            downloads.getPromotionSnapshot(night).queued.map { it.id },
        )
    }

    @Test
    fun `deleting a queue moves its items to Main without deleting files`() = runBlocking {
        val main = mainId()
        val night = queues.insert(QueueEntity(name = "Night"))
        val partA = File.createTempFile("neodm-night-a", ".part").apply { writeText("a") }
        val partB = File.createTempFile("neodm-night-b", ".part").apply { writeText("b") }
        val idA = downloads.insert(
            download(night, priority = 0, createdAt = 100).copy(partPath = partA.absolutePath),
        )
        val idB = downloads.insert(
            download(night, priority = 0, createdAt = 200).copy(partPath = partB.absolutePath),
        )
        try {
            queues.delete(night)
            assertNull("the queue is gone", queues.get(night))
            val rowA = downloads.get(idA)!!
            val rowB = downloads.get(idB)!!
            assertEquals("item A moves to Main", main, rowA.queueId)
            assertEquals("item B moves to Main", main, rowB.queueId)
            assertEquals("item A is not deleted", DownloadStatus.QUEUED, rowA.status)
            assertEquals("item B is not deleted", DownloadStatus.QUEUED, rowB.status)
            assertTrue("item A's file is untouched", partA.exists())
            assertTrue("item B's file is untouched", partB.exists())
        } finally {
            partA.delete()
            partB.delete()
        }
    }

    @Test
    fun `deleting a built-in queue is refused`() = runBlocking {
        try {
            queues.delete(mainId())
            fail("deleting Main must be refused")
        } catch (e: IllegalStateException) {
            // Expected: built-in queues cannot be deleted.
        }
        assertNotNull("Main survives the refused delete", queues.getMain())
    }

    @Test
    fun `reorder writes dense descending priorities in one transaction`() = runBlocking {
        val night = queues.insert(QueueEntity(name = "Night"))
        val idA = downloads.insert(download(night, priority = 0, createdAt = 100))
        val idB = downloads.insert(download(night, priority = 0, createdAt = 200))
        val idC = downloads.insert(download(night, priority = 0, createdAt = 300))
        // The user drags C to the top: the new order is C, A, B.
        queues.reorder(night, listOf(idC, idA, idB))
        assertEquals("top item gets the highest value", 3, downloads.get(idC)!!.priority)
        assertEquals(2, downloads.get(idA)!!.priority)
        assertEquals("bottom item gets the lowest value", 1, downloads.get(idB)!!.priority)
        // The promotion order follows the new priorities.
        assertEquals(
            listOf(idC, idA, idB),
            downloads.getPromotionSnapshot(night).queued.map { it.id },
        )
    }
}

package com.dreamsofts.neodm.data

import androidx.room.Room
import androidx.room.RoomDatabase
import com.dreamsofts.neodm.runtime.FaultHooks
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Regression guard for the CI-fix-25 race (CI run 46949331133).
 *
 * Runs the DataTest split-fault scenario 150× in one JVM. The scenario
 * body is copied verbatim from DataTest so the guard is the same test,
 * just repeated: each iteration has a ~2% chance of hitting the race
 * pre-fix (3 failures in 150 iterations), so a green 150-iteration run
 * is strong evidence the bridge serialization holds. If this test ever
 * fails, the bridge transaction serialization regressed — see
 * `JvmRoomBridge` (txOwner) and specs/025-1dm-logic-parity/proof-ci-fix-25.md.
 *
 * The race: the InvalidationTracker refresh opens a native transaction
 * on an arch_disk_io thread; the seg3 insert nests on it; the faulted
 * split poisons the shared txFailed; the refresh's end then ROLLBACKs
 * the whole native transaction, including the already-visible seg3.
 * The fix serializes logical transactions in the bridge (txOwner +
 * wait/notify), so the insert fully commits before the split begins.
 */
class SplitSegmentTxRaceTest {

    private class StubContext : android.content.ContextWrapper(null) {
        override fun getApplicationContext(): android.content.Context = this
        override fun getSystemService(name: String): Any? = null
    }

    @Test
    fun `splitSegmentTx fault leaves the table byte-identical across 150 runs`() = runBlocking {
        var failures = 0
        var firstMessage: String? = null
        repeat(150) { i ->
            try {
                runOnce()
            } catch (e: AssertionError) {
                failures++
                if (firstMessage == null) firstMessage = e.message
                System.err.println("RACE-REPRO: iteration $i FAILED: ${e.message}")
                if (failures >= 3) {
                    throw AssertionError(
                        "reproduced $failures times in 150 iterations; first: $firstMessage",
                    )
                }
            }
        }
        println("RACE-REPRO: 150 iterations, $failures failures")
        assertEquals(
            "fault scenario must leave the table byte-identical every time",
            0,
            failures,
        )
    }

    private suspend fun runOnce() {
        val context = StubContext()
        val dbFile = File.createTempFile("neodm-t006a", ".db")
        val db = Room.databaseBuilder(context, NeoDMDatabase::class.java, dbFile.absolutePath)
            .openHelperFactory(BundledDriverOpenHelperFactory())
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .allowMainThreadQueries()
            .build()
        try {
            val hooks = object : FaultHooks {
                override val failPartOpen = false
                override val failDbOpen = false
                override val throwInWorker = false
                override val failSplitAfterVictimShorten = true
            }
            val repository = RoomDownloadRepository(db, hooks)
            val now = 1_700_000_000_000L
            val downloadId = repository.insert(
                DownloadEntity(
                    url = "http://127.0.0.1:18080/range-ok/file.bin",
                    fileName = "file.bin",
                    partPath = "/tmp/neodm/1.part",
                    totalBytes = 3000L,
                    downloadedBytes = 500L,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            val victimId = repository.insertSegment(
                SegmentEntity(
                    downloadId = downloadId, segmentIndex = 0, endByte = 999,
                    downloadedBytes = 400, state = SegmentState.RUNNING,
                ),
            )
            repository.insertSegment(
                SegmentEntity(
                    downloadId = downloadId, segmentIndex = 1, startByte = 1000, endByte = 1999,
                    downloadedBytes = 0, state = SegmentState.PENDING,
                ),
            )
            repository.insertSegment(
                SegmentEntity(
                    downloadId = downloadId, segmentIndex = 2, startByte = 2000, endByte = 2999,
                    downloadedBytes = 100, state = SegmentState.RUNNING,
                ),
            )
            val beforeSegments = repository.getSegments(downloadId)
            val beforeDownload = repository.get(downloadId)!!

            try {
                repository.splitSegment(downloadId, victimId, 600L, 3, now)
                fail("the armed fault hook must throw inside the transaction")
            } catch (e: IllegalStateException) {
                assertTrue(
                    "expected the injected fault, got: ${e.message}",
                    e.message!!.contains("split fault after victim shorten"),
                )
            }
            assertEquals(
                "victim row unchanged after a mid-transaction fault",
                beforeSegments,
                repository.getSegments(downloadId),
            )
            assertEquals(
                "download total unchanged after a mid-transaction fault",
                beforeDownload.downloadedBytes,
                repository.get(downloadId)!!.downloadedBytes,
            )

            val cleanRepository = RoomDownloadRepository(db)
            val newId = cleanRepository.splitSegment(downloadId, victimId, 600L, 3, now)
            assertTrue("the disarmed split must succeed", newId != null)
            val victim = cleanRepository.getSegments(downloadId).first { it.id == victimId }
            assertEquals(599L, victim.endByte)
            assertEquals(400L, victim.downloadedBytes)
            assertEquals(SegmentState.RUNNING, victim.state)
            val thief = cleanRepository.getSegments(downloadId).first { it.id == newId }
            assertEquals(600L, thief.startByte)
            assertEquals(999L, thief.endByte)
            assertEquals(500L, cleanRepository.get(downloadId)!!.downloadedBytes)
        } finally {
            db.close()
            dbFile.delete()
            File(dbFile.absolutePath + "-journal").delete()
        }
    }
}

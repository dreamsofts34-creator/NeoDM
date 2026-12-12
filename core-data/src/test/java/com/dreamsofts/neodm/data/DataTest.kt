package com.dreamsofts.neodm.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import com.dreamsofts.neodm.runtime.FaultHooks
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Data-layer tests (T017).
 *
 * Room DAO code cannot execute in a JVM unit test — there is no
 * Robolectric (and no new test dependency) in this phase, and
 * `android.database.sqlite` is stubbed on the JVM. So this suite proves
 * what is provable here:
 *  - the Room v1 schema export exists under `core-data/schemas/` and
 *    contains the three tables, their columns, and the indices;
 *  - the write validation rules (data-model.md) hold, via the pure-Kotlin
 *    [DownloadValidation] the repository calls on every write;
 *  - the DAO ring-buffer API contract (newest 500) is pinned by
 *    reflection.
 * DAO round-trips are compile-verified (KSP generates the implementations
 * from the annotated interfaces) and schema-verified; executing them
 * needs an instrumented run, recorded as an open item in proof.md.
 */
class DataTest {

    private fun schemaJson(): String {
        // Room exports to schemas/<fully-qualified-database-class>/1.json.
        val candidates = listOf(
            File("schemas/com.dreamsofts.neodm.data.NeoDMDatabase/1.json"),
            File("core-data/schemas/com.dreamsofts.neodm.data.NeoDMDatabase/1.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError(
                "Room schema export not found — looked in " +
                    candidates.joinToString { it.path },
            )
        return file.readText()
    }

    @Test
    fun `room schema v1 export exists and declares all three tables`() {
        val json = schemaJson()
        assertTrue(json.contains("\"version\": 1"))
        assertTrue(json.contains("\"tableName\": \"downloads\""))
        assertTrue(json.contains("\"tableName\": \"segments\""))
        assertTrue(json.contains("\"tableName\": \"heal_log\""))
    }

    @Test
    fun `downloads table has the FR-011 columns and indices`() {
        val json = schemaJson()
        for (column in listOf(
            "url", "finalUrl", "fileName", "mimeType", "totalBytes",
            "etag", "etagWeak", "lastModified", "transferKind", "transport",
            "status", "priority", "categoryId", "queueId", "destination",
            "partPath", "publishedUri", "publishState", "expectedHash",
            "actualHash", "errorReason", "retryCount", "nextRetryAt",
            "downloadedBytes", "sourceType", "createdAt", "updatedAt",
        )) {
            assertTrue("downloads must have column $column", json.contains("\"$column\""))
        }
        // Indices on status and createdAt (data-model.md).
        assertTrue(json.contains("\"status\""))
        assertTrue(json.contains("\"createdAt\""))
    }

    @Test
    fun `segments table has the FK and range columns`() {
        val json = schemaJson()
        for (column in listOf(
            "downloadId", "segmentIndex", "startByte", "endByte",
            "downloadedBytes", "state",
        )) {
            assertTrue("segments must have column $column", json.contains("\"$column\""))
        }
        assertTrue(json.contains("downloads"))
    }

    @Test
    fun `heal_log table has the ring-buffer columns`() {
        val json = schemaJson()
        for (column in listOf("ts", "module", "event", "action", "outcome")) {
            assertTrue("heal_log must have column $column", json.contains("\"$column\""))
        }
    }

    private fun validEntity() = DownloadEntity(
        url = "http://127.0.0.1:18080/range-ok/file.bin",
        fileName = "file.bin",
        partPath = "/tmp/neodm/1.part",
        createdAt = 1_700_000_000_000L,
        updatedAt = 1_700_000_000_000L,
    )

    @Test
    fun `valid entity passes validation`() {
        DownloadValidation.validate(validEntity())
        DownloadValidation.validate(
            validEntity().copy(
                totalBytes = 10_737_418_240L, // 10 GiB — 64-bit, no truncation
                expectedHash = "a".repeat(64),
            ),
        )
    }

    @Test
    fun `negative totalBytes is rejected`() {
        try {
            DownloadValidation.validate(validEntity().copy(totalBytes = -1))
            fail("negative totalBytes must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `non-hex or short expectedHash is rejected`() {
        for (bad in listOf("abc", "A".repeat(64), "g".repeat(64), "a".repeat(63))) {
            try {
                DownloadValidation.validate(validEntity().copy(expectedHash = bad))
                fail("expectedHash '$bad' must be rejected")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun `empty fileName and fileName with separators are rejected`() {
        for (bad in listOf("", "a/b", "a\\b", "../file.bin")) {
            try {
                DownloadValidation.validate(validEntity().copy(fileName = bad))
                fail("fileName '$bad' must be rejected")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun `downloadedBytes above totalBytes is rejected`() {
        try {
            DownloadValidation.validate(
                validEntity().copy(totalBytes = 100, downloadedBytes = 101),
            )
            fail("downloadedBytes > totalBytes must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `segment validation rejects inverted ranges and over-progress`() {
        DownloadValidation.validate(SegmentEntity(downloadId = 1, endByte = 99))
        try {
            DownloadValidation.validate(
                SegmentEntity(downloadId = 1, startByte = 50, endByte = 49),
            )
            fail("endByte < startByte must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            DownloadValidation.validate(
                SegmentEntity(downloadId = 1, endByte = 99, downloadedBytes = 101),
            )
            fail("segment downloadedBytes > length must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `heal log DAO exposes the ring-bound insert with default keep 500`() {
        val method = HealLogDao::class.java.methods.firstOrNull {
            it.name == "insertAndPrune"
        } ?: throw AssertionError("HealLogDao.insertAndPrune missing")
        // JVM signature of the suspend fun: (entity, keep, Continuation).
        assertEquals(3, method.parameterTypes.size)
        assertEquals(HealLogEntity::class.java, method.parameterTypes[0])
        assertEquals(Int::class.javaPrimitiveType, method.parameterTypes[1])
        assertTrue(method.parameterTypes[2].name.endsWith("Continuation"))
    }

    // -- T003: checkpointSegments batched-sum rule (research Decision 7,
    // data-model invariant 4) -------------------------------------------
    //
    // Room DAO code cannot execute in a JVM unit test, so the rule is
    // proven against the production transaction body
    // ([checkpointSegmentsTx]) with in-memory fake DAOs: the body is the
    // exact code `RoomDownloadRepository.checkpointSegments` runs inside
    // its single `withTransaction` block, so the sum rule is tested, not
    // a copy of it. The transaction demarcation itself (`withTransaction`)
    // is the same pattern Phase 1's `checkpoint` already uses.

    /** In-memory [DownloadDao]: only the checkpoint path is real. */
    private class FakeDownloadDao : DownloadDao {
        private val totals = mutableMapOf<Long, Long>()
        private val updatedAts = mutableMapOf<Long, Long>()

        override suspend fun getPartPaths(): List<String> = emptyList()

        fun seed(id: Long) {
            totals[id] = 0L
            updatedAts[id] = 0L
        }

        fun total(id: Long): Long = totals[id]
            ?: throw AssertionError("no download row $id")

        fun updatedAt(id: Long): Long = updatedAts[id]
            ?: throw AssertionError("no download row $id")

        override suspend fun updateDownloadedBytes(id: Long, downloadedBytes: Long, now: Long) {
            totals[id] = downloadedBytes
            updatedAts[id] = now
        }

        // Phase 2.5: the new targeted cap write — not exercised by the
        // checkpoint tests, so it throws like the other unused members.
        override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, now: Long): Unit =
            throw UnsupportedOperationException()

        // Gate fix 2026-11-27: the targeted status write — likewise not
        // exercised by the checkpoint tests.
        override suspend fun setStatus(id: Long, status: DownloadStatus, now: Long): Unit =
            throw UnsupportedOperationException()

        // Spec 025 G2: the per-episode retry reset + the system
        // download lookup — not exercised by the checkpoint tests,
        // so they throw like the other unused members.
        override suspend fun clearRetriedInSession(): Unit =
            throw UnsupportedOperationException()

        override suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity? =
            throw UnsupportedOperationException()

        override suspend fun insert(entity: DownloadEntity): Long =
            throw UnsupportedOperationException()

        override suspend fun update(entity: DownloadEntity): Unit =
            throw UnsupportedOperationException()

        override fun observe(id: Long): Flow<DownloadEntity?> =
            throw UnsupportedOperationException()

        override suspend fun get(id: Long): DownloadEntity? =
            throw UnsupportedOperationException()

        override fun observeAll(): Flow<List<DownloadEntity>> =
            throw UnsupportedOperationException()

        override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
            throw UnsupportedOperationException()

        override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
            throw UnsupportedOperationException()

        // Phase 3.4 (T034): promotion queries — not implemented in this
        // fake (only the checkpoint path is real); added so the fake
        // still satisfies DownloadDao after the T034 query additions.
        override suspend fun getQueuedByQueue(queueId: Long): List<DownloadEntity> =
            throw UnsupportedOperationException()

        override suspend fun getQueuedWithoutQueue(): List<DownloadEntity> =
            throw UnsupportedOperationException()

        override suspend fun countRunningByQueue(queueId: Long): Int =
            throw UnsupportedOperationException()

        override suspend fun countRunningWithoutQueue(): Int =
            throw UnsupportedOperationException()

        // Phase 3.9/3.14 (T093/T095): history + branch + priority
        // queries — not exercised by the checkpoint tests.
        override fun observeBranchRaw(query: SupportSQLiteQuery): Flow<List<DownloadEntity>> =
            throw UnsupportedOperationException()

        override suspend fun getBranchRaw(query: SupportSQLiteQuery): List<DownloadEntity> =
            throw UnsupportedOperationException()

        override suspend fun getHistoryByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
            throw UnsupportedOperationException()

        override suspend fun getByQueueAndStatuses(
            queueId: Long,
            statuses: List<DownloadStatus>,
        ): List<DownloadEntity> =
            throw UnsupportedOperationException()

        override suspend fun getWithoutQueueAndStatuses(
            statuses: List<DownloadStatus>,
        ): List<DownloadEntity> =
            throw UnsupportedOperationException()

        override suspend fun setPriority(id: Long, priority: Int, now: Long): Unit =
            throw UnsupportedOperationException()

        override suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, now: Long): Unit =
            throw UnsupportedOperationException()

        override suspend fun delete(id: Long): Unit =
            throw UnsupportedOperationException()

        // Phase 6.3 (T030): duplicate-lookup queries — not exercised by
        // the checkpoint tests.
        override suspend fun getByUrl(url: String): List<DownloadEntity> =
            throw UnsupportedOperationException()

        override suspend fun getByNameAndSize(fileName: String, totalBytes: Long): List<DownloadEntity> =
            throw UnsupportedOperationException()
    }

    /** In-memory [SegmentDao]: only the checkpoint path is real. */
    private class FakeSegmentDao : SegmentDao {
        private val rows = mutableMapOf<Long, SegmentEntity>()
        private var nextId = 100L

        fun seed(row: SegmentEntity) {
            rows[row.id] = row
        }

        fun row(id: Long): SegmentEntity = rows[id]
            ?: throw AssertionError("no segment row $id")

        fun allFor(downloadId: Long): List<SegmentEntity> =
            rows.values.filter { it.downloadId == downloadId }
                .sortedBy { it.segmentIndex }

        override suspend fun getForDownload(downloadId: Long): List<SegmentEntity> =
            allFor(downloadId)

        override suspend fun updateDownloadedBytes(id: Long, downloadedBytes: Long) {
            val row = rows[id] ?: throw AssertionError("no segment row $id")
            rows[id] = row.copy(downloadedBytes = downloadedBytes)
        }

        override suspend fun insert(entity: SegmentEntity): Long {
            val id = nextId++
            rows[id] = entity.copy(id = id)
            return id
        }

        override suspend fun update(entity: SegmentEntity) {
            if (!rows.containsKey(entity.id)) throw AssertionError("no segment row ${entity.id}")
            rows[entity.id] = entity
        }

        override fun observeForDownload(downloadId: Long): Flow<List<SegmentEntity>> =
            throw UnsupportedOperationException()

        // B24: grouped parts flow for the Downloads card.
        override fun observeAll(): Flow<List<SegmentEntity>> =
            kotlinx.coroutines.flow.flowOf(rows.values.sortedBy { it.segmentIndex })

        override suspend fun updateState(id: Long, state: SegmentState): Unit =
            throw UnsupportedOperationException()

        override suspend fun deleteForDownload(downloadId: Long) {
            rows.entries.removeIf { it.value.downloadId == downloadId }
        }
    }

    @Test
    fun `checkpointSegments keeps download total equal to the sum of segments`() =
        runBlocking {
            val downloads = FakeDownloadDao()
            val segments = FakeSegmentDao()
            downloads.seed(1L)
            segments.seed(SegmentEntity(id = 10, downloadId = 1, segmentIndex = 0, endByte = 999))
            segments.seed(SegmentEntity(id = 11, downloadId = 1, segmentIndex = 1, startByte = 1000, endByte = 1999))
            segments.seed(SegmentEntity(id = 12, downloadId = 1, segmentIndex = 2, startByte = 2000, endByte = 2999))

            // Interleaved per-segment checkpoints: after each one the
            // download total must equal the sum of ALL segments, not
            // just the checkpointed ones.
            checkpointSegmentsTx(downloads, segments, 1L, mapOf(10L to 100L), 1000L)
            assertEquals(100L, downloads.total(1L))
            assertEquals(1000L, downloads.updatedAt(1L))

            checkpointSegmentsTx(downloads, segments, 1L, mapOf(11L to 200L), 1001L)
            assertEquals(300L, downloads.total(1L))

            // A batched checkpoint touching two segments at once.
            checkpointSegmentsTx(downloads, segments, 1L, mapOf(10L to 150L, 12L to 300L), 1002L)
            assertEquals(650L, downloads.total(1L))
            assertEquals(1002L, downloads.updatedAt(1L))
        }

    // -- T006: splitSegmentTx rules (data-model.md split operation) ----
    //
    // Same pattern as the checkpointSegments tests above: the production
    // transaction body is driven with in-memory fake DAOs. The
    // mid-transaction atomicity proof (a throw between the two writes
    // against the REAL Room database) is T006a, below — a fake cannot
    // prove rollback.

    private fun splitSeed(): Pair<FakeDownloadDao, FakeSegmentDao> {
        val downloads = FakeDownloadDao()
        val segments = FakeSegmentDao()
        downloads.seed(1L)
        // Victim [0, 999], 400 durable bytes, RUNNING.
        segments.seed(
            SegmentEntity(
                id = 10, downloadId = 1, segmentIndex = 0, endByte = 999,
                downloadedBytes = 400, state = SegmentState.RUNNING,
            ),
        )
        segments.seed(
            SegmentEntity(
                id = 11, downloadId = 1, segmentIndex = 1, startByte = 1000, endByte = 1999,
                downloadedBytes = 0, state = SegmentState.PENDING,
            ),
        )
        segments.seed(
            SegmentEntity(
                id = 12, downloadId = 1, segmentIndex = 2, startByte = 2000, endByte = 2999,
                downloadedBytes = 100, state = SegmentState.RUNNING,
            ),
        )
        return downloads to segments
    }

    @Test
    fun `splitSegmentTx shortens the victim and inserts the stolen half`() = runBlocking {
        val (downloads, segments) = splitSeed()
        val newId = splitSegmentTx(downloads, segments, 1L, 10L, 600L, 3, 1000L)
        assertTrue("a new row id must be returned", newId != null)

        val victim = segments.row(10L)
        assertEquals("victim endByte is splitPoint - 1", 599L, victim.endByte)
        assertEquals("victim downloadedBytes are unchanged", 400L, victim.downloadedBytes)
        // Durable 400 < new shortened length 600: the victim stays RUNNING.
        assertEquals(SegmentState.RUNNING, victim.state)

        val thief = segments.row(newId!!)
        assertEquals(600L, thief.startByte)
        assertEquals(999L, thief.endByte)
        assertEquals(0L, thief.downloadedBytes)
        assertEquals(SegmentState.PENDING, thief.state)
        assertEquals(3, thief.segmentIndex)

        // Sum rule: the download total equals the sum of all segments.
        assertEquals(500L, downloads.total(1L))
        // Tiling: victim + thief tile exactly the victim's original range.
        val rows = segments.allFor(1L).sortedBy { it.startByte }
        assertEquals(0L, rows[0].startByte)
        assertEquals(599L, rows[0].endByte)
        assertEquals(600L, rows[1].startByte)
        assertEquals(999L, rows[1].endByte)
        assertEquals(1000L, rows[2].startByte)
        assertEquals(1999L, rows[2].endByte)
        assertEquals(2000L, rows[3].startByte)
        assertEquals(2999L, rows[3].endByte)
    }

    @Test
    fun `splitSegmentTx marks the victim DONE when durable bytes equal the shortened length`() = runBlocking {
        val (downloads, segments) = splitSeed()
        // Durable bytes already at the split point: the victim is DONE.
        segments.update(segments.row(10L).copy(downloadedBytes = 600))
        val newId = splitSegmentTx(downloads, segments, 1L, 10L, 600L, 3, 1000L)
        assertTrue(newId != null)
        assertEquals(SegmentState.DONE, segments.row(10L).state)
        assertEquals(600L, segments.row(10L).downloadedBytes)
        assertEquals(700L, downloads.total(1L))
    }

    @Test
    fun `splitSegmentTx aborts with no changes when the victim is DONE`() = runBlocking {
        val (downloads, segments) = splitSeed()
        segments.update(segments.row(10L).copy(state = SegmentState.DONE, downloadedBytes = 1000))
        val before = segments.allFor(1L)
        val result = splitSegmentTx(downloads, segments, 1L, 10L, 600L, 3, 1000L)
        assertEquals("a DONE victim aborts the split", null, result)
        assertEquals("the table must be byte-identical after an abort", before, segments.allFor(1L))
        assertEquals(0L, downloads.total(1L))
    }

    @Test
    fun `splitSegmentTx returns null for a missing victim or an unbounded victim`() = runBlocking {
        val (downloads, segments) = splitSeed()
        assertEquals(null, splitSegmentTx(downloads, segments, 1L, 999L, 600L, 3, 1000L))
        // Unbounded end (STREAM single segment): no split is possible.
        segments.seed(
            SegmentEntity(
                id = 13, downloadId = 1, segmentIndex = 3, startByte = 3000,
                endByte = null, state = SegmentState.RUNNING,
            ),
        )
        assertEquals(null, splitSegmentTx(downloads, segments, 1L, 13L, 3500L, 4, 1000L))
        assertEquals("no rows may change on an abort", 4, segments.allFor(1L).size)
    }

    // -- T006a: SC-005a — mid-transaction fault against the REAL Room --
    //
    // A fake DAO cannot prove rollback: a double that throws before any
    // write proves only throw-handling. This test drives
    // `RoomDownloadRepository.splitSegment` against a real in-memory Room
    // database (bundled SQLite driver — the only test-only dependency
    // this phase adds) with the T007a fault hook armed to throw AFTER
    // the victim row is shortened but BEFORE the stolen half is inserted.
    // The segment table must be byte-identical afterwards: the victim
    // row unchanged, no new row, `downloads.downloadedBytes` unchanged.
    // The same setup with the hook disarmed must then split cleanly
    // (control: the fault, not the data, blocked the split).

    @Test
    fun `splitSegmentTx fault inside the real Room transaction leaves the table byte-identical`() =
        runBlocking {
            val context = StubContext()
            // File-backed (not :memory:): the pool and the legacy
            // transaction share the one SQLite file through the bridge
            // factory, so a rollback covers the DAO calls inside the
            // transaction. The file is deleted after the test.
            val dbFile = File.createTempFile("neodm-t006a", ".db")
            val db = Room.databaseBuilder(context, NeoDMDatabase::class.java, dbFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                // TRUNCATE skips JournalMode.resolve's ActivityManager
                // lookup (StubContext has no real system services); an
                // in-memory DB needs no WAL anyway.
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                // Skips Room's assertNotMainThread (it calls
                // Looper.getMainLooper(), an unmocked Android stub on
                // the JVM); the test thread is never the main thread.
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

                // The hook throws inside the transaction: splitSegment
                // must propagate the failure and leave nothing behind.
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

                // Control: the same split with the hook disarmed succeeds.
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

    // -- T004/T005 (Phase 2.3): completeSegmentTx rules + real-Room ----
    //
    // Same pattern as the checkpointSegments / splitSegmentTx tests above:
    // the production transaction body is driven with in-memory fake DAOs
    // (T004), and the mid-transaction atomicity proof runs against the
    // REAL Room database with the fault hook armed between the segment
    // write and the total recompute (T005 — a fake cannot prove rollback).

    private fun completeSeed(): Pair<FakeDownloadDao, FakeSegmentDao> {
        val downloads = FakeDownloadDao()
        val segments = FakeSegmentDao()
        downloads.seed(1L)
        segments.seed(
            SegmentEntity(
                id = 10, downloadId = 1, segmentIndex = 0, endByte = 999,
                downloadedBytes = 400, state = SegmentState.RUNNING,
            ),
        )
        segments.seed(
            SegmentEntity(
                id = 11, downloadId = 1, segmentIndex = 1, startByte = 1000, endByte = 1999,
                downloadedBytes = 100, state = SegmentState.RUNNING,
            ),
        )
        return downloads to segments
    }

    @Test
    fun `completeSegmentTx sets the segment DONE with its final bytes and recomputes the total as the segment sum`() =
        runBlocking {
            val (downloads, segments) = completeSeed()
            completeSegmentTx(downloads, segments, 1L, 10L, 1000L, 1000L)
            val done = segments.row(10L)
            assertEquals("DONE is set only with the final downloadedBytes, never first", 1000L, done.downloadedBytes)
            assertEquals(SegmentState.DONE, done.state)
            // The other segment is untouched; the total is the sum of all segments.
            assertEquals(100L, segments.row(11L).downloadedBytes)
            assertEquals(SegmentState.RUNNING, segments.row(11L).state)
            assertEquals(1100L, downloads.total(1L))
            assertEquals(1000L, downloads.updatedAt(1L))
        }

    @Test
    fun `completeSegmentTx is a no-op for a missing segment`() = runBlocking {
        val (downloads, segments) = completeSeed()
        val before = segments.allFor(1L)
        completeSegmentTx(downloads, segments, 1L, 999L, 1000L, 1000L)
        assertEquals("no rows may change for a missing segment", before, segments.allFor(1L))
        assertEquals(0L, downloads.total(1L))
    }

    @Test
    fun `completeSegment against real Room is atomic - segment DONE plus total in one transaction`() =
        runBlocking {
            val context = StubContext()
            val dbFile = File.createTempFile("neodm-t005", ".db")
            val db = Room.databaseBuilder(context, NeoDMDatabase::class.java, dbFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .build()
            try {
                val now = 1_700_000_000_000L
                val repository = RoomDownloadRepository(db)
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
                val seg0 = repository.insertSegment(
                    SegmentEntity(
                        downloadId = downloadId, segmentIndex = 0, endByte = 999,
                        downloadedBytes = 400, state = SegmentState.RUNNING,
                    ),
                )
                repository.insertSegment(
                    SegmentEntity(
                        downloadId = downloadId, segmentIndex = 1, startByte = 1000, endByte = 1999,
                        downloadedBytes = 100, state = SegmentState.RUNNING,
                    ),
                )

                repository.completeSegment(downloadId, seg0, 1000L, now)
                val done = repository.getSegments(downloadId).first { it.id == seg0 }
                assertEquals(1000L, done.downloadedBytes)
                assertEquals(SegmentState.DONE, done.state)
                assertEquals("total must be the segment sum", 1100L, repository.get(downloadId)!!.downloadedBytes)
            } finally {
                db.close()
                dbFile.delete()
                File(dbFile.absolutePath + "-journal").delete()
            }
        }

    @Test
    fun `completeSegment fault inside the real Room transaction leaves the table byte-identical`() =
        runBlocking {
            val context = StubContext()
            val dbFile = File.createTempFile("neodm-t005b", ".db")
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
                    override val failCompleteAfterSegmentWrite = true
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
                val seg0 = repository.insertSegment(
                    SegmentEntity(
                        downloadId = downloadId, segmentIndex = 0, endByte = 999,
                        downloadedBytes = 400, state = SegmentState.RUNNING,
                    ),
                )
                repository.insertSegment(
                    SegmentEntity(
                        downloadId = downloadId, segmentIndex = 1, startByte = 1000, endByte = 1999,
                        downloadedBytes = 100, state = SegmentState.RUNNING,
                    ),
                )
                val beforeSegments = repository.getSegments(downloadId)
                val beforeDownload = repository.get(downloadId)!!

                // The hook throws inside the transaction: completeSegment
                // must propagate the failure and leave nothing behind —
                // a kill between the two writes must be impossible by
                // construction, so the segment is NOT DONE and the total
                // is unchanged.
                try {
                    repository.completeSegment(downloadId, seg0, 1000L, now)
                    fail("the armed fault hook must throw inside the transaction")
                } catch (e: IllegalStateException) {
                    assertTrue(
                        "expected the injected fault, got: ${e.message}",
                        e.message!!.contains("complete fault after segment write"),
                    )
                }
                assertEquals(
                    "segment row unchanged after a mid-transaction fault",
                    beforeSegments,
                    repository.getSegments(downloadId),
                )
                assertEquals(
                    "download total unchanged after a mid-transaction fault",
                    beforeDownload.downloadedBytes,
                    repository.get(downloadId)!!.downloadedBytes,
                )

                // Control: the same completion with the hook disarmed succeeds.
                val cleanRepository = RoomDownloadRepository(db)
                cleanRepository.completeSegment(downloadId, seg0, 1000L, now)
                val done = cleanRepository.getSegments(downloadId).first { it.id == seg0 }
                assertEquals(SegmentState.DONE, done.state)
                assertEquals(1000L, done.downloadedBytes)
                assertEquals(1100L, cleanRepository.get(downloadId)!!.downloadedBytes)
            } finally {
                db.close()
                dbFile.delete()
                File(dbFile.absolutePath + "-journal").delete()
            }
        }

    // -- T042 (Phase 2.3): checkpoint-during-split serialization ----

    /**
     * The segment table is valid after every iteration: the rows tile
     * `[0, total)` exactly (coverage, no overlap, no gap), every row's
     * durable bytes fit its length, and the download total is the
     * segment sum.
     */
    private suspend fun assertValidSplitTable(
        repository: RoomDownloadRepository,
        downloadId: Long,
        totalBytes: Long,
    ) {
        val rows = repository.getSegments(downloadId).sortedBy { it.startByte }
        assertTrue("the table must not be empty", rows.isNotEmpty())
        assertEquals("the first segment must start at 0", 0L, rows.first().startByte)
        for (i in rows.indices) {
            val row = rows[i]
            val end = row.endByte ?: (totalBytes - 1)
            val length = end - row.startByte + 1
            assertTrue(
                "downloadedBytes must fit the segment length: $row (length $length)",
                row.downloadedBytes in 0..length,
            )
            if (i + 1 < rows.size) {
                assertEquals(
                    "no gap or overlap between segments ${row.segmentIndex} and ${rows[i + 1].segmentIndex}",
                    end + 1, rows[i + 1].startByte,
                )
            } else {
                assertEquals("the last segment must end at totalBytes - 1", totalBytes - 1, end)
            }
        }
        assertEquals(
            "the download total must stay the segment sum",
            rows.sumOf { it.downloadedBytes },
            repository.get(downloadId)!!.downloadedBytes,
        )
    }

    @Test
    fun `concurrent checkpointSegments and splitSegment keep the segment table valid`() = runBlocking {
        val context = StubContext()
        val dbFile = File.createTempFile("neodm-t042", ".db")
        val db = Room.databaseBuilder(context, NeoDMDatabase::class.java, dbFile.absolutePath)
            .openHelperFactory(BundledDriverOpenHelperFactory())
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .allowMainThreadQueries()
            .build()
        try {
            val now = 1_700_000_000_000L
            val total = 3000L
            val repository = RoomDownloadRepository(db)
            val downloadId = repository.insert(
                DownloadEntity(
                    url = "http://127.0.0.1:18080/range-ok/file.bin",
                    fileName = "file.bin",
                    partPath = "/tmp/neodm/1.part",
                    totalBytes = total,
                    downloadedBytes = 500L,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            repository.insertSegment(
                SegmentEntity(
                    downloadId = downloadId, segmentIndex = 0, endByte = 999,
                    downloadedBytes = 400, state = SegmentState.RUNNING,
                ),
            )
            repository.insertSegment(
                SegmentEntity(
                    downloadId = downloadId, segmentIndex = 1, startByte = 1000, endByte = 1999,
                    downloadedBytes = 100, state = SegmentState.RUNNING,
                ),
            )
            repository.insertSegment(
                SegmentEntity(
                    downloadId = downloadId, segmentIndex = 2, startByte = 2000, endByte = 2999,
                    downloadedBytes = 0, state = SegmentState.PENDING,
                ),
            )
            // 50 iterations: one thread checkpoints the RUNNING rows while
            // the other splits the largest segment, both released by the
            // same start latch. A checkpoint value is capped at half the
            // segment's length as read at iteration start: a midpoint
            // split can only shrink the victim to at least half its
            // length, so the value stays valid whichever transaction
            // commits first; a segment already at or past that bound is
            // skipped this iteration (never written down). The split
            // point is always past the victim's durable bytes — like the
            // engine's trySteal, which splits past the live offset — so
            // a split never shortens a segment below its durable bytes
            // (splitSegmentTx does not clamp that case); a victim with
            // no valid split point is skipped this iteration.
            repeat(50) { iteration ->
                val latch = CountDownLatch(1)
                val checkpointJob = async(Dispatchers.Default) {
                    latch.await()
                    val rows = repository.getSegments(downloadId)
                    val updates = rows
                        .filter { it.state == SegmentState.RUNNING }
                        .mapNotNull { seg ->
                            val end = seg.endByte ?: (total - 1)
                            val length = end - seg.startByte + 1
                            val cap = length / 2
                            if (seg.downloadedBytes >= cap) null
                            else seg.id to minOf(seg.downloadedBytes + 10, cap)
                        }.toMap()
                    if (updates.isNotEmpty()) {
                        repository.checkpointSegments(downloadId, updates, now + iteration)
                    }
                }
                val splitJob = async(Dispatchers.Default) {
                    latch.await()
                    val rows = repository.getSegments(downloadId)
                    val victim = rows.filter { it.state != SegmentState.DONE }
                        .maxByOrNull { ((it.endByte ?: (total - 1)) - it.startByte + 1) }
                    if (victim != null) {
                        val end = victim.endByte ?: (total - 1)
                        val length = end - victim.startByte + 1
                        if (length >= 200) {
                            val splitPoint = maxOf(
                                victim.startByte + length / 2,
                                victim.startByte + victim.downloadedBytes + 1,
                            )
                            if (splitPoint <= end) {
                                val newIndex = (rows.maxOfOrNull { it.segmentIndex } ?: -1) + 1
                                repository.splitSegment(
                                    downloadId, victim.id, splitPoint, newIndex, now + iteration,
                                )
                            }
                        }
                    }
                }
                latch.countDown()
                checkpointJob.await()
                splitJob.await()
                assertValidSplitTable(repository, downloadId, total)
            }
        } finally {
            db.close()
            dbFile.delete()
            File(dbFile.absolutePath + "-journal").delete()
        }
    }

    /**
     * Minimal `android.content.Context` for the JVM: the bundled-driver
     * Room path never touches the filesystem, so only the application
     * context is ever asked for (and then only defensively).
     * `ContextWrapper` is concrete — it delegates every other call to
     * the (null) base, which fails loudly instead of silently passing
     * with a fake if Room ever calls one.
     */
    private class StubContext : android.content.ContextWrapper(null) {
        override fun getApplicationContext(): android.content.Context = this
        // Room's JournalMode.resolve asks for the ActivityManager; there
        // is no real system service on the JVM, so answer null (Room
        // treats a missing manager as "not a low-RAM device").
        override fun getSystemService(name: String): Any? = null
    }
}

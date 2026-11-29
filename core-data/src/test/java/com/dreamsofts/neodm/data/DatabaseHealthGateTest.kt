package com.dreamsofts.neodm.data

import android.database.Cursor
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.lang.reflect.Proxy
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.3 (T007): `DatabaseHealthGate` unit tests.
 *
 * Healthy/corrupt verdicts against the REAL Room database (bundled
 * driver); the timeout / non-`ok` row / empty-cursor / open-failure
 * cases against the [DatabaseHealthGate.checkDatabase] seam with a
 * fault-injecting fake database (a real database cannot produce those
 * on demand).
 */
class DatabaseHealthGateTest {

    /** Fake cursor with a single first row (null = empty cursor). */
    private fun fakeCursor(firstRow: String?): Cursor {
        return Proxy.newProxyInstance(
            Cursor::class.java.classLoader,
            arrayOf(Cursor::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "moveToFirst" -> firstRow != null
                "getString" -> firstRow
                "getCount" -> if (firstRow == null) 0 else 1
                "close" -> null
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as Cursor
    }

    /**
     * Fake database whose `query` runs [behavior] (return a cursor, throw,
     * or block). Any `query` overload routes to it — the gate only calls
     * `query(SimpleSQLiteQuery)`.
     */
    private fun fakeDatabase(behavior: () -> Cursor?): SupportSQLiteDatabase {
        return Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "query" -> behavior()
                "close" -> null
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as SupportSQLiteDatabase
    }

    private fun realRoomDb(file: File): NeoDMDatabase {
        val context = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getSystemService(name: String): Any? = null
        }
        return Room.databaseBuilder(context, NeoDMDatabase::class.java, file.absolutePath)
            .openHelperFactory(BundledDriverOpenHelperFactory())
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .allowMainThreadQueries()
            .build()
    }

    @Test
    fun `healthy real Room database returns Healthy`() = runBlocking {
        val dbFile = File.createTempFile("neodm-gate-healthy", ".db")
        val db = realRoomDb(dbFile)
        try {
            val repository = RoomDownloadRepository(db)
            val now = 1_700_000_000_000L
            repository.insert(
                DownloadEntity(
                    url = "http://127.0.0.1:18080/range-ok/file.bin",
                    fileName = "file.bin",
                    partPath = "/tmp/neodm/1.part",
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            assertEquals(DatabaseHealth.Healthy, DatabaseHealthGate().check(db))
        } finally {
            db.close()
            dbFile.delete()
            File(dbFile.absolutePath + "-journal").delete()
        }
    }

    @Test
    fun `corrupt real Room file returns Corrupt and never throws`() = runBlocking {
        // Build a healthy database, close it, then flip its header bytes
        // in a COPY (a fresh file name avoids the bridge's per-file
        // connection cache) and check the copy.
        val dbFile = File.createTempFile("neodm-gate-corrupt-src", ".db")
        val src = realRoomDb(dbFile)
        try {
            val now = 1_700_000_000_000L
            RoomDownloadRepository(src).insert(
                DownloadEntity(
                    url = "http://127.0.0.1:18080/range-ok/file.bin",
                    fileName = "file.bin",
                    partPath = "/tmp/neodm/1.part",
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        } finally {
            src.close()
        }
        val corruptFile = File.createTempFile("neodm-gate-corrupt", ".db")
        val bytes = dbFile.readBytes()
        // SQLite header magic "SQLite format 3\0" — corrupt it.
        for (i in 0 until 16) bytes[i] = (bytes[i].toInt() xor 0xFF).toByte()
        corruptFile.writeBytes(bytes)
        dbFile.delete()
        File(dbFile.absolutePath + "-journal").delete()
        val db = realRoomDb(corruptFile)
        try {
            val health = DatabaseHealthGate().check(db)
            assertTrue("a corrupt database must report Corrupt, got $health", health is DatabaseHealth.Corrupt)
            assertTrue(
                "the reason must be recorded, got ${(health as DatabaseHealth.Corrupt).reason}",
                (health as DatabaseHealth.Corrupt).reason.isNotEmpty(),
            )
        } finally {
            runCatching { db.close() }
            corruptFile.delete()
            File(corruptFile.absolutePath + "-journal").delete()
        }
    }

    @Test
    fun `quick_check returning ok returns Healthy`() = runBlocking {
        val health = DatabaseHealthGate().checkDatabase(fakeDatabase { fakeCursor("ok") })
        assertEquals(DatabaseHealth.Healthy, health)
    }

    @Test
    fun `quick_check returning a problem row returns Corrupt keeping the reason`() = runBlocking {
        val health = DatabaseHealthGate().checkDatabase(
            fakeDatabase { fakeCursor("*** in database main ***") },
        )
        assertTrue(health is DatabaseHealth.Corrupt)
        assertEquals("*** in database main ***", (health as DatabaseHealth.Corrupt).reason)
    }

    @Test
    fun `quick_check reason longer than 200 chars is truncated`() = runBlocking {
        val longReason = "x".repeat(500)
        val health = DatabaseHealthGate().checkDatabase(fakeDatabase { fakeCursor(longReason) })
        assertTrue(health is DatabaseHealth.Corrupt)
        assertEquals(200, (health as DatabaseHealth.Corrupt).reason.length)
    }

    @Test
    fun `empty quick_check cursor returns Corrupt`() = runBlocking {
        val health = DatabaseHealthGate().checkDatabase(fakeDatabase { fakeCursor(null) })
        assertTrue(health is DatabaseHealth.Corrupt)
    }

    @Test
    fun `open failure returns Corrupt`() = runBlocking {
        val health = DatabaseHealthGate().checkDatabase(
            fakeDatabase { throw IllegalStateException("injected: database open failed") },
        )
        assertTrue(health is DatabaseHealth.Corrupt)
        assertTrue((health as DatabaseHealth.Corrupt).reason.contains("database open failed"))
    }

    @Test
    fun `quick_check past the 2s bound returns CheckTimedOut promptly and never retries`() = runBlocking {
        val gate = DatabaseHealthGate()
        var calls = 0
        // The query blocks for 5 s on an IO thread; the gate must give up
        // at 2 s and return — it must not wait for the query and must not
        // retry it.
        val db = fakeDatabase {
            calls++
            Thread.sleep(5_000)
            fakeCursor("ok")
        }
        val started = System.currentTimeMillis()
        val health = gate.checkDatabase(db)
        val elapsed = System.currentTimeMillis() - started
        assertEquals(DatabaseHealth.CheckTimedOut, health)
        assertEquals("the timed-out check must run exactly once", 1, calls)
        assertTrue("the timeout must return promptly, took ${elapsed}ms", elapsed < 4_500)
    }

    @Test
    fun `quick_check on a realistic database is far inside the 2s bound`() = runBlocking {
        // T025 measurement (research Decision 4): the 2 s bound is set
        // from this measurement, not from a guess — 300 downloads × 4
        // segments is a realistic row count for the gate to scan.
        val dbFile = File.createTempFile("neodm-gate-timing", ".db")
        val db = realRoomDb(dbFile)
        try {
            val repository = RoomDownloadRepository(db)
            val now = 1_700_000_000_000L
            // One transaction for the whole seed: 300 separate
            // transactions tripped a non-deterministic native crash in
            // the bundled SQLite JNI (SIGSEGV in sqlite3ResolveExprListNames
            // during a segment-insert prepare) — the row count is what
            // the measurement needs, not the transaction pattern.
            db.withTransaction {
                repeat(300) { i ->
                    val id = repository.insert(
                        DownloadEntity(
                            url = "http://127.0.0.1:18080/range-ok/file-$i.bin",
                            fileName = "file-$i.bin",
                            partPath = "/tmp/neodm/$i.part",
                            totalBytes = 1_000_000L,
                            downloadedBytes = 500_000L,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                    repeat(4) { j ->
                        repository.insertSegment(
                            SegmentEntity(
                                downloadId = id, segmentIndex = j,
                                startByte = j * 250_000L, endByte = (j + 1) * 250_000L - 1,
                                downloadedBytes = 125_000L, state = SegmentState.RUNNING,
                            ),
                        )
                    }
                }
            }
            val elapsedMs = measureTimeMillis {
                assertEquals(DatabaseHealth.Healthy, DatabaseHealthGate().check(db))
            }
            println("quick_check on 300 downloads x 4 segments: ${elapsedMs}ms (bound 2000ms)")
            assertTrue("quick_check must stay inside the 2 s bound, took ${elapsedMs}ms", elapsedMs < 2_000)
        } finally {
            db.close()
            dbFile.delete()
            File(dbFile.absolutePath + "-journal").delete()
        }
    }
}

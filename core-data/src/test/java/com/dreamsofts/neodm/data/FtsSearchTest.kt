package com.dreamsofts.neodm.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * FTS search tests (Phase 3.10, SC-3.10.1, T069).
 *
 * Robolectric (lane A T002 pin 4.18.1): a real in-memory Room
 * database with the v4 schema (FTS4 + sync triggers). 5,000 seeded
 * rows; the search is timed on this harness (the JVM test bridge —
 * the on-device number is a Phase 8.2 calibration row).
 */
@RunWith(RobolectricTestRunner::class)
class FtsSearchTest {

    private lateinit var db: NeoDMDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NeoDMDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun row(i: Int, fileName: String) = DownloadEntity(
        url = "https://example.com/$fileName",
        fileName = fileName,
        partPath = "/tmp/$fileName.part",
        status = DownloadStatus.COMPLETED,
        createdAt = i.toLong(),
        updatedAt = i.toLong(),
    )

    @Test
    fun `5000 seeded rows, report returns under 200ms and scrolls paged`() = runBlocking {
        val dao = db.downloadDao()
        val fts = db.ftsDao()
        // 5,000 rows; 200 of them are reports.
        for (i in 1..5_000) {
            val name = if (i % 25 == 0) "report-$i.pdf" else "file-$i.bin"
            dao.insert(row(i, name))
        }
        val match = FtsQuery.toMatchQuery("report")
        val started = System.nanoTime()
        val firstPage = fts.search(match, limit = 50, offset = 0)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(50, firstPage.size)
        assertTrue("all results are reports", firstPage.all { it.fileName.startsWith("report-") })
        assertTrue("search must return in under 200ms, took ${elapsedMs}ms", elapsedMs < 200)
        // Paged scroll: page 2 is disjoint from page 1, same order.
        val secondPage = fts.search(match, limit = 50, offset = 50)
        assertEquals(50, secondPage.size)
        assertTrue(
            "pages must be disjoint",
            firstPage.map { it.id }.intersect(secondPage.map { it.id }.toSet()).isEmpty(),
        )
        assertEquals(200, fts.searchCount(match))
        // Total across all 4 pages is exactly the 200 reports.
        val all = (0..3).flatMap { page -> fts.search(match, limit = 50, offset = page * 50) }
        assertEquals(200, all.size)
        assertEquals(200, all.map { it.id }.toSet().size)
    }

    @Test
    fun `tag filter returns exactly the tagged rows`() = runBlocking {
        val dao = db.downloadDao()
        val fts = db.ftsDao()
        val taggedIds = mutableListOf<Long>()
        for (i in 1..20) {
            val id = dao.insert(row(i, "file-$i.bin"))
            if (i % 2 == 0) {
                taggedIds += id
                db.openHelper.writableDatabase.execSQL(
                    "INSERT INTO download_tags(downloadId, tag) VALUES (?, ?)",
                    arrayOf<Any>(id, "work"),
                )
            }
        }
        val found = fts.byTag("work", limit = 50, offset = 0)
        assertEquals(taggedIds.sorted(), found.map { it.id }.sorted())
        assertEquals(0, fts.byTag("no-such-tag", limit = 50, offset = 0).size)
        assertEquals(listOf("work"), fts.allTags())
    }

    @Test
    fun `index rebuild from truth matches`() = runBlocking {
        val dao = db.downloadDao()
        val fts = db.ftsDao()
        for (i in 1..500) {
            dao.insert(row(i, "doc-$i.pdf"))
        }
        assertEquals(500, fts.ftsCount())
        assertEquals(500, fts.searchCount(FtsQuery.toMatchQuery("doc")))
        // Corrupt the index directly (gate fix 2026-11-28): `DELETE FROM
        // downloads_fts` is a NO-OP on an external-content FTS4 table
        // (proven against system SQLite 3.45.1 — the FTS table holds no
        // rows of its own; COUNT(*) tracks the content table). The
        // supported way to reach "truth without index" is to drop Room's
        // sync triggers (names from the 4.json schema, verbatim), replace
        // the truth, and leave the index stale: the old doc-* entries
        // still answer (for deleted rows!) while the new report2-* rows
        // are invisible. The DB is fresh per test, so the triggers need
        // no restoration here.
        val writable = db.openHelper.writableDatabase
        for (trigger in listOf(
            "room_fts_content_sync_downloads_fts_BEFORE_UPDATE",
            "room_fts_content_sync_downloads_fts_BEFORE_DELETE",
            "room_fts_content_sync_downloads_fts_AFTER_UPDATE",
            "room_fts_content_sync_downloads_fts_AFTER_INSERT",
        )) {
            writable.execSQL("DROP TRIGGER IF EXISTS $trigger")
        }
        writable.execSQL("DELETE FROM downloads")
        // Explicit ids (gate fix 2026-11-28, round 3): the search
        // queries JOIN downloads ON d.id = downloads_fts.docid, so the
        // stale index entries only answer when the replacement truth
        // sits at the SAME docids. Auto-generated ids would move (the
        // table is AUTOINCREMENT), the join would find nothing, and the
        // stale assert would read 0 — which is what the first version
        // of this test measured.
        for (i in 1..500) {
            dao.insert(row(i, "report2-$i.pdf").copy(id = i.toLong()))
        }
        // Corrupt state proven both ways: stale entries answer for
        // deleted rows, new rows are invisible to search.
        assertEquals(500, fts.ftsCount())
        assertEquals(500, fts.searchCount(FtsQuery.toMatchQuery("doc")))
        assertEquals(0, fts.searchCount(FtsQuery.toMatchQuery("report2")))
        // Rebuild from the truth: the index matches again.
        fts.rebuild()
        assertEquals(500, fts.ftsCount())
        assertEquals(0, fts.searchCount(FtsQuery.toMatchQuery("doc")))
        assertEquals(500, fts.searchCount(FtsQuery.toMatchQuery("report2")))
        val found = fts.search(FtsQuery.toMatchQuery("report2"), limit = 500, offset = 0)
        assertTrue(found.any { it.fileName == "report2-42.pdf" })
        assertEquals(500, found.size)
    }

    @Test
    fun `incognito download appears nowhere in history or search`() = runBlocking {
        val dao = db.downloadDao()
        val fts = db.ftsDao()
        val visible = dao.insert(row(1, "visible-report.pdf"))
        val hidden = dao.insert(
            row(2, "secret-report.pdf").copy(incognito = true),
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO download_tags(downloadId, tag) VALUES (?, ?)",
            arrayOf<Any>(hidden, "secret"),
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO download_tags(downloadId, tag) VALUES (?, ?)",
            arrayOf<Any>(visible, "work"),
        )
        val match = FtsQuery.toMatchQuery("report")
        // Search: only the visible row.
        assertEquals(listOf(visible), fts.search(match, limit = 50, offset = 0).map { it.id })
        assertEquals(1, fts.searchCount(match))
        // Tag filter: the incognito tag never surfaces.
        assertTrue(fts.byTag("secret", limit = 50, offset = 0).isEmpty())
        assertEquals(listOf("work"), fts.allTags())
        // Filtered history query: the incognito row is absent.
        val filtered = fts.searchFiltered(HistoryFilter(query = "report").toQuery(0))
        assertEquals(listOf(visible), filtered.map { it.id })
        // Repository history: only the visible row.
        val repository = RoomDownloadRepository(db)
        val history = repository.getHistoryByStatuses(listOf(DownloadStatus.COMPLETED))
        assertEquals(listOf(visible), history.map { it.id })
        // The engine's own queries still see it (it downloads + recovers).
        assertTrue(dao.getByStatus(DownloadStatus.COMPLETED).map { it.id }.contains(hidden))
    }

    @Test
    fun `match query sanitizes hostile input`() {
        assertEquals("", FtsQuery.toMatchQuery(""))
        assertEquals("", FtsQuery.toMatchQuery("   "))
        assertEquals("\"report\"*", FtsQuery.toMatchQuery("report"))
        assertEquals("\"report\"* \"2024\"*", FtsQuery.toMatchQuery("report 2024"))
        assertEquals("\"report\"*", FtsQuery.toMatchQuery("report\"*"))
        assertEquals("\"a\"* \"b\"*", FtsQuery.toMatchQuery("a  b"))
    }
}

package com.dreamsofts.neodm.downloads

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.HealLogEntity
import com.dreamsofts.neodm.data.NeoDMDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Diagnostics tests (Phase 3.9, SC-3.9.3, T067a).
 *
 * Robolectric (lane A T002 pin 4.18.1): a real in-memory Room database
 * backs the HealLog legs. The rebuild line parses the Doctor's entry;
 * the export is redacted by construction.
 */
@RunWith(RobolectricTestRunner::class)
class DiagnosticsTest {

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

    @Test
    fun `after a corrupt-DB rebuild the screen shows the restored count and the list is intact`() = runBlocking {
        // 7 downloads in the list before the rebuild.
        val ids = (1L..7L).map { id ->
            db.downloadDao().insert(
                DownloadEntity(
                    url = "https://example.com/f$id.bin",
                    fileName = "f$id.bin",
                    partPath = "/tmp/f$id.bin.part",
                    status = DownloadStatus.PAUSED,
                    createdAt = 1L,
                    updatedAt = 1L,
                ),
            )
        }
        assertEquals(7, ids.size)
        // The Doctor's rebuild entry.
        db.healLogDao().insertAndPrune(
            HealLogEntity(
                ts = 1_000L,
                module = "core-runtime",
                event = "DB_REBUILD",
                action = "REBUILD_FROM_SNAPSHOT",
                outcome = "RECOVERED: 7 restored",
            ),
        )
        val entries = db.healLogDao().recent(100)
        assertEquals(RebuildLine.Rebuilt(7), Diagnostics.latestRebuildLine(entries))
        // The list is intact: every row is still there, still PAUSED.
        for (id in ids) {
            val row = db.downloadDao().get(id)
            assertEquals(DownloadStatus.PAUSED, row?.status)
        }
    }

    @Test
    fun `no rebuild shows No rebuilds`() {
        assertEquals(RebuildLine.None, Diagnostics.latestRebuildLine(emptyList()))
        val failed = listOf(
            HealLogEntity(
                ts = 1_000L,
                module = "core-runtime",
                event = "DB_REBUILD",
                action = "REBUILD_FROM_SNAPSHOT",
                outcome = "FAILED: no snapshot found",
            ),
        )
        assertEquals(RebuildLine.None, Diagnostics.latestRebuildLine(failed))
        val skipped = listOf(
            HealLogEntity(
                ts = 1_000L,
                module = "core-runtime",
                event = "DB_REBUILD",
                action = "REBUILD_FROM_SNAPSHOT",
                outcome = "SKIPPED: no snapshot",
            ),
        )
        assertEquals(RebuildLine.None, Diagnostics.latestRebuildLine(skipped))
    }

    @Test
    fun `the diagnostics export contains no secret`() {
        val entries = listOf(
            HealLogEntity(
                ts = 1_000L,
                module = "core-runtime",
                event = "DB_REBUILD",
                action = "REBUILD_FROM_SNAPSHOT",
                outcome = "RECOVERED: 3 restored",
            ),
            // A hostile outcome carrying a secret-looking value: the
            // exporter must redact it, never pass it through.
            HealLogEntity(
                ts = 2_000L,
                module = "core-engine",
                event = "PROBE_FAILED",
                action = "REPORTED",
                outcome = "auth failed password=hunter2 token=abc123",
            ),
        )
        val export = Diagnostics.buildExport("1.0.0", entries)
        assertFalse("export must not contain the password value", "hunter2" in export)
        assertFalse("export must not contain the token value", "abc123" in export)
        assertTrue("export keeps the rebuild line", "Database rebuilt — 3 downloads restored" in export)
        assertTrue("export keeps the version", "Version: 1.0.0" in export)
    }
}

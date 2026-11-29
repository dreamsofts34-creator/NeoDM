package com.dreamsofts.neodm.browser

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 50k-row history performance fixture (Phase 4.6, T064; FR-435,
 * contracts §6.1).
 *
 * Room DAOs cannot execute in a JVM unit test (no Robolectric;
 * `android.database.sqlite` is stubbed — see `DataTest` KDoc), so this
 * test proves the query plan with the same engine Room uses: the raw
 * bundled SQLite driver (`androidx.sqlite:sqlite-bundled-jvm`, the
 * `JvmRoomBridge` driver). The table + index DDL below mirrors the
 * Room export for `HistoryEntity` exactly (`history` + index
 * `index_history_visitedAt` on `visitedAt`) — verify against
 * `feature-browser/schemas/` once lane 4A's KSP run commits it.
 *
 * JVM assertions: the paged query's plan uses the `visitedAt` index
 * (no temp B-tree sort); the search query returns rows in `visitedAt`
 * DESC order; the 50k fixture loads. Latency is MEASURED and printed
 * (JVM timing is not the device budget) — the on-device latency
 * (SC-4.9) is proven in the Phase 8.2 gate, never claimed here.
 */
class HistoryPerfTest {

    private val driver = BundledSQLiteDriver()
    private val connection = driver.open(":memory:")

    @Before
    fun createHistoryTable() {
        exec("CREATE TABLE IF NOT EXISTS history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, url TEXT NOT NULL, title TEXT, visitedAt INTEGER NOT NULL, visitCount INTEGER NOT NULL)")
        exec("CREATE INDEX IF NOT EXISTS index_history_visitedAt ON history (visitedAt)")
    }

    @After
    fun close() {
        connection.close()
    }

    @Test
    fun fiftyThousandRowsLoadAndPagedQueryUsesTheIndex() {
        seedHistory(50_000)
        assertEquals(50_000L, scalarLong("SELECT COUNT(*) FROM history"))

        val plan = explain("SELECT * FROM history ORDER BY visitedAt DESC LIMIT 20 OFFSET 0")
        println("Paged query plan:\n$plan")
        assertTrue("paged query must use the visitedAt index:\n$plan", plan.contains("USING INDEX"))
        assertFalse("paged query must not sort with a temp B-tree:\n$plan", plan.contains("USE TEMP B-TREE"))

        val startMs = System.currentTimeMillis()
        val firstPage = queryLongs("SELECT visitedAt FROM history ORDER BY visitedAt DESC LIMIT 20 OFFSET 0")
        val elapsedMs = System.currentTimeMillis() - startMs
        println("Paged query (20 rows over 50k): ${elapsedMs}ms")
        assertEquals(20, firstPage.size)
        assertEquals(firstPage.sortedDescending(), firstPage)
    }

    @Test
    fun searchQueryReturnsVisitedAtDescending() {
        seedHistory(50_000)
        val plan = explain(
            "SELECT * FROM history WHERE url LIKE '%' || 'neo' || '%' OR title LIKE '%' || 'neo' || '%' " +
                "ORDER BY visitedAt DESC LIMIT 20 OFFSET 0",
        )
        println("Search query plan:\n$plan")
        val rows = queryLongs(
            "SELECT visitedAt FROM history WHERE url LIKE '%neo%' OR title LIKE '%neo%' " +
                "ORDER BY visitedAt DESC LIMIT 20 OFFSET 0",
        )
        assertTrue(rows.isNotEmpty())
        assertEquals(rows.sortedDescending(), rows)
    }

    private fun seedHistory(count: Int) {
        // One fresh prepared statement per row: `SQLiteStatement.reset()`
        // was NOT verified against the resolved androidx.sqlite artifact
        // (the `sqlite-jvm` jar is absent from the local cache; only
        // `prepare`/`step`/`bind*` are proven by JvmRoomBridge), so the
        // seed loop re-prepares instead of reusing + resetting. All rows
        // land in one transaction, so this stays fast on :memory:.
        exec("BEGIN")
        try {
            for (i in 0 until count) {
                connection.prepare(
                    "INSERT INTO history (url, title, visitedAt, visitCount) VALUES (?, ?, ?, ?)",
                ).use { stmt ->
                    stmt.bindText(1, "https://example.com/page-$i")
                    stmt.bindText(2, if (i % 100 == 0) "Neo page $i" else "Page $i")
                    stmt.bindLong(3, 1_000_000L + i)
                    stmt.bindLong(4, (i % 12) + 1L)
                    stmt.step()
                }
            }
            exec("COMMIT")
        } catch (e: Exception) {
            exec("ROLLBACK")
            throw e
        }
    }

    private fun explain(sql: String): String {
        val lines = StringBuilder()
        connection.prepare("EXPLAIN QUERY PLAN $sql").use { stmt ->
            while (stmt.step()) {
                lines.append(stmt.getText(3)).append('\n')
            }
        }
        return lines.toString()
    }

    private fun queryLongs(sql: String): List<Long> {
        val out = mutableListOf<Long>()
        connection.prepare(sql).use { stmt ->
            while (stmt.step()) out += stmt.getLong(0)
        }
        return out
    }

    private fun scalarLong(sql: String): Long {
        connection.prepare(sql).use { stmt ->
            check(stmt.step())
            return stmt.getLong(0)
        }
    }

    private fun exec(sql: String) {
        connection.prepare(sql).use { stmt -> stmt.step() }
    }
}

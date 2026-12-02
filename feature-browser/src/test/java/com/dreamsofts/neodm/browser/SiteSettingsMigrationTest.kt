package com.dreamsofts.neodm.browser

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Spec 025 Batch A (§21 minimal): the `browser.db` 1 → 2 migration.
 * Room's `MigrationTestHelper` needs `room-testing`, which is not in
 * the local artifact cache (and the sandbox proxy cannot fetch it),
 * so the migration is proven the same way `HistoryPerfTest` proves
 * its queries — the raw bundled SQLite driver, running the exact
 * statements [MIGRATION_1_2] executes, against a real v1 schema.
 *
 * The v1 `site_settings` DDL below mirrors the Room v1 export
 * (`feature-browser/schemas/.../1.json`) exactly; the v2 columns
 * are verified against the v2 export once KSP commits it.
 */
class SiteSettingsMigrationTest {

    private val driver = BundledSQLiteDriver()
    private val connection = driver.open(":memory:")

    @Before
    fun createV1Table() {
        // Room v1 `site_settings` (see schemas/.../1.json).
        exec(
            "CREATE TABLE IF NOT EXISTS site_settings (" +
                "host TEXT NOT NULL PRIMARY KEY, " +
                "javaScriptEnabled INTEGER NOT NULL DEFAULT 1, " +
                "thirdPartyCookies INTEGER NOT NULL DEFAULT 0, " +
                "desktopMode INTEGER NOT NULL DEFAULT 0, " +
                "textZoom INTEGER NOT NULL DEFAULT 100, " +
                "adBlockerOff INTEGER NOT NULL DEFAULT 0)",
        )
        exec(
            "INSERT INTO site_settings (host, javaScriptEnabled, thirdPartyCookies, desktopMode, textZoom, adBlockerOff) " +
                "VALUES ('example.com', 0, 1, 1, 150, 1)",
        )
    }

    @After
    fun close() {
        connection.close()
    }

    @Test
    fun `migration adds all thirteen v2 columns with the entity defaults`() {
        for (statement in MIGRATION_1_2_STATEMENTS) exec(statement)
        val columns = columnNames("site_settings")
        for (name in listOf(
            "blockWebsite", "blockImages", "popupHandling", "captureResources",
            "skipDownloadEditor", "useragent", "darkMode", "cookies",
            "doNotTrack", "saveData", "blockWebRTCLeak", "ignoreSSLErrors",
            "httpsEverywhere",
        )) {
            assertTrue("v2 column $name must exist after the migration", columns.contains(name))
        }
        // The pre-existing row keeps its v1 values, and the new
        // columns read as their defaults (cookies on, the rest off).
        val row = queryRow("SELECT * FROM site_settings WHERE host = 'example.com'")
        assertEquals(0L, row["javaScriptEnabled"])
        assertEquals(1L, row["thirdPartyCookies"])
        assertEquals(1L, row["desktopMode"])
        assertEquals(150L, row["textZoom"])
        assertEquals(1L, row["adBlockerOff"])
        assertEquals(0L, row["blockWebsite"])
        assertEquals(0L, row["blockImages"])
        assertEquals(0L, row["popupHandling"])
        assertEquals(0L, row["captureResources"])
        assertEquals(0L, row["skipDownloadEditor"])
        assertEquals(0L, row["useragent"])
        assertEquals(0L, row["darkMode"])
        assertEquals(1L, row["cookies"])
        assertEquals(0L, row["doNotTrack"])
        assertEquals(0L, row["saveData"])
        assertEquals(0L, row["blockWebRTCLeak"])
        assertEquals(0L, row["ignoreSSLErrors"])
        assertEquals(0L, row["httpsEverywhere"])
    }

    @Test
    fun `migration object reports 1 to 2`() {
        assertEquals(1, MIGRATION_1_2.startVersion)
        assertEquals(2, MIGRATION_1_2.endVersion)
        assertEquals(MIGRATION_1_2_STATEMENTS.size, 13)
    }

    /**
     * Spec 025 Batch F (§5 rows 22–24): the 2 → 3 migration. The
     * pre-existing row's `captureResources` flips to 1 (1DM's
     * default-true — no UI ever set it false, so no user choice is
     * lost) and the seven new sniffer columns read as their
     * defaults (iframe caching on, the rest empty/off).
     */
    @Test
    fun `migration 2 to 3 flips captureResources and adds the sniffer columns`() {
        for (statement in MIGRATION_1_2_STATEMENTS) exec(statement)
        for (statement in MIGRATION_2_3_STATEMENTS) exec(statement)
        val columns = columnNames("site_settings")
        for (name in listOf(
            "cacheIFrameUrls", "additionalContentTypes", "additionalFileExtensions",
            "additionalFileTypeAndContentType", "additionalResourceSniffing",
            "additionalResourceContentTypes", "additionalResourceExtensions",
        )) {
            assertTrue("v3 column $name must exist after the migration", columns.contains(name))
        }
        val row = queryRow("SELECT * FROM site_settings WHERE host = 'example.com'")
        assertEquals(1L, row["captureResources"])
        assertEquals(1L, row["cacheIFrameUrls"])
        assertEquals(0L, row["additionalResourceSniffing"])
        assertEquals("", queryText("SELECT additionalContentTypes FROM site_settings WHERE host = 'example.com'"))
        assertEquals("", queryText("SELECT additionalFileExtensions FROM site_settings WHERE host = 'example.com'"))
        assertEquals("", queryText("SELECT additionalFileTypeAndContentType FROM site_settings WHERE host = 'example.com'"))
        assertEquals("", queryText("SELECT additionalResourceContentTypes FROM site_settings WHERE host = 'example.com'"))
        assertEquals("", queryText("SELECT additionalResourceExtensions FROM site_settings WHERE host = 'example.com'"))
    }

    @Test
    fun `migration object reports 2 to 3`() {
        assertEquals(2, MIGRATION_2_3.startVersion)
        assertEquals(3, MIGRATION_2_3.endVersion)
        assertEquals(MIGRATION_2_3_STATEMENTS.size, 8)
    }

    private fun exec(sql: String) {
        connection.prepare(sql).use { stmt -> stmt.step() }
    }

    private fun columnNames(table: String): List<String> {
        val out = mutableListOf<String>()
        connection.prepare("PRAGMA table_info($table)").use { stmt ->
            while (stmt.step()) {
                out.add(stmt.getText(1))
            }
        }
        return out
    }

    private fun queryRow(sql: String): Map<String, Long> {
        val out = mutableMapOf<String, Long>()
        connection.prepare(sql).use { stmt ->
            check(stmt.step()) { "expected one row: $sql" }
            for (i in 0 until stmt.getColumnCount()) {
                out[stmt.getColumnName(i)] = stmt.getLong(i)
            }
        }
        return out
    }

    private fun queryText(sql: String): String {
        connection.prepare(sql).use { stmt ->
            check(stmt.step()) { "expected one row: $sql" }
            return stmt.getText(0)
        }
    }
}

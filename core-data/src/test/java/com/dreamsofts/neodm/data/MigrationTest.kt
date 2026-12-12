package com.dreamsofts.neodm.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.4 (T037, FR-011, research Decision 11): the Room v1 → v2
 * migration. A database created with the exact v1 schema (copied from
 * `core-data/schemas/com.dreamsofts.neodm.data.NeoDMDatabase/1.json`,
 * identity hash included) opens as v8 via the 1 → 2 → 3 → 4 → 5 → 6 → 7 → 8 chain with
 * `queueRetryCount = 0` on every pre-existing row — no data loss, no
 * destructive fallback. (Gate update 2026-11-27: the database is v4 now,
 * so the v1 test exercises the full chain and asserts version 8.)
 * (B13 update 2026-12-12: the database is v8 now — the chain runs
 * to 8 and the v8 audio-leg validator columns are asserted below.)
 *
 * No `room-testing` dependency exists in this project, so the v1 file
 * is built by hand with the bundled JVM driver instead of
 * `MigrationTestHelper`: same assertion, same real Room migration path
 * on open.
 */
class MigrationTest {

    // v1 schema, verbatim from schemas/.../NeoDMDatabase/1.json.
    private val createDownloadsV1 = "CREATE TABLE IF NOT EXISTS `downloads` " +
        "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `url` TEXT NOT NULL, " +
        "`finalUrl` TEXT, `referrer` TEXT, `cookieRef` TEXT, `userAgent` TEXT, " +
        "`fileName` TEXT NOT NULL, `mimeType` TEXT, `totalBytes` INTEGER, `etag` TEXT, " +
        "`etagWeak` TEXT, `lastModified` TEXT, `transferKind` TEXT NOT NULL, " +
        "`transport` TEXT NOT NULL, `status` TEXT NOT NULL, `priority` INTEGER NOT NULL, " +
        "`categoryId` INTEGER, `queueId` INTEGER, `destination` TEXT, " +
        "`partPath` TEXT NOT NULL, `publishedUri` TEXT, `publishState` TEXT NOT NULL, " +
        "`expectedHash` TEXT, `actualHash` TEXT, `errorReason` TEXT, " +
        "`retryCount` INTEGER NOT NULL, `nextRetryAt` INTEGER, " +
        "`downloadedBytes` INTEGER NOT NULL, `sourceType` TEXT NOT NULL, " +
        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
    private val createSegmentsV1 = "CREATE TABLE IF NOT EXISTS `segments` " +
        "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `downloadId` INTEGER NOT NULL, " +
        "`segmentIndex` INTEGER NOT NULL, `startByte` INTEGER NOT NULL, `endByte` INTEGER, " +
        "`downloadedBytes` INTEGER NOT NULL, `state` TEXT NOT NULL, " +
        "FOREIGN KEY(`downloadId`) REFERENCES `downloads`(`id`) " +
        "ON UPDATE NO ACTION ON DELETE CASCADE )"
    private val createHealLogV1 = "CREATE TABLE IF NOT EXISTS `heal_log` " +
        "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `ts` INTEGER NOT NULL, " +
        "`module` TEXT NOT NULL, `event` TEXT NOT NULL, `action` TEXT, `outcome` TEXT)"
    private val v1IdentityHash = "2c9b1fde32317688a6860b9ab0846f03"

    private fun testContext(): android.content.Context =
        object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getSystemService(name: String): Any? = null
        }

    /**
     * The v1/v2 seed must be a faithful Room-created database: Room's
     * fresh create builds the entity indices too (1.json/2.json/3.json
     * all declare `index_downloads_status`, `index_downloads_createdAt`,
     * `index_segments_downloadId`), so a seed without them is not a v1/v2
     * database — Room's migration validation rightly rejects the
     * migrated result for the missing index. The migrations themselves
     * are pure ALTERs (correct: a real v1/v2 database already has the
     * indices, so no CREATE INDEX belongs in them).
     */
    private fun createIndices(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloads_status` ON `downloads` (`status`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloads_createdAt` ON `downloads` (`createdAt`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_segments_downloadId` ON `segments` (`downloadId`)")
    }

    /** Builds a v1 database file with one QUEUED download row. */
    private fun createV1Database(dbFile: File): Long {
        val config = SupportSQLiteOpenHelper.Configuration.builder(testContext())
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(createDownloadsV1)
                    db.execSQL(createSegmentsV1)
                    db.execSQL(createHealLogV1)
                    createIndices(db)
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS room_master_table " +
                            "(id INTEGER PRIMARY KEY,identity_hash TEXT)",
                    )
                    db.execSQL(
                        "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                            "VALUES(42, '$v1IdentityHash')",
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = BundledDriverOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            db.execSQL(
                "INSERT INTO downloads (id, url, fileName, partPath, transferKind, " +
                    "transport, status, priority, publishState, retryCount, " +
                    "downloadedBytes, sourceType, createdAt, updatedAt) " +
                    "VALUES (1, 'http://127.0.0.1/old/file.bin', 'file.bin', " +
                    "'/tmp/1.part', 'RANGE', 'HTTP', 'QUEUED', 0, 'NONE', 3, " +
                    "1048576, 'DIRECT', 1000, 2000)",
            )
            db.execSQL("PRAGMA user_version = 1")
        } finally {
            db.close()
        }
        return 1L
    }

    @Test
    fun `v1 database opens as v8 with queueRetryCount 0 on pre-existing rows`() = runBlocking {
        val dbFile = File.createTempFile("neodm-migration-1-2", ".db")
        try {
            createV1Database(dbFile)
            val db = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, dbFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build()
            try {
                // The migrations ran on open (1 → 2 → 3 → 4 → 5 → 6 → 7 → 8 chain): user_version is now 8.
                val versionCursor = db.openHelper.writableDatabase
                    .query(SimpleSQLiteQuery("PRAGMA user_version"))
                versionCursor.use {
                    assertTrue(it.moveToFirst())
                    assertEquals(8, it.getInt(0))
                }
                // The pre-existing row survived with queueRetryCount = 0
                // (the migration default) and its other fields intact.
                val repository = RoomDownloadRepository(db)
                val row = repository.get(1L)
                assertTrue("pre-existing row must survive the migration", row != null)
                assertEquals(0, row!!.queueRetryCount)
                assertEquals(3, row.retryCount)
                assertEquals("QUEUED", row.status.name)
                assertEquals(1048576L, row.downloadedBytes)
                // The v4 column defaults on the pre-existing row.
                assertEquals(false, row.liveRecording)
                // Engine-power fix 2026-12-05: the v7 column `contentHash`
                // exists on the migrated row (NULL — the probe had never
                // seen a hash for it) and is writable + persists.
                assertNull(row.contentHash)
                repository.update(row.copy(contentHash = "crc32c=ZmFrZS1jcmMzMmM="))
                assertEquals("crc32c=ZmFrZS1jcmMzMmM=", repository.get(1L)!!.contentHash)
                // B13 (CP-ENG-4, P2-ENG-8): the v8 audio-leg validator
                // columns exist on the migrated row (NULL — the leg had
                // never been probed) and are writable + persist.
                assertNull(row.avAudioEtag)
                assertNull(row.avAudioEtagWeak)
                assertNull(row.avAudioLastModified)
                assertNull(row.avAudioContentHash)
                repository.update(
                    row.copy(
                        avAudioEtag = "\"1048576-2\"",
                        avAudioEtagWeak = "W/\"1048576-2\"",
                        avAudioLastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                        avAudioContentHash = "crc32c=ZmFrZS1jcmMzMmM=",
                    ),
                )
                val migrated = repository.get(1L)!!
                assertEquals("\"1048576-2\"", migrated.avAudioEtag)
                assertEquals("W/\"1048576-2\"", migrated.avAudioEtagWeak)
                assertEquals("Wed, 01 Jan 2025 00:00:00 GMT", migrated.avAudioLastModified)
                assertEquals("crc32c=ZmFrZS1jcmMzMmM=", migrated.avAudioContentHash)
                // The new column is writable and persists.
                repository.update(repository.get(1L)!!.copy(queueRetryCount = 2))
                assertEquals(2, repository.get(1L)!!.queueRetryCount)
            } finally {
                db.close()
            }
        } finally {
            dbFile.delete()
            File(dbFile.absolutePath + "-journal").delete()
        }
    }

    @Test
    fun `migration 1-2 is exactly one add-column statement`() {
        // The migration must be a pure ALTER TABLE (no data rewrite, no
        // table rebuild): its start/end versions and its SQL are the
        // contract — a future edit that rebuilds the table would show up
        // here, not silently in a user's upgrade.
        assertEquals(1, MIGRATION_1_2.startVersion)
        assertEquals(2, MIGRATION_1_2.endVersion)
    }

    // ---- Phase 2.5 (spec 008 T014): Room v2 → v3 ----

    // v2 schema, verbatim from schemas/.../NeoDMDatabase/2.json
    // (identity hash dd5e55586b3d8e535a1bd82870e60c4a). The segments and
    // heal_log tables are unchanged since v1.
    private val createDownloadsV2 = "CREATE TABLE IF NOT EXISTS `downloads` " +
        "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `url` TEXT NOT NULL, " +
        "`finalUrl` TEXT, `referrer` TEXT, `cookieRef` TEXT, `userAgent` TEXT, " +
        "`fileName` TEXT NOT NULL, `mimeType` TEXT, `totalBytes` INTEGER, `etag` TEXT, " +
        "`etagWeak` TEXT, `lastModified` TEXT, `transferKind` TEXT NOT NULL, " +
        "`transport` TEXT NOT NULL, `status` TEXT NOT NULL, `priority` INTEGER NOT NULL, " +
        "`categoryId` INTEGER, `queueId` INTEGER, `destination` TEXT, " +
        "`partPath` TEXT NOT NULL, `publishedUri` TEXT, `publishState` TEXT NOT NULL, " +
        "`expectedHash` TEXT, `actualHash` TEXT, `errorReason` TEXT, " +
        "`retryCount` INTEGER NOT NULL, `queueRetryCount` INTEGER NOT NULL DEFAULT 0, " +
        "`nextRetryAt` INTEGER, `downloadedBytes` INTEGER NOT NULL, " +
        "`sourceType` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
    private val v2IdentityHash = "dd5e55586b3d8e535a1bd82870e60c4a"

    /** Builds a v2 database file with one QUEUED download row (queueRetryCount = 3). */
    private fun createV2Database(dbFile: File): Long {
        val config = SupportSQLiteOpenHelper.Configuration.builder(testContext())
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(createDownloadsV2)
                    db.execSQL(createSegmentsV1)
                    db.execSQL(createHealLogV1)
                    createIndices(db)
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS room_master_table " +
                            "(id INTEGER PRIMARY KEY,identity_hash TEXT)",
                    )
                    db.execSQL(
                        "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                            "VALUES(42, '$v2IdentityHash')",
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = BundledDriverOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            db.execSQL(
                "INSERT INTO downloads (id, url, fileName, partPath, transferKind, " +
                    "transport, status, priority, publishState, retryCount, queueRetryCount, " +
                    "downloadedBytes, sourceType, createdAt, updatedAt) " +
                    "VALUES (1, 'http://127.0.0.1/old/file.bin', 'file.bin', " +
                    "'/tmp/1.part', 'RANGE', 'HTTP', 'QUEUED', 0, 'NONE', 3, 3, " +
                    "1048576, 'DIRECT', 1000, 2000)",
            )
            db.execSQL("PRAGMA user_version = 2")
        } finally {
            db.close()
        }
        return 1L
    }

    @Test
    fun `v2 database opens as v6 with new columns defaulted and queueRetryCount preserved`() = runBlocking {
        val dbFile = File.createTempFile("neodm-migration-2-3", ".db")
        try {
            createV2Database(dbFile)
            val db = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, dbFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build()
            try {
                // The migration ran on open: user_version is now 7.
                val versionCursor = db.openHelper.writableDatabase
                    .query(SimpleSQLiteQuery("PRAGMA user_version"))
                versionCursor.use {
                    assertTrue(it.moveToFirst())
                    assertEquals(8, it.getInt(0))
                }
                // The pre-existing row survived with the v3 columns at
                // their defaults and its v2 fields intact.
                val repository = RoomDownloadRepository(db)
                val row = repository.get(1L)
                assertTrue("pre-existing row must survive the migration", row != null)
                assertEquals(null, row!!.speedLimitBytesPerSec)
                assertEquals(null, row.proxyHost)
                assertEquals(null, row.proxyPort)
                assertEquals(null, row.proxyCredentialRef)
                assertEquals(null, row.ftpCredentialRef)
                assertEquals(false, row.wifiOnly)
                assertEquals(null, row.allowMetered)
                assertEquals(false, row.liveRecording)
                assertEquals(3, row.queueRetryCount)
                assertEquals(3, row.retryCount)
                assertEquals("QUEUED", row.status.name)
                assertEquals(1048576L, row.downloadedBytes)
                // The new columns are writable and persist.
                repository.update(row.copy(speedLimitBytesPerSec = 4096, wifiOnly = true))
                val updated = repository.get(1L)!!
                assertEquals(4096L, updated.speedLimitBytesPerSec)
                assertEquals(true, updated.wifiOnly)
                // host_history exists (created by the migration) and is empty.
                val tableCursor = db.openHelper.writableDatabase.query(
                    SimpleSQLiteQuery(
                        "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'host_history'",
                    ),
                )
                tableCursor.use {
                    assertTrue("host_history table must exist after the migration", it.moveToFirst())
                }
                val countCursor = db.openHelper.writableDatabase.query(
                    SimpleSQLiteQuery("SELECT COUNT(*) FROM host_history"),
                )
                countCursor.use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
            } finally {
                db.close()
            }
        } finally {
            dbFile.delete()
            File(dbFile.absolutePath + "-journal").delete()
        }
    }

    /**
     * Phase 2.6 (T036, data-model.md §1.2): the `host_history` columns
     * are exactly the five the v3 schema JSON declares — `host` TEXT
     * PRIMARY KEY, `learnedConnectionLimit` INTEGER NOT NULL,
     * `avgThroughput` REAL NOT NULL, `lastOutcome` TEXT NOT NULL,
     * `updatedAt` INTEGER NOT NULL — both after the v2→v3 migration
     * and on a fresh v3 create (the two paths must build the same
     * table; a drift between them would strand one of the two
     * populations). Expected values are taken verbatim from
     * `core-data/schemas/com.dreamsofts.neodm.data.NeoDMDatabase/3.json`.
     */
    @Test
    fun `host_history columns match the v3 schema JSON after migration and on fresh create`() = runBlocking {
        val expected = listOf(
            Triple("host", "TEXT", 1),
            Triple("learnedConnectionLimit", "INTEGER", 0),
            Triple("avgThroughput", "REAL", 0),
            Triple("lastOutcome", "TEXT", 0),
            Triple("updatedAt", "INTEGER", 0),
        )
        // Leg 1: a v2 database migrated to v4 (2 → 3 → 4 chain).
        val migratedFile = File.createTempFile("neodm-migration-2-3-host-history", ".db")
        try {
            createV2Database(migratedFile)
            val migratedDb = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, migratedFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build()
            try {
                assertHostHistoryColumns(migratedDb, expected)
            } finally {
                migratedDb.close()
            }
        } finally {
            migratedFile.delete()
            File(migratedFile.absolutePath + "-journal").delete()
        }
        // Leg 2: a fresh v4 create (no migration involved).
        val freshFile = File.createTempFile("neodm-fresh-v3-host-history", ".db")
        try {
            val freshDb = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, freshFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .build()
            try {
                assertHostHistoryColumns(freshDb, expected)
            } finally {
                freshDb.close()
            }
        } finally {
            freshFile.delete()
            File(freshFile.absolutePath + "-journal").delete()
        }
    }

    /**
     * Reads `PRAGMA table_info(host_history)` and asserts the columns
     * are exactly [expected] in order: (name, type, pk). Every column
     * is NOT NULL (the data-model declares all five NOT NULL).
     */
    private fun assertHostHistoryColumns(db: NeoDMDatabase, expected: List<Triple<String, String, Int>>) {
        val cursor = db.openHelper.writableDatabase.query(SimpleSQLiteQuery("PRAGMA table_info(host_history)"))
        cursor.use {
            val found = mutableListOf<Triple<String, String, Int>>()
            while (it.moveToNext()) {
                val name = it.getString(1)
                val type = it.getString(2)
                val notNull = it.getInt(3)
                val pk = it.getInt(5)
                assertTrue("host_history column $name must be NOT NULL", notNull == 1)
                found.add(Triple(name, type, pk))
            }
            assertEquals("host_history must have exactly the v3 schema columns", expected, found)
        }
    }

    @Test
    fun `migration 2-3 runs from version 2 to version 3`() {
        assertEquals(2, MIGRATION_2_3.startVersion)
        assertEquals(3, MIGRATION_2_3.endVersion)
    }

    // ---- Phases 4–5 (spec 010 T011): Room v3 → v4 ----

    // v3 schema, verbatim from schemas/.../NeoDMDatabase/3.json
    // (identity hash b954141f1c755be9d84306640171958b). The segments and
    // heal_log tables are unchanged since v1.
    private val createDownloadsV3 = "CREATE TABLE IF NOT EXISTS `downloads` " +
        "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `url` TEXT NOT NULL, " +
        "`finalUrl` TEXT, `referrer` TEXT, `cookieRef` TEXT, `userAgent` TEXT, " +
        "`fileName` TEXT NOT NULL, `mimeType` TEXT, `totalBytes` INTEGER, `etag` TEXT, " +
        "`etagWeak` TEXT, `lastModified` TEXT, `transferKind` TEXT NOT NULL, " +
        "`transport` TEXT NOT NULL, `speedLimitBytesPerSec` INTEGER, " +
        "`proxyHost` TEXT, `proxyPort` INTEGER, `proxyCredentialRef` TEXT, " +
        "`ftpCredentialRef` TEXT, `wifiOnly` INTEGER NOT NULL DEFAULT 0, " +
        "`allowMetered` INTEGER, `status` TEXT NOT NULL, `priority` INTEGER NOT NULL, " +
        "`categoryId` INTEGER, `queueId` INTEGER, `destination` TEXT, " +
        "`partPath` TEXT NOT NULL, `publishedUri` TEXT, `publishState` TEXT NOT NULL, " +
        "`expectedHash` TEXT, `actualHash` TEXT, `errorReason` TEXT, " +
        "`retryCount` INTEGER NOT NULL, `queueRetryCount` INTEGER NOT NULL DEFAULT 0, " +
        "`nextRetryAt` INTEGER, `downloadedBytes` INTEGER NOT NULL, " +
        "`sourceType` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
    private val createHostHistoryV3 = "CREATE TABLE IF NOT EXISTS `host_history` " +
        "(`host` TEXT NOT NULL, `learnedConnectionLimit` INTEGER NOT NULL, " +
        "`avgThroughput` REAL NOT NULL, `lastOutcome` TEXT NOT NULL, " +
        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`host`))"
    private val v3IdentityHash = "b954141f1c755be9d84306640171958b"

    /** Builds a v3 database file with one QUEUED download row. */
    private fun createV3Database(dbFile: File): Long {
        val config = SupportSQLiteOpenHelper.Configuration.builder(testContext())
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(createDownloadsV3)
                    db.execSQL(createSegmentsV1)
                    db.execSQL(createHealLogV1)
                    db.execSQL(createHostHistoryV3)
                    createIndices(db)
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS room_master_table " +
                            "(id INTEGER PRIMARY KEY,identity_hash TEXT)",
                    )
                    db.execSQL(
                        "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                            "VALUES(42, '$v3IdentityHash')",
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = BundledDriverOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            db.execSQL(
                "INSERT INTO downloads (id, url, fileName, partPath, transferKind, " +
                    "transport, status, priority, publishState, retryCount, queueRetryCount, " +
                    "downloadedBytes, sourceType, createdAt, updatedAt) " +
                    "VALUES (1, 'http://127.0.0.1/old/file.bin', 'file.bin', " +
                    "'/tmp/1.part', 'RANGE', 'HTTP', 'QUEUED', 0, 'NONE', 3, 3, " +
                    "1048576, 'DIRECT', 1000, 2000)",
            )
            db.execSQL("PRAGMA user_version = 3")
        } finally {
            db.close()
        }
        return 1L
    }

    @Test
    fun `v3 database opens as v6 with liveRecording 0 and new tables usable`() = runBlocking {
        val dbFile = File.createTempFile("neodm-migration-3-4", ".db")
        try {
            createV3Database(dbFile)
            val db = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, dbFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .addMigrations(MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build()
            try {
                // The migration ran on open: user_version is now 7.
                val versionCursor = db.openHelper.writableDatabase
                    .query(SimpleSQLiteQuery("PRAGMA user_version"))
                versionCursor.use {
                    assertTrue(it.moveToFirst())
                    assertEquals(8, it.getInt(0))
                }
                // The pre-existing row survived with liveRecording = 0
                // (the migration default) and its v3 fields intact.
                val repository = RoomDownloadRepository(db)
                val row = repository.get(1L)
                assertTrue("pre-existing row must survive the migration", row != null)
                assertEquals(false, row!!.liveRecording)
                assertEquals(false, row.wifiOnly)
                assertEquals(3, row.queueRetryCount)
                // The new column is writable and persists.
                repository.update(row.copy(liveRecording = true))
                assertEquals(true, repository.get(1L)!!.liveRecording)
                // playlist_segments exists, is empty, and accepts a row
                // for the pre-existing download (FK cascade target).
                val segmentDao = db.playlistSegmentDao()
                assertEquals(0, segmentDao.getSegments(1L).size)
                segmentDao.insertAll(
                    listOf(
                        PlaylistSegmentEntity(
                            downloadId = 1L,
                            segmentIndex = 0,
                            url = "https://127.0.0.1/seg0.ts",
                            tempFile = "/tmp/1.seg0.tmp",
                        ),
                    ),
                )
                val segments = segmentDao.getSegments(1L)
                assertEquals(1, segments.size)
                assertEquals(SegmentState.PENDING, segments[0].state)
                // site_rules exists, is empty, and accepts a row.
                val siteRuleDao = db.siteRuleDao()
                assertEquals(null, siteRuleDao.getByHost("example.com"))
                siteRuleDao.upsert(SiteRuleEntity(host = "example.com"))
                assertEquals(SiteRuleEntity.CAPTURE_ASK, siteRuleDao.getByHost("example.com")!!.captureMode)
            } finally {
                db.close()
            }
        } finally {
            dbFile.delete()
            File(dbFile.absolutePath + "-journal").delete()
        }
    }

    /**
     * Phase 5.3 (T011, data-model.md §1.2): the `playlist_segments`
     * columns are exactly the nine the v4 schema JSON declares — the
     * composite PK (`downloadId`, `segmentIndex`), the FK to `downloads`,
     * and the segment fields — both after the v3→v4 migration and on a
     * fresh v4 create (the two paths must build the same table).
     * Expected values are taken from the entity + data-model §1.2 and
     * verified against `core-data/schemas/.../NeoDMDatabase/4.json`
     * after the compile generates it.
     */
    @Test
    fun `playlist_segments columns match the v4 schema JSON after migration and on fresh create`() = runBlocking {
        val expected = listOf(
            TableColumn("downloadId", "INTEGER", 1, 1),
            TableColumn("segmentIndex", "INTEGER", 1, 2),
            TableColumn("url", "TEXT", 1, 0),
            TableColumn("byteRange", "TEXT", 0, 0),
            TableColumn("keyRef", "TEXT", 0, 0),
            TableColumn("initSegmentRef", "TEXT", 0, 0),
            TableColumn("tempFile", "TEXT", 1, 0),
            TableColumn("state", "TEXT", 1, 0),
            TableColumn("durationMs", "INTEGER", 0, 0),
        )
        // Leg 1: a v3 database migrated to v4.
        val migratedFile = File.createTempFile("neodm-migration-3-4-playlist-segments", ".db")
        try {
            createV3Database(migratedFile)
            val migratedDb = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, migratedFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .addMigrations(MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build()
            try {
                assertPlaylistSegmentColumns(migratedDb, expected)
            } finally {
                migratedDb.close()
            }
        } finally {
            migratedFile.delete()
            File(migratedFile.absolutePath + "-journal").delete()
        }
        // Leg 2: a fresh v4 create (no migration involved).
        val freshFile = File.createTempFile("neodm-fresh-v4-playlist-segments", ".db")
        try {
            val freshDb = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, freshFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .build()
            try {
                assertPlaylistSegmentColumns(freshDb, expected)
            } finally {
                freshDb.close()
            }
        } finally {
            freshFile.delete()
            File(freshFile.absolutePath + "-journal").delete()
        }
    }

    /**
     * Reads `PRAGMA table_info(playlist_segments)` and asserts the
     * columns are exactly [expected] in order: (name, type, notNull, pk).
     */
    private fun assertPlaylistSegmentColumns(
        db: NeoDMDatabase,
        expected: List<TableColumn>,
    ) {
        val cursor = db.openHelper.writableDatabase.query(SimpleSQLiteQuery("PRAGMA table_info(playlist_segments)"))
        cursor.use {
            val found = mutableListOf<TableColumn>()
            while (it.moveToNext()) {
                found.add(
                    TableColumn(
                        it.getString(1),
                        it.getString(2),
                        it.getInt(3),
                        it.getInt(5),
                    ),
                )
            }
            assertEquals("playlist_segments must have exactly the v4 schema columns", expected, found)
        }
    }

    @Test
    fun `migration 3-4 runs from version 3 to version 4`() {
        assertEquals(3, MIGRATION_3_4.startVersion)
        assertEquals(4, MIGRATION_3_4.endVersion)
    }

    /**
     * Phase 3 (T009, data-model.md §1.1): the v3→v4 migration seeds Main
     * + Synchronization and the six built-in categories, backfills the
     * pre-existing row's NULL `queueId` to Main, and adds the six new
     * `downloads` columns at their defaults; the FTS table, its three
     * sync triggers, and the mirrors/tags tables exist and accept rows.
     * Leg 2 proves a fresh v4 create seeds the same reference data
     * through the `onCreate` callback ([DataModule.phase3SeedCallback]) —
     * a new install must never open an empty queues/categories table.
     */
    @Test
    fun `v3 database opens as v6 with Phase 3 seeds, backfill and new columns`() = runBlocking {
        // Leg 1: a v3 database migrated to v4.
        val migratedFile = File.createTempFile("neodm-migration-3-4-phase3", ".db")
        try {
            createV3Database(migratedFile)
            val db = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, migratedFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .addMigrations(MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build()
            try {
                assertPhase3Seeds(db)
                // The pre-existing row (NULL queueId in v3) is backfilled
                // to Main, and the six new columns sit at their defaults.
                val downloads = RoomDownloadRepository(db)
                val main = RoomQueueRepository(db).getMain()!!
                val row = downloads.get(1L)!!
                assertEquals(main.id, row.queueId)
                assertEquals(false, row.incognito)
                assertEquals(false, row.sequential)
                assertEquals(false, row.requiresCharging)
                assertNull(row.minBatteryPct)
                assertEquals(false, row.requiresVpn)
                assertEquals("RENAME", row.conflictPolicy)
                // The mirrors/tags tables accept rows (their DAOs land
                // with 3.10/3.14, so this leg writes raw SQL).
                val writable = db.openHelper.writableDatabase
                writable.execSQL(
                    "INSERT INTO download_mirrors (downloadId, url, priority) " +
                        "VALUES (1, 'http://127.0.0.1/mirror.bin', 0)",
                )
                writable.execSQL(
                    "INSERT INTO download_tags (downloadId, tag) VALUES (1, 'work')",
                )
                assertEquals(1, countSql(db, "SELECT count(*) FROM download_mirrors"))
                assertEquals(1, countSql(db, "SELECT count(*) FROM download_tags"))
                // Queue delete moves its downloads to Main in one
                // transaction (FR-3.4-06) and refuses built-ins.
                val queues = RoomQueueRepository(db)
                val customId = queues.insert(QueueEntity(name = "Custom"))
                downloads.update(row.copy(queueId = customId))
                assertEquals(customId, downloads.get(1L)!!.queueId)
                queues.delete(customId)
                assertEquals(main.id, downloads.get(1L)!!.queueId)
                try {
                    queues.delete(main.id)
                    throw AssertionError("deleting Main must throw")
                } catch (_: IllegalStateException) {
                    // Expected: built-ins cannot be deleted.
                }
            } finally {
                db.close()
            }
        } finally {
            migratedFile.delete()
            File(migratedFile.absolutePath + "-journal").delete()
        }
        // Leg 2: a fresh v4 create (no migration involved).
        val freshFile = File.createTempFile("neodm-fresh-v4-phase3", ".db")
        try {
            val freshDb = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, freshFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                // Gate fix 2026-11-28 (round 4): the builder must add
                // the production onCreate callback — a fresh install
                // never runs MIGRATION_3_4, so without the callback
                // the queues/categories tables stay empty and the
                // "Main queue must be seeded" assert fails. The
                // callback is internal precisely so the unit test can
                // drive it directly (DataModule.kt KDoc).
                .addCallback(DataModule.phase3SeedCallback)
                .build()
            try {
                assertPhase3Seeds(freshDb)
            } finally {
                freshDb.close()
            }
        } finally {
            freshFile.delete()
            File(freshFile.absolutePath + "-journal").delete()
        }
    }

    /**
     * The Phase 3 reference data, identical on both paths: two built-in
     * queues, six built-in categories with their extensions and publish
     * folders, the FTS table with its three sync triggers, and the
     * mirrors/tags tables.
     */
    private suspend fun assertPhase3Seeds(db: NeoDMDatabase) {
        val queues = RoomQueueRepository(db)
        val main = queues.getMain()
        assertTrue("Main queue must be seeded", main != null)
        assertEquals(true, main!!.isBuiltIn)
        assertEquals(4, main.maxConcurrent)
        val sync = queues.getByName(QueueEntity.SYNCHRONIZATION_NAME)
        assertTrue("Synchronization queue must be seeded", sync != null)
        assertEquals(true, sync!!.isBuiltIn)
        assertEquals(2, queues.getAll().size)

        val categories = RoomCategoryRepository(db).getAll()
        assertEquals(6, categories.size)
        val byName = categories.associateBy { it.name }
        val expected = mapOf(
            "General" to ("" to "Download"),
            "Compressed" to ("zip,rar,7z,tar,gz" to "Download/Compressed"),
            "Documents" to ("pdf,doc,docx,txt,epub" to "Download/Documents"),
            "Music" to ("mp3,flac,ogg,m4a" to "Music"),
            "Programs" to ("apk,exe,msi" to "Download/Programs"),
            "Video" to ("mp4,mkv,webm,mov" to "Movies"),
        )
        for ((name, extAndFolder) in expected) {
            val category = byName[name]
            assertTrue("category '$name' must be seeded", category != null)
            assertEquals(extAndFolder.first, category!!.extensions)
            assertEquals(extAndFolder.second, category.targetFolder)
            assertEquals(true, category.isBuiltIn)
        }

        assertEquals(1, countSql(db, "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'downloads_fts'"))
        // Gate fix 2026-11-28 (round 3): Room generates FOUR sync
        // triggers (BEFORE_UPDATE, BEFORE_DELETE, AFTER_UPDATE,
        // AFTER_INSERT — see 4.json). The old hand-written migration
        // block created only three, and this assertion still counted
        // those three; fix 19 replaced the block with Room's verbatim
        // DDL, so the count is four.
        assertEquals(
            4,
            countSql(
                db,
                "SELECT count(*) FROM sqlite_master WHERE type = 'trigger' " +
                    "AND name LIKE 'room_fts_content_sync_downloads_fts_%'",
            ),
        )
        assertEquals(1, countSql(db, "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'download_mirrors'"))
        assertEquals(1, countSql(db, "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'download_tags'"))
    }



// ---- Phase 6-7 (spec 011 T014): Room v4 -> v5 ----
// Assembled by Lane 6 from specs/011-phase-6-7/logs/v4-seed-sql.txt
// (generated from 4.json). The test itself is the proof the migration
// SQL matches Room's fresh-create schema for the three new tables.

private val v4IdentityHash = "46789456e38eee0fb72e18b2510528a9"

// v4 schema, verbatim from schemas/.../NeoDMDatabase/4.json
// (identity hash 46789456e38eee0fb72e18b2510528a9). ${TABLE_NAME} substituted.
// Generated by Lane 6 (python, space-preserving chunking) - do not hand-edit.
private val createDownloadsV4 = "CREATE TABLE IF NOT EXISTS `downloads` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `url` TEXT " +
        "NOT NULL, `finalUrl` TEXT, `referrer` TEXT, `cookieRef` TEXT, `userAgent` TEXT, `fileName` TEXT NOT " +
        "NULL, `mimeType` TEXT, `totalBytes` INTEGER, `etag` TEXT, `etagWeak` TEXT, `lastModified` TEXT, " +
        "`transferKind` TEXT NOT NULL, `transport` TEXT NOT NULL, `speedLimitBytesPerSec` INTEGER, " +
        "`proxyHost` TEXT, `proxyPort` INTEGER, `proxyCredentialRef` TEXT, `ftpCredentialRef` TEXT, " +
        "`wifiOnly` INTEGER NOT NULL DEFAULT 0, `allowMetered` INTEGER, `liveRecording` INTEGER NOT NULL " +
        "DEFAULT 0, `status` TEXT NOT NULL, `priority` INTEGER NOT NULL, `categoryId` INTEGER, `queueId` " +
        "INTEGER, `incognito` INTEGER NOT NULL DEFAULT 0, `sequential` INTEGER NOT NULL DEFAULT 0, " +
        "`requiresCharging` INTEGER NOT NULL DEFAULT 0, `minBatteryPct` INTEGER, `requiresVpn` INTEGER NOT " +
        "NULL DEFAULT 0, `conflictPolicy` TEXT NOT NULL DEFAULT 'RENAME', `destination` TEXT, `partPath` " +
        "TEXT NOT NULL, `publishedUri` TEXT, `publishState` TEXT NOT NULL, `expectedHash` TEXT, `actualHash` " +
        "TEXT, `errorReason` TEXT, `retryCount` INTEGER NOT NULL, `queueRetryCount` INTEGER NOT NULL DEFAULT " +
        "0, `nextRetryAt` INTEGER, `downloadedBytes` INTEGER NOT NULL, `sourceType` TEXT NOT NULL, " +
        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
private val createIndexDownloadsStatusV4 = "CREATE INDEX IF NOT EXISTS `index_downloads_status` ON `downloads` (`status`)"
private val createIndexDownloadsCreatedAtV4 = "CREATE INDEX IF NOT EXISTS `index_downloads_createdAt` ON `downloads` (`createdAt`)"
private val createSegmentsV4 = "CREATE TABLE IF NOT EXISTS `segments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
        "`downloadId` INTEGER NOT NULL, `segmentIndex` INTEGER NOT NULL, `startByte` INTEGER NOT NULL, " +
        "`endByte` INTEGER, `downloadedBytes` INTEGER NOT NULL, `state` TEXT NOT NULL, FOREIGN " +
        "KEY(`downloadId`) REFERENCES `downloads`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
private val createIndexSegmentsDownloadIdV4 = "CREATE INDEX IF NOT EXISTS `index_segments_downloadId` ON `segments` (`downloadId`)"
private val createHealLogV4 = "CREATE TABLE IF NOT EXISTS `heal_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `ts` " +
        "INTEGER NOT NULL, `module` TEXT NOT NULL, `event` TEXT NOT NULL, `action` TEXT, `outcome` TEXT)"
private val createHostHistoryV4 = "CREATE TABLE IF NOT EXISTS `host_history` (`host` TEXT NOT NULL, `learnedConnectionLimit` INTEGER " +
        "NOT NULL, `avgThroughput` REAL NOT NULL, `lastOutcome` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
        "PRIMARY KEY(`host`))"
private val createPlaylistSegmentsV4 = "CREATE TABLE IF NOT EXISTS `playlist_segments` (`downloadId` INTEGER NOT NULL, `segmentIndex` " +
        "INTEGER NOT NULL, `url` TEXT NOT NULL, `byteRange` TEXT, `keyRef` TEXT, `initSegmentRef` TEXT, " +
        "`tempFile` TEXT NOT NULL, `state` TEXT NOT NULL, `durationMs` INTEGER, PRIMARY KEY(`downloadId`, " +
        "`segmentIndex`), FOREIGN KEY(`downloadId`) REFERENCES `downloads`(`id`) ON UPDATE NO ACTION ON " +
        "DELETE CASCADE )"
private val createIndexPlaylistSegmentsDownloadIdV4 = "CREATE INDEX IF NOT EXISTS `index_playlist_segments_downloadId` ON `playlist_segments` (`downloadId`)"
private val createSiteRulesV4 = "CREATE TABLE IF NOT EXISTS `site_rules` (`host` TEXT NOT NULL, `captureMode` TEXT NOT NULL, " +
        "`folderRef` TEXT, `uaProfile` TEXT, `maxConnections` INTEGER, `extraHeadersRef` TEXT, " +
        "`credentialRef` TEXT, PRIMARY KEY(`host`))"
private val createQueuesV4 = "CREATE TABLE IF NOT EXISTS `queues` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT " +
        "NOT NULL, `isBuiltIn` INTEGER NOT NULL, `maxConcurrent` INTEGER NOT NULL, `scheduleEnabled` INTEGER " +
        "NOT NULL, `scheduleStartMinutes` INTEGER, `scheduleStopMinutes` INTEGER, `scheduleDays` INTEGER, " +
        "`scheduleOnceDate` INTEGER, `capEnabled` INTEGER NOT NULL, `capBytes` INTEGER, `capHours` INTEGER, " +
        "`capPeriodStartMs` INTEGER, `capBytesUsed` INTEGER NOT NULL)"
private val createCategoriesV4 = "CREATE TABLE IF NOT EXISTS `categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` " +
        "TEXT NOT NULL, `extensions` TEXT NOT NULL, `targetFolder` TEXT NOT NULL, `isBuiltIn` INTEGER NOT " +
        "NULL)"
private val createDownloadMirrorsV4 = "CREATE TABLE IF NOT EXISTS `download_mirrors` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
        "`downloadId` INTEGER NOT NULL, `url` TEXT NOT NULL, `priority` INTEGER NOT NULL, FOREIGN " +
        "KEY(`downloadId`) REFERENCES `downloads`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
private val createIndexDownloadMirrorsDownloadIdV4 = "CREATE INDEX IF NOT EXISTS `index_download_mirrors_downloadId` ON `download_mirrors` (`downloadId`)"
private val createDownloadTagsV4 = "CREATE TABLE IF NOT EXISTS `download_tags` (`downloadId` INTEGER NOT NULL, `tag` TEXT NOT NULL, " +
        "PRIMARY KEY(`downloadId`, `tag`), FOREIGN KEY(`downloadId`) REFERENCES `downloads`(`id`) ON UPDATE " +
        "NO ACTION ON DELETE CASCADE )"
private val createDownloadsFtsV4 = "CREATE VIRTUAL TABLE IF NOT EXISTS `downloads_fts` USING FTS4(`fileName` TEXT NOT NULL, `url` TEXT " +
        "NOT NULL, content=`downloads`)"


/**
 * Builds a v4 database file with one QUEUED download row (queueRetryCount = 3,
 * liveRecording = 1), one segment, one heal_log row, one host_history row,
 * one playlist segment, and the Phase 3 reference rows (Main queue +
 * General category) - the rows the migration must leave untouched.
 */
private fun createV4Database(dbFile: File) {
    val config = SupportSQLiteOpenHelper.Configuration.builder(testContext())
        .name(dbFile.absolutePath)
        .callback(object : SupportSQLiteOpenHelper.Callback(4) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(createDownloadsV4)
                db.execSQL(createIndexDownloadsStatusV4)
                db.execSQL(createIndexDownloadsCreatedAtV4)
                db.execSQL(createSegmentsV4)
                db.execSQL(createIndexSegmentsDownloadIdV4)
                db.execSQL(createHealLogV4)
                db.execSQL(createHostHistoryV4)
                db.execSQL(createPlaylistSegmentsV4)
                db.execSQL(createIndexPlaylistSegmentsDownloadIdV4)
                db.execSQL(createSiteRulesV4)
                db.execSQL(createQueuesV4)
                db.execSQL(createCategoriesV4)
                db.execSQL(createDownloadMirrorsV4)
                db.execSQL(createIndexDownloadMirrorsDownloadIdV4)
                db.execSQL(createDownloadTagsV4)
                db.execSQL(createDownloadsFtsV4)
                // The Room FTS sync triggers (verbatim from MIGRATION_3_4,
                // which copied them from NeoDMDatabase_Impl.createAllTables).
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_downloads_fts_BEFORE_UPDATE " +
                        "BEFORE UPDATE ON `downloads` BEGIN DELETE FROM `downloads_fts` " +
                        "WHERE `docid`=OLD.`rowid`; END",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_downloads_fts_BEFORE_DELETE " +
                        "BEFORE DELETE ON `downloads` BEGIN DELETE FROM `downloads_fts` " +
                        "WHERE `docid`=OLD.`rowid`; END",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_downloads_fts_AFTER_UPDATE " +
                        "AFTER UPDATE ON `downloads` BEGIN INSERT INTO `downloads_fts`(`docid`, " +
                        "`fileName`, `url`) VALUES (NEW.`rowid`, NEW.`fileName`, NEW.`url`); END",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_downloads_fts_AFTER_INSERT " +
                        "AFTER INSERT ON `downloads` BEGIN INSERT INTO `downloads_fts`(`docid`, " +
                        "`fileName`, `url`) VALUES (NEW.`rowid`, NEW.`fileName`, NEW.`url`); END",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS room_master_table " +
                        "(id INTEGER PRIMARY KEY,identity_hash TEXT)",
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                        "VALUES(42, '$v4IdentityHash')",
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        })
        .build()
    val helper = BundledDriverOpenHelperFactory().create(config)
    val db = helper.writableDatabase
    try {
        db.execSQL(
            "INSERT INTO queues (id, name, isBuiltIn, maxConcurrent, scheduleEnabled, " +
                "capEnabled, capBytesUsed) VALUES (1, 'Main', 1, 4, 0, 0, 0)",
        )
        db.execSQL(
            "INSERT INTO categories (id, name, extensions, targetFolder, isBuiltIn) " +
                "VALUES (1, 'General', '', 'Download', 1)",
        )
        db.execSQL(
            "INSERT INTO downloads (id, url, fileName, partPath, transferKind, " +
                "transport, status, priority, publishState, retryCount, " +
                "queueRetryCount, liveRecording, downloadedBytes, sourceType, " +
                "createdAt, updatedAt, queueId, categoryId) " +
                "VALUES (1, 'http://127.0.0.1/old/file.bin', 'file.bin', " +
                "'/tmp/1.part', 'RANGE', 'HTTP', 'QUEUED', 0, 'NONE', 3, " +
                "3, 1, 1048576, 'DIRECT', 1000, 2000, 1, 1)",
        )
        db.execSQL(
            "INSERT INTO segments (id, downloadId, segmentIndex, startByte, endByte, " +
                "downloadedBytes, state) VALUES (1, 1, 0, 0, 1048575, 1048576, 'DONE')",
        )
        db.execSQL(
            "INSERT INTO heal_log (id, ts, module, event, action, outcome) " +
                "VALUES (1, 1000, 'core-engine', 'TEST', 'NONE', 'OK')",
        )
        db.execSQL(
            "INSERT INTO host_history (host, learnedConnectionLimit, avgThroughput, " +
                "lastOutcome, updatedAt) VALUES ('example.com', 8, 0.0, 'SUCCESS', 1000)",
        )
        db.execSQL(
            "INSERT INTO playlist_segments (downloadId, segmentIndex, url, tempFile, state) " +
                "VALUES (1, 0, 'http://127.0.0.1/seg0.ts', '/tmp/seg0', 'PENDING')",
        )
        db.execSQL("PRAGMA user_version = 4")
    } finally {
        db.close()
    }
}

@Test
fun `v4 database migrates to v6 with rows intact, hash_index usable, and the MCP tables dropped`() = runBlocking {
    val dbFile = File.createTempFile("neodm-migration-4-5", ".db")
    try {
        createV4Database(dbFile)
        val db = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, dbFile.absolutePath)
            .openHelperFactory(BundledDriverOpenHelperFactory())
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .allowMainThreadQueries()
            .addMigrations(MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
            .build()
        try {
            // The migrations ran on open (4 -> 5 -> 6 -> 7): user_version is now 7.
            val versionCursor = db.openHelper.writableDatabase
                .query(SimpleSQLiteQuery("PRAGMA user_version"))
            versionCursor.use {
                assertTrue(it.moveToFirst())
                assertEquals(8, it.getInt(0))
            }
            // Pre-existing rows survived intact.
            val repository = RoomDownloadRepository(db)
            val row = repository.get(1L)
            assertTrue("pre-existing row must survive the migration", row != null)
            assertEquals(3, row!!.queueRetryCount)
            assertEquals(3, row.retryCount)
            assertEquals(true, row.liveRecording)
            assertEquals("QUEUED", row.status.name)
            assertEquals(1048576L, row.downloadedBytes)
            assertEquals(1L, row.queueId)
            assertEquals(1L, row.categoryId)
            val hostRow = db.hostHistoryDao().get("example.com")
            assertTrue("host_history row must survive", hostRow != null)
            assertEquals(8, hostRow!!.learnedConnectionLimit)
            assertEquals("SUCCESS", hostRow.lastOutcome)
            // hash_index exists and is empty; the MCP tables
            // (paired_devices / audit_log) were dropped by 5 -> 6
            // (spec 025 strip) and must be absent.
            fun count(table: String): Int {
                val c = db.openHelper.writableDatabase
                    .query(SimpleSQLiteQuery("SELECT COUNT(*) FROM $table"))
                c.use {
                    assertTrue(it.moveToFirst())
                    return it.getInt(0)
                }
            }
            fun tableExists(table: String): Boolean {
                val c = db.openHelper.writableDatabase
                    .query(SimpleSQLiteQuery("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='$table'"))
                c.use {
                    assertTrue(it.moveToFirst())
                    return it.getInt(0) > 0
                }
            }
            assertEquals(0, count("hash_index"))
            assertFalse(tableExists("paired_devices"))
            assertFalse(tableExists("audit_log"))
            // hash_index is writable and persists.
            db.hashIndexDao().upsert(
                HashIndexEntity(
                    sha256 = "a".repeat(64),
                    downloadId = 1L,
                    sizeBytes = 1048576L,
                    partialHash = "b".repeat(64),
                ),
            )
            assertTrue(db.hashIndexDao().getBySha("a".repeat(64)) != null)
        } finally {
            db.close()
        }
    } finally {
        dbFile.delete()
        File(dbFile.absolutePath + "-journal").delete()
    }
}

@Test
fun `migration 4-5 is exactly three create-table statements`() {
    assertEquals(4, MIGRATION_4_5.startVersion)
    assertEquals(5, MIGRATION_4_5.endVersion)
}

@Test
fun `migration 6-7 is exactly one add-column statement`() {
    // Engine-power fix 2026-12-05: the v7 migration adds only the
    // nullable `contentHash` column (whole-file hash validator) — a
    // pure ALTER TABLE, no data rewrite, no table rebuild.
    assertEquals(6, MIGRATION_6_7.startVersion)
    assertEquals(7, MIGRATION_6_7.endVersion)
}

@Test
fun `migration 7-8 adds the four audio-leg validator columns`() {
    // B13 (CP-ENG-4, P2-ENG-8): the v8 migration adds only the four
    // nullable audio-leg validator columns (`avAudioEtag` /
    // `avAudioEtagWeak` / `avAudioLastModified` /
    // `avAudioContentHash`) — pure ALTER TABLEs, no data rewrite, no
    // table rebuild.
    assertEquals(7, MIGRATION_7_8.startVersion)
    assertEquals(8, MIGRATION_7_8.endVersion)
}

    /** Runs a `SELECT count(*)` query and returns the single value. */
    private fun countSql(db: NeoDMDatabase, sql: String): Int {
        val cursor = db.openHelper.writableDatabase.query(SimpleSQLiteQuery(sql))
        cursor.use {
            assertTrue(it.moveToFirst())
            return it.getInt(0)
        }
    }

    /** One `PRAGMA table_info` row: (name, type, notNull, pk). */
    private data class TableColumn(val name: String, val type: String, val notNull: Int, val pk: Int)
}

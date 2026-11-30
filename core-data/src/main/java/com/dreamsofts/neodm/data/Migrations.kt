package com.dreamsofts.neodm.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Room migrations (data-model.md §6, research Decision 11): explicit
 * [Migration] objects only, never a destructive fallback — a user's
 * in-progress downloads must survive an app update.
 *
 * **v1 → v2** (Phase 2.4, FR-011): adds `queueRetryCount` to `downloads`
 * — the queue-level re-try counter. Existing rows default to 0 (no
 * re-tries used), so the migration is a pure `ALTER TABLE`.
 *
 * **v2 → v3** (Phase 2.5–2.13 combined, data-model.md §1): seven new
 * `downloads` columns (`speedLimitBytesPerSec`, `proxyHost`, `proxyPort`,
 * `proxyCredentialRef`, `ftpCredentialRef`, `wifiOnly` DEFAULT 0,
 * `allowMetered` nullable — NULL inherits the global rule) plus the new
 * `host_history` table. Existing rows get NULLs (no cap, no proxy, no
 * credential) and `wifiOnly = 0`, so the migration is a pure `ALTER TABLE`
 * set + one `CREATE TABLE`.
 *
 * `heal_log` is deliberately NOT created here: the table has existed since
 * schema v1 (nullable `action`/`outcome`), and data-model §1.3's "new
 * table" premise is wrong — the entity is unchanged, so the v3 schema's
 * `heal_log` is identical to v2's and no migration step is needed for it.
 * Creating it would crash on every existing database.
 *
 * **v3 → v4** (Phases 4–5, data-model.md §1): the `playlist_segments`
 * table (composite PK `downloadId + segmentIndex`, FK cascade delete)
 * + the `site_rules` table (`host` PK) + one `downloads` column
 * (`liveRecording` INTEGER NOT NULL DEFAULT 0 — 1 = record-until-stop
 * recording of a live playlist, decided before the download starts).
 * Existing rows get `liveRecording = 0` (bounded playlist). The
 * `playlist_segments` FK-child index (`index_playlist_segments_downloadId`)
 * is created here because Room's schema validation requires the migrated
 * schema to match the fresh-create schema exactly, indices included.
 *
 * **v3 → v4, Phase 3 part (T007, spec 009 data-model.md §1):** the same
 * migration also carries the Phase 3 tables — `queues` (seeded Main +
 * Synchronization), `categories` (seeded six built-ins),
 * `download_mirrors`, `download_tags`, the `downloads_fts` FTS4 virtual
 * table (external content `downloads`) + its Room sync triggers — and
 * six new `downloads` columns (`incognito`, `sequential`,
 * `requiresCharging`, `minBatteryPct`, `requiresVpn`, `conflictPolicy`
 * DEFAULT 'RENAME'). Existing rows get `queueId` backfilled to Main
 * (NULL → Main id); `categoryId` NULL stays NULL and reads as General.
 * One migration, sequential by design: the Phases 4–5 part landed first
 * (their lanes ran ahead), the Phase 3 part extends it — there is no
 * second v4 migration and no v5.
 *
 * `site_rules` note: the table's `folderRef` column is the Phases 4–5
 * name (their `SiteRuleEntity`); spec 009's data-model §1.1 calls the
 * same column `folder`. The entity + migration agree, so the column is
 * NOT renamed — lane C's T102 reads `folderRef`.
 *
 * **v4 → v5** (Phases 6–7, spec 011 data-model.md §1, REBASED — the
 * spec's v3→v4 wording is stale, the tree was already v4): three new
 * tables, explicit-only — `hash_index` (6.3, whole-file SHA-256 PK),
 * `paired_devices` (7.5, `dev_<32 hex>` PK, tokenRef alias only),
 * `audit_log` (7.8, autoGenerate id, 500-row ring). No `ALTER TABLE`
 * on existing tables, no data movement, no seeds. Existing tables are
 * untouched.
 */
val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE downloads ADD COLUMN queueRetryCount INTEGER NOT NULL DEFAULT 0",
        )
    }
}

val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN speedLimitBytesPerSec INTEGER")
        db.execSQL("ALTER TABLE downloads ADD COLUMN proxyHost TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN proxyPort INTEGER")
        db.execSQL("ALTER TABLE downloads ADD COLUMN proxyCredentialRef TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN ftpCredentialRef TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN wifiOnly INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN allowMetered INTEGER")
        db.execSQL(
            "CREATE TABLE `host_history` (" +
                "`host` TEXT NOT NULL, " +
                "`learnedConnectionLimit` INTEGER NOT NULL, " +
                "`avgThroughput` REAL NOT NULL, " +
                "`lastOutcome` TEXT NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`host`))",
        )
    }
}

val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `playlist_segments` (" +
                "`downloadId` INTEGER NOT NULL, " +
                "`segmentIndex` INTEGER NOT NULL, " +
                "`url` TEXT NOT NULL, " +
                "`byteRange` TEXT, " +
                "`keyRef` TEXT, " +
                "`initSegmentRef` TEXT, " +
                "`tempFile` TEXT NOT NULL, " +
                "`state` TEXT NOT NULL, " +
                "`durationMs` INTEGER, " +
                "PRIMARY KEY(`downloadId`, `segmentIndex`), " +
                "FOREIGN KEY(`downloadId`) REFERENCES `downloads`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_playlist_segments_downloadId` " +
                "ON `playlist_segments` (`downloadId`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `site_rules` (" +
                "`host` TEXT NOT NULL, " +
                "`captureMode` TEXT NOT NULL, " +
                "`folderRef` TEXT, " +
                "`uaProfile` TEXT, " +
                "`maxConnections` INTEGER, " +
                "`extraHeadersRef` TEXT, " +
                "`credentialRef` TEXT, " +
                "PRIMARY KEY(`host`))",
        )
        db.execSQL("ALTER TABLE downloads ADD COLUMN liveRecording INTEGER NOT NULL DEFAULT 0")
        // ---- Phase 3 part (T007, spec 009 data-model.md §1) ----
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `queues` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, " +
                "`isBuiltIn` INTEGER NOT NULL DEFAULT 0, " +
                "`maxConcurrent` INTEGER NOT NULL DEFAULT 4, " +
                "`scheduleEnabled` INTEGER NOT NULL DEFAULT 0, " +
                "`scheduleStartMinutes` INTEGER, " +
                "`scheduleStopMinutes` INTEGER, " +
                "`scheduleDays` INTEGER, " +
                "`scheduleOnceDate` INTEGER, " +
                "`capEnabled` INTEGER NOT NULL DEFAULT 0, " +
                "`capBytes` INTEGER, " +
                "`capHours` INTEGER, " +
                "`capPeriodStartMs` INTEGER, " +
                "`capBytesUsed` INTEGER NOT NULL DEFAULT 0)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `categories` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, " +
                "`extensions` TEXT NOT NULL, " +
                "`targetFolder` TEXT NOT NULL, " +
                "`isBuiltIn` INTEGER NOT NULL DEFAULT 0)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `download_mirrors` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`downloadId` INTEGER NOT NULL, " +
                "`url` TEXT NOT NULL, " +
                "`priority` INTEGER NOT NULL, " +
                "FOREIGN KEY(`downloadId`) REFERENCES `downloads`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_download_mirrors_downloadId` " +
                "ON `download_mirrors` (`downloadId`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `download_tags` (" +
                "`downloadId` INTEGER NOT NULL, " +
                "`tag` TEXT NOT NULL, " +
                "PRIMARY KEY(`downloadId`, `tag`), " +
                "FOREIGN KEY(`downloadId`) REFERENCES `downloads`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        // FTS4 external-content index over `downloads` (fileName, url).
        // Gate fix 2026-11-28: the previous hand-written block was
        // wrong in two ways and broke EVERY v3→v4 migration
        // (MigrationTest 6/6 failed at Migrations.kt:173): (1) it
        // added `content_rowid=`id`` — an FTS5-only option, FTS4
        // rejects it with "unrecognized parameter"; (2) its three
        // triggers were named/defined differently from Room's four
        // (`..._insert/_delete/_update` with the special-'delete'
        // INSERT form vs Room's BEFORE/AFTER set), which the
        // post-migration schema validation against 4.json would
        // reject next. Rule: the FTS DDL below is copied VERBATIM
        // from the generated `NeoDMDatabase_Impl` (createAllTables)
        // — never hand-write FTS SQL; if Room regenerates it, copy
        // the new text here.
        db.execSQL(
            "CREATE VIRTUAL TABLE IF NOT EXISTS `downloads_fts` USING FTS4(" +
                "`fileName` TEXT NOT NULL, `url` TEXT NOT NULL, content=`downloads`)",
        )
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
        db.execSQL("ALTER TABLE downloads ADD COLUMN incognito INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN sequential INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN requiresCharging INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN minBatteryPct INTEGER")
        db.execSQL("ALTER TABLE downloads ADD COLUMN requiresVpn INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN conflictPolicy TEXT NOT NULL DEFAULT 'RENAME'")
        // Seeds: Main + Synchronization queues, then the six built-in
        // categories (data-model.md §1.1). Shared with the fresh-create
        // callback ([seedPhase3ReferenceData]) so a new install gets
        // exactly the same reference data as a migrated database.
        seedPhase3ReferenceData(db)
        db.execSQL(
            "UPDATE downloads SET queueId = " +
                "(SELECT id FROM queues WHERE name = 'Main') WHERE queueId IS NULL",
        )
    }
}

/**
 * Phase 6–7 (spec 011, T012, REBASED v4→v5 — see the file KDoc): three
 * new tables, explicit-only. No `ALTER TABLE` on existing tables, no
 * data movement, no seeds. The SQL must match Room's fresh-create
 * schema for the three entities exactly (verified by the T014
 * migration test, which opens a migrated v4 database and lets Room
 * validate it against the entities).
 */
val MIGRATION_4_5: Migration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `hash_index` (" +
                "`sha256` TEXT NOT NULL, " +
                "`downloadId` INTEGER NOT NULL, " +
                "`sizeBytes` INTEGER NOT NULL, " +
                "`partialHash` TEXT NOT NULL, " +
                "PRIMARY KEY(`sha256`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `paired_devices` (" +
                "`id` TEXT NOT NULL, " +
                "`displayName` TEXT NOT NULL, " +
                "`tokenRef` TEXT NOT NULL, " +
                "`transport` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, " +
                "`lastSeenAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`id`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `audit_log` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`ts` INTEGER NOT NULL, " +
                "`callerId` TEXT NOT NULL, " +
                "`tool` TEXT NOT NULL, " +
                "`argsRedacted` TEXT NOT NULL, " +
                "`outcome` TEXT NOT NULL)",
        )
    }
}

/**
 * Phase 3 reference-data seeds (T009): the two built-in queues and the
 * six built-in categories (data-model.md §1.1). Main is inserted first,
 * so the migration's backfill resolves it by name, never by a hardcoded
 * id. Used by [MIGRATION_3_4] AND by the fresh-create callback in
 * [DataModule] — one function, so the two paths can never drift apart.
 * `INSERT OR IGNORE` keeps it safe if it ever runs twice.
 */
internal fun seedPhase3ReferenceData(db: SupportSQLiteDatabase) {
    db.execSQL(
        "INSERT OR IGNORE INTO queues (name, isBuiltIn, maxConcurrent, scheduleEnabled, " +
            "capEnabled, capBytesUsed) VALUES ('Main', 1, 4, 0, 0, 0)",
    )
    db.execSQL(
        "INSERT OR IGNORE INTO queues (name, isBuiltIn, maxConcurrent, scheduleEnabled, " +
            "capEnabled, capBytesUsed) VALUES ('Synchronization', 1, 4, 0, 0, 0)",
    )
    db.execSQL(
        "INSERT OR IGNORE INTO categories (name, extensions, targetFolder, isBuiltIn) " +
            "VALUES ('General', '', 'Download', 1)",
    )
    db.execSQL(
        "INSERT OR IGNORE INTO categories (name, extensions, targetFolder, isBuiltIn) " +
            "VALUES ('Compressed', 'zip,rar,7z,tar,gz', 'Download/Compressed', 1)",
    )
    db.execSQL(
        "INSERT OR IGNORE INTO categories (name, extensions, targetFolder, isBuiltIn) " +
            "VALUES ('Documents', 'pdf,doc,docx,txt,epub', 'Download/Documents', 1)",
    )
    db.execSQL(
        "INSERT OR IGNORE INTO categories (name, extensions, targetFolder, isBuiltIn) " +
            "VALUES ('Music', 'mp3,flac,ogg,m4a', 'Music', 1)",
    )
    db.execSQL(
        "INSERT OR IGNORE INTO categories (name, extensions, targetFolder, isBuiltIn) " +
            "VALUES ('Programs', 'apk,exe,msi', 'Download/Programs', 1)",
    )
    db.execSQL(
        "INSERT OR IGNORE INTO categories (name, extensions, targetFolder, isBuiltIn) " +
            "VALUES ('Video', 'mp4,mkv,webm,mov', 'Movies', 1)",
    )
}

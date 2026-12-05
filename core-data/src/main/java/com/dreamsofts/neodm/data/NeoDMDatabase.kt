package com.dreamsofts.neodm.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

/** Room type converters: enums are stored as their names (data-model.md). */
class Converters {
    @TypeConverter
    fun fromStatus(value: DownloadStatus): String = value.name

    @TypeConverter
    fun toStatus(value: String): DownloadStatus = DownloadStatus.valueOf(value)

    @TypeConverter
    fun fromTransferKind(value: TransferKind): String = value.name

    @TypeConverter
    fun toTransferKind(value: String): TransferKind = TransferKind.valueOf(value)

    @TypeConverter
    fun fromTransport(value: Transport): String = value.name

    @TypeConverter
    fun toTransport(value: String): Transport = Transport.valueOf(value)

    @TypeConverter
    fun fromPublishState(value: PublishState): String = value.name

    @TypeConverter
    fun toPublishState(value: String): PublishState = PublishState.valueOf(value)

    @TypeConverter
    fun fromSegmentState(value: SegmentState): String = value.name

    @TypeConverter
    fun toSegmentState(value: String): SegmentState = SegmentState.valueOf(value)

    @TypeConverter
    fun fromSourceType(value: SourceType): String = value.name

    @TypeConverter
    fun toSourceType(value: String): SourceType = SourceType.valueOf(value)
}

/**
 * Room database, schema **v4** — v3 plus the Phases 4–5 changes: the
 * `playlist_segments` table, the `site_rules` table, and the `downloads`
 * `liveRecording` column — plus the Phase 3 changes (T007): the `queues`,
 * `categories`, `download_mirrors`, `download_tags` tables, the
 * `downloads_fts` FTS4 index, and six new `downloads` columns. One
 * migration (`MIGRATION_3_4`), sequential by design. `exportSchema =
 * true`; the schema JSON is committed under `core-data/schemas/`.
 *
 * Note: `heal_log` is NOT a v3 addition — the table has existed since
 * schema v1 (nullable `action`/`outcome`). Data-model §1.3 calls it new,
 * but the code predates the spec; the entity is unchanged, so the
 * migration does not touch it.
 */
@Database(
    entities = [DownloadEntity::class, SegmentEntity::class, HealLogEntity::class, HostHistoryEntity::class, PlaylistSegmentEntity::class, SiteRuleEntity::class, QueueEntity::class, CategoryEntity::class, DownloadMirrorEntity::class, DownloadTagEntity::class, DownloadsFtsEntity::class, HashIndexEntity::class, ResumeRecord::class, DownloadScheduleEntity::class],
    version = 7,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class NeoDMDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun segmentDao(): SegmentDao
    abstract fun healLogDao(): HealLogDao
    abstract fun hostHistoryDao(): HostHistoryDao
    abstract fun playlistSegmentDao(): PlaylistSegmentDao
    abstract fun siteRuleDao(): SiteRuleDao
    /** Phase 3.4 (T007/T009): the `queues` table. */
    abstract fun queueDao(): QueueDao
    /** Phase 3.2 (T007/T009): the `categories` table. */
    abstract fun categoryDao(): CategoryDao
    /**
     * Phase 3.5 (T044, lane C): the cap columns of the `queues` table.
     * The accessor lives here because the DAO queries the table this
     * migration creates; the store wiring is lane C's.
     */
    abstract fun queueCapDao(): QueueCapDao

    /** Phase 3.10 (T070): the FTS search DAO over `downloads_fts`. */
    abstract fun ftsDao(): FtsDao

    /** Phase 3.14 (T100): the alternate-URL rows for one download. */
    abstract fun downloadMirrorDao(): DownloadMirrorDao

    /** Phase 6.3 (T009): the whole-file hash index. */
    abstract fun hashIndexDao(): HashIndexDao

    /** Spec 025 G2 (§26): the persisted `Resume` records. */
    abstract fun resumeDao(): ResumeDao

    /** Spec 025 G2 (§11): the per-download + global schedules. */
    abstract fun downloadScheduleDao(): DownloadScheduleDao
}

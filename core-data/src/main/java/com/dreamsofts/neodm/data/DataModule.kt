package com.dreamsofts.neodm.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.dreamsofts.neodm.runtime.CredentialStore
import com.dreamsofts.neodm.runtime.HealLogSink
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Singleton

/**
 * Hilt bindings for `:core-data` (Phase 1.2): the Room v1 database, its
 * DAOs, the repository (single source of truth, FR-014), and the Room-backed
 * [HealLogSink] for `:core-runtime`'s [com.dreamsofts.neodm.runtime.HealLog].
 * Replaces the Phase 0 placeholder object (T011).
 */
@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    /** Package marker for the module shell. */
    const val MODULE_NAME: String = "core-data"

    /**
     * Phase 2.3 (contract §1.2, research Decision 1): `PRAGMA synchronous
     * = FULL` on every Room connection. Room runs WAL + `synchronous =
     * NORMAL` by default on non-low-RAM devices, so a checkpoint commit
     * survives a process kill but can roll back on power loss — the FR-005
     * one-interval bound does not hold without this. `synchronous` is a
     * per-connection setting, not persisted in the file, so `onOpen` —
     * which runs every time the database opens — is the correct place.
     * `internal` so the unit test can drive the callback directly.
     */
    internal val synchronousFullCallback = object : RoomDatabase.Callback() {
        override fun onOpen(db: SupportSQLiteDatabase) {
            db.execSQL("PRAGMA synchronous = FULL")
        }
    }

    /**
     * Phase 3 (T009): a fresh install never runs [MIGRATION_3_4], so
     * its `queues`/`categories` tables would be empty — no Main queue,
     * no built-in categories. `onCreate` seeds exactly the same
     * reference data the migration inserts, through the shared
     * [seedPhase3ReferenceData], so the two paths can never drift.
     * `internal` so the unit test can drive the callback directly.
     */
    internal val phase3SeedCallback = object : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            seedPhase3ReferenceData(db)
        }
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): NeoDMDatabase =
        Room.databaseBuilder(context, NeoDMDatabase::class.java, "neodm.db")
            .addCallback(synchronousFullCallback)
            .addCallback(phase3SeedCallback)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
            .build()

    @Provides
    fun provideDownloadDao(db: NeoDMDatabase): DownloadDao = db.downloadDao()

    @Provides
    fun provideSegmentDao(db: NeoDMDatabase): SegmentDao = db.segmentDao()

    @Provides
    fun provideHealLogDao(db: NeoDMDatabase): HealLogDao = db.healLogDao()

    /** Phase 3.10 (T070): the FTS search DAO over `downloads_fts`. */
    @Provides
    fun provideFtsDao(db: NeoDMDatabase): FtsDao = db.ftsDao()

    /** Phase 3.14 (T100): the alternate-URL rows for one download. */
    @Provides
    fun provideDownloadMirrorDao(db: NeoDMDatabase): DownloadMirrorDao = db.downloadMirrorDao()

    /** Phase 3.14 (T102): the per-site rules table. */
    @Provides
    fun provideSiteRuleDao(db: NeoDMDatabase): SiteRuleDao = db.siteRuleDao()

    @Provides
    @Singleton
    fun provideRepository(db: NeoDMDatabase): DownloadRepository =
        RoomDownloadRepository(db)

    @Provides
    fun provideQueueDao(db: NeoDMDatabase): QueueDao = db.queueDao()

    @Provides
    fun provideCategoryDao(db: NeoDMDatabase): CategoryDao = db.categoryDao()

    /** Spec 025 G2 (§26): the persisted `Resume` records. */
    @Provides
    fun provideResumeDao(db: NeoDMDatabase): ResumeDao = db.resumeDao()

    /** Spec 025 G2 (§11): the per-download + global schedules. */
    @Provides
    fun provideDownloadScheduleDao(db: NeoDMDatabase): DownloadScheduleDao =
        db.downloadScheduleDao()

    /** Phase 3.4 (T009): queues repository (single source of truth, FR-014). */
    @Provides
    @Singleton
    fun provideQueueRepository(db: NeoDMDatabase): QueueRepository =
        RoomQueueRepository(db)

    /** Phase 3.2 (T009): categories repository (single source of truth, FR-014). */
    @Provides
    @Singleton
    fun provideCategoryRepository(db: NeoDMDatabase): CategoryRepository =
        RoomCategoryRepository(db)

    /**
     * Engine-settings DataStore (T006, FR-020): Preferences file
     * `neodm_settings` under `filesDir/datastore/`. One instance per
     * process — the engine and Settings share it through [EngineSettings].
     */
    @Provides
    @Singleton
    fun provideEngineSettingsDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile("neodm_settings") },
        )

    @Provides
    @Singleton
    fun provideEngineSettings(dataStore: DataStore<Preferences>): EngineSettings =
        DataStoreEngineSettings(dataStore)

    /**
     * Spec 025 Batch F (UX-28): the HLS AES key store, backed by the
     * same `neodm_settings` DataStore as the engine settings (one
     * string key — no Room migration, no new file).
     */
    @Provides
    @Singleton
    fun provideHlsAesKeyStore(dataStore: DataStore<Preferences>): HlsAesKeyStore =
        DataStoreHlsAesKeyStore(dataStore)

    /**
     * Room-backed heal-log sink: writes go through [HealLogDao.insertAndPrune],
     * so the ring buffer stays bounded at the newest 500 rows.
     */
    @Provides
    @Singleton
    fun provideHealLogSink(dao: HealLogDao): HealLogSink =
        HealLogSink { module, event, action, outcome ->
            dao.insertAndPrune(
                HealLogEntity(
                    ts = System.currentTimeMillis(),
                    module = module,
                    event = event,
                    action = action,
                    outcome = outcome,
                ),
            )
        }

    /**
     * Production credential store (Phase 3.6, FR-3.6-05/06/07, T052):
     * Keystore AES/GCM master key + Tink AEAD, encrypted blob in its own
     * DataStore file (`neodm_credentials` — separate from settings, so a
     * settings clear never wipes credentials). This binding fills
     * `EngineModule`'s `Optional<CredentialStore>`, so the FTP/FTPS
     * transports and the proxy authenticator resolve through it (2.9/2.10
     * `resolve` paths); before this binding they were anonymous-only.
     */
    @Provides
    @Singleton
    fun provideCredentialStore(@ApplicationContext context: Context): CredentialStore {
        val dataStore = PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile("neodm_credentials") },
        )
        return KeystoreTinkCredentialStore(dataStore, androidKeystoreMasterKey())
    }

    /**
     * The master key: an AES key in the Android Keystore, created once
     * and reused. No user authentication is required (the key is not
     * auth-bound), so it is available at app start even on a locked
     * device. If the Keystore itself is unavailable the store cannot
     * be built — that fails fast here, never silently anonymous.
     */
    private fun androidKeystoreMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(MASTER_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                MASTER_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private const val MASTER_KEY_ALIAS: String = "neodm-cred-master"
}

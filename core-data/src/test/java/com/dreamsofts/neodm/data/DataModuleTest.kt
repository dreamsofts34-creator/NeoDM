package com.dreamsofts.neodm.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DataModuleTest {
    @Test
    fun moduleNameIsCoreData() {
        assertEquals("core-data", DataModule.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.data", DataModule::class.java.packageName)
    }

    /**
     * Phase 2.3 (T010, contract §1.2): the `RoomDatabase.Callback.onOpen`
     * executes exactly `PRAGMA synchronous = FULL` — a recording
     * `SupportSQLiteDatabase` asserts the exact statement.
     */
    @Test
    fun `onOpen executes PRAGMA synchronous equals FULL`() {
        val calls = mutableListOf<String>()
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    calls.add(args?.firstOrNull() as? String ?: "")
                    null
                }
                "close" -> null
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as SupportSQLiteDatabase
        DataModule.synchronousFullCallback.onOpen(db)
        assertEquals(listOf("PRAGMA synchronous = FULL"), calls)
    }

    /**
     * Phase 2.3 (T003, research Decision 1 verification note): the
     * bundled JVM test driver accepts `PRAGMA synchronous = FULL` via
     * `execSQL` — a real Room database built with the callback reports
     * synchronous = 2 (FULL) afterwards. If this ever fails, the
     * callback test above is the recording-fake fallback and the gap
     * must be recorded in the proof, never silently skipped.
     */
    @Test
    fun `bundled driver accepts PRAGMA synchronous equals FULL and reports FULL afterwards`() =
        runBlocking {
            val dbFile = File.createTempFile("neodm-full-pragma", ".db")
            val context = object : android.content.ContextWrapper(null) {
                override fun getApplicationContext(): android.content.Context = this
                override fun getSystemService(name: String): Any? = null
            }
            val db = Room.databaseBuilder(context, NeoDMDatabase::class.java, dbFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .addCallback(DataModule.synchronousFullCallback)
                .build()
            try {
                // Opening the database runs onOpen (the FULL callback).
                val cursor = db.openHelper.writableDatabase
                    .query(SimpleSQLiteQuery("PRAGMA synchronous"))
                cursor.use {
                    assertTrue("PRAGMA synchronous must return a row", it.moveToFirst())
                    assertEquals("synchronous must be 2 (FULL) after onOpen", 2, it.getInt(0))
                }
            } finally {
                db.close()
                dbFile.delete()
                File(dbFile.absolutePath + "-journal").delete()
            }
        }

    /**
     * T004 (FR-020): the "many connections" toggle defaults to false when
     * unset and persists across a settings-instance restart — proven with
     * a real Preferences DataStore on a temp file (no fake): a second
     * settings instance over the same file must read back the value the
     * first instance wrote.
     */
    @Test
    fun `manyConnections defaults false and persists across a settings restart`() =
        runBlocking {
            val dir = Files.createTempDirectory("neodm-settings-test").toFile()
            try {
                val file = File(dir, "neodm_settings.preferences_pb")
                val scope1 = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val settings1 = DataStoreEngineSettings(
                    PreferenceDataStoreFactory.create(scope = scope1, produceFile = { file }),
                )
                assertFalse(settings1.manyConnections.first())
                settings1.setManyConnections(true)
                assertTrue(settings1.manyConnections.first())
                // cancel() is async: join the scope so the first
                // DataStore's file lock is actually released before a
                // second DataStore opens the same file, or the open
                // races and throws "multiple DataStores active".
                scope1.cancel()
                scope1.coroutineContext[Job]?.join()

                val scope2 = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val settings2 = DataStoreEngineSettings(
                    PreferenceDataStoreFactory.create(scope = scope2, produceFile = { file }),
                )
                assertTrue(settings2.manyConnections.first())
                scope2.cancel()
            } finally {
                dir.deleteRecursively()
            }
        }

    /**
     * Beta (spec 014, Settings lane): the 7 new keys read their
     * defaults from a fresh empty DataStore — dual ON, warn ON,
     * stop-on-roaming ON, ask-before-remove ON, no daily cap (null),
     * 0 bytes used today, no date — and a set value round-trips.
     * Same real-DataStore pattern as the tests above (no fake).
     */
    @Test
    fun `beta settings keys read their defaults and round-trip`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-settings-beta-test").toFile()
        try {
            val file = File(dir, "neodm_settings.preferences_pb")
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            val settings = DataStoreEngineSettings(
                PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }),
            )
            // Defaults.
            assertTrue(settings.warnBeforeData.first())
            assertTrue(settings.stopOnRoaming.first())
            assertTrue(settings.askBeforeRemove.first())
            // Sim run 1 (S12): Wi-Fi-only defaults ON (the owner's
            // standing decision keeps the rule) — it must agree with
            // NeoState.pauseOnMobile's default (true).
            assertTrue(settings.wifiOnlyGlobal.first())
            // Spec 023 (B-05): search suggestions default ON (Chrome parity).
            assertTrue(settings.searchSuggestEnabled.first())
            assertNull(settings.dailyMobileDataCapBytes.first())
            assertEquals(0L, settings.dailyMobileBytesUsed.first())
            assertNull(settings.dailyMobileBytesDate.first())
            // Round-trip.
            settings.setSearchSuggestEnabled(false)
            assertFalse(settings.searchSuggestEnabled.first())
            settings.setSearchSuggestEnabled(true)
            assertTrue(settings.searchSuggestEnabled.first())
            settings.setWarnBeforeData(false)
            assertFalse(settings.warnBeforeData.first())
            settings.setStopOnRoaming(false)
            assertFalse(settings.stopOnRoaming.first())
            settings.setAskBeforeRemove(false)
            assertFalse(settings.askBeforeRemove.first())
            settings.setDailyMobileDataCapBytes(2L * 1024L * 1024L * 1024L)
            assertEquals(2L * 1024L * 1024L * 1024L, settings.dailyMobileDataCapBytes.first())
            // A zero cap clears it (null = no cap).
            settings.setDailyMobileDataCapBytes(0L)
            assertNull(settings.dailyMobileDataCapBytes.first())
            settings.setDailyMobileBytesUsed(123_456L)
            assertEquals(123_456L, settings.dailyMobileBytesUsed.first())
            settings.setDailyMobileBytesDate("2026-11-30")
            assertEquals("2026-11-30", settings.dailyMobileBytesDate.first())
            scope.cancel()
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * B20 (CP-BRW-4, P1-BRW-7): `mostVisitedEnabled` defaults to
     * true (Chrome parity) and persists across a settings-instance
     * restart — proven with a real Preferences DataStore on a temp
     * file (no fake): a second settings instance over the same file
     * must read back the value the first instance wrote.
     */
    @Test
    fun `mostVisitedEnabled defaults true and persists across a settings restart`() =
        runBlocking {
            val dir = Files.createTempDirectory("neodm-settings-mostvisited-test").toFile()
            try {
                val file = File(dir, "neodm_settings.preferences_pb")
                val scope1 = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val settings1 = DataStoreEngineSettings(
                    PreferenceDataStoreFactory.create(scope = scope1, produceFile = { file }),
                )
                assertTrue(settings1.mostVisitedEnabled.first())
                settings1.setMostVisitedEnabled(false)
                assertFalse(settings1.mostVisitedEnabled.first())
                // cancel() is async: join the scope so the first
                // DataStore's file lock is actually released before a
                // second DataStore opens the same file, or the open
                // races and throws "multiple DataStores active".
                scope1.cancel()
                scope1.coroutineContext[Job]?.join()

                val scope2 = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val settings2 = DataStoreEngineSettings(
                    PreferenceDataStoreFactory.create(scope = scope2, produceFile = { file }),
                )
                assertFalse(settings2.mostVisitedEnabled.first())
                scope2.cancel()
            } finally {
                dir.deleteRecursively()
            }
        }

    /**
     * Spec 025 H (§12): restore-tabs defaults ON (1DM's
     * `restoreLostTabs`) and round-trips — the same real-DataStore
     * pattern as the tests above (no fake).
     */
    @Test
    fun `restoreTabsOnStartup defaults true and round-trips`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-settings-restore-test").toFile()
        try {
            val file = File(dir, "neodm_settings.preferences_pb")
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            val settings = DataStoreEngineSettings(
                PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }),
            )
            assertTrue(settings.restoreTabsOnStartup.first())
            settings.setRestoreTabsOnStartup(false)
            assertFalse(settings.restoreTabsOnStartup.first())
            settings.setRestoreTabsOnStartup(true)
            assertTrue(settings.restoreTabsOnStartup.first())
            scope.cancel()
        } finally {
            dir.deleteRecursively()
        }
    }
}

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
     * Phase 6-7 (spec 011 T015/T017, SC-6.0): the 6 new keys + the
     * NIA toggle read their defaults from a fresh empty DataStore —
     * a missing `nia_enabled` key reads as OFF, `mcp_enabled` OFF,
     * `mcp_auto_off_minutes` 30, all three AI-permission toggles OFF,
     * `mcp_last_pairing_at` null. Same real-DataStore pattern as the
     * T004 test above (no fake).
     */
    @Test
    fun `phase 6-7 keys read their defaults from an empty DataStore`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-settings-67-test").toFile()
        try {
            val file = File(dir, "neodm_settings.preferences_pb")
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            val settings = DataStoreEngineSettings(
                PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }),
            )
            assertFalse(settings.niaEnabled.first())
            assertFalse(settings.mcpEnabled.first())
            assertEquals(30, settings.mcpAutoOffMinutes.first())
            assertFalse(settings.aiPermDownloads.first())
            assertFalse(settings.aiPermQueue.first())
            assertFalse(settings.aiPermBrowser.first())
            assertNull(settings.mcpLastPairingAt.first())
            scope.cancel()
        } finally {
            dir.deleteRecursively()
        }
    }
}

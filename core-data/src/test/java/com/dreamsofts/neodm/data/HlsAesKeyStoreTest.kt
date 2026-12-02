package com.dreamsofts.neodm.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HLS AES key store tests (spec 025 Batch F, UX-28): the
 * DataStore-backed key list — a real Preferences DataStore on a
 * temp file (the same pattern as DataModuleTest, no fake).
 */
class HlsAesKeyStoreTest {

    private fun keyBase64(size: Int = 16): String =
        Base64.getEncoder().encodeToString(ByteArray(size) { it.toByte() })

    private fun ivBase64(size: Int = 16): String =
        Base64.getEncoder().encodeToString(ByteArray(size) { (it + 1).toByte() })

    private fun store(): Pair<DataStoreHlsAesKeyStore, CoroutineScope> {
        val dir = Files.createTempDirectory("neodm-hls-keys-test").toFile()
        val file = File(dir, "neodm_settings.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val dataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        return DataStoreHlsAesKeyStore(dataStore) to scope
    }

    @Test
    fun putKeyStoresAndKeyForReadsIt() = runBlocking {
        val (store, scope) = store()
        try {
            val entry = HlsAesKey("https://keys.example.com/k1", keyBase64(), ivBase64(), 1000L)
            assertTrue(store.putKey(entry))
            val read = store.keyFor("https://keys.example.com/k1")
            assertEquals(entry.keyBase64, read?.keyBase64)
            assertEquals(entry.ivBase64, read?.ivBase64)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun putKeyRejectsShortKey() = runBlocking {
        val (store, scope) = store()
        try {
            val entry = HlsAesKey("https://keys.example.com/k1", keyBase64(15), ivBase64(), 1000L)
            assertFalse(store.putKey(entry))
            assertNull(store.keyFor("https://keys.example.com/k1"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun putKeyRejectsBadIv() = runBlocking {
        val (store, scope) = store()
        try {
            val entry = HlsAesKey("https://keys.example.com/k1", keyBase64(), ivBase64(8), 1000L)
            assertFalse(store.putKey(entry))
            assertNull(store.keyFor("https://keys.example.com/k1"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun putKeyAcceptsNullIv() = runBlocking {
        val (store, scope) = store()
        try {
            val entry = HlsAesKey("https://keys.example.com/k1", keyBase64(), null, 1000L)
            assertTrue(store.putKey(entry))
            assertNull(store.keyFor("https://keys.example.com/k1")?.ivBase64)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun putKeyOverwritesSameUri() = runBlocking {
        val (store, scope) = store()
        try {
            val first = HlsAesKey("https://keys.example.com/k1", keyBase64(), ivBase64(), 1000L)
            val second = HlsAesKey("https://keys.example.com/k1", keyBase64(), null, 2000L)
            assertTrue(store.putKey(first))
            assertTrue(store.putKey(second))
            assertEquals(1, store.allKeys().size)
            assertEquals(2000L, store.allKeys().single().updatedAt)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun removeKeyRemoves() = runBlocking {
        val (store, scope) = store()
        try {
            store.putKey(HlsAesKey("https://keys.example.com/k1", keyBase64(), null, 1000L))
            store.removeKey("https://keys.example.com/k1")
            assertTrue(store.allKeys().isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun allKeysNewestFirst() = runBlocking {
        val (store, scope) = store()
        try {
            store.putKey(HlsAesKey("https://keys.example.com/k1", keyBase64(), null, 1000L))
            store.putKey(HlsAesKey("https://keys.example.com/k2", keyBase64(), null, 3000L))
            store.putKey(HlsAesKey("https://keys.example.com/k3", keyBase64(), null, 2000L))
            val uris = store.allKeys().map { it.keyUri }
            assertEquals(
                listOf("https://keys.example.com/k2", "https://keys.example.com/k3", "https://keys.example.com/k1"),
                uris,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun clearRemovesAll() = runBlocking {
        val (store, scope) = store()
        try {
            store.putKey(HlsAesKey("https://keys.example.com/k1", keyBase64(), null, 1000L))
            store.clear()
            assertTrue(store.allKeys().isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun malformedLinesAreSkipped() = runBlocking {
        val dir = Files.createTempDirectory("neodm-hls-keys-malformed-test").toFile()
        val file = File(dir, "neodm_settings.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
            dataStore.edit { prefs ->
                prefs[DataStoreHlsAesKeyStore.HLS_AES_KEYS_KEY] =
                    "not-a-valid-line\n" +
                        "${Base64.getUrlEncoder().withoutPadding().encodeToString("https://keys.example.com/k1".toByteArray())}|${keyBase64()}||1000"
            }
            val store = DataStoreHlsAesKeyStore(dataStore)
            val keys = store.allKeys()
            assertEquals(1, keys.size)
            assertEquals("https://keys.example.com/k1", keys.single().keyUri)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}

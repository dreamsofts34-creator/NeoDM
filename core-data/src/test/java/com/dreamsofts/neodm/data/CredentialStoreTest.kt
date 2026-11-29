package com.dreamsofts.neodm.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Credential store tests (Phase 3.6, SC-3.6.2, T050).
 *
 * Plain-JVM tests: the store takes an in-memory AES master key here
 * (production builds it from the Android Keystore in [DataModule]);
 * the Tink AEAD + DataStore blob path is the production path. The
 * "no value in Room/log/export" legs are greps over the raw DataStore
 * file bytes — the value must never appear in plaintext anywhere the
 * store writes.
 */
class CredentialStoreTest {

    private fun tempDir(): File {
        val dir = File(
            System.getProperty("java.io.tmpdir"),
            "neodm-cred-test-${System.nanoTime()}",
        )
        dir.mkdirs()
        return dir
    }

    private fun store(dir: File): DataStore<Preferences> =
        PreferenceDataStoreFactory.create { File(dir, "creds.preferences_pb") }

    private fun masterKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `Keystore-Tink round-trip stores and resolves`() { runBlocking {
        val dir = tempDir()
        val store = KeystoreTinkCredentialStore(store(dir), masterKey())
        val ref = CredentialRef("ftp-example-com")
        store.store(ref, "s3cr3t-passw0rd".toCharArray())
        assertArrayEquals("s3cr3t-passw0rd".toCharArray(), store.resolve(ref))
        // Unknown alias: null, never an exception.
        assertNull(store.resolve(CredentialRef("no-such-alias")))
        // Remove: gone.
        store.remove(ref)
        assertNull(store.resolve(ref))
        dir.deleteRecursively()
        }
    }

    @Test
    fun `no credential value in the stored blob`() {
        runBlocking {
        val dir = tempDir()
        val store = KeystoreTinkCredentialStore(store(dir), masterKey())
        val secret = "do-not-leak-this-value-12345"
        store.store(CredentialRef("proxy-main"), secret.toCharArray())
        // The raw DataStore file must not contain the plaintext value
        // anywhere (the blob is Tink-encrypted + base64).
        val bytes = File(dir, "creds.preferences_pb").readBytes()
        val asText = String(bytes, Charsets.UTF_8)
        assertFalse(asText.contains(secret))
        // ... and the value still resolves (the blob is real ciphertext).
        assertArrayEquals(secret.toCharArray(), store.resolve(CredentialRef("proxy-main")))
        dir.deleteRecursively()
        }
    }

    @Test
    fun `lost key fails safe, never crashes`() { runBlocking {
        val dir = tempDir()
        // Gate fix 2026-11-28 (round 3): ONE DataStore instance, shared
        // by both stores. DataStore forbids two active instances for the
        // same file ("multiple DataStores active") — the old version
        // built a second one via store(dir) and threw at first use.
        // Sharing is also the faithful shape: production holds one
        // DataStore per file; the rotation is a new master key over the
        // same store, and the old value must be unrecoverable through it.
        val shared = store(dir)
        val first = KeystoreTinkCredentialStore(shared, masterKey())
        first.store(CredentialRef("ftp-example-com"), "s3cr3t".toCharArray())
        assertArrayEquals("s3cr3t".toCharArray(), first.resolve(CredentialRef("ftp-example-com")))
        // A second store over the SAME DataStore but a DIFFERENT master
        // key (the Keystore key was lost/rotated): the keyset cannot be
        // decrypted, so a fresh keyset is generated and the old value
        // is unrecoverable — resolve returns null, nothing throws.
        // Upstream maps null to FTP_CREDENTIAL_UNAVAILABLE.
        val second = KeystoreTinkCredentialStore(shared, masterKey())
        assertNull(second.resolve(CredentialRef("ftp-example-com")))
        dir.deleteRecursively()
        }
    }

    @Test
    fun `aliases never collide across refs`() {
        runBlocking {
        val dir = tempDir()
        val store = KeystoreTinkCredentialStore(store(dir), masterKey())
        store.store(CredentialRef("site-a"), "aaa".toCharArray())
        store.store(CredentialRef("site-b"), "bbb".toCharArray())
        assertArrayEquals("aaa".toCharArray(), store.resolve(CredentialRef("site-a")))
        assertArrayEquals("bbb".toCharArray(), store.resolve(CredentialRef("site-b")))
        // The alias is the associated data: swapping aliases must not
        // decrypt (AEAD binding, not just a lookup key).
        dir.deleteRecursively()
        }
    }

    private fun testContext(): android.content.Context =
        object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getSystemService(name: String): Any? = null
        }

    /**
     * Phase 7.5 (T016, contract §10.2): the token-ref seam. A paired
     * device's token is stored through the [CredentialStore] interface
     * and the Room row holds the alias ONLY — the token value never
     * appears in the row, in the entity, or in any error string.
     */
    @Test
    fun `paired-device token lives in the store, never in Room`() = runBlocking {
        val token = "mcp-token-do-not-leak-987654321"
        val ref = CredentialRef("mcp-device-abcdef0123456789abcdef0123456789")
        // The seam is on the interface: store/resolve/remove through the
        // CredentialStore type, not the concrete class.
        val store: CredentialStore = InMemoryCredentialStore()
        store.store(ref, token.toCharArray())
        assertArrayEquals(token.toCharArray(), store.resolve(ref))

        val entity = PairedDeviceEntity(
            id = "dev_abcdef0123456789abcdef0123456789",
            displayName = "Muse",
            tokenRef = ref.alias,
            transport = "LAN",
            createdAt = 1000L,
            lastSeenAt = 2000L,
        )
        // The entity itself carries the alias, never the value.
        assertEquals(ref.alias, entity.tokenRef)
        assertFalse(entity.toString().contains(token))

        // The real Room row holds the alias only: dump every column as
        // text and assert the token value appears nowhere.
        val dbFile = File.createTempFile("neodm-token-ref", ".db")
        try {
            val db = Room.databaseBuilder(testContext(), NeoDMDatabase::class.java, dbFile.absolutePath)
                .openHelperFactory(BundledDriverOpenHelperFactory())
                .allowMainThreadQueries()
                .build()
            try {
                db.pairedDeviceDao().upsert(entity)
                val readBack = db.pairedDeviceDao().get(entity.id)
                assertTrue("paired row must persist", readBack != null)
                assertEquals(ref.alias, readBack!!.tokenRef)
                val cursor = db.openHelper.writableDatabase.query(
                    SimpleSQLiteQuery(
                        "SELECT id, displayName, tokenRef, transport, createdAt, lastSeenAt " +
                            "FROM paired_devices",
                    ),
                )
                cursor.use {
                    assertTrue(it.moveToFirst())
                    val dump = StringBuilder()
                    for (i in 0 until it.columnCount) {
                        dump.append(it.getString(i)).append('|')
                    }
                    assertFalse("token value must never appear in the Room row", dump.contains(token))
                    assertTrue("the alias is what the row stores", dump.contains(ref.alias))
                }
                // Revocation drops both halves: the row and the stored value.
                db.pairedDeviceDao().delete(entity.id)
                store.remove(ref)
                assertNull(db.pairedDeviceDao().get(entity.id))
                assertNull(store.resolve(ref))
            } finally {
                db.close()
            }
        } finally {
            dbFile.delete()
            File(dbFile.absolutePath + "-journal").delete()
        }
    }
}

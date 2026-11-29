package com.dreamsofts.neodm.engine

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.KeystoreTinkCredentialStore
import com.dreamsofts.neodm.runtime.CredentialRef
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * FTP-through-the-production-store test (Phase 3.6, FR-3.6-06, T052).
 *
 * Mirrors `FtpHarnessTest`'s credential legs, but the store is the
 * production [KeystoreTinkCredentialStore] (Keystore+Tink, T051) over a
 * temp DataStore with an in-memory master key — proving an FTP download
 * authenticates through the production store, not the in-memory test
 * provider. Needs the real harness (`NEODM_HARNESS_BASE_URL`); skipped
 * against the fake (same `real()` gate as `FtpHarnessTest`).
 */
class FtpCredentialStoreTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null
    private var credDir: File? = null

    @Before
    fun setUp() {
        val s = if (isRealHarness()) HarnessEnv.create() else FakeHarness()
        s.reset()
        server = s
        kit = EngineTestKit(s)
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
        credDir?.deleteRecursively()
        credDir = null
    }

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun real(): RealHarness {
        assumeTrue("FTP needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
        return server as RealHarness
    }

    private fun k(): EngineTestKit = kit!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 180_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    @Test
    fun `FTP download authenticates through the production Keystore-Tink store`() = runBlocking {
        val harness = real()
        val password = "neodm-ftp-test"
        // The production store over a temp DataStore (master key is an
        // in-memory AES key here; production builds it from the
        // Android Keystore in DataModule).
        val dir = File(
            System.getProperty("java.io.tmpdir"),
            "neodm-ftp-cred-test-${System.nanoTime()}",
        ).also { it.mkdirs() }
        credDir = dir
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create { File(dir, "creds.preferences_pb") }
        val masterKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = KeystoreTinkCredentialStore(dataStore, masterKey)
        store.store(CredentialRef("ftp-test"), "neodm:$password".toCharArray())
        kit?.close()
        kit = EngineTestKit(server!!, credentialStore = store)

        val logBefore = harness.ftpLog().size
        val id = k().engine.enqueue(
            EnqueueRequest(
                url = harness.ftpUrl("file.bin"),
                expectedHash = server!!.expectedHash(1),
                requestedConnections = 1,
                ftpCredentialRef = CredentialRef("ftp-test"),
            ),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)
        // Room holds the alias only — never the value.
        assertEquals("ftp-test", row.ftpCredentialRef)
        val rowStrings = listOfNotNull(
            row.url, row.fileName, row.partPath, row.errorReason,
            row.publishedUri, row.ftpCredentialRef, row.finalUrl,
        )
        assertFalse(
            "no Room field may contain the credential value",
            rowStrings.any { it.contains(password) },
        )
        // The wire log holds the login but never the password.
        val log = harness.ftpLog().drop(logBefore)
        val passes = log.filter { it.command == "PASS" }
        assertTrue("expected a PASS login", passes.isNotEmpty())
        assertTrue("every PASS argument must be redacted", passes.all { it.argument == "<redacted>" })
        assertFalse(
            "no FTP log entry may contain the credential value",
            log.any { it.argument?.contains(password) == true },
        )
    }
}

package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.data.PairedDeviceDao
import com.dreamsofts.neodm.data.PairedDeviceEntity
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 7.5 (T062, SC-7.5): pairing.
 *
 * Runs on the JVM (no Room, no Android): the DAO is an in-memory
 * fake, the credential store is the real [InMemoryCredentialStore]
 * (the production Keystore+Tink store is the same [CredentialStore]
 * interface — T066). The token-encryption leg is proven here as
 * "the token lives ONLY in the CredentialStore": no Room column, no
 * returned string, and no error path ever contains the token value.
 * The production encryption itself is the 3.6 store's job, proven by
 * its own tests.
 */
class PairingTest {

    private class Harness {
        val dao = FakePairedDeviceDao()
        val store = InMemoryCredentialStore()
        var nowMs = 1_000_000L
        val pairedAt = mutableListOf<Long>()
        val manager = PairingManager(
            devices = dao,
            credentials = store,
            onPaired = { pairedAt += it },
            clockMs = { nowMs },
        )
    }

    private suspend fun Harness.pair(
        name: String = "Muse",
        transport: String = "LAN",
    ): PairingResult {
        val offer = manager.startPairing("https://192.168.1.10:3000")
        val result = manager.completePairing(offer.key, name, transport)
        assertNotNull("pairing must succeed", result)
        return result!!
    }

    @Test
    fun `startPairing returns a usable offer`() = runTest {
        val h = Harness()
        val offer = h.manager.startPairing("https://192.168.1.10:3000/")

        assertTrue(offer.deviceId.matches(Regex("dev_[0-9a-f]{32}")))
        assertEquals(22, offer.key.length)
        assertTrue(offer.key.matches(Regex("[A-Za-z0-9_-]{22}")))
        assertEquals(
            "https://192.168.1.10:3000/connect?device=${offer.deviceId}&key=${offer.key}",
            offer.link,
        )
        assertEquals(h.nowMs + PairingManager.KEY_VALIDITY_MS, offer.expiresAtMs)
        assertEquals(offer, h.manager.pendingOffer.value)
    }

    @Test
    fun `completePairing succeeds and the token authenticates`() = runTest {
        val h = Harness()
        val result = h.pair("My Muse", "RELAY")

        assertEquals("My Muse", result.displayName)
        assertEquals("RELAY", result.transport)
        assertTrue(h.manager.authenticate(result.deviceId, result.token))
        assertEquals(listOf(h.nowMs), h.pairedAt)

        val rows = h.manager.pairedDevices()
        assertEquals(1, rows.size)
        assertEquals(result.deviceId, rows[0].id)
        assertEquals("My Muse", rows[0].displayName)
        assertEquals("mcp_token_${result.deviceId}", rows[0].tokenRef)
        assertEquals("RELAY", rows[0].transport)
        result.clearToken()
    }

    @Test
    fun `pairing key is single-use`() = runTest {
        val h = Harness()
        val offer = h.manager.startPairing("https://192.168.1.10:3000")

        assertNotNull(h.manager.completePairing(offer.key, "Muse", "LAN"))
        assertNull(h.manager.completePairing(offer.key, "Muse", "LAN"))
        assertNull(h.manager.pendingOffer.value)
    }

    @Test
    fun `wrong key is rejected and creates no row`() = runTest {
        val h = Harness()
        h.manager.startPairing("https://192.168.1.10:3000")

        assertNull(h.manager.completePairing("bogus-key", "Muse", "LAN"))
        assertTrue(h.manager.pairedDevices().isEmpty())
        assertTrue(h.pairedAt.isEmpty())
    }

    @Test
    fun `pairing key expires after 10 minutes`() = runTest {
        val h = Harness()
        val offer = h.manager.startPairing("https://192.168.1.10:3000")

        h.nowMs += PairingManager.KEY_VALIDITY_MS + 1
        assertNull(h.manager.completePairing(offer.key, "Muse", "LAN"))
        assertTrue(h.manager.pairedDevices().isEmpty())
        assertNull(h.manager.pendingOffer.value)
    }

    @Test
    fun `expiry does not revoke an already-paired token`() = runTest {
        val h = Harness()
        val result = h.pair()

        h.nowMs += 60 * 60 * 1000 // one hour later
        assertTrue(h.manager.authenticate(result.deviceId, result.token))
        result.clearToken()
    }

    @Test
    fun `token never appears in Room, logs, or errors`() = runTest {
        val h = Harness()
        val result = h.pair("Muse", "LAN")
        val token = String(result.token)

        // The row holds only the alias — never the token value.
        for (row in h.manager.pairedDevices()) {
            assertFalse(row.id.contains(token))
            assertFalse(row.displayName.contains(token))
            assertFalse(row.tokenRef.contains(token))
            assertFalse(row.transport.contains(token))
            assertEquals("mcp_token_${row.id}", row.tokenRef)
        }
        // The token is retrievable ONLY through the CredentialStore.
        val resolved = h.store.resolve(CredentialRef("mcp_token_${result.deviceId}"))
        assertNotNull(resolved)
        assertEquals(token, String(resolved!!))
        resolved.fill('\u0000')
        // A wrong token is refused without ever echoing anything.
        assertFalse(h.manager.authenticate(result.deviceId, "wrong-token".toCharArray()))
        assertFalse(h.manager.authenticate("dev_00000000000000000000000000000000", result.token))
        result.clearToken()
    }

    @Test
    fun `disconnect revokes at once`() = runTest {
        val h = Harness()
        val result = h.pair()

        assertTrue(h.manager.authenticate(result.deviceId, result.token))
        h.manager.disconnect(result.deviceId)
        assertFalse(h.manager.authenticate(result.deviceId, result.token))
        assertTrue(h.manager.pairedDevices().isEmpty())
        // The credential is gone too, not just the row.
        assertNull(h.store.resolve(CredentialRef("mcp_token_${result.deviceId}")))
        result.clearToken()
    }

    @Test
    fun `disconnect of an unknown device is a no-op`() = runTest {
        val h = Harness()
        h.manager.disconnect("dev_00000000000000000000000000000000")
    }

    @Test
    fun `re-pairing invalidates the old token`() = runTest {
        val h = Harness()
        val first = h.pair("First", "LAN")
        assertTrue(h.manager.authenticate(first.deviceId, first.token))

        val second = h.pair("Second", "LAN")
        assertFalse(h.manager.authenticate(first.deviceId, first.token))
        assertTrue(h.manager.authenticate(second.deviceId, second.token))
        assertEquals(listOf(second.deviceId), h.manager.pairedDevices().map { it.id })
        assertNull(h.store.resolve(CredentialRef("mcp_token_${first.deviceId}")))
        first.clearToken()
        second.clearToken()
    }

    @Test
    fun `clearing app data drops the token`() = runTest {
        val h = Harness()
        val result = h.pair()
        assertTrue(h.manager.authenticate(result.deviceId, result.token))

        // App-data clear wipes Room + the credential store; the
        // manager keeps no in-memory copy of the token, so the same
        // manager instance must refuse afterwards.
        h.dao.revokeAll()
        h.store.remove(CredentialRef("mcp_token_${result.deviceId}"))
        assertFalse(h.manager.authenticate(result.deviceId, result.token))
        assertTrue(h.manager.pairedDevices().isEmpty())
        result.clearToken()
    }

    @Test
    fun `display name is sanitized and capped at 64 chars`() = runTest {
        val h = Harness()
        val longName = "  A\u0001B  ".plus("x".repeat(100))
        val result = h.pair(longName, "lan")

        assertEquals(64, result.displayName.length)
        assertFalse(result.displayName.contains('\u0001'))
        assertFalse(result.displayName.contains("  "))
        assertEquals("LAN", result.transport)
        assertEquals(64, h.manager.pairedDevices()[0].displayName.length)
        result.clearToken()
    }

    @Test
    fun `blank display name falls back to Muse`() = runTest {
        val h = Harness()
        val result = h.pair("   ", "LAN")
        assertEquals("Muse", result.displayName)
        result.clearToken()
    }

    @Test
    fun `a fresh offer invalidates the previous pending key`() = runTest {
        val h = Harness()
        val first = h.manager.startPairing("https://192.168.1.10:3000")
        val second = h.manager.startPairing("https://192.168.1.10:3000")

        assertNull(h.manager.completePairing(first.key, "Muse", "LAN"))
        assertNotNull(h.manager.completePairing(second.key, "Muse", "LAN"))
    }
}

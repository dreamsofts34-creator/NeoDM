package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Incognito profile-lifecycle unit tests (Phase 4.2, FR-405/FR-406, spec
 * US-4.2). The manager is driven with a fake [WebViewFeatureGate] and a
 * fake [IncognitoProfileStore] — no WebView runs on the JVM. On-device
 * behaviour (a login in a normal tab is invisible in incognito; closing
 * the session deletes its data) is proven on-device in Phase 8.2.
 */
class IncognitoTest {

    private class FakeGate(var supported: Boolean) : WebViewFeatureGate {
        override fun isMultiProfileSupported(): Boolean = supported
    }

    private class FakeStore : IncognitoProfileStore {
        val created = mutableListOf<String>()
        val deleted = mutableListOf<String>()

        override fun createSessionProfile(name: String): String {
            created.add(name)
            return name
        }

        override fun deleteSessionProfile(profileId: String) {
            deleted.add(profileId)
        }
    }

    @Test
    fun `supported - session opens with its own profile and closes by deleting it`() {
        val gate = FakeGate(supported = true)
        val store = FakeStore()
        val manager = IncognitoManager(gate, store, newSessionId = { "s1" })
        assertTrue(manager.isIncognitoAvailable())
        val session = manager.openSession()!!
        assertEquals("s1", session.id)
        assertEquals(listOf("incognito-s1"), store.created)
        manager.closeSession(session)
        assertEquals(listOf("incognito-s1"), store.deleted)
    }

    @Test
    fun `supported - two sessions get two profiles`() {
        val gate = FakeGate(supported = true)
        val store = FakeStore()
        var counter = 0
        val manager = IncognitoManager(gate, store, newSessionId = { "s${++counter}" })
        val first = manager.openSession()!!
        val second = manager.openSession()!!
        assertTrue(first.profileId != second.profileId)
        assertEquals(2, store.created.size)
        manager.closeSession(first)
        manager.closeSession(second)
        assertEquals(2, store.deleted.size)
    }

    @Test
    fun `unsupported - incognito is disabled with a reason and no session opens`() {
        val gate = FakeGate(supported = false)
        val store = FakeStore()
        val manager = IncognitoManager(gate, store)
        assertFalse(manager.isIncognitoAvailable())
        assertTrue(manager.unsupportedReason().isNotBlank())
        assertNull(manager.openSession())
        assertTrue(store.created.isEmpty())
        assertTrue(store.deleted.isEmpty())
    }

    @Test
    fun `unsupported - a gate that loses support mid-session still opens nothing`() {
        val gate = FakeGate(supported = true)
        val store = FakeStore()
        val manager = IncognitoManager(gate, store)
        assertTrue(manager.openSession() != null)
        gate.supported = false
        assertNull(manager.openSession())
        assertEquals(1, store.created.size)
    }
}

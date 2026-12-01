package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Incognito session-lifecycle unit tests (Phase 4.2, FR-405/FR-406, spec
 * US-4.2) — WebView edition (spec 015).
 *
 * Incognito is a named WebView profile (`ProfileStore`), gated on
 * `WebViewFeature.MULTI_PROFILE`. The gate is injected, so both
 * branches are testable on the JVM (where there is no WebView at all —
 * the default gate returns false there, never a crash). On-device
 * behaviour (a login in a normal tab is invisible in incognito;
 * closing the last incognito tab deletes the profile's data) is proven
 * on-device in Phase 8.2.
 */
class IncognitoTest {

    @Test
    fun `incognito is available when multi-profile is supported`() {
        val manager = IncognitoManager(multiProfileSupported = { true })
        assertTrue(manager.isIncognitoAvailable())
    }

    @Test
    fun `incognito is unavailable when multi-profile is not supported`() {
        val manager = IncognitoManager(multiProfileSupported = { false })
        assertFalse(manager.isIncognitoAvailable())
        assertTrue(manager.unsupportedReason().isNotBlank())
    }

    @Test
    fun `the default gate never crashes on the JVM`() {
        // There is no WebView on the JVM — the gate must return false,
        // not throw (runCatching in the default).
        val manager = IncognitoManager()
        assertFalse(manager.isIncognitoAvailable())
    }

    @Test
    fun `session opens with its own id and the shared profile id`() {
        val manager = IncognitoManager(
            newSessionId = { "s1" },
            multiProfileSupported = { true },
        )
        val session = manager.openSession()
        assertNotNull(session)
        assertEquals("s1", session.id)
        assertEquals(IncognitoManager.INCOGNITO_PROFILE, session.profileId)
        manager.closeSession(session)
    }

    @Test
    fun `two sessions get two ids but the same profile`() {
        var counter = 0
        val manager = IncognitoManager(
            newSessionId = { "s${++counter}" },
            multiProfileSupported = { true },
        )
        val first = manager.openSession()
        val second = manager.openSession()
        assertNotEquals(first.id, second.id)
        assertEquals(first.profileId, second.profileId)
        manager.closeSession(first)
        manager.closeSession(second)
    }

    @Test
    fun `deleteProfile never crashes on the JVM`() {
        val manager = IncognitoManager(multiProfileSupported = { true })
        // No ProfileStore on the JVM — the call is best-effort (runCatching).
        manager.deleteProfile()
    }
}

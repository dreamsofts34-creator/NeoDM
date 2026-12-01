package com.dreamsofts.neodm.fulguris.browser

import android.app.Application
import android.os.Bundle
import com.dreamsofts.neodm.fulguris.browser.sessions.Session
import com.dreamsofts.neodm.fulguris.utils.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Delta tests for the forked session manager (spec 019): the
 * session bundle save/load the tab restore relies on.
 *
 * Behaviour pinned here is the forked implementation's own:
 * a fresh manager has NO sessions (the "Default" session is
 * created by the tab layer when it first saves, not by this
 * manager), and [SessionsManager.isValidSessionName] rejects
 * blank names and duplicates only — it does not validate
 * characters.
 */
@RunWith(RobolectricTestRunner::class)
class SessionsManagerTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
    }

    /** Writes a SESSIONS bundle in exactly the format saveSessions() uses. */
    private fun writeSessionsBundle(names: List<Pair<String, Int>>, current: String) {
        val bundle = Bundle(app.classLoader)
        val list = ArrayList(names.map { Session(it.first, it.second) })
        bundle.putParcelableArrayList(KEY_SESSIONS, list)
        bundle.putString(KEY_CURRENT_SESSION, current)
        FileUtils.writeBundleToStorage(app, bundle, FILENAME_SESSIONS)
    }

    @Test
    fun `fresh manager has no sessions and no current session`() {
        val manager = SessionsManager(app)
        assertTrue(manager.sessions().isEmpty())
        assertEquals("", manager.currentSessionName())
    }

    @Test
    fun `save and reload round trip keeps the sessions`() {
        writeSessionsBundle(listOf("Default" to 3, "Work" to 1), "Default")

        val manager = SessionsManager(app)
        assertEquals(listOf("Default", "Work"), manager.sessions().map { it.name })
        assertEquals("Default", manager.currentSessionName())
        assertEquals(3, manager.session("Default").tabCount)

        manager.saveSessions()
        val reloaded = SessionsManager(app)
        assertEquals(listOf("Default", "Work"), reloaded.sessions().map { it.name })
        assertEquals("Default", reloaded.currentSessionName())
    }

    @Test
    fun `missing session file is recovered from per-session files`() {
        // No SESSIONS bundle at all — only a per-session file.
        FileUtils.writeBundleToStorage(app, Bundle(app.classLoader), "SESSION_Recovered")

        val manager = SessionsManager(app)
        assertEquals(listOf("Recovered"), manager.sessions().map { it.name })
        assertEquals(-1, manager.session("Recovered").tabCount)
        assertEquals("Recovered", manager.currentSessionName())
    }

    @Test
    fun `unknown session name returns an empty session`() {
        val manager = SessionsManager(app)
        assertEquals("", manager.session("Default").name)
    }

    @Test
    fun `invalid session names are rejected`() {
        val manager = SessionsManager(app)
        assertFalse(manager.isValidSessionName(""))
        assertFalse(manager.isValidSessionName("   "))
        assertTrue(manager.isValidSessionName("Work"))
        // No character validation in the fork: a slash is accepted
        // (the per-session file path is the host's concern).
        assertTrue(manager.isValidSessionName("bad/name"))

        writeSessionsBundle(listOf("Work" to 1), "Work")
        val loaded = SessionsManager(app)
        assertFalse(loaded.isValidSessionName("Work"))
        assertTrue(loaded.isValidSessionName("Personal"))
    }

    @Test
    fun `session file name is derived from the session name`() {
        val manager = SessionsManager(app)
        assertEquals("SESSION_Work", manager.fileNameFromSessionName("Work"))
        assertFalse(manager.sessionExists("No such session"))

        FileUtils.writeBundleToStorage(app, Bundle(app.classLoader), "SESSION_Work")
        assertTrue(manager.sessionExists("Work"))
    }

    companion object {
        // Mirror of SessionsManager's private constants (same file
        // format saveSessions()/loadSessions() use).
        private const val KEY_SESSIONS = "KEY_SESSIONS"
        private const val KEY_CURRENT_SESSION = "KEY_CURRENT_SESSION"
        private const val FILENAME_SESSIONS = "SESSIONS"
    }
}

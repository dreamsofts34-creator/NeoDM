package com.dreamsofts.neodm.neo

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.dreamsofts.neodm.browser.SiteSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * Spec 021 B-09: the per-site pop-up exception round-trips through
 * the browser prefs store's site-settings JSON (and old rows without
 * the key still parse as blocked — the safe default).
 */
@RunWith(RobolectricTestRunner::class)
class BrowserPrefsSiteSettingsTest {

    private fun store(name: String): BrowserPrefsStore {
        val file = File(RuntimeEnvironment.getApplication().filesDir, "$name.preferences_pb")
        val dataStore: androidx.datastore.core.DataStore<Preferences> =
            PreferenceDataStoreFactory.create(produceFile = { file })
        return BrowserPrefsStore(dataStore)
    }

    @Test
    fun `popupsAllowed round-trips through the store`() = runBlocking {
        val prefs = store("site-settings-popup")
        prefs.set("example.com", SiteSettings(popupsAllowed = true))
        assertTrue(prefs.get("example.com").popupsAllowed)
        prefs.set("example.com", SiteSettings(popupsAllowed = false))
        assertFalse(prefs.get("example.com").popupsAllowed)
        // The other fields survive alongside it.
        prefs.set("other.example", SiteSettings(javaScriptEnabled = false, textZoom = 150, popupsAllowed = true))
        val back = prefs.get("other.example")
        assertEquals(false, back.javaScriptEnabled)
        assertEquals(150, back.textZoom)
        assertTrue(back.popupsAllowed)
    }
}

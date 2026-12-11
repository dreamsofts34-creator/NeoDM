package com.dreamsofts.neodm.neo

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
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

    @Test
    fun `spec 025 minimal model fields round-trip through the store`() = runBlocking {
        val prefs = store("site-settings-minimal")
        val settings = SiteSettings(
            blockWebsite = true,
            blockImages = true,
            popupHandling = 2,
            skipDownloadEditor = true,
            useragent = 2,
            darkMode = true,
            cookies = false,
            doNotTrack = true,
            saveData = true,
            blockWebRTCLeak = true,
            ignoreSSLErrors = true,
            httpsEverywhere = true,
        )
        prefs.set("example.com", settings)
        val back = prefs.get("example.com")
        assertEquals(settings, back)
    }

    @Test
    fun `old stored rows without the new keys read as the minimal defaults`() = runBlocking {
        // A row written before Batch A has only the six old keys in
        // its JSON; the thirteen new fields must read as their
        // defaults (cookies on, the rest off / 0) via optBoolean /
        // optInt. Written raw, so `set` (which writes all keys)
        // cannot mask a missing-default bug.
        val file = File(RuntimeEnvironment.getApplication().filesDir, "site-settings-oldrow.preferences_pb")
        val dataStore: androidx.datastore.core.DataStore<Preferences> =
            PreferenceDataStoreFactory.create(produceFile = { file })
        val oldJson = """{"old.example":{"javaScriptEnabled":false,"thirdPartyCookies":false,"desktopMode":false,"textZoom":125,"adBlockerOff":false,"popupsAllowed":false}}"""
        dataStore.edit { it[stringPreferencesKey("site_settings")] = oldJson }
        val prefs = BrowserPrefsStore(dataStore)
        val back = prefs.get("old.example")
        assertEquals(false, back.javaScriptEnabled)
        assertEquals(125, back.textZoom)
        assertEquals(SiteSettings().blockImages, back.blockImages)
        assertEquals(SiteSettings().useragent, back.useragent)
        assertEquals(SiteSettings().cookies, back.cookies)
        assertEquals(SiteSettings().httpsEverywhere, back.httpsEverywhere)
    }

    @Test
    fun `get walks up to a parent domain setting (B3)`() = runBlocking {
        // A setting stored for `example.com` applies to
        // `a.b.example.com` (and `b.example.com`); an exact-host
        // row still wins over the parent.
        val prefs = store("site-settings-walkup")
        prefs.set("example.com", SiteSettings(javaScriptEnabled = false, textZoom = 150))
        assertEquals(false, prefs.get("a.b.example.com").javaScriptEnabled)
        assertEquals(150, prefs.get("a.b.example.com").textZoom)
        assertEquals(false, prefs.get("b.example.com").javaScriptEnabled)
        // An exact row wins over the parent row.
        prefs.set("a.b.example.com", SiteSettings(javaScriptEnabled = true, textZoom = 100))
        assertEquals(true, prefs.get("a.b.example.com").javaScriptEnabled)
        assertEquals(100, prefs.get("a.b.example.com").textZoom)
        // An unrelated host gets the defaults, not the parent's.
        assertEquals(SiteSettings(), prefs.get("other.org"))
    }

    @Test
    fun `spec 025 VS compat fields round-trip through the store`() = runBlocking {
        val prefs = store("site-settings-vs-compat")
        val settings = SiteSettings(
            captureResources = false,
            cacheIFrameUrls = false,
            additionalContentTypes = "application/x-foo, video/x-matroska",
            additionalFileExtensions = "m2ts, f4v",
            additionalFileTypeAndContentType = "m2ts:video/x-matroska",
            additionalResourceSniffing = true,
            additionalResourceContentTypes = "application/x-bar",
            additionalResourceExtensions = "m2ts",
        )
        prefs.set("example.com", settings)
        val back = prefs.get("example.com")
        assertEquals(false, back.captureResources)
        assertEquals(false, back.cacheIFrameUrls)
        assertEquals("application/x-foo, video/x-matroska", back.additionalContentTypes)
        assertEquals("m2ts, f4v", back.additionalFileExtensions)
        assertEquals("m2ts:video/x-matroska", back.additionalFileTypeAndContentType)
        assertEquals(true, back.additionalResourceSniffing)
        assertEquals("application/x-bar", back.additionalResourceContentTypes)
        assertEquals("m2ts", back.additionalResourceExtensions)
    }

    @Test
    fun `old rows without the VS compat keys read as the defaults`() = runBlocking {
        // A row written before this batch has no capture keys: it
        // reads as capture ON (the 1DM default) with empty lists.
        val file = File(RuntimeEnvironment.getApplication().filesDir, "site-settings-vs-compat-old.preferences_pb")
        val dataStore: androidx.datastore.core.DataStore<Preferences> =
            PreferenceDataStoreFactory.create(produceFile = { file })
        dataStore.edit {
            it[stringPreferencesKey("site_settings")] =
                """{"example.com":{"javaScriptEnabled":false}}"""
        }
        val prefs = BrowserPrefsStore(dataStore)
        val back = prefs.get("example.com")
        assertEquals(false, back.javaScriptEnabled)
        assertEquals(true, back.captureResources)
        assertEquals(true, back.cacheIFrameUrls)
        assertEquals("", back.additionalContentTypes)
        assertEquals("", back.additionalFileExtensions)
        assertEquals(false, back.additionalResourceSniffing)
    }
}

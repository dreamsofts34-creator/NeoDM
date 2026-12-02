package com.dreamsofts.neodm.neo

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import com.dreamsofts.neodm.browser.SiteSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * BrowserPrefsStore tests (spec 015).
 *
 * Robolectric: the real DataStore over the test context — the search
 * engine choice, the per-site settings and the per-site permission
 * grants round-trip, hosts are case-insensitive, and a corrupt value
 * loads as the default (never a crash, never a fake grant — a corrupt
 * permissions value means ASK, the safe default).
 */
@RunWith(RobolectricTestRunner::class)
class BrowserPrefsStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `search engine defaults to google and round-trips`() = runBlocking {
        val store = BrowserPrefsStore(context)
        // The default (a fresh store) is google.
        assertEquals("google", store.searchEngine.first())
        store.saveSearchEngine("duckduckgo")
        assertEquals("duckduckgo", store.loadSearchEngine())
        // Restore the default so other tests see it.
        store.saveSearchEngine("google")
    }

    @Test
    fun `site settings round-trip through the store`() = runBlocking {
        val store = BrowserPrefsStore(context)
        val settings = SiteSettings(
            javaScriptEnabled = false,
            thirdPartyCookies = true,
            desktopMode = true,
            textZoom = 150,
            adBlockerOff = true,
        )
        store.set("example.com", settings)
        assertEquals(settings, store.get("example.com"))
    }

    @Test
    fun `site settings default for an unknown host`() = runBlocking {
        val store = BrowserPrefsStore(context)
        assertEquals(SiteSettings(), store.get("never-seen.example"))
    }

    @Test
    fun `site settings are case-insensitive on the host`() = runBlocking {
        val store = BrowserPrefsStore(context)
        val settings = SiteSettings(textZoom = 120)
        store.set("Example.COM", settings)
        assertEquals(settings, store.get("example.com"))
        assertEquals(settings, store.get("EXAMPLE.com"))
    }

    @Test
    fun `site permissions round-trip through the store`() = runBlocking {
        val store = BrowserPrefsStore(context)
        store.set("example.com", SitePermission.CAMERA, PermissionGrant.ALLOW)
        store.set("example.com", SitePermission.MICROPHONE, PermissionGrant.DENY)
        assertEquals(PermissionGrant.ALLOW, store.get("example.com", SitePermission.CAMERA))
        assertEquals(PermissionGrant.DENY, store.get("example.com", SitePermission.MICROPHONE))
        assertEquals(
            mapOf(
                SitePermission.CAMERA to PermissionGrant.ALLOW,
                SitePermission.MICROPHONE to PermissionGrant.DENY,
            ),
            store.all()["example.com"],
        )
    }

    @Test
    fun `site permissions default to no stored grant (ASK)`() = runBlocking {
        val store = BrowserPrefsStore(context)
        assertNull(store.get("never-seen.example", SitePermission.CAMERA))
    }

    @Test
    fun `corrupt site settings load as the default`() = runBlocking {
        val (store, dataStore) = testStore("browser_prefs_corrupt_settings")
        dataStore.edit { it[stringPreferencesKey("site_settings")] = "not json at all" }
        assertEquals(SiteSettings(), store.get("example.com"))
    }

    @Test
    fun `corrupt site permissions load as no stored grant`() = runBlocking {
        val (store, dataStore) = testStore("browser_prefs_corrupt_permissions")
        dataStore.edit { it[stringPreferencesKey("site_permissions")] = "not json at all" }
        assertNull(store.get("example.com", SitePermission.CAMERA))
        assertEquals(emptyMap<String, Map<SitePermission, PermissionGrant>>(), store.all())
    }

    @Test
    fun `origin-keyed grants are found by host lookup (P-2)`() = runBlocking {
        val (store, dataStore) = testStore("browser_prefs_p2_legacy")
        // An older build stored the grant under the full origin.
        dataStore.edit {
            it[stringPreferencesKey("site_permissions")] =
                """{"https://example.com:443":{"CAMERA":"ALLOW"}}"""
        }
        assertEquals(PermissionGrant.ALLOW, store.get("example.com", SitePermission.CAMERA))
        assertEquals(PermissionGrant.ALLOW, store.get("https://example.com/", SitePermission.CAMERA))
        assertEquals(listOf("example.com"), store.all().keys.toList())
    }

    @Test
    fun `set under an origin stores under the host (P-2)`() = runBlocking {
        val (store, _) = testStore("browser_prefs_p2_write")
        store.set("https://example.com:443/path", SitePermission.CAMERA, PermissionGrant.ALLOW)
        assertEquals(PermissionGrant.ALLOW, store.get("example.com", SitePermission.CAMERA))
        assertEquals(listOf("example.com"), store.all().keys.toList())
    }

    @Test
    fun `migration re-keys origin keys with deny winning (P-2)`() = runBlocking {
        val (store, dataStore) = testStore("browser_prefs_p2_migrate")
        dataStore.edit {
            it[stringPreferencesKey("site_permissions")] =
                """{"https://example.com":{"CAMERA":"ALLOW"},"http://example.com:80":{"CAMERA":"DENY"}}"""
        }
        // DENY wins the collapse (fail closed).
        assertEquals(PermissionGrant.DENY, store.get("example.com", SitePermission.CAMERA))
        assertEquals(true, store.migratePermissionKeys())
        assertEquals(PermissionGrant.DENY, store.get("example.com", SitePermission.CAMERA))
        assertEquals(listOf("example.com"), store.all().keys.toList())
        // Idempotent: the second run rewrites nothing.
        assertEquals(false, store.migratePermissionKeys())
    }

    @Test
    fun `blank host is never stored (P-2)`() = runBlocking {
        val (store, _) = testStore("browser_prefs_p2_blank")
        store.set("   ", SitePermission.CAMERA, PermissionGrant.ALLOW)
        assertEquals(emptyMap<String, Map<SitePermission, PermissionGrant>>(), store.all())
    }

    @Test
    fun `site settings round-trip keeps the section 15 flags`() = runBlocking {
        val store = BrowserPrefsStore(context)
        val settings = SiteSettings(
            blockWebRTCLeak = true,
            allowOpenExternalApp = false,
            askOpenTab = true,
        )
        store.set("example.com", settings)
        assertEquals(settings, store.get("example.com"))
    }

    @Test
    fun `site settings default flags allow external apps and do not ask for tabs`() {
        val defaults = SiteSettings()
        assertEquals(true, defaults.allowOpenExternalApp)
        assertEquals(false, defaults.askOpenTab)
        assertEquals(false, defaults.blockWebRTCLeak)
    }

    @Test
    fun `origin-keyed site settings are found by host lookup (section 15)`() = runBlocking {
        val (store, dataStore) = testStore("browser_prefs_s15_legacy")
        // An older build stored the row under the full origin.
        dataStore.edit {
            it[stringPreferencesKey("site_settings")] =
                """{"https://example.com:443":{"askOpenTab":true,"allowOpenExternalApp":false}}"""
        }
        val settings = store.get("example.com")
        assertEquals(true, settings.askOpenTab)
        assertEquals(false, settings.allowOpenExternalApp)
        assertEquals(listOf("example.com"), store.allSiteSettings().keys.toList())
    }

    /**
     * A store over its own temp file (so the corrupt-value tests do
     * not touch the shared `browser_prefs` file). The primary
     * constructor takes the DataStore directly.
     */
    private fun testStore(
        fileName: String,
    ): Pair<BrowserPrefsStore, androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>> {
        val dataStore = androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile(fileName) },
        )
        return BrowserPrefsStore(dataStore) to dataStore
    }
}

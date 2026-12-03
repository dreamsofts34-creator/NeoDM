package com.dreamsofts.neodm.neo

import android.content.Context
import android.webkit.WebResourceRequest
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import com.dreamsofts.neodm.browser.SiteSettings
import com.dreamsofts.neodm.browser.SiteSettingsResolver
import com.dreamsofts.neodm.browser.canonicalPermissionHost
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.NoYesAsk
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.adblock.NetworkDecision
import com.dreamsofts.neodm.fulguris.documentstart.JsBridge
import com.dreamsofts.neodm.fulguris.documentstart.JsBridgeDeps
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import com.dreamsofts.neodm.fulguris.pipeline.XhrConsumedTracker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun `site settings round-trip keeps the ajax override mode`() = runBlocking {
        val (store, _) = testStore("browser_prefs_relay_mode")
        val settings = SiteSettings(ajaxOverrideMode = 5)
        store.set("example.com", settings)
        assertEquals(settings, store.get("example.com"))
        assertEquals(5, store.get("example.com").ajaxOverrideMode)
    }

    @Test
    fun `ajax override mode defaults to capture-only for old rows`() = runBlocking {
        val (store, dataStore) = testStore("browser_prefs_relay_mode_legacy")
        // An older build stored the row without the key.
        dataStore.edit {
            it[stringPreferencesKey("site_settings")] =
                """{"example.com":{"textZoom":150},"other.example":{"ajaxOverrideMode":4}}"""
        }
        assertEquals(1, store.get("example.com").ajaxOverrideMode)
        assertEquals(4, store.get("other.example").ajaxOverrideMode)
        assertEquals(1, SiteSettings().ajaxOverrideMode)
    }

    @Test
    fun `stored ajax override mode reaches the JS bridge, unset site stays capture-only`() = runBlocking {
        val (store, _) = testStore("browser_prefs_relay_activation")
        store.set("example.com", SiteSettings(ajaxOverrideMode = 4))
        val settings = StoreBackedDomainSettings(store.allSiteSettings())
        val bridge = JsBridge(
            JsBridgeDeps(
                domainSettings = settings,
                tabId = "relay-activation",
                topUrlProvider = { "https://example.com/" },
                xhrConsumedTracker = XhrConsumedTracker(),
                networkAdBlock = AllowAllAdBlock(),
            ),
        )
        // Relay-only (bit 4): the mode the JS reads to create
        // window.__ndmWebResourceRelay (F-RELAY Node R10).
        assertEquals(4, settings.getAjaxOverrideMode("example.com"))
        assertEquals(4, bridge.getAjaxOverrideMode("https://example.com/"))
        assertTrue(bridge.getAjaxOverrideMode("https://example.com/") and 4 != 0)
        // The parent-domain walk rides along: a setting stored for
        // example.com applies to its subdomains, as the host resolves it.
        assertEquals(4, bridge.getAjaxOverrideMode("https://sub.example.com/"))
        // No record → 1 (capture-only, today's behaviour).
        assertEquals(1, settings.getAjaxOverrideMode("never-seen.example"))
        assertEquals(1, bridge.getAjaxOverrideMode("https://never-seen.example/"))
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

    /**
     * Spec 025 relay activation (§3.1): a [DomainSettings] backed by
     * the store-loaded per-site settings — the same read the
     * production host performs
     * (`siteSettings(domain).ajaxOverrideMode`, via the same
     * [SiteSettingsResolver] subdomain walk). Only the AJAX mode
     * reads the map; the other seams return safe constants because
     * this fake exists to prove the mode read path. The one line
     * still missing in production is the host override in
     * `FulgurisBrowserHost.NeoDomainSettings` (see
     * proof-gap-relay-activation.md).
     */
    private class StoreBackedDomainSettings(
        private val stored: Map<String, SiteSettings>,
    ) : DomainSettings {
        private fun siteSettings(domain: String): SiteSettings =
            SiteSettingsResolver.resolve(canonicalPermissionHost(domain), stored)

        override fun getAjaxOverrideMode(domain: String): Int =
            siteSettings(domain).ajaxOverrideMode

        override fun desktopMode(domain: String): Boolean = false
        override fun darkMode(domain: String): Boolean = false
        override fun javaScriptEnabled(domain: String): Boolean = true
        override fun thirdPartyCookiesEnabled(domain: String): Boolean = true
        override fun domStorageEnabled(domain: String): Boolean = true
        override fun locationEnabled(domain: String): Boolean = false
        override fun launchApp(domain: String): NoYesAsk = NoYesAsk.ASK
        override fun sslError(domain: String): NoYesAsk = NoYesAsk.ASK
        override fun ignoreSslErrors(domain: String): Boolean = false
        override fun httpsEverywhere(domain: String): Boolean = false
        override fun blockWebRTCLeak(domain: String): Boolean = false
        override fun allowOpenExternalApp(domain: String): Boolean = true
        override fun askOpenTab(domain: String): Boolean = false
        override fun textZoom(domain: String): Int = 100
        override fun blockImages(domain: String): Boolean = false
        override fun adBlockEnabled(domain: String): Boolean = true
        override fun blockWebsite(domain: String): Boolean = false
        override fun userAgentMode(domain: String): Int = 0
        override fun setDomainOverride(
            domain: String, desktopMode: Boolean?, darkMode: Boolean?,
            javaScriptEnabled: Boolean?, thirdPartyCookiesEnabled: Boolean?,
            domStorageEnabled: Boolean?, locationEnabled: Boolean?,
            launchApp: NoYesAsk?, sslError: NoYesAsk?, blockImages: Boolean?,
            useragent: Int?,
        ) {
        }
    }

    /** An ad-block stub that allows everything (the mode test needs no engine). */
    private class AllowAllAdBlock : NetworkAdBlock {
        override fun isBlockAd(pageUrl: String): Boolean = false
        override fun getResourceTypeHint(url: String): ResourceTypeHint = ResourceTypeHint.OTHER
        override fun getNetworkResponse(
            request: WebResourceRequest, pageUrl: String, isMainFrame: Boolean,
            isSubdocument: Boolean, xhrConsumed: Boolean, resourceTypeHint: ResourceTypeHint?,
        ): NetworkDecision = NetworkDecision(blocked = false, response = null, rule = null)
        override fun getUrlSkipTarget(tabId: String, url: String, blocked: Boolean): String? = null
        override fun cacheCosmeticFiltersInfo(pageUrl: String) {}
    }
}

package com.dreamsofts.neodm.fulguris.view

import android.webkit.WebSettings
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.NoYesAsk
import com.dreamsofts.neodm.fulguris.view.LayerType
import com.dreamsofts.neodm.fulguris.view.NewTabPosition
import com.dreamsofts.neodm.fulguris.view.RenderingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 Batch A (§1): the `WebViewSettingsApplier` — every
 * table entry of `applyBaseSettings` and every step of the
 * 20-step `applyPreferences`, plus the UA detection, the client
 * hints and the XRW policy. The applier writes to a recording
 * fake target, so no real WebView is needed. Runs under
 * Robolectric (not plain JUnit): the autosizing-failure path logs
 * via `FulgurisLog` → `android.util.Log`, which is only mocked
 * under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
class WebViewSettingsApplierTest {

    companion object {
        const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 11; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }

    private open class FakePrefs : FulgurisCorePreferences {
        override val homepage: String = "fulguris://home"
        override var userAgent: String = MOBILE_UA
        override var desktopUserAgent: String = DESKTOP_UA
        override val textEncoding: String = "UTF-8"
        override val newTabPosition: NewTabPosition = NewTabPosition.AFTER_CURRENT_TAB
        override val maxTabCount: Int = 10000
        override val restoreTabsOnStartup: Boolean = true
        override var popupsEnabled: Boolean = true
        override var loadImages: Boolean = true
        override val forceZoom: Boolean = false
        override var browserTextSize: Int = 50
        override var textReflowEnabled: Boolean = false
        override var doNotTrackEnabled: Boolean = false
        override var saveDataEnabled: Boolean = false
        override var removeIdentifyingHeadersEnabled: Boolean = false
        override var gpcEnabled: Boolean = false
        override val safeBrowsingEnabled: Boolean = true
        override val webRtcEnabled: Boolean = true
        override var savePasswordsEnabled: Boolean = true
        override val renderingMode: RenderingMode = RenderingMode.NORMAL
        override val layerType: LayerType = LayerType.Hardware
        override var overviewModeEnabled: Boolean = true
        override val adBlockEnabled: Boolean = true
        override val elementHide: Boolean = false
        override val isLog: Boolean = false
        override val scrollbarSize: Int = 4
        override val scrollbarFading: Boolean = true
        override val scrollbarFadeDuration: Int = 250
        override val scrollbarDelayBeforeFade: Int = 400
        override val toolbarsBottom: Boolean = false
        override val desktopWidth: Int = 100
        override val pullToRefresh: Boolean = true
        override val appDarkTheme: Boolean = false
    }

    private class FakeDomainSettings : DomainSettings {
        var js: Boolean = true
        var thirdPartyCookies: Boolean = true
        var domStorage: Boolean = true
        var blockImages: Boolean = false
        var userAgentMode: Int = WebViewSettingsApplier.USER_AGENT_MODE_DEFAULT
        var textZoom: Int = 100
        var desktop: Boolean = false
        var dark: Boolean = false
        override fun desktopMode(domain: String): Boolean = desktop
        override fun darkMode(domain: String): Boolean = dark
        override fun javaScriptEnabled(domain: String): Boolean = js
        override fun thirdPartyCookiesEnabled(domain: String): Boolean = thirdPartyCookies
        override fun domStorageEnabled(domain: String): Boolean = domStorage
        override fun locationEnabled(domain: String): Boolean = false
        override fun launchApp(domain: String): NoYesAsk = NoYesAsk.ASK
        override fun sslError(domain: String): NoYesAsk = NoYesAsk.ASK
        override fun ignoreSslErrors(domain: String): Boolean = false
        override fun httpsEverywhere(domain: String): Boolean = false
        override fun blockWebRTCLeak(domain: String): Boolean = false
        override fun allowOpenExternalApp(domain: String): Boolean = true
        override fun askOpenTab(domain: String): Boolean = false
        override fun textZoom(domain: String): Int = textZoom
        override fun blockImages(domain: String): Boolean = blockImages
        override fun userAgentMode(domain: String): Int = userAgentMode
        override fun adBlockEnabled(domain: String): Boolean = true
        override fun blockWebsite(domain: String): Boolean = false
        override fun setDomainOverride(
            domain: String,
            desktopMode: Boolean?,
            darkMode: Boolean?,
            javaScriptEnabled: Boolean?,
            thirdPartyCookiesEnabled: Boolean?,
            domStorageEnabled: Boolean?,
            locationEnabled: Boolean?,
            launchApp: NoYesAsk?,
            sslError: NoYesAsk?,
            blockImages: Boolean?,
            useragent: Int?,
        ) = Unit
    }

    /** Records every target call, in order, plus the final state. */
    private class RecordingTarget : WebSettingsTarget {
        val calls = mutableListOf<String>()
        val values = mutableMapOf<String, Any?>()
        val syncedHeaders = mutableListOf<Map<String, String>>()
        override var currentUserAgent: String = MOBILE_UA
        override var mobileUserAgent: String = MOBILE_UA
        override var desktopUserAgent: String = DESKTOP_UA
        override var isDesktopMode: Boolean = false
        override var currentUrl: String = "https://example.com/"
        override var modifiesHeaders: Boolean = false
        var throwOnTextAutosizing: Boolean = false
        /** Bug A-1: when set, the named setter throws (a broken platform WebView). */
        var throwOnCall: String? = null
        /** Bug A-1: when set, syncHeaders throws (a broken profile-header path). */
        var throwOnSyncHeaders: Boolean = false
        var colorModeCalls: Int = 0
        var metadataCalls: Int = 0

        private fun record(name: String, value: Any?) {
            if (name == throwOnCall) throw RuntimeException("simulated WebSettings failure: $name")
            calls.add(name)
            values[name] = value
        }

        override fun setMediaPlaybackRequiresUserGesture(value: Boolean) =
            record("gesture", value)

        override fun setMixedContentMode(mode: Int) = record("mixedContent", mode)
        override fun setDomStorageEnabled(value: Boolean) = record("domStorage", value)
        override fun setDatabaseEnabled(value: Boolean) = record("database", value)
        override fun setCacheMode(mode: Int) = record("cacheMode", mode)
        override fun setSupportZoom(value: Boolean) = record("supportZoom", value)
        override fun setBuiltInZoomControls(value: Boolean) = record("builtInZoom", value)
        override fun setDisplayZoomControls(value: Boolean) = record("displayZoom", value)
        override fun setAllowContentAccess(value: Boolean) = record("allowContent", value)
        override fun setAllowFileAccess(value: Boolean) = record("allowFile", value)
        override fun setAllowFileAccessFromFileURLs(value: Boolean) = record("allowFileFromFile", value)
        override fun setAllowUniversalAccessFromFileURLs(value: Boolean) = record("allowUniversalFromFile", value)
        override fun setSystemAutofillEnabled(value: Boolean) = record("autofill", value)
        override fun setDefaultTextEncodingName(value: String) = record("encoding", value)
        override fun applyColorMode() {
            colorModeCalls++
            calls.add("colorMode")
        }

        override fun setGeolocationEnabled(value: Boolean) = record("geolocation", value)
        override fun setSaveFormData(value: Boolean) = record("saveFormData", value)
        override fun setJavaScriptEnabled(value: Boolean) = record("js", value)
        override fun setJavaScriptCanOpenWindowsAutomatically(value: Boolean) = record("jsWindows", value)
        override fun setLayoutAlgorithm(algorithm: WebSettings.LayoutAlgorithm) {
            if (throwOnTextAutosizing && algorithm == WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING) {
                throw RuntimeException("TEXT_AUTOSIZING unsupported")
            }
            record("layout", algorithm)
        }

        override fun setLoadsImagesAutomatically(value: Boolean) = record("loadsImages", value)
        override fun setSupportMultipleWindows(value: Boolean) = record("multiWindows", value)
        override fun setUseWideViewPort(value: Boolean) = record("wideViewport", value)
        override fun setLoadWithOverviewMode(value: Boolean) = record("overview", value)
        override fun setTextZoom(value: Int) = record("textZoom", value)
        override fun setAcceptThirdPartyCookies(value: Boolean) = record("thirdPartyCookies", value)
        override fun setUserAgentString(value: String) {
            // CI-fix-36: record first — a throwing setter must not
            // leave a half-applied value behind. The real
            // WebSettings.setUserAgentString is one native call: if it
            // throws, the UA is unchanged. Assigning before record()
            // made the fake apply DESKTOP_UA and then throw, so the
            // "throwing setter does not escape" test saw the desktop
            // UA instead of the mobile one it started with.
            record("ua", value)
            currentUserAgent = value
        }

        override fun applyUserAgentMetadata() {
            metadataCalls++
            calls.add("uaMetadata")
        }

        override fun syncHeaders(headers: Map<String, String>) {
            if (throwOnSyncHeaders) throw RuntimeException("simulated profile-header failure")
            syncedHeaders.add(LinkedHashMap(headers))
            calls.add("syncHeaders")
        }
    }

    private fun applier(
        prefs: FakePrefs = FakePrefs(),
        domains: FakeDomainSettings = FakeDomainSettings(),
        incognito: Boolean = false,
    ) = WebViewSettingsApplier(prefs, domains, incognito)

    // ---- applyBaseSettings ----

    @Test
    fun `base settings normal tab match the 1DM table`() {
        val target = RecordingTarget()
        applier().applyBaseSettings(target)
        assertEquals(true, target.values["gesture"])
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, target.values["mixedContent"])
        assertEquals(true, target.values["domStorage"])
        assertEquals(WebSettings.LOAD_DEFAULT, target.values["cacheMode"])
        assertEquals(true, target.values["database"])
        assertEquals(true, target.values["supportZoom"])
        assertEquals(true, target.values["builtInZoom"])
        assertEquals(false, target.values["displayZoom"])
        assertEquals(true, target.values["allowContent"])
        assertEquals(true, target.values["allowFile"])
        assertEquals(false, target.values["allowFileFromFile"])
        assertEquals(false, target.values["allowUniversalFromFile"])
    }

    @Test
    fun `base settings incognito follows the 1DM incognito row`() {
        val target = RecordingTarget()
        applier(incognito = true).applyBaseSettings(target)
        // Mixed content is NEVER_ALLOW for every tab, incognito included.
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, target.values["mixedContent"])
        // domStorage = !global-block-images = loadImages (true by default).
        assertEquals(true, target.values["domStorage"])
        assertEquals(false, target.values["database"])
        assertEquals(WebSettings.LOAD_NO_CACHE, target.values["cacheMode"])
    }

    @Test
    fun `base settings incognito domStorage follows the images pref`() {
        val prefs = FakePrefs().also { it.loadImages = false }
        val target = RecordingTarget()
        applier(prefs = prefs, incognito = true).applyBaseSettings(target)
        assertEquals(false, target.values["domStorage"])
        assertEquals(false, target.values["database"])
        assertEquals(WebSettings.LOAD_NO_CACHE, target.values["cacheMode"])
    }

    // ---- Bug A-1 (phone verdict #3): throwing settings must not escape ----

    @Test
    fun `base settings throwing setter does not escape and later setters still apply`() {
        val target = RecordingTarget().also { it.throwOnCall = "mixedContent" }
        applier().applyBaseSettings(target)
        // The throw is contained by the per-setter guard: the later
        // setters still ran, so the tab loads with the rest.
        assertEquals(true, target.values["domStorage"])
        assertEquals(true, target.values["supportZoom"])
        assertEquals(false, target.values["allowFileFromFile"])
    }

    @Test
    fun `preferences throwing setter does not escape`() {
        val target = RecordingTarget().also { it.throwOnCall = "js" }
        // Must not throw — the failure is logged and the tab keeps
        // its current settings.
        applier().applyPreferences(target, "https://example.com/", reload = false)
        // Steps before the throw ran (step 2 autofill, step 6 encoding).
        assertEquals(true, target.values["autofill"])
        assertEquals("UTF-8", target.values["encoding"])
    }

    @Test
    fun `preferences throwing syncHeaders does not escape`() {
        val target = RecordingTarget().also { it.throwOnSyncHeaders = true }
        applier().applyPreferences(target, "https://example.com/", reload = false)
        // The step-5 throw is contained by the applier guard; the
        // earlier steps still ran.
        assertEquals(true, target.values["autofill"])
    }

    @Test
    fun `applyUserAgentForUrl throwing setter does not escape`() {
        val domains = FakeDomainSettings().also {
            it.userAgentMode = WebViewSettingsApplier.USER_AGENT_MODE_DESKTOP
        }
        val target = RecordingTarget().also { it.throwOnCall = "ua" }
        applier(domains = domains).applyUserAgentForUrl(target, "https://example.com/")
        // Must not throw; the UA simply stays mobile.
        assertEquals(MOBILE_UA, target.currentUserAgent)
    }

    // ---- applyPreferences: the 20 steps ----

    @Test
    fun `preferences apply the 20 steps with defaults`() {
        val target = RecordingTarget()
        applier().applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(true, target.values["autofill"])
        assertEquals("UTF-8", target.values["encoding"])
        assertEquals(1, target.colorModeCalls)
        assertEquals(true, target.values["geolocation"])
        assertEquals(true, target.values["saveFormData"])
        assertEquals(true, target.values["js"])
        assertEquals(true, target.values["jsWindows"])
        assertEquals(WebSettings.LayoutAlgorithm.NORMAL, target.values["layout"])
        assertEquals(true, target.values["loadsImages"])
        assertEquals(true, target.values["multiWindows"])
        assertEquals(true, target.values["wideViewport"])
        assertEquals(true, target.values["overview"])
        assertEquals(100, target.values["textZoom"])
        assertEquals(true, target.values["thirdPartyCookies"])
        // No UA switch on a plain navigation (reload=false): the
        // mobile UA is already current, so no write happens.
        assertFalse(target.calls.contains("ua"))
        // Headers sync twice: step 5 (DNT/Save-Data/XRW/GPC) and
        // step 11 (with the hints). Nothing is on by default, so
        // both maps are empty.
        assertEquals(2, target.syncedHeaders.size)
        assertTrue(target.syncedHeaders[0].isEmpty())
        assertTrue(target.syncedHeaders[1].isEmpty())
    }

    @Test
    fun `preferences incognito blocks third-party cookies and form data`() {
        val target = RecordingTarget()
        applier(incognito = true).applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(false, target.values["thirdPartyCookies"])
        assertEquals(false, target.values["saveFormData"])
    }

    @Test
    fun `preferences blank url enables JavaScript (step 13 start-page rule)`() {
        val domains = FakeDomainSettings().also { it.js = false }
        // No explicit URL AND no current URL (a blank tab): the
        // start-page rule forces JavaScript on, whatever the
        // per-site setting says.
        val target = RecordingTarget().also { it.currentUrl = "" }
        applier(domains = domains).applyPreferences(target, null, reload = false)
        assertEquals(true, target.values["js"])
    }

    @Test
    fun `preferences start page enables JavaScript (step 13 start-page rule)`() {
        val domains = FakeDomainSettings().also { it.js = false }
        val target = RecordingTarget()
        applier(domains = domains).applyPreferences(target, "fulguris://home", reload = false)
        assertEquals(true, target.values["js"])
    }

    @Test
    fun `preferences per-site JavaScript off is honoured`() {
        val domains = FakeDomainSettings().also { it.js = false }
        val target = RecordingTarget()
        applier(domains = domains).applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(false, target.values["js"])
        // Step 16 still sets "JS may open windows" to true always.
        assertEquals(true, target.values["jsWindows"])
    }

    @Test
    fun `preferences text reflow goes narrow then autosizing`() {
        val prefs = FakePrefs().also { it.textReflowEnabled = true }
        val target = RecordingTarget()
        applier(prefs = prefs).applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING, target.values["layout"])
        assertTrue(target.calls.contains("layout"))
    }

    @Test
    fun `preferences autosizing failure keeps narrow columns`() {
        val prefs = FakePrefs().also { it.textReflowEnabled = true }
        val target = RecordingTarget().also { it.throwOnTextAutosizing = true }
        applier(prefs = prefs).applyPreferences(target, "https://example.com/", reload = false)
        // The applier catches the throw and finishes: layout stays
        // NARROW_COLUMNS (the last successful write).
        assertEquals(WebSettings.LayoutAlgorithm.NARROW_COLUMNS, target.values["layout"])
        // ... and the later steps still ran.
        assertEquals(true, target.values["loadsImages"])
        assertEquals(100, target.values["textZoom"])
    }

    @Test
    fun `preferences per-site image block is honoured on navigation`() {
        val domains = FakeDomainSettings().also { it.blockImages = true }
        val target = RecordingTarget()
        applier(domains = domains).applyPreferences(target, "https://example.com/page", reload = false)
        assertEquals(false, target.values["loadsImages"])
    }

    @Test
    fun `preferences reload path uses the global image pref`() {
        val prefs = FakePrefs().also { it.loadImages = false }
        val target = RecordingTarget()
        applier(prefs = prefs).applyPreferences(target, null, reload = true)
        assertEquals(false, target.values["loadsImages"])
    }

    @Test
    fun `preferences pop-ups off when the header map is in use`() {
        val target = RecordingTarget().also { it.modifiesHeaders = true }
        applier().applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(false, target.values["multiWindows"])
    }

    @Test
    fun `preferences per-site text zoom wins over the global size`() {
        val domains = FakeDomainSettings().also { it.textZoom = 150 }
        val target = RecordingTarget()
        applier(domains = domains).applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(150, target.values["textZoom"])
    }

    @Test
    fun `preferences reload re-sets the user agent (step 10)`() {
        val target = RecordingTarget().also { it.isDesktopMode = true }
        applier().applyPreferences(target, "https://example.com/", reload = true)
        assertEquals(DESKTOP_UA, target.values["ua"])
        assertEquals(1, target.metadataCalls)
    }

    @Test
    fun `step 2 autofill and step 12 save-form-data are separate prefs (A7)`() {
        // 1DM has two prefs (`system_autofill_enabled` for step 2,
        // `password` for step 12); NeoDM collapsed them. Turning
        // autofill off must not turn save-form-data off.
        val prefs = object : FakePrefs() {
            override val autofillEnabled: Boolean = false
        }
        val target = RecordingTarget()
        applier(prefs = prefs).applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(false, target.values["autofill"])
        assertEquals(true, target.values["saveFormData"])
    }

    @Test
    fun `step 2 autofill follows save-passwords until a real pref lands (A7 default)`() {
        // The interface default: a prefs implementation that does
        // not override `autofillEnabled` gets save-passwords.
        val prefs = FakePrefs().also { it.savePasswordsEnabled = false }
        val target = RecordingTarget()
        applier(prefs = prefs).applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(false, target.values["autofill"])
        assertEquals(false, target.values["saveFormData"])
    }

    @Test
    fun `step 18 wide viewport and overview mode are separate prefs`() {
        // 1DM has two prefs (`wideViewPort` and `overViewMode`);
        // NeoDM collapsed them. Turning the viewport off must not
        // turn overview mode off.
        val prefs = object : FakePrefs() {
            override val wideViewportEnabled: Boolean = false
        }
        val target = RecordingTarget()
        applier(prefs = prefs).applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(false, target.values["wideViewport"])
        assertEquals(true, target.values["overview"])
    }

    @Test
    fun `step 18 wide viewport follows overview mode until a real pref lands`() {
        val prefs = FakePrefs().also { it.overviewModeEnabled = false }
        val target = RecordingTarget()
        applier(prefs = prefs).applyPreferences(target, "https://example.com/", reload = false)
        assertEquals(false, target.values["wideViewport"])
        assertEquals(false, target.values["overview"])
    }

    // ---- headers (steps 3-5 + GPC + step 11) ----

    @Test
    fun `headers DNT Save-Data GPC use the 1DM values`() {
        val prefs = FakePrefs().also {
            it.doNotTrackEnabled = true
            it.saveDataEnabled = true
            it.gpcEnabled = true
        }
        val target = RecordingTarget()
        applier(prefs = prefs).applyPreferences(target, "https://example.com/", reload = false)
        val first = target.syncedHeaders[0]
        assertEquals("1", first["DNT"])
        // 1DM's Save-Data value is "1", not NeoDM's old "on".
        assertEquals("1", first["Save-Data"])
        assertEquals("1", first["Sec-GPC"])
        // XRW is unmanaged (no removal, no identity) → absent, so
        // the hints are removed too (the second sync has no hints).
        assertFalse(first.containsKey("X-Requested-With"))
        assertFalse(target.syncedHeaders[1].containsKey("sec-ch-ua"))
    }

    @Test
    fun `headers XRW removal empties the header and enables the hints`() {
        val prefs = FakePrefs().also { it.removeIdentifyingHeadersEnabled = true }
        val target = RecordingTarget()
        applier(prefs = prefs).applyPreferences(target, "https://example.com/", reload = false)
        val first = target.syncedHeaders[0]
        assertEquals("", first["X-Requested-With"])
        val second = target.syncedHeaders[1]
        assertTrue(second.containsKey("sec-ch-ua"))
        assertEquals("?1", second["sec-ch-ua-mobile"])
        assertEquals("\"Android\"", second["sec-ch-ua-platform"])
        assertTrue(second["sec-ch-ua"]!!.contains("\"Chromium\";v=\"126\""))
        assertTrue(second["sec-ch-ua"]!!.contains("\"Google Chrome\";v=\"126\""))
    }

    @Test
    fun `headers kissanime is stripped even when removal is off (C3)`() {
        // 1DM's per-navigation decision: `kissanime.ru` is stripped
        // even when header removal is off (the site breaks under
        // the opposite rule). The global decision would have left
        // the header alone.
        val target = RecordingTarget()
        applier().applyPreferences(target, "https://www.kissanime.ru/page", reload = false)
        val first = target.syncedHeaders[0]
        assertEquals("", first["X-Requested-With"])
        // ... and the hints follow (XRW is managed).
        assertTrue(target.syncedHeaders[1].containsKey("sec-ch-ua"))
    }

    @Test
    fun `headers sport5 keeps its identity when removal is on (C3)`() {
        // 1DM's per-navigation decision: `sport5.co.*` keeps its
        // configured identity even when removal is on. With no
        // configured identity that means the header is left alone
        // (no entry), so the hints are removed too.
        val prefs = FakePrefs().also { it.removeIdentifyingHeadersEnabled = true }
        val target = RecordingTarget()
        applier(prefs = prefs).applyPreferences(target, "https://www.sport5.co.il/page", reload = false)
        val first = target.syncedHeaders[0]
        assertFalse(first.containsKey("X-Requested-With"))
        assertFalse(target.syncedHeaders[1].containsKey("sec-ch-ua"))
    }

    @Test
    fun `headers desktop UA gets desktop hints`() {
        val prefs = FakePrefs().also { it.removeIdentifyingHeadersEnabled = true }
        val target = RecordingTarget().also {
            it.currentUserAgent = DESKTOP_UA
            it.isDesktopMode = true
        }
        applier(prefs = prefs).applyPreferences(target, "https://example.com/", reload = false)
        val second = target.syncedHeaders[1]
        assertEquals("?0", second["sec-ch-ua-mobile"])
        assertEquals("\"Linux\"", second["sec-ch-ua-platform"])
    }

    // ---- user agent ----

    @Test
    fun `isDesktopUserAgentString matches the 1DM rule`() {
        assertTrue(WebViewSettingsApplier.isDesktopUserAgentString(DESKTOP_UA))
        assertTrue(WebViewSettingsApplier.isDesktopUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/126.0.0.0"))
        assertTrue(WebViewSettingsApplier.isDesktopUserAgentString("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15) Chrome/126.0.0.0"))
        assertTrue(WebViewSettingsApplier.isDesktopUserAgentString("Mozilla/5.0 (X11; Linux x86_64) Chrome/126.0.0.0"))
        assertTrue(WebViewSettingsApplier.isDesktopUserAgentString("Mozilla/5.0 (X11; U; Linux i686) Chrome/126.0.0.0"))
        assertFalse(WebViewSettingsApplier.isDesktopUserAgentString(MOBILE_UA))
        assertFalse(WebViewSettingsApplier.isDesktopUserAgentString("Mozilla/5.0 (Linux; Android 11; Pixel 5) Chrome/126.0.0.0 Mobile"))
        assertFalse(WebViewSettingsApplier.isDesktopUserAgentString(null))
        assertFalse(WebViewSettingsApplier.isDesktopUserAgentString(""))
    }

    @Test
    fun `isWow64UserAgent detects WOW64`() {
        assertTrue(WebViewSettingsApplier.isWow64UserAgent("Mozilla/5.0 (Windows NT 10.0; WOW64) Chrome/126.0.0.0"))
        assertFalse(WebViewSettingsApplier.isWow64UserAgent(DESKTOP_UA))
        assertFalse(WebViewSettingsApplier.isWow64UserAgent(null))
    }

    @Test
    fun `resolveDesktopForUrl follows mode 2 and mode 4`() {
        val desktop = WebViewSettingsApplier.USER_AGENT_MODE_DESKTOP
        val auto = WebViewSettingsApplier.USER_AGENT_MODE_AUTO
        val def = WebViewSettingsApplier.USER_AGENT_MODE_DEFAULT
        assertTrue(WebViewSettingsApplier.resolveDesktopForUrl(false, desktop, MOBILE_UA))
        assertTrue(WebViewSettingsApplier.resolveDesktopForUrl(false, auto, DESKTOP_UA))
        assertFalse(WebViewSettingsApplier.resolveDesktopForUrl(false, auto, MOBILE_UA))
        assertTrue(WebViewSettingsApplier.resolveDesktopForUrl(true, def, MOBILE_UA))
        assertFalse(WebViewSettingsApplier.resolveDesktopForUrl(false, def, MOBILE_UA))
    }

    @Test
    fun `applyUserAgentForUrl switches only when the UA differs`() {
        val domains = FakeDomainSettings().also {
            it.userAgentMode = WebViewSettingsApplier.USER_AGENT_MODE_DESKTOP
        }
        val target = RecordingTarget()
        applier(domains = domains).applyUserAgentForUrl(target, "https://example.com/")
        assertEquals(DESKTOP_UA, target.currentUserAgent)
        assertEquals(1, target.metadataCalls)
        // A second call is a no-op (the UA already matches).
        val callsBefore = target.calls.size
        applier(domains = domains).applyUserAgentForUrl(target, "https://example.com/")
        assertEquals(callsBefore, target.calls.size)
    }

    @Test
    fun `applyUserAgentForUrl keeps the mobile UA for the default mode`() {
        val target = RecordingTarget()
        applier().applyUserAgentForUrl(target, "https://example.com/")
        assertEquals(MOBILE_UA, target.currentUserAgent)
        assertEquals(0, target.metadataCalls)
    }

    // ---- client hints (pure) ----

    @Test
    fun `client hint platform values match the 1DM table`() {
        val f = WebViewSettingsApplier::getClientHintPlatformValue
        assertEquals("Windows", f("Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/126"))
        assertEquals("macOS", f("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15) Chrome/126"))
        assertEquals("macOS", f("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15) AppleWebKit/605.1.15"))
        assertEquals("Android", f(MOBILE_UA))
        // iPhone/iPad/iPod tokens are checked BEFORE "Mac OS X"
        // (fix 2026-12-03, re-audit R-7): a real iOS UA contains
        // "like Mac OS X", so checking Mac first read iOS as macOS
        // in the sec-ch-ua-platform hint. Matches
        // platformValueFromUa (utils/UserAgent.kt).
        assertEquals("iOS", f("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15"))
        assertEquals("iOS", f("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0) AppleWebKit/605.1.15"))
        assertEquals("iOS", f("Mozilla/5.0 (iPad; CPU OS 17_0) AppleWebKit/605.1.15"))
        assertEquals("iOS", f("Mozilla/5.0 (iPod touch; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15"))
        assertEquals("Linux", f(DESKTOP_UA))
        assertEquals("Android", f(null))
        assertEquals("Android", f(""))
    }

    @Test
    fun `client hint UA falls back to the default UA version`() {
        val ua = WebViewSettingsApplier.getChromeClientHintUa(null, MOBILE_UA)
        assertTrue(ua.contains("\"Chromium\";v=\"126\""))
        val none = WebViewSettingsApplier.getChromeClientHintUa(null, "")
        assertTrue(none.contains("\"Chromium\";v=\"0\""))
    }

    @Test
    fun `syncChromeClientHintHeaders removes the hints without XRW`() {
        val headers = mutableMapOf(
            "sec-ch-ua" to "old",
            "sec-ch-ua-mobile" to "?1",
            "sec-ch-ua-platform" to "\"Android\"",
        )
        WebViewSettingsApplier.syncChromeClientHintHeaders(headers, MOBILE_UA, MOBILE_UA, false)
        assertTrue(headers.isEmpty())
    }

    // ---- misc pure helpers ----

    @Test
    fun `domainOf lowercases and returns empty for blank`() {
        assertEquals("example.com", WebViewSettingsApplier.domainOf("https://EXAMPLE.com/page?q=1"))
        assertEquals("", WebViewSettingsApplier.domainOf(null))
        assertEquals("", WebViewSettingsApplier.domainOf(""))
    }

    @Test
    fun `isStartPageUrl matches the new-tab pages`() {
        assertTrue(WebViewSettingsApplier.isStartPageUrl("fulguris://home"))
        assertTrue(WebViewSettingsApplier.isStartPageUrl("fulguris://incognito"))
        assertTrue(WebViewSettingsApplier.isStartPageUrl("about:blank"))
        assertFalse(WebViewSettingsApplier.isStartPageUrl("https://example.com/"))
        assertFalse(WebViewSettingsApplier.isStartPageUrl(null))
    }

    @Test
    fun `computeRequestHeaders is empty when everything is off`() {
        val map = WebViewSettingsApplier.computeRequestHeaders(
            dnt = false, saveData = false, gpc = false,
            removeIdentifying = false, configuredIdentity = null,
            userAgent = MOBILE_UA, defaultUserAgent = MOBILE_UA, isDesktop = false,
        )
        assertTrue(map.isEmpty())
    }

    @Test
    fun `computeRequestHeaders configured identity is used when not removing`() {
        val map = WebViewSettingsApplier.computeRequestHeaders(
            dnt = false, saveData = false, gpc = false,
            removeIdentifying = false, configuredIdentity = "com.example.app",
            userAgent = MOBILE_UA, defaultUserAgent = MOBILE_UA, isDesktop = false,
        )
        assertEquals("com.example.app", map["X-Requested-With"])
        // ... and the hints follow (XRW is managed).
        assertTrue(map.containsKey("sec-ch-ua"))
    }

    @Test
    fun `extractChromiumVersion parses the Chrome token`() {
        assertEquals("126.0.0.0", WebViewSettingsApplier.extractChromiumVersion(MOBILE_UA))
        assertNull(WebViewSettingsApplier.extractChromiumVersion("Mozilla/5.0 (X11; Linux x86_64) Safari/537.36"))
        assertNull(WebViewSettingsApplier.extractChromiumVersion(null))
    }
}

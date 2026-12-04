package com.dreamsofts.neodm.fulguris.view

import android.webkit.WebSettings
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.constant.Uris
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog

/**
 * The surface a [WebViewSettingsApplier] writes to — a thin adapter
 * over a live WebView's settings, the tab's colour/UA state and the
 * header/profile machinery. The production implementation wraps the
 * tab's WebView (see `WebPageTab`); tests use a recording fake, so
 * every table entry and every step is unit-testable without a real
 * WebView.
 */
interface WebSettingsTarget {
    // -- applyBaseSettings (the intrinsic table) --
    fun setMediaPlaybackRequiresUserGesture(value: Boolean)
    fun setMixedContentMode(mode: Int)
    fun setDomStorageEnabled(value: Boolean)
    fun setDatabaseEnabled(value: Boolean)
    fun setCacheMode(mode: Int)
    fun setSupportZoom(value: Boolean)
    fun setBuiltInZoomControls(value: Boolean)
    fun setDisplayZoomControls(value: Boolean)
    fun setAllowContentAccess(value: Boolean)
    fun setAllowFileAccess(value: Boolean)
    fun setAllowFileAccessFromFileURLs(value: Boolean)
    fun setAllowUniversalAccessFromFileURLs(value: Boolean)

    // -- applyPreferences (the 20 steps) --
    fun setSystemAutofillEnabled(value: Boolean)
    fun setDefaultTextEncodingName(value: String)
    /**
     * The tab's colour-mode application (step 7): the rendering mode
     * (`setColorMode`) then dark mode (`applyDarkMode`), in that
     * order — the tab's own methods, called, never re-implemented.
     */
    fun applyColorMode()
    fun setGeolocationEnabled(value: Boolean)
    fun setSaveFormData(value: Boolean)
    fun setJavaScriptEnabled(value: Boolean)
    fun setJavaScriptCanOpenWindowsAutomatically(value: Boolean)
    fun setLayoutAlgorithm(algorithm: WebSettings.LayoutAlgorithm)
    fun setLoadsImagesAutomatically(value: Boolean)
    fun setSupportMultipleWindows(value: Boolean)
    fun setUseWideViewPort(value: Boolean)
    fun setLoadWithOverviewMode(value: Boolean)
    fun setTextZoom(value: Int)
    fun setAcceptThirdPartyCookies(value: Boolean)

    // -- user agent --
    val currentUserAgent: String
    val mobileUserAgent: String
    val desktopUserAgent: String
    fun setUserAgentString(value: String)
    /** The reduced client-hints setup (API 33+); best-effort. */
    fun applyUserAgentMetadata()

    // -- tab state the applier reads --
    val isDesktopMode: Boolean
    val currentUrl: String
    /** True when the navigation header map is in use (the pop-ups guard, step 17). */
    val modifiesHeaders: Boolean

    // -- headers --
    /** Push the effective header map to the profile / navigation map. */
    fun syncHeaders(headers: Map<String, String>)
}

/**
 * 1DM's WebView settings, re-implemented clean-room for NeoDM
 * (spec 025 Batch A, FEATURE_MAP §1). Two entry points mirroring
 * 1DM's `LightningView` exactly:
 *
 * - [applyBaseSettings] — the `initializeSettings` table
 *   (intrinsic, per-tab: gesture, mixed content, storage, zoom,
 *   file access).
 * - [applyPreferences] — the `initializePreferences` 20-step order
 *   (per-site, per-navigation: autofill, DNT/Save-Data/XRW/GPC,
 *   encoding, colour mode, geolocation, UA, client hints, form data,
 *   JavaScript, layout, images, windows, viewport, text zoom,
 *   third-party cookies).
 *
 * Both run on every tab creation AND on every reload/navigation
 * that changes the per-site settings (back/forward included) — the
 * tab calls [applyPreferences] from `initializePreferences`,
 * `reload`, `onPageStarted` (via `applyPerSiteSettingsForNavigation`)
 * and the history navigation methods.
 *
 * Deliberate divergences from 1DM (recorded, not silent):
 * - The warn-before-data dialog (spec 023 B-01) is kept — the gate
 *   stays, the silence goes. Nothing here touches it.
 * - GPC (`Sec-GPC`) is a NeoDM addition (spec 021 B-06), applied
 *   next to DNT/Save-Data; 1DM has no such step.
 * - `setSupportMultipleWindows` keeps NeoDM's `!modifiesHeaders`
 *   guard (the navigation-map path broke page history, #414/#743).
 * - Step 1 (`i.x73` setup call) is resolved as the effective URL
 *   only — the helper's internals are undecoded (§28.2).
 * - The `Save-Data` value is `1` (1DM's value), not NeoDM's old
 *   `on` — a deliberate parity change.
 * - `blockNetworkImage` is gone: 1DM blocks images with
 *   `setLoadsImagesAutomatically(false)` (step 15), not with the
 *   network-image flag.
 */
class WebViewSettingsApplier(
    private val prefs: FulgurisCorePreferences,
    private val domainSettings: DomainSettings,
    private val isIncognito: Boolean,
) {

    /**
     * Bug A-1 (phone verdict #3, 2026-12-04): a single WebSettings
     * setter can throw on a broken/old platform WebView (the code
     * itself admits the feature checks can lie — see applyDarkMode),
     * and the old table let that throw escape and kill the tab.
     * Each setter is guarded so one bad setter neither kills the
     * tab nor skips the rest; the failure is logged and the tab
     * loads with the remaining settings.
     */
    private inline fun guardedSetting(label: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            FulgurisLog.e(t, "applyBaseSettings: $label failed")
        }
    }

    /**
     * The `initializeSettings` table. API < 17 / API < 19 branches
     * are n/a — NeoDM's minSdk is 29, so they are not present here
     * at all (no dead branches).
     */
    fun applyBaseSettings(target: WebSettingsTarget) {
        // API > 16: a user gesture is required to start media.
        // 1DM: true. NeoDM was false (autoplay) — changed (Batch A).
        guardedSetting("setMediaPlaybackRequiresUserGesture") {
            target.setMediaPlaybackRequiresUserGesture(true)
        }
        // Mixed content: NEVER_ALLOW, always, all tabs. 1DM is
        // stricter than NeoDM's old COMPATIBILITY for normal tabs.
        guardedSetting("setMixedContentMode") {
            target.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW)
        }
        if (isIncognito) {
            // 1DM: domStorage = !f12931, where f12931 is the global
            // block-images pref — CONFIRMED by dexdump (1DM 20.0):
            // `initializeSettings` reads `Li/w53;.ۦۢ�` (field@b160,
            // SharedPreferences key "cb_images", default false),
            // xors it and stores it as domStorageEnabled; the same
            // field is the global fallback of the per-site
            // `getBlockImages()` resolver. `!blockImages` is
            // `loadImages`, so incognito DOM storage follows the
            // images pref. databaseEnabled is always false in
            // incognito; cache is never used.
            val blockImagesGlobal = !prefs.loadImages
            guardedSetting("setDomStorageEnabled") { target.setDomStorageEnabled(!blockImagesGlobal) }
            guardedSetting("setDatabaseEnabled") { target.setDatabaseEnabled(false) }
            guardedSetting("setCacheMode") { target.setCacheMode(WebSettings.LOAD_NO_CACHE) }
        } else {
            guardedSetting("setDomStorageEnabled") { target.setDomStorageEnabled(true) }
            guardedSetting("setCacheMode") { target.setCacheMode(WebSettings.LOAD_DEFAULT) }
            guardedSetting("setDatabaseEnabled") { target.setDatabaseEnabled(true) }
        }
        guardedSetting("setSupportZoom") { target.setSupportZoom(true) }
        guardedSetting("setBuiltInZoomControls") { target.setBuiltInZoomControls(true) }
        guardedSetting("setDisplayZoomControls") { target.setDisplayZoomControls(false) }
        guardedSetting("setAllowContentAccess") { target.setAllowContentAccess(true) }
        guardedSetting("setAllowFileAccess") { target.setAllowFileAccess(true) }
        guardedSetting("setAllowFileAccessFromFileURLs") { target.setAllowFileAccessFromFileURLs(false) }
        guardedSetting("setAllowUniversalAccessFromFileURLs") { target.setAllowUniversalAccessFromFileURLs(false) }
        // Database path: `setDatabasePath` is API < 19 only — n/a.
    }

    /**
     * The `initializePreferences` 20-step order. [url] is the URL
     * the settings apply to (null/blank = the tab's current URL);
     * [reload] is true for a reload (step 10 fires only then).
     * The steps are numbered in the comments, matching FEATURE_MAP
     * §1 / the parity checklist.
     *
     * Bug A-1 (phone verdict #3, 2026-12-04): the 20 steps below
     * call direct WebSettings setters that can throw on a broken
     * platform WebView. Guarding this method also covers A-3
     * (`WebPageTab.reload()` re-applies settings unguarded): a
     * throw anywhere in the steps is logged and the tab keeps its
     * current settings instead of dying. The individually-guarded
     * steps (syncHeaders, UA metadata, TEXT_AUTOSIZING, dark mode)
     * still contain their own throws first, so a failure there
     * does not abort the later steps.
     */
    fun applyPreferences(target: WebSettingsTarget, url: String?, reload: Boolean) {
        runCatching { applyPreferencesUnsafe(target, url, reload) }
            .onFailure { FulgurisLog.e(it, "applyPreferences failed — settings partially applied") }
    }

    private fun applyPreferencesUnsafe(target: WebSettingsTarget, url: String?, reload: Boolean) {
        // Step 1: the `i.x73` WebView setup call with the URL (or
        // the current URL) and flags (false, true). The helper's
        // internals are undecoded (§28.2); the observable part is
        // the effective URL, which anchors every step below.
        val effectiveUrl = url?.takeIf { it.isNotBlank() } ?: target.currentUrl
        val domain = domainOf(effectiveUrl)

        // Step 2: system autofill, from its own pref (1DM's
        // `system_autofill_enabled`, default true — a SEPARATE
        // field from step 12's save-form-data pref `password`,
        // default true; dexdump, 1DM 20.0, fields @b15c/@b189).
        // The interface default keeps it following
        // save-passwords until the host wires a real pref.
        target.setSystemAutofillEnabled(prefs.autofillEnabled)

        // Steps 3–5: the outgoing request headers, built in order
        // (DNT, Save-Data, X-Requested-With) and synchronised to the
        // profile at step 5. GPC rides along (NeoDM addition).
        // The XRW entry is the PER-NAVIGATION decision for the
        // effective URL (1DM's `RequestedWithHeaderPolicy.
        // applyForNavigation`, called from `loadUrl` and
        // `handleRequestedWithAndLoadUrl` — the global
        // `applyGlobal` is only the step-5 baseline inside
        // `initializePreferences`; the per-navigation call is
        // what a navigation actually sends).
        val headers = computeHeadersMap(effectiveUrl)
        target.syncHeaders(headers)

        // Step 6: default text encoding, pref or "UTF-8".
        target.setDefaultTextEncodingName(prefs.textEncoding.ifBlank { "UTF-8" })

        // Step 7: colour mode (dark / force-dark) — the tab's own
        // applyDarkMode; this step calls it, never re-implements it.
        target.applyColorMode()

        // Step 8: geolocation is always enabled at the settings
        // level; the per-site permission prompt is the gate (Batch H
        // §15), not this flag.
        target.setGeolocationEnabled(true)

        // Step 9: plugin state — API < 19 only, n/a (minSdk 29).

        // Step 10: on a reload, (re-)set the user agent from the
        // per-site resolution (NeoDM has no global UA-mode pref;
        // the resolution is the desktop state + per-site UA mode).
        if (reload) {
            applyUserAgentForUrl(target, effectiveUrl)
        }

        // Step 11: Sec-CH-UA client hints, computed from the UA the
        // tab will actually send — only when the XRW header is
        // managed (present in the map), otherwise removed.
        val desktop = resolveDesktopForUrl(
            target.isDesktopMode,
            domainSettings.userAgentMode(domain),
            target.currentUserAgent,
        )
        val withHints = headers.toMutableMap()
        syncChromeClientHintHeaders(withHints, target.currentUserAgent, prefs.userAgent, desktop)
        target.syncHeaders(withHints)

        // Step 12: save form data, unless incognito — from the
        // `password` pref (1DM field @b189, default true), NOT the
        // step-2 autofill pref (see step 2).
        target.setSaveFormData(prefs.savePasswordsEnabled && !isIncognito)

        // Step 13: JavaScript — a blank/start URL is always
        // enabled; otherwise the per-site setting. (A14, corrected
        // by dexdump, 1DM 20.0: the per-site resolver falls back
        // to the GLOBAL pref `cb_javascript`, whose default is
        // TRUE — the DECOMPILE's "default off" was wrong, and
        // NeoDM's per-site default true already matches it.
        // Nuance, NOT implemented: 1DM calls the resolver with
        // `!reload`, so on a reload the global pref wins over the
        // per-site row; NeoDM has no global JS pref, so there is
        // nothing to prefer — the per-site value (default true)
        // is used on reload too.)
        val javaScriptEnabled =
            if (effectiveUrl.isBlank() || isStartPageUrl(effectiveUrl)) true
            else domainSettings.javaScriptEnabled(domain)
        target.setJavaScriptEnabled(javaScriptEnabled)

        // Step 14: layout — text reflow on: NARROW_COLUMNS, then
        // TEXT_AUTOSIZING (try/catch, logs on failure); off: NORMAL.
        if (prefs.textReflowEnabled) {
            target.setLayoutAlgorithm(WebSettings.LayoutAlgorithm.NARROW_COLUMNS)
            try {
                target.setLayoutAlgorithm(WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING)
            } catch (e: Exception) {
                // KitKat-era WebViews crash on TEXT_AUTOSIZING;
                // the narrow-columns fallback already applied.
                FulgurisLog.e(e, "Problem setting LayoutAlgorithm to TEXT_AUTOSIZING")
            }
        } else {
            target.setLayoutAlgorithm(WebSettings.LayoutAlgorithm.NORMAL)
        }

        // Step 15: images — an explicit URL uses its per-site block;
        // the reload path uses the global block; otherwise the
        // per-site block for the current URL.
        val blockImages = when {
            !url.isNullOrBlank() -> domainSettings.blockImages(domain)
            reload -> !prefs.loadImages
            // No explicit URL and not a reload: the per-site block
            // for the current URL (`domain` already resolved from it).
            else -> domainSettings.blockImages(domain)
        }
        target.setLoadsImagesAutomatically(!blockImages)

        // Step 16: JavaScript may always open windows automatically.
        target.setJavaScriptCanOpenWindowsAutomatically(true)

        // Step 17: multiple windows (pop-ups) from the pref — with
        // NeoDM's `!modifiesHeaders` guard. RECORDED DIVERGENCE
        // (A4, dexdump, 1DM 20.0): 1DM sets this from the pref
        // directly, with NO guard (`initializePreferences`
        // offset 017d). The guard stays because it is load-bearing
        // in NeoDM: on WebViews WITHOUT the custom-header /
        // multi-profile features the headers ride the `loadUrl`
        // map, and that path broke page history (#414/#743). On
        // modern WebViews `requestHeaders` is cleared and the pref
        // rules, exactly as in 1DM.
        target.setSupportMultipleWindows(prefs.popupsEnabled && !target.modifiesHeaders)

        // Step 18: wide viewport + overview mode. 1DM has two
        // prefs (`wideViewPort`, field @b154, default true, and
        // `overViewMode`, field @b15a, default true); NeoDM had
        // one overview-mode pref driving both. The interface
        // default keeps the wide viewport following overview mode
        // until the host wires a real pref. (The page-start
        // desktop logic in `WebPageClient` only ever forces the
        // viewport true for desktop+custom-width now — it no
        // longer clears the step-18 value, A5.)
        target.setUseWideViewPort(prefs.wideViewportEnabled)
        target.setLoadWithOverviewMode(prefs.overviewModeEnabled)

        // Step 19: text zoom — the per-site value when the domain
        // has one, else the global size. `DomainSettings.textZoom`
        // already resolves that fallback (a stored row wins over
        // `browserTextSize + 50`).
        target.setTextZoom(domainSettings.textZoom(domain))

        // Step 20: third-party cookies — on unless the per-site
        // block is set; incognito always blocks (spec 023 B-03,
        // Chrome parity).
        target.setAcceptThirdPartyCookies(
            if (isIncognito) false else domainSettings.thirdPartyCookiesEnabled(domain),
        )
    }

    /**
     * The per-site user-agent switch (1DM's
     * `setUserAgent(context, perSiteMode)` on navigation and
     * `setWebViewSettingsOnBackOrForwardPress`): desktop when the
     * tab is in desktop mode or the site's UA mode forces it
     * (mode 2), auto-detect from the UA string for mode 4,
     * otherwise the mobile UA. Only writes when the UA actually
     * changes. Called before [applyPreferences] on navigation so
     * step 11's hints are computed from the final UA.
     */
    /**
     * Bug A-1 (phone verdict #3, 2026-12-04): same guard as
     * [applyPreferences] — this is also called directly from
     * `WebPageTab.applyPerSiteSettingsForNavigation`, outside the
     * 20 steps, so it guards itself.
     */
    fun applyUserAgentForUrl(target: WebSettingsTarget, url: String?) {
        runCatching { applyUserAgentForUrlUnsafe(target, url) }
            .onFailure { FulgurisLog.e(it, "applyUserAgentForUrl failed") }
    }

    private fun applyUserAgentForUrlUnsafe(target: WebSettingsTarget, url: String?) {
        val domain = domainOf(url)
        val desktop = resolveDesktopForUrl(
            target.isDesktopMode,
            domainSettings.userAgentMode(domain),
            target.currentUserAgent,
        )
        val wanted = if (desktop) target.desktopUserAgent else target.mobileUserAgent
        if (target.currentUserAgent != wanted) {
            target.setUserAgentString(wanted)
            target.applyUserAgentMetadata()
        }
    }

    /** The effective request-header map for [target]'s current UA (steps 3–5 + GPC). */
    fun computeRequestHeaders(currentUserAgent: String, isDesktop: Boolean): Map<String, String> =
        computeRequestHeaders(
            dnt = prefs.doNotTrackEnabled,
            saveData = prefs.saveDataEnabled,
            gpc = prefs.gpcEnabled,
            removeIdentifying = prefs.removeIdentifyingHeadersEnabled,
            configuredIdentity = null,
            userAgent = currentUserAgent,
            defaultUserAgent = prefs.userAgent,
            isDesktop = isDesktop,
        )

    /** Steps 3–5 (+ GPC) as a map, before the step-11 hints are added. The XRW entry is the per-navigation decision for [url] (C3). */
    private fun computeHeadersMap(url: String): MutableMap<String, String> {
        val headers = LinkedHashMap<String, String>()
        if (prefs.doNotTrackEnabled) headers[HEADER_DNT] = "1"
        if (prefs.saveDataEnabled) headers[HEADER_SAVEDATA] = "1"
        if (prefs.gpcEnabled) headers[HEADER_GPC] = "1"
        RequestedWithHeaderPolicy.applyForNavigation(
            headers,
            url,
            prefs.removeIdentifyingHeadersEnabled,
            configuredIdentity = null,
        )
        return headers
    }

    companion object {
        const val HEADER_DNT = "DNT"
        const val HEADER_SAVEDATA = "Save-Data"
        const val HEADER_GPC = "Sec-GPC"
        const val HEADER_SEC_CH_UA = "sec-ch-ua"
        const val HEADER_SEC_CH_UA_MOBILE = "sec-ch-ua-mobile"
        const val HEADER_SEC_CH_UA_PLATFORM = "sec-ch-ua-platform"

        /** Every header the applier manages (for clearing stale profile headers). */
        val MANAGED_REQUEST_HEADERS: Set<String> = setOf(
            HEADER_DNT,
            HEADER_SAVEDATA,
            HEADER_GPC,
            RequestedWithHeaderPolicy.HEADER_REQUESTED_WITH,
            HEADER_SEC_CH_UA,
            HEADER_SEC_CH_UA_MOBILE,
            HEADER_SEC_CH_UA_PLATFORM,
        )

        /** Per-site UA mode (1DM's 4-bit `useragent` field, §21): follow the tab's desktop mode. */
        const val USER_AGENT_MODE_DEFAULT = 0
        /** Per-site UA mode: force the desktop UA for this site. */
        const val USER_AGENT_MODE_DESKTOP = 2
        /** Per-site UA mode: decide from the UA string itself. Modes 1 and 3 are undecoded. */
        const val USER_AGENT_MODE_AUTO = 4

        /**
         * The full header computation, pure (all inputs explicit).
         * [WebPageTab.fallbackPrivacyHeaders] delegates here for the
         * DNT/GPC/Save-Data subset.
         */
        fun computeRequestHeaders(
            dnt: Boolean,
            saveData: Boolean,
            gpc: Boolean,
            removeIdentifying: Boolean,
            configuredIdentity: String?,
            userAgent: String,
            defaultUserAgent: String,
            isDesktop: Boolean,
        ): Map<String, String> {
            val headers = LinkedHashMap<String, String>()
            if (dnt) headers[HEADER_DNT] = "1"
            if (saveData) headers[HEADER_SAVEDATA] = "1"
            if (gpc) headers[HEADER_GPC] = "1"
            RequestedWithHeaderPolicy.applyGlobal(headers, removeIdentifying, configuredIdentity)
            syncChromeClientHintHeaders(headers, userAgent, defaultUserAgent, isDesktop)
            return headers
        }

        /**
         * Step 11: Sec-CH-UA hints. Only when the `X-Requested-With`
         * header is managed (present in the map) are the hints sent;
         * otherwise all three are removed.
         */
        fun syncChromeClientHintHeaders(
            headers: MutableMap<String, String>,
            userAgent: String,
            defaultUserAgent: String,
            isDesktop: Boolean,
        ) {
            if (!headers.containsKey(RequestedWithHeaderPolicy.HEADER_REQUESTED_WITH)) {
                headers.remove(HEADER_SEC_CH_UA)
                headers.remove(HEADER_SEC_CH_UA_MOBILE)
                headers.remove(HEADER_SEC_CH_UA_PLATFORM)
            } else {
                headers[HEADER_SEC_CH_UA] = getChromeClientHintUa(userAgent, defaultUserAgent)
                headers[HEADER_SEC_CH_UA_MOBILE] = getChromeClientHintMobile(isDesktop)
                headers[HEADER_SEC_CH_UA_PLATFORM] = getChromeClientHintPlatform(userAgent)
            }
        }

        /** `?0` on desktop, `?1` on mobile. */
        fun getChromeClientHintMobile(isDesktop: Boolean): String = if (isDesktop) "?0" else "?1"

        /** `"Windows"` / `"macOS"` / `"Android"` / `"iOS"` / `"Linux"`, quoted. */
        fun getChromeClientHintPlatform(userAgent: String?): String =
            "\"" + getClientHintPlatformValue(userAgent) + "\""

        /**
         * The platform value, from the UA string. Falls back to
         * `"Android"` (a mobile browser's default) when the UA is
         * blank or matches nothing.
         */
        fun getClientHintPlatformValue(userAgent: String?): String {
            if (!userAgent.isNullOrEmpty()) {
                if (userAgent.contains("Windows NT")) return "Windows"
                // iOS before "Mac OS X" (fix 2026-12-03, re-audit
                // R-7): a real iPhone/iPad UA contains "like Mac OS
                // X", so checking Mac first read iOS as macOS in
                // the sec-ch-ua-platform hint. Matches
                // platformValueFromUa (utils/UserAgent.kt), which
                // already checks iOS first.
                if (userAgent.contains("iPhone") || userAgent.contains("iPad") || userAgent.contains("iPod")) return "iOS"
                if (userAgent.contains("Macintosh") || userAgent.contains("Mac OS X")) return "macOS"
                if (userAgent.contains("Android")) return "Android"
                if (userAgent.contains("Linux") || userAgent.contains("X11")) return "Linux"
            }
            return "Android"
        }

        /**
         * The `sec-ch-ua` brands list, from the Chromium version in
         * the UA (falling back to the default UA's version).
         * 1DM greases and shuffles the brand list per version
         * (anti-fingerprinting); NeoDM uses the fixed conventional
         * form — the Chromium and Google Chrome versions are exact.
         */
        fun getChromeClientHintUa(userAgent: String?, defaultUserAgent: String): String {
            val full = extractChromiumVersion(userAgent)
                ?: extractChromiumVersion(defaultUserAgent)
                ?: "0.0.0.0"
            val major = full.substringBefore('.')
            return "\"Chromium\";v=\"$major\", \"Google Chrome\";v=\"$major\", \"Not-A.Brand\";v=\"99\""
        }

        /** The `Chrome/x.y.z.w` token in [userAgent], or null. */
        fun extractChromiumVersion(userAgent: String?): String? {
            if (userAgent.isNullOrEmpty()) return null
            return CHROME_VERSION_REGEX.find(userAgent)?.groupValues?.getOrNull(1)
        }

        private val CHROME_VERSION_REGEX = Regex("Chrome/(\\d+\\.\\d+\\.\\d+\\.\\d+)")

        /** Desktop when the tab is in desktop mode, the site forces it (mode 2), or mode 4 auto-detects it. */
        fun resolveDesktopForUrl(
            desktopMode: Boolean,
            userAgentMode: Int,
            currentUserAgent: String,
        ): Boolean =
            desktopMode || userAgentMode == USER_AGENT_MODE_DESKTOP ||
                (userAgentMode == USER_AGENT_MODE_AUTO && isDesktopUserAgentString(currentUserAgent))

        /**
         * Desktop UA detection: contains `Windows NT`, `Macintosh`
         * or `X11`, or `Linux` without `Android`.
         */
        fun isDesktopUserAgentString(userAgent: String?): Boolean {
            if (userAgent.isNullOrEmpty()) return false
            if (userAgent.contains("Windows NT") ||
                userAgent.contains("Macintosh") ||
                userAgent.contains("X11")
            ) return true
            return userAgent.contains("Linux") && !userAgent.contains("Android")
        }

        /** `WOW64` in the UA (32-bit browser on 64-bit Windows). */
        fun isWow64UserAgent(userAgent: String?): Boolean =
            userAgent != null && userAgent.contains("WOW64")

        /** Host part of [url] (lower-cased), or "" when blank/unparseable (the "global" domain). */
        fun domainOf(url: String?): String =
            if (url.isNullOrBlank()) "" else RequestedWithHeaderPolicy.hostOf(url) ?: ""

        /** True for NeoDM's start pages (new-tab page / blank) — JavaScript is always on there. */
        fun isStartPageUrl(url: String?): Boolean =
            url != null && (
                url == Uris.FulgurisHome ||
                    url == Uris.FulgurisIncognito ||
                    url == Uris.FulgurisStart ||
                    url == Uris.AboutHome ||
                    url == Uris.AboutBlank ||
                    url == Uris.AboutIncognito
                )
    }
}

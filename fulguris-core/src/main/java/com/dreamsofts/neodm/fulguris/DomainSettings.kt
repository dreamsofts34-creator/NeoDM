package com.dreamsofts.neodm.fulguris

/**
 * Per-site (per-domain) browser settings.
 *
 * This replaces Fulguris's `DomainPreferences` (a SharedPreferences-backed
 * class keyed by domain, with override/local/parent resolution). The
 * forked core asks for the settings of the domain it is about to load;
 * the host backs this with NeoDM's own per-site store (spec 015),
 * falling back to the global defaults when a domain has no override.
 *
 * NeoDM code; not forked from Fulguris.
 */
interface DomainSettings {

    /** Desktop mode forced for this domain. */
    fun desktopMode(domain: String): Boolean

    /** Forced dark mode for this domain. */
    fun darkMode(domain: String): Boolean

    /** JavaScript allowed for this domain. */
    fun javaScriptEnabled(domain: String): Boolean

    /** Third-party cookies allowed for this domain. */
    fun thirdPartyCookiesEnabled(domain: String): Boolean

    /** DOM storage allowed for this domain. */
    fun domStorageEnabled(domain: String): Boolean

    /** Geolocation allowed for this domain. */
    fun locationEnabled(domain: String): Boolean

    /** What to do when a link wants to open another app. */
    fun launchApp(domain: String): NoYesAsk

    /** What to do when a page has an SSL error. */
    fun sslError(domain: String): NoYesAsk

    /**
     * Spec 025 H (§14): ignore SSL errors for this site (the
     * remembered "always ignore" choice — checked at the top of
     * `onReceivedSslError`, so the site proceeds without asking).
     */
    fun ignoreSslErrors(domain: String): Boolean

    /**
     * Spec 025 H (§14): upgrade this site to HTTPS (1DM's
     * `httpsEverywhere`). The accessor is the per-site read; the
     * upgrade step itself lives in the request pipeline (Batch B).
     */
    fun httpsEverywhere(domain: String): Boolean

    /** Spec 025 H (§15): block WebRTC IP leaks for this site. */
    fun blockWebRTCLeak(domain: String): Boolean

    /** Spec 025 H (§15): this site may open external apps. */
    fun allowOpenExternalApp(domain: String): Boolean

    /** Spec 025 H (§15): ask before this site opens a new tab. */
    fun askOpenTab(domain: String): Boolean

    /** Text zoom for this domain (percent, 100 = normal). Falls back
     * to the global text size when the domain has no override. */
    fun textZoom(domain: String): Int

    /** Images blocked for this domain (spec 025 Batch A, §1 step 15). */
    fun blockImages(domain: String): Boolean

    /**
     * Ad-blocking enabled for this domain (spec 025 Batch B, §2
     * step 8 — 1DM's `mAdBlock.isBlockAd(pageUrl)`): the global
     * toggle AND not per-site off.
     */
    fun adBlockEnabled(domain: String): Boolean

    /**
     * Spec 025 Batch D (§3): the AJAX/fetch override mode for this
     * domain (1DM's `getAjaxOverrideMode()`): a bitmask — bit 1 =
     * capture/log (record every request and its response in the
     * tab's resource list, and ask the ad-blocker whether the
     * connection may proceed), bit 4 = relay (the document-start
     * script creates `window.__ndmWebResourceRelay` and
     * relay-eligible requests go through the native
     * `WebResourceRelay`, Batch F-RELAY). Bit 2 is unused by
     * NeoDM's AJAX script — the old KDoc's "2 = block" was never
     * implemented (neutering is driven by the
     * `isAjaxConnectionAllowed` allow check, not by the mode).
     * Default 1 — capture-only, because the media sniffer needs
     * capture ON to see anything.
     *
     * Backing (relay activation, 2026-12-03): implementations
     * backed by the per-site store read the stored
     * `SiteSettings.ajaxOverrideMode` for the domain — 1 when the
     * site has no record, so a site with no record behaves exactly
     * as before this lane. This interface default (1) is the
     * fallback for implementations without a store. The production
     * host override is one line:
     * `override fun getAjaxOverrideMode(domain: String): Int =
     * siteSettings(domain).ajaxOverrideMode`.
     *
     * 1DM divergence (documented, not silent): 1DM computes this
     * mode per URL instead of storing it — its
     * `JSInterface.getAjaxOverrideMode` (smali) returns 0 when the
     * per-URL capture gate fails / the URL is a DDOS-check URL, 1
     * or 3 (a global flag adds bit 2) otherwise, and ORs bit 4
     * when a relay-eligibility predicate matches the URL. No
     * per-site ajax-mode field exists in 1DM's
     * `WebsiteSettingsInfo`. NeoDM stores the mode per site; this
     * field is the setter path that makes bit 4 reachable. The
     * per-site UI is Batch J (Beta.7).
     */
    fun getAjaxOverrideMode(domain: String): Int = 1

    /**
     * Spec 025 Batch D (§3): the popup override mode for this
     * domain (1DM's `getPopupOverrideMode()`): 0 = off (let
     * `window.open` through natively), 1 = capture (record the call
     * through `prepareWindowOpen` so the native side can match it
     * to a token), 2 = block-and-log (record and refuse it in JS).
     * Default 1: the native side vetoes a popup the JS side
     * recorded (the one-shot `DISABLE_NEW_WINDOW` flag) unless the
     * site explicitly allows popups, in which case the host returns
     * 0 here (see [isPopupAllowed]).
     */
    fun getPopupOverrideMode(domain: String): Int = 1

    /**
     * Spec 025 Batch D (§3): the text-selection mode for this
     * domain (1DM's `getTextSelectionMode()`): 0 = off (leave text
     * selection alone), 1 = force-enable (the script overrides the
     * page's `user-select: none` and context-menu suppression so
     * the user can select text). Default 0 — forcing selection
     * everywhere can break pages; it is an opt-in per-site
     * override (Batch J / K3).
     */
    fun getTextSelectionMode(domain: String): Int = 0

    /**
     * Spec 025 Batch D (§3): the viewport mode for this domain
     * (1DM's `getViewportMode()`): 0 = off (leave the viewport
     * meta tag alone), 1 = desktop viewport (the script rewrites
     * the viewport meta so a desktop page renders at full width).
     * Default 0 — the desktop-mode viewport is already handled by
     * the core's own `SetMetaViewport` script; installing both
     * would conflict.
     */
    fun getViewportMode(domain: String): Int = 0

    /**
     * Spec 025 Batch D (§3): whether the WebSocket override is
     * enabled for this domain (1DM's `getWebSocketOverrideMode()`
     * != 0 — a boolean read; the mode itself is off/on only):
     * when true, the script records every WebSocket connection
     * (URL, protocol, origin) in the tab's resource list. Default
     * false — WebSocket capture is opt-in (Batch F wires it into
     * the sniffer).
     */
    fun isWebSocketOverrideEnabled(domain: String): Boolean = false

    /**
     * Spec 025 Batch D (§3): whether the resource-type-hints
     * script is enabled for this domain (1DM's
     * `getResourceTypeHintsMode()`): when true, the script reports
     * every resource URL it sees (scripts, styles, images, media)
     * to the bridge. Default true — the reporting is gated at
     * runtime by the user-script generation (Batch K2), which is
     * -1 until then, so the script installs but stays dormant.
     */
    fun isResourceTypeHintsEnabled(domain: String): Boolean = true

    /**
     * Spec 025 Batch D (§8): whether this site may open popups
     * (the 1DM popup policy, read at the JS layer): true = popups
     * open natively (the JS override is off for the site), false =
     * the JS records the call and the native side vetoes it unless
     * the user allows it. Default false — the safe BLOCK default
     * (Batch C's `PopupPolicy` default is BLOCK; the host returns
     * the per-site policy here).
     */
    fun isPopupAllowed(domain: String): Boolean = false

    /**
     * The site itself is blocked for this domain (spec 025 Batch B,
     * §2 step 6 — 1DM's `getBlockWebsite() == 1`): a navigation to
     * it is answered with the block page.
     */
    fun blockWebsite(domain: String): Boolean

    /**
     * Per-site user-agent mode for this domain (spec 025 Batch A,
     * §21): 0 = follow the tab's desktop mode, 2 = force the desktop
     * UA, 4 = auto-detect from the UA string (see
     * `WebViewSettingsApplier.USER_AGENT_MODE_*`).
     */
    fun userAgentMode(domain: String): Int

    /**
     * Spec 025 Batch F (§5 rows 22–24): the media sniffer's per-site
     * settings. The host backs these with NeoDM's per-site store
     * (the `SiteSettings` fields); the defaults are 1DM's.
     * `captureResources` defaults TRUE — 1DM's `m9076(pageUrl, true,
     * null)` (DECOMPILE.md:258) — so the Grabber is never
     * permanently empty for a site with no override.
     */
    fun getCaptureResources(domain: String): Boolean = true

    /** Spec 025 Batch F (§5): iframe/subdocument resources are cached for the Grabber. */
    fun getCacheIFrameUrlsEnabled(domain: String): Boolean = true

    /** Spec 025 Batch F (§5): additional content types the sniffer treats as downloadable. */
    fun getAdditionalContentTypesInSniffer(domain: String): Set<String> = emptySet()

    /** Spec 025 Batch F (§5): additional file extensions the sniffer treats as downloadable. */
    fun getAdditionalFileExtensionsInSniffer(domain: String): Set<String> = emptySet()

    /**
     * Spec 025 Batch F (§5): the combined file-type-and-content-type
     * string for this site (the stored `additionalFileTypeAndContentType`
     * field, as-is).
     */
    fun getAdditionalFileTypeAndContentTypeInSnifferStr(domain: String): String = ""

    /** Spec 025 Batch F (§5): additional resource sniffing for this site. */
    fun getAdditionalResourceSniffing(domain: String): Boolean = false

    /** Spec 025 Batch F (§5): additional resource content types for this site. */
    fun getAdditionalResourceContentTypes(domain: String): Set<String> = emptySet()

    /** Spec 025 Batch F (§5): additional resource extensions for this site. */
    fun getAdditionalResourceExtensions(domain: String): Set<String> = emptySet()

    /** Record a per-domain override. `null` values clear the override
     *  (the domain falls back to the global default). */
    fun setDomainOverride(
        domain: String,
        desktopMode: Boolean? = null,
        darkMode: Boolean? = null,
        javaScriptEnabled: Boolean? = null,
        thirdPartyCookiesEnabled: Boolean? = null,
        domStorageEnabled: Boolean? = null,
        locationEnabled: Boolean? = null,
        launchApp: NoYesAsk? = null,
        sslError: NoYesAsk? = null,
        blockImages: Boolean? = null,
        useragent: Int? = null,
    )
}

/**
 * A three-way choice: yes, no, or ask the user.
 * (Fulguris's `NoYesAsk`; the fork keeps the name and meaning.)
 */
enum class NoYesAsk {
    YES,
    NO,
    ASK
}

/**
 * Spec 025 H (§15): whether the WebRTC leak guard applies for a
 * site — the per-site `blockWebRTCLeak` flag AND WebRTC enabled
 * globally. The guard itself is injected by the document-start
 * script (Batch D); this is the decision it consults. Pure, so the
 * gate is testable without a settings store.
 */
fun shouldApplyWebRtcLeakGuard(blockWebRTCLeak: Boolean, webRtcEnabled: Boolean): Boolean =
    blockWebRTCLeak && webRtcEnabled

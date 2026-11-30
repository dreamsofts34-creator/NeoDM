package com.dreamsofts.neodm.browser

/**
 * Web-platform policy (Phase 4.7, T068–T073; FR-445–FR-453, contracts
 * §6.3–§6.4).
 *
 * Pure Kotlin — NO `android.webkit.*` here (D-4B-9, contracts §1.1).
 * The policy (what to allow / ask / remember, per site) lives in this
 * object as pure functions over plain data types; `SystemWebViewEngine`
 * (lane 4A) owns ALL `WebViewClient`/`WebChromeClient` overrides and
 * translates framework params (`FileChooserParams`, `PermissionRequest`,
 * `SslErrorHandler`, …) to these plain types and back.
 *
 * Per-site memory lives in `browser.db` (`permissions_per_site`,
 * `site_settings` — lane 4A, T012); this object only decides, given the
 * stored grant. Settings keys (`https_only_mode`,
 * `default_ua_profile`) arrive via the IPC settings snapshot (D-4B-3);
 * the engine applies them.
 *
 * On-device only (Decision 4-8): uploads, permission prompts,
 * fullscreen/PiP, OAuth, cert-interstitial rendering — JVM tests prove
 * this state machine/policy only, never the WebView behaviour.
 */

/** A permission a page can request. */
enum class SitePermission { CAMERA, MICROPHONE, LOCATION, NOTIFICATIONS }

/** The stored per-site grant (data-model §2 `permissions_per_site`). */
enum class PermissionGrant { ASK, ALLOW, DENY }

/** What the browser does when a page requests a permission. */
enum class PermissionOutcome { PROMPT, ALLOW, DENY }

/** What happens when a page wants to leave the WebView. */
enum class ExternalUrlAction {
    /** Normal navigation inside the WebView. */
    OPEN_IN_APP,
    /** Open the external app only after user confirmation — every time. */
    CONFIRM,
}

/** What happens on a TLS certificate error. */
enum class CertAction {
    /** Show the interstitial; the user chooses. Never a silent bypass. */
    SHOW_INTERSTITIAL,
    /** Proceed — only ever as the user's explicit interstitial choice. */
    PROCEED,
}

/** HTTPS-only mode outcome for a navigation. */
sealed class HttpsOnlyAction {
    /** Allowed as-is (https, or HTTP when HTTPS-only is off). */
    data object Allow : HttpsOnlyAction()

    /** Upgrade the URL to https and navigate there. */
    data class UpgradeToHttps(val httpsUrl: String) : HttpsOnlyAction()

    /** Block and tell the user why (fallback notice). */
    data class BlockWithNotice(val reason: String) : HttpsOnlyAction()
}

/** What a `window.open` / `target=_blank` request does. */
enum class WindowOpenAction {
    /** Open as a new tab. */
    NEW_TAB,
    /** Block the popup and report it to the user. */
    BLOCK_AND_REPORT,
}

/** File-chooser sources (FR-445). */
enum class ChooserSource { CAMERA, GALLERY, FILES }

/** `beforeunload` outcome. */
enum class BeforeUnloadAction { SHOW_CONFIRM, ALLOW_NAVIGATION }

/** HTTP-auth outcome — always prompt; never auto-fill (contracts §6.6). */
enum class HttpAuthAction { PROMPT }

/** JS-dialog outcome — handled natively. */
enum class JsDialogAction { SHOW_NATIVE, DISMISS }

/** Print / save-as-PDF outcome — the native print sheet. */
enum class PrintAction { SHOW_PRINT_SHEET }

/** Fullscreen / Picture-in-Picture state. */
enum class FullscreenState { HIDDEN, SHOWING, PICTURE_IN_PICTURE }

object WebPlatform {

    /**
     * Permission decision (T069, FR-446, contracts §6.3).
     *
     * Camera/mic/location NEVER default to ALLOW: no stored grant means
     * PROMPT. A stored ALLOW/DENY is honoured; ASK prompts again.
     * The caller persists the user's choice in `permissions_per_site`.
     */
    fun decidePermission(permission: SitePermission, stored: PermissionGrant?): PermissionOutcome =
        when (stored) {
            null -> PermissionOutcome.PROMPT
            PermissionGrant.ASK -> PermissionOutcome.PROMPT
            PermissionGrant.ALLOW -> PermissionOutcome.ALLOW
            PermissionGrant.DENY -> PermissionOutcome.DENY
        }

    /**
     * External-URL classification (T072, FR-451, contracts §6.4).
     *
     * `intent://`, custom schemes (`tel:`, `mailto:`, app schemes) and
     * app-links ALWAYS need user confirmation — every time, no
     * remember-forever. Plain http(s) navigates inside the WebView.
     */
    fun classifyExternalUrl(url: String, isAppLink: Boolean = false): ExternalUrlAction {
        val lower = url.lowercase()
        if (isAppLink) return ExternalUrlAction.CONFIRM
        if (lower.startsWith("intent://")) return ExternalUrlAction.CONFIRM
        if (lower.startsWith("http://") || lower.startsWith("https://")) return ExternalUrlAction.OPEN_IN_APP
        return ExternalUrlAction.CONFIRM
    }

    /**
     * Certificate error (T072, FR-450, contracts §6.4): always show the
     * interstitial. The engine never proceeds silently; [CertAction.PROCEED]
     * is only ever the user's explicit choice inside the interstitial.
     */
    fun onCertError(): CertAction = CertAction.SHOW_INTERSTITIAL

    /**
     * HTTPS-only mode (T073, FR-453). HTTP navigations upgrade to https
     * when the mode is on; https navigations and HTTP-when-off are
     * allowed as-is. When an upgrade is impossible the ENGINE shows the
     * user-told fallback ([HttpsOnlyAction.BlockWithNotice]) — this
     * function never silently loads the http page.
     */
    fun httpsOnlyAction(url: String, httpsOnlyEnabled: Boolean): HttpsOnlyAction {
        if (!httpsOnlyEnabled) return HttpsOnlyAction.Allow
        if (url.lowercase().startsWith("https://")) return HttpsOnlyAction.Allow
        if (url.lowercase().startsWith("http://")) {
            return HttpsOnlyAction.UpgradeToHttps("https://" + url.substring("http://".length))
        }
        return HttpsOnlyAction.BlockWithNotice("Only secure (https) pages are allowed in HTTPS-only mode.")
    }

    /** Safe Browsing (T073, FR-453): whether this URL gets a Safe Browsing check. */
    fun shouldCheckUrl(url: String, safeBrowsingEnabled: Boolean): Boolean = safeBrowsingEnabled

    /**
     * Do-Not-Track / Global Privacy Control headers (T073, FR-453).
     * Sent only when the user enabled them; otherwise nothing is sent.
     */
    fun trackingHeaders(dntEnabled: Boolean, gpcEnabled: Boolean): Map<String, String> =
        buildMap {
            if (dntEnabled) put("DNT", "1")
            if (gpcEnabled) put("Sec-GPC", "1")
        }

    /** Third-party-cookie control (T073): the per-site setting decides. */
    fun thirdPartyCookiesAllowed(siteSetting: Boolean): Boolean = siteSetting

    /** Per-site JavaScript toggle (T073): the site override wins; with no override the global default applies. */
    fun javaScriptEnabled(siteOverride: Boolean?, globalDefault: Boolean): Boolean =
        siteOverride ?: globalDefault

    /**
     * `window.open` / `target=_blank` / multi-window (T070, FR-447):
     * a user gesture opens a new tab; an unsolicited popup is blocked
     * and reported.
     */
    fun windowOpenAction(isUserGesture: Boolean): WindowOpenAction =
        if (isUserGesture) WindowOpenAction.NEW_TAB else WindowOpenAction.BLOCK_AND_REPORT

    /**
     * File chooser (T068, FR-445): camera / gallery / files — all three
     * when the device has a camera, otherwise gallery + files. The
     * engine renders the chooser; the upload completes through it.
     */
    fun chooserOptions(hasCamera: Boolean): List<ChooserSource> =
        if (hasCamera) {
            listOf(ChooserSource.CAMERA, ChooserSource.GALLERY, ChooserSource.FILES)
        } else {
            listOf(ChooserSource.GALLERY, ChooserSource.FILES)
        }

    /** JS dialogs (T070, FR-448): handled natively, never auto-dismissed. */
    fun jsDialogAction(): JsDialogAction = JsDialogAction.SHOW_NATIVE

    /** HTTP auth (T070, FR-448): always prompt; passwords go through Autofill only. */
    fun httpAuthAction(): HttpAuthAction = HttpAuthAction.PROMPT

    /** `beforeunload` (T070, FR-448): confirm only when there are unsaved changes. */
    fun beforeUnloadAction(hasUnsavedChanges: Boolean): BeforeUnloadAction =
        if (hasUnsavedChanges) BeforeUnloadAction.SHOW_CONFIRM else BeforeUnloadAction.ALLOW_NAVIGATION

    /** Fullscreen video (T071, FR-449): entering fullscreen shows the custom view. */
    fun enterFullscreen(): FullscreenState = FullscreenState.SHOWING

    /** Returning from fullscreen restores the page. */
    fun exitFullscreen(): FullscreenState = FullscreenState.HIDDEN

    /** Picture-in-Picture (T071, FR-449). */
    fun enterPictureInPicture(): FullscreenState = FullscreenState.PICTURE_IN_PICTURE

    /** Print / save-as-PDF (T072, FR-452): the native print sheet. */
    fun printAction(): PrintAction = PrintAction.SHOW_PRINT_SHEET
}

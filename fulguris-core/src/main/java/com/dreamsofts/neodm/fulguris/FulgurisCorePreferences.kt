package com.dreamsofts.neodm.fulguris

import com.dreamsofts.neodm.fulguris.view.LayerType
import com.dreamsofts.neodm.fulguris.view.NewTabPosition
import com.dreamsofts.neodm.fulguris.view.RenderingMode

/**
 * The only browser preferences the forked Fulguris core reads.
 *
 * This replaces Fulguris's `UserPreferences` (a SharedPreferences-backed
 * class with ~60 fields). The core must not know how NeoDM stores its
 * settings: the host app implements this interface over its own settings
 * store (DataStore), and the core re-reads the values whenever it
 * (re-)initialises a tab's WebView, so a change applies on next resume.
 *
 * NeoDM code; not forked from Fulguris. Defaults mirror Fulguris's
 * defaults except where NeoDM differs (noted per field).
 */
interface FulgurisCorePreferences {

    /** The URL loaded for the home button / a new tab. NeoDM: the NTP. */
    val homepage: String

    /** Effective (mobile) user-agent string. */
    val userAgent: String

    /** Desktop user-agent string, used when a tab is in desktop mode. */
    val desktopUserAgent: String

    /** Default text encoding for pages. */
    val textEncoding: String

    /** Where a newly opened tab is inserted. */
    val newTabPosition: NewTabPosition

    /** Maximum number of open tabs. NeoDM has no paid tier, so this is
     *  effectively unlimited (10000); Fulguris capped free users at 20
     *  via Sponsorship — that cap is deliberately NOT carried over. */
    val maxTabCount: Int

    /** Restore open tabs on startup. */
    val restoreTabsOnStartup: Boolean

    /** Allow sites to open pop-up windows. */
    val popupsEnabled: Boolean

    /** Load images automatically. */
    val loadImages: Boolean

    /** Force pages to allow pinch zoom. */
    val forceZoom: Boolean

    /** Text zoom, 0–100 (50 = 100%). */
    val browserTextSize: Int

    /** Reflow text on double-tap (TextReflow.js). */
    val textReflowEnabled: Boolean

    /** Send DNT / Save-Data / remove identifying headers. */
    val doNotTrackEnabled: Boolean
    val saveDataEnabled: Boolean
    val removeIdentifyingHeadersEnabled: Boolean

    /** Send the Global Privacy Control header (spec 021 B-06). */
    val gpcEnabled: Boolean

    /** Safe Browsing (spec 021 B-06). */
    val safeBrowsingEnabled: Boolean

    /** Allow pages to use WebRTC (camera/mic). */
    val webRtcEnabled: Boolean

    /** Let pages store passwords (WebView credential store). */
    val savePasswordsEnabled: Boolean

    /**
     * System autofill for web forms (step 2). 1DM has a SEPARATE
     * pref for this (`system_autofill_enabled`, default true) from
     * the save-form-data pref (`password`, default true, step 12):
     * the two were collapsed into [savePasswordsEnabled] in NeoDM.
     * The default keeps the old behaviour (autofill follows save
     * passwords) until the host wires a real pref; the applier
     * reads this one for step 2 and [savePasswordsEnabled] for
     * step 12.
     */
    val autofillEnabled: Boolean get() = savePasswordsEnabled

    /** Page rendering mode (normal / inverted / grayscale / …). */
    val renderingMode: RenderingMode

    /** WebView layer type (hardware / software / none). */
    val layerType: LayerType

    /** Use wide viewport + overview mode. */
    val overviewModeEnabled: Boolean

    /**
     * Wide viewport on its own (step 18). 1DM has a SEPARATE pref
     * for this (`wideViewPort`, default true) from the overview
     * pref (`overViewMode`, default true): the two were collapsed
     * into [overviewModeEnabled] in NeoDM. The default keeps the
     * old behaviour (wide viewport follows overview mode) until
     * the host wires a real pref; the applier reads this one for
     * `setUseWideViewPort` and [overviewModeEnabled] for
     * `setLoadWithOverviewMode`.
     */
    val wideViewportEnabled: Boolean get() = overviewModeEnabled

    /** Block ads / trackers via the core's AdBlocker. */
    val adBlockEnabled: Boolean

    /** Element hiding (ad-block CSS injection). Currently unused: the
     *  fork's engine does request blocking; cosmetic hiding lands
     *  with Batch C's engine (the facade's cosmetic cache). Kept so
     *  the setting survives if element hiding is added later. */
    val elementHide: Boolean

    /** Verbose logging from the core. */
    val isLog: Boolean

    /** Scrollbar appearance. */
    val scrollbarSize: Int
    val scrollbarFading: Boolean
    val scrollbarFadeDuration: Int
    val scrollbarDelayBeforeFade: Int

    /** Toolbars at the bottom of the screen. NeoDM: false (top). */
    val toolbarsBottom: Boolean

    /** Desktop-mode viewport width. */
    val desktopWidth: Int

    /** Pull-to-refresh gesture on the page. The host implements the
     *  gesture; the core only reads the flag. */
    val pullToRefresh: Boolean

    /** Whether the app itself is in dark theme. The core needs this
     *  to decide the WebView's forced-dark strategy (a page gets the
     *  dark web theme when the app is dark, even without forced dark
     *  mode). The host reads NeoDM's theme setting. */
    val appDarkTheme: Boolean
}

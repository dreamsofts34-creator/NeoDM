package com.dreamsofts.neodm.fulguris.adblock

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * The step-3 surrogate / redirect factory (spec 025, re-audit R-1 /
 * audit B4 — 1DM's static `i.m70` check).
 *
 * 1DM's check maps well-known tracker/ad script filenames to
 * neutered placeholder responses, so a first-party / self-hosted
 * copy of a known tracker loads as a stub instead of running — and
 * a page that depends on the script's globals keeps working instead
 * of throwing. The decoded filename list (dex `Li/m70;.ۦۖ�`, 1982
 * insns — see `proof-gap-browser-settings.md` §B4) is the map's
 * key set; the dex evidence lists the filenames, NOT which
 * placeholder each one maps to, so the filename→surrogate pairing
 * below is a best-effort reconstruction from the catalog (see the
 * judgment calls at the end of this KDoc).
 *
 * Matching: the URL's last path segment, exact, case-insensitive,
 * with the query string and fragment stripped — a filename match
 * only, never a substring (a legit `my-google-analytics.js`
 * must not be stubbed). Anything else returns null and the request
 * passes through untouched.
 *
 * Position: the pipeline consults this at step 3 (and again at
 * step 5, after localhost remapping) — BEFORE the step-8
 * ad-block gate, exactly where 1DM's check sits. The factory is
 * therefore unconditional: a known tracker filename is stubbed
 * even on a page whose ad-blocking is off, because the check is
 * about the FILENAME, not about a list rule for the page.
 *
 * Why the content is mirrored here instead of read from
 * [ScriptletCatalog]: `:fulguris-core` cannot depend on
 * `:feature-browser` — the dependency runs the other way
 * (`:feature-browser` → `:fulguris-core`), so an edge back would
 * be a module cycle, and the host (the only module that sees both)
 * is not the place for a per-request factory the pipeline calls on
 * the network thread. Every entry below therefore names the
 * catalog resource it mirrors (`catalogName`) and carries the SAME
 * bytes / MIME the catalog's `$redirect=` / scriptlet entry has —
 * no new surrogate content is invented here. If the catalog ever
 * changes a stub, this map's copy must change with it (grep for
 * the catalog name); a future lane that can reach the catalog from
 * here should delegate instead of mirroring.
 *
 * Judgment calls (dex gives filenames, not targets):
 * - `amazon_ads.js` → the `amazon-apstag` stub (the catalog's only
 *   Amazon stub — it defines the `apstag` global the page expects).
 * - `google-ima.js`, `ampproject_v0.js`, `hd-main.js`,
 *   `monkeybroker.js`, `ligatus_angular-tag.js` → empty JS
 *   (`noopjs`): no matching catalog stub exists, so the quiet
 *   neuter is an empty script, not an error.
 * - `html-load.js` → empty JS (`noopjs`): it is requested as a
 *   script, so the quiet neuter is executable JS; a `text/html`
 *   answer would only produce a MIME-type console error.
 * - `noeval-silent.js` → the `noeval` stub, `popads-dummy.js` →
 *   the `popads` stub, `google-analytics_cx_api.js` /
 *   `google-analytics_inpage_linkid.js` → the `google-analytics`
 *   stub (same family, same globals).
 * - The dex list ends with "…" — more filenames may exist in 1DM
 *   than the 30 mapped here; only the evidenced ones are mapped.
 */
object SurrogateResponses {

    /** One mapped filename: the catalog resource it mirrors, its MIME, and its bytes. */
    private data class Surrogate(val catalogName: String, val mime: String, val bytes: ByteArray)

    // -- Scriptlet stubs (exact copies of the catalog's own JS) -------------

    /** Mirrors `ScriptletCatalog` `google-analytics`. */
    private const val GOOGLE_ANALYTICS_JS =
        """(function(){window.ga=function(){};window._gaq={push:function(){}};window.GoogleAnalyticsObject='ga';})();"""

    /** Mirrors `ScriptletCatalog` `googletagmanager-gtm`. */
    private const val GOOGLE_TAG_MANAGER_JS =
        """(function(){window.dataLayer=window.dataLayer||[];window.gtag=function(){};window.google_tag_manager={};})();"""

    /** Mirrors `ScriptletCatalog` `noeval`. */
    private const val NOEVAL_JS =
        """(function(){window.eval=function(){return undefined;};})();"""

    /** Mirrors `ScriptletCatalog` `nobab`. */
    private const val NOBAB_JS =
        """(function(){window.bab=function(){};window.bab_detect=function(){return false;};})();"""

    /** Mirrors `ScriptletCatalog` `nofab`. */
    private const val NOFAB_JS =
        """(function(){window.FuckAdBlock=function(){};window.BlockAdBlock=function(){};})();"""

    /** Mirrors `ScriptletCatalog` `doubleclick`. */
    private const val DOUBLECLICK_JS =
        """(function(){window.googletag=window.googletag||{};window.googletag.cmd=window.googletag.cmd||[];})();"""

    /** Mirrors `ScriptletCatalog` `amazon-apstag`. */
    private const val AMAZON_APSTAG_JS =
        """(function(){window.apstag={fetchBids:function(){},init:function(){},setDisplayBids:function(){}};})();"""

    /** Mirrors `ScriptletCatalog` `chartbeat`. */
    private const val CHARTBEAT_JS =
        """(function(){window._sf_async_config={};window._sf_endpt=function(){};})();"""

    /** Mirrors `ScriptletCatalog` `outbrain`. */
    private const val OUTBRAIN_JS =
        """(function(){window.OUTBRAIN={call:function(){},callPure:function(){}};})();"""

    /** Mirrors `ScriptletCatalog` `scorecardresearch`. */
    private const val SCORECARD_JS =
        """(function(){window.COMSCORE={beacon:function(){}};window._comscore=[];})();"""

    /** Mirrors `ScriptletCatalog` `addthis`. */
    private const val ADDTHIS_JS =
        """(function(){window.addthis={init:function(){},layers:{refresh:function(){}}};})();"""

    /** Mirrors `ScriptletCatalog` `popads`. */
    private const val POPADS_JS =
        """(function(){window.PopAds={open:function(){return null;}};})();"""

    // -- Image bytes (exact copies of the catalog's own minimal images) -----

    /** Mirrors `ScriptletCatalog.NOOP_GIF_1X1` — the standard minimal GIF. */
    private val GIF_1X1: ByteArray = byteArrayOf(
        0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x21, 0xF9.toByte(), 0x04, 0x01, 0x00, 0x00, 0x00, 0x00,
        0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x02, 0x02, 0x44, 0x01, 0x00, 0x3B,
    )

    /** Mirrors `ScriptletCatalog.NOOP_PNG_2X2`. */
    private val PNG_2X2: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x02, 0x08, 0x06, 0x00, 0x00, 0x00, 0x72, 0xB6.toByte(), 0x0D, 0x24,
        0x00, 0x00, 0x00, 0x0B, 0x49, 0x44, 0x41, 0x54, 0x78, 0xDA.toByte(), 0x63, 0x60, 0x40, 0x07, 0x00, 0x00, 0x12, 0x00,
        0x01, 0xE4.toByte(), 0x55, 0x8D.toByte(), 0xE7.toByte(), 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    /** Mirrors `ScriptletCatalog.NOOP_PNG_32X32`. */
    private val PNG_32X32: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x20, 0x00, 0x00, 0x00, 0x20, 0x08, 0x06, 0x00, 0x00, 0x00, 0x73, 0x7A, 0x7A, 0xF4.toByte(),
        0x00, 0x00, 0x00, 0x1A, 0x49, 0x44, 0x41, 0x54, 0x78, 0xDA.toByte(), 0xED.toByte(), 0xC1.toByte(), 0x01, 0x01, 0x00, 0x00,
        0x00, 0x82.toByte(), 0x20, 0xFF.toByte(), 0xAF.toByte(), 0x6E, 0x48, 0x40, 0x01, 0x00, 0x00, 0x00, 0xEF.toByte(),
        0x06, 0x10, 0x20, 0x00, 0x01, 0xC9.toByte(), 0xB5.toByte(), 0xC3.toByte(), 0xB1.toByte(), 0x00, 0x00, 0x00, 0x00,
        0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    /** Mirrors `ScriptletCatalog.CLICK2LOAD_HTML`. */
    private const val CLICK2LOAD_HTML: String = """<!DOCTYPE html>
<html><head><meta charset="utf-8"><style>
body{margin:0;background:#f5f1ea;color:#15110f;font:14px system-ui,sans-serif;
display:flex;align-items:center;justify-content:center;height:100vh}
button{background:#f2501b;color:#fff;border:0;border-radius:14px;padding:12px 20px;
font:600 14px system-ui,sans-serif;cursor:pointer}
</style></head><body><button type="button">Load content</button></body></html>"""

    private const val JS_MIME = "application/javascript"

    /** The decoded filename list → the catalog surrogate each one mirrors. */
    private val BY_FILENAME: Map<String, Surrogate> = mapOf(
        "hd-main.js" to Surrogate("noopjs", JS_MIME, ByteArray(0)),
        "addthis_widget.js" to Surrogate("addthis", JS_MIME, ADDTHIS_JS.toByteArray(Charsets.UTF_8)),
        "outbrain-widget.js" to Surrogate("outbrain", JS_MIME, OUTBRAIN_JS.toByteArray(Charsets.UTF_8)),
        "noop-0.5s.mp3" to Surrogate("noop-0.5s.mp3", "audio/mp3", ByteArray(0)),
        "amazon_ads.js" to Surrogate("amazon-apstag", JS_MIME, AMAZON_APSTAG_JS.toByteArray(Charsets.UTF_8)),
        "monkeybroker.js" to Surrogate("noopjs", JS_MIME, ByteArray(0)),
        "doubleclick_instream_ad_status.js" to Surrogate("doubleclick", JS_MIME, DOUBLECLICK_JS.toByteArray(Charsets.UTF_8)),
        "chartbeat.js" to Surrogate("chartbeat", JS_MIME, CHARTBEAT_JS.toByteArray(Charsets.UTF_8)),
        "click2load.html" to Surrogate("click2load", "text/html", CLICK2LOAD_HTML.toByteArray(Charsets.UTF_8)),
        "google-analytics_cx_api.js" to Surrogate("google-analytics", JS_MIME, GOOGLE_ANALYTICS_JS.toByteArray(Charsets.UTF_8)),
        "nobab.js" to Surrogate("nobab", JS_MIME, NOBAB_JS.toByteArray(Charsets.UTF_8)),
        "google-analytics_inpage_linkid.js" to Surrogate("google-analytics", JS_MIME, GOOGLE_ANALYTICS_JS.toByteArray(Charsets.UTF_8)),
        "ampproject_v0.js" to Surrogate("noopjs", JS_MIME, ByteArray(0)),
        "noeval.js" to Surrogate("noeval", JS_MIME, NOEVAL_JS.toByteArray(Charsets.UTF_8)),
        "ligatus_angular-tag.js" to Surrogate("noopjs", JS_MIME, ByteArray(0)),
        "html-load.js" to Surrogate("noopjs", JS_MIME, ByteArray(0)),
        "noop-0.1s.mp3" to Surrogate("noop-0.1s.mp3", "audio/mp3", ByteArray(0)),
        "google-ima.js" to Surrogate("noopjs", JS_MIME, ByteArray(0)),
        "popads.js" to Surrogate("popads", JS_MIME, POPADS_JS.toByteArray(Charsets.UTF_8)),
        "noeval-silent.js" to Surrogate("noeval", JS_MIME, NOEVAL_JS.toByteArray(Charsets.UTF_8)),
        "1x1.gif" to Surrogate("noop-1x1.gif", "image/gif", GIF_1X1),
        "32x32.png" to Surrogate("32x32.png", "image/png", PNG_32X32),
        "popads-dummy.js" to Surrogate("popads", JS_MIME, POPADS_JS.toByteArray(Charsets.UTF_8)),
        "googletagmanager_gtm.js" to Surrogate("googletagmanager-gtm", JS_MIME, GOOGLE_TAG_MANAGER_JS.toByteArray(Charsets.UTF_8)),
        "scorecardresearch_beacon.js" to Surrogate("scorecardresearch", JS_MIME, SCORECARD_JS.toByteArray(Charsets.UTF_8)),
        "amazon_apstag.js" to Surrogate("amazon-apstag", JS_MIME, AMAZON_APSTAG_JS.toByteArray(Charsets.UTF_8)),
        "2x2.png" to Surrogate("2x2.png", "image/png", PNG_2X2),
        "nofab.js" to Surrogate("nofab", JS_MIME, NOFAB_JS.toByteArray(Charsets.UTF_8)),
        "google-analytics_analytics.js" to Surrogate("google-analytics", JS_MIME, GOOGLE_ANALYTICS_JS.toByteArray(Charsets.UTF_8)),
        "noop-1s.mp4" to Surrogate("noop-1s.mp4", "video/mp4", ByteArray(0)),
    )

    /** The mapped filenames (the decoded list). */
    val filenames: Set<String> get() = BY_FILENAME.keys

    /** The catalog resource a filename mirrors, or null when the URL is not a known surrogate. */
    fun catalogNameFor(url: String): String? = BY_FILENAME[filenameOf(url)]?.catalogName

    /**
     * The surrogate response for [url], or null when its filename
     * is not a known tracker/ad file. The response shape mirrors
     * the engine's `$redirect=` answers (200 + the surrogate MIME
     * + `Access-Control-Allow-Origin: *`, so a fetch/XHR load can
     * read the stub cross-origin) — a blocked-looking empty
     * `text/plain` would make the page throw on the missing global.
     */
    fun responseFor(url: String): WebResourceResponse? {
        val surrogate = BY_FILENAME[filenameOf(url)] ?: return null
        return WebResourceResponse(
            surrogate.mime,
            "utf-8",
            200,
            "OK",
            mapOf("Access-Control-Allow-Origin" to "*"),
            ByteArrayInputStream(surrogate.bytes),
        )
    }

    /**
     * The URL's last path segment, lowercased, with the query
     * string and fragment stripped. Empty when the URL has no file
     * segment (a bare host or a trailing slash) — never a match.
     */
    fun filenameOf(url: String): String =
        url.substringBefore('#').substringBefore('?').substringAfterLast('/').lowercase()
}

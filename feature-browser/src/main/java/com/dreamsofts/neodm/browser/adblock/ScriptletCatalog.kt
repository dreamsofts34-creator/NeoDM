package com.dreamsofts.neodm.browser.adblock

/**
 * The scriptlet / redirect-resource catalog (spec 025 Batch C, §7.4).
 *
 * AdGuard's scriptlets are GPL-3.0 ONLY (verified 2026-12-02: the
 * AdguardTeam/Scriptlets repo LICENSE is GPL-3.0, 0 mentions of
 * Apache; the EULA's dual-licence claim does not appear in the repo,
 * so it cannot be relied on) — they are NOT shipped. Every scriptlet
 * here is OUR OWN JavaScript, written for this engine, implementing
 * the same behaviours (defuse `window.open`, stub analytics, …) in
 * our own words. The catalog model (kind / name / dialect /
 * functionName / scriptlet / requiresTrust / dependencies / aliases /
 * code) mirrors the shape 1DM's catalog has, because the `$redirect=`
 * rules and the document-start engine address scriptlets by name.
 *
 * The `noop.*` stubs are our own empty resources (an empty JS file, an
 * empty stylesheet, a 1×1 transparent GIF/PNG built from bytes here,
 * …) — the same role as 1DM's `noopframe` / empty responses.
 */
data class CatalogResource(
    /** `scriptlet` or `redirect`. */
    val kind: String,
    /** The name `$redirect=` rules and lists address (e.g. `noopjs`). */
    val name: String,
    /** The scriptlet dialect (`uBO` here — our own dialect tag). */
    val dialect: String,
    /** The JS function name for scriptlets. */
    val functionName: String,
    /** The scriptlet body (the JS that runs). Empty for redirects. */
    val scriptlet: String,
    /** True when the scriptlet needs a trusted context (never true here — ours are all safe stubs). */
    val requiresTrust: Boolean,
    /** Other catalog names this one depends on. */
    val dependencies: List<String>,
    /** Alternative names for the same resource. */
    val aliases: List<String>,
    /** The resource bytes for redirects (the `noop.*` content). */
    val code: ByteArray?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CatalogResource) return false
        return kind == other.kind && name == other.name && dialect == other.dialect &&
            functionName == other.functionName && scriptlet == other.scriptlet &&
            requiresTrust == other.requiresTrust && dependencies == other.dependencies &&
            aliases == other.aliases && (code ?: ByteArray(0)).contentEquals(other.code ?: ByteArray(0))
    }

    override fun hashCode(): Int {
        var result = kind.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + dialect.hashCode()
        result = 31 * result + functionName.hashCode()
        result = 31 * result + scriptlet.hashCode()
        result = 31 * result + requiresTrust.hashCode()
        result = 31 * result + dependencies.hashCode()
        result = 31 * result + aliases.hashCode()
        result = 31 * result + (code?.contentHashCode() ?: 0)
        return result
    }
}

object ScriptletCatalog {

    /** The 1×1 transparent GIF (our own bytes — the standard minimal GIF). */
    val NOOP_GIF_1X1: ByteArray = byteArrayOf(
        0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x21, 0xF9.toByte(), 0x04, 0x01, 0x00, 0x00, 0x00, 0x00,
        0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x02, 0x02, 0x44, 0x01, 0x00, 0x3B,
    )

    /** The 1×1 transparent PNG (our own bytes — the standard minimal PNG). */
    val NOOP_PNG_1X1: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
        0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
        0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    /** The 2×2 transparent PNG (our own bytes — generated, verified decodable). */
    val NOOP_PNG_2X2: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x02, 0x08, 0x06, 0x00, 0x00, 0x00, 0x72, 0xB6.toByte(), 0x0D, 0x24,
        0x00, 0x00, 0x00, 0x0B, 0x49, 0x44, 0x41, 0x54, 0x78, 0xDA.toByte(), 0x63, 0x60, 0x40, 0x07, 0x00, 0x00, 0x12, 0x00,
        0x01, 0xE4.toByte(), 0x55, 0x8D.toByte(), 0xE7.toByte(), 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    /** The 32×32 transparent PNG (our own bytes — generated, verified decodable). */
    val NOOP_PNG_32X32: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x20, 0x00, 0x00, 0x00, 0x20, 0x08, 0x06, 0x00, 0x00, 0x00, 0x73, 0x7A, 0x7A, 0xF4.toByte(),
        0x00, 0x00, 0x00, 0x1A, 0x49, 0x44, 0x41, 0x54, 0x78, 0xDA.toByte(), 0xED.toByte(), 0xC1.toByte(), 0x01, 0x01, 0x00, 0x00,
        0x00, 0x82.toByte(), 0x20, 0xFF.toByte(), 0xAF.toByte(), 0x6E, 0x48, 0x40, 0x01, 0x00, 0x00, 0x00, 0xEF.toByte(),
        0x06, 0x10, 0x20, 0x00, 0x01, 0xC9.toByte(), 0xB5.toByte(), 0xC3.toByte(), 0xB1.toByte(), 0x00, 0x00, 0x00, 0x00,
        0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    /** The 3×2 transparent PNG (our own bytes — generated, verified decodable). */
    val NOOP_PNG_3X2: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x03, 0x00, 0x00, 0x00, 0x02, 0x08, 0x06, 0x00, 0x00, 0x00, 0x9D.toByte(), 0x74, 0x66, 0x1A,
        0x00, 0x00, 0x00, 0x0B, 0x49, 0x44, 0x41, 0x54, 0x78, 0xDA.toByte(), 0x63, 0x60, 0xC0.toByte(), 0x05, 0x00, 0x00, 0x1A,
        0x00, 0x01, 0x2F, 0x98.toByte(), 0x97.toByte(), 0xA6.toByte(), 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    /** A minimal valid VAST document with no ads (our own XML — the `noopvast*.xml` equivalent). */
    const val NOOP_VAST_XML: String =
        """<?xml version="1.0" encoding="UTF-8"?><VAST version="3.0"></VAST>"""

    /** A minimal valid VMAP document with no ad breaks (our own XML — the `noopvmap*.xml` equivalent). */
    const val NOOP_VMAP_XML: String =
        """<?xml version="1.0" encoding="UTF-8"?><vmap:VMAP xmlns:vmap="http://www.iab.net/videosuite/vmap" version="1.0"></vmap:VMAP>"""
    const val CLICK2LOAD_HTML: String = """<!DOCTYPE html>
<html><head><meta charset="utf-8"><style>
body{margin:0;background:#f5f1ea;color:#15110f;font:14px system-ui,sans-serif;
display:flex;align-items:center;justify-content:center;height:100vh}
button{background:#f2501b;color:#fff;border:0;border-radius:14px;padding:12px 20px;
font:600 14px system-ui,sans-serif;cursor:pointer}
</style></head><body><button type="button">Load content</button></body></html>"""

    private fun scriptlet(
        name: String, functionName: String, code: String, aliases: List<String> = emptyList(),
    ) = CatalogResource(
        kind = "scriptlet", name = name, dialect = "neodm", functionName = functionName,
        scriptlet = code, requiresTrust = false, dependencies = emptyList(), aliases = aliases,
        code = null,
    )

    private fun redirect(name: String, mime: String, bytes: ByteArray, aliases: List<String> = emptyList()) =
        CatalogResource(
            kind = "redirect", name = name, dialect = "neodm", functionName = "",
            scriptlet = "", requiresTrust = false, dependencies = emptyList(), aliases = aliases,
            code = bytes,
        ).also { redirectMimes[name] = mime }

    /** The MIME type for each redirect resource. */
    val redirectMimes: MutableMap<String, String> = mutableMapOf()

    /** All catalog entries, by name (aliases resolve to the same entry). */
    val all: Map<String, CatalogResource> by lazy {
        val entries = mutableListOf<CatalogResource>()
        // ---- Scriptlets (our own JS) ----
        entries += scriptlet(
            name = "window-open-defuser", functionName = "windowOpenDefuser",
            code = """(function(){var o=window.open;window.open=function(){return null;};})();""",
            aliases = listOf("nowoif", "no-window-open"),
        )
        entries += scriptlet(
            name = "noeval", functionName = "noEval",
            code = """(function(){window.eval=function(){return undefined;};})();""",
        )
        entries += scriptlet(
            name = "nobab", functionName = "noBab",
            code = """(function(){window.bab=function(){};window.bab_detect=function(){return false;};})();""",
        )
        entries += scriptlet(
            name = "nofab", functionName = "noFab",
            code = """(function(){window.FuckAdBlock=function(){};window.BlockAdBlock=function(){};})();""",
        )
        entries += scriptlet(
            name = "google-analytics", functionName = "stubGoogleAnalytics",
            code = """(function(){window.ga=function(){};window._gaq={push:function(){}};window.GoogleAnalyticsObject='ga';})();""",
            aliases = listOf("google-analytics_ga"),
        )
        entries += scriptlet(
            name = "googletagmanager-gtm", functionName = "stubGoogleTagManager",
            code = """(function(){window.dataLayer=window.dataLayer||[];window.gtag=function(){};window.google_tag_manager={};})();""",
            aliases = listOf("googletagmanager_gtm"),
        )
        entries += scriptlet(
            name = "googlesyndication-adsbygoogle", functionName = "stubAdsByGoogle",
            code = """(function(){window.adsbygoogle=window.adsbygoogle||[];window.adsbygoogle.push=function(){};})();""",
            aliases = listOf("googlesyndication_adsbygoogle"),
        )
        entries += scriptlet(
            name = "doubleclick", functionName = "stubDoubleClick",
            code = """(function(){window.googletag=window.googletag||{};window.googletag.cmd=window.googletag.cmd||[];})();""",
        )
        entries += scriptlet(
            name = "amazon-apstag", functionName = "stubAmazonApstag",
            code = """(function(){window.apstag={fetchBids:function(){},init:function(){},setDisplayBids:function(){}};})();""",
        )
        entries += scriptlet(
            name = "disqus", functionName = "stubDisqus",
            code = """(function(){window.DISQUS={reset:function(){}};window.disqus_config=function(){};})();""",
        )
        entries += scriptlet(
            name = "chartbeat", functionName = "stubChartbeat",
            code = """(function(){window._sf_async_config={};window._sf_endpt=function(){};})();""",
        )
        entries += scriptlet(
            name = "outbrain", functionName = "stubOutbrain",
            code = """(function(){window.OUTBRAIN={call:function(){},callPure:function(){}};})();""",
        )
        entries += scriptlet(
            name = "scorecardresearch", functionName = "stubScorecardResearch",
            code = """(function(){window.COMSCORE={beacon:function(){}};window._comscore=[];})();""",
        )
        entries += scriptlet(
            name = "addthis", functionName = "stubAddThis",
            code = """(function(){window.addthis={init:function(){},layers:{refresh:function(){}}};})();""",
        )
        entries += scriptlet(
            name = "popads", functionName = "stubPopAds",
            code = """(function(){window.PopAds={open:function(){return null;}};})();""",
        )
        // ---- Redirect resources (our own empty content) ----
        entries += redirect("noopjs", "application/javascript", ByteArray(0), aliases = listOf("noop.js"))
        entries += redirect("noopcss", "text/css", ByteArray(0), aliases = listOf("noop.css"))
        entries += redirect("noophtml", "text/html", ByteArray(0), aliases = listOf("noop.html"))
        entries += redirect("noopframe", "text/html", "<html><body></body></html>".toByteArray(Charsets.UTF_8))
        entries += redirect("nooptext", "text/plain", ByteArray(0), aliases = listOf("noop.txt"))
        entries += redirect("noopxml", "text/xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>".toByteArray(Charsets.UTF_8))
        entries += redirect("noopmp3", "audio/mp3", ByteArray(0))
        entries += redirect("noopmp4", "video/mp4", ByteArray(0))
        entries += redirect("noop-0.1s.mp3", "audio/mp3", ByteArray(0))
        entries += redirect("noop-0.5s.mp3", "audio/mp3", ByteArray(0))
        entries += redirect("noop-1s.mp4", "video/mp4", ByteArray(0))
        entries += redirect("noopvast02.xml", "text/xml", NOOP_VAST_XML.toByteArray(Charsets.UTF_8))
        entries += redirect("noopvast03.xml", "text/xml", NOOP_VAST_XML.toByteArray(Charsets.UTF_8))
        entries += redirect("noopvast04.xml", "text/xml", NOOP_VAST_XML.toByteArray(Charsets.UTF_8))
        entries += redirect("noopvmap01.xml", "text/xml", NOOP_VMAP_XML.toByteArray(Charsets.UTF_8))
        entries += redirect("noop-vmap1.0.xml", "text/xml", NOOP_VMAP_XML.toByteArray(Charsets.UTF_8))
        entries += redirect("noop-1x1.gif", "image/gif", NOOP_GIF_1X1, aliases = listOf("noopgif"))
        entries += redirect("noop-1x1.png", "image/png", NOOP_PNG_1X1, aliases = listOf("nooppng"))
        entries += redirect("2x2.png", "image/png", NOOP_PNG_2X2)
        entries += redirect("32x32.png", "image/png", NOOP_PNG_32X32)
        entries += redirect("3x2.png", "image/png", NOOP_PNG_3X2)
        entries += redirect("click2load", "text/html", CLICK2LOAD_HTML.toByteArray(Charsets.UTF_8))
        val map = mutableMapOf<String, CatalogResource>()
        for (entry in entries) {
            map[entry.name] = entry
            for (alias in entry.aliases) map[alias] = entry
        }
        map
    }

    /** Returns the catalog entry for a `$redirect=` name (or an alias), or null. */
    fun find(name: String): CatalogResource? = all[name.lowercase()]

    /** The redirect resource bytes + MIME for a `$redirect=` name, or null. */
    fun redirectResource(name: String): Pair<ByteArray, String>? {
        val entry = find(name) ?: return null
        if (entry.kind != "redirect") return null
        return (entry.code ?: ByteArray(0)) to (redirectMimes[entry.name] ?: "application/octet-stream")
    }
}

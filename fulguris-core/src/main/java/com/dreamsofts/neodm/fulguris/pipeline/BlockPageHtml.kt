package com.dreamsofts.neodm.fulguris.pipeline

/**
 * The block page (spec 025 Batch B, §2 step 14 — 1DM's
 * `getAdBlockMainResponse` / `getAdBlockMainResponseBlockWebsite`).
 *
 * A blocked main-frame navigation is answered with a real page, not
 * a blank white load: the page names the rule that blocked it and
 * the URL it blocked, so the user can judge it (§7.5: the rule name
 * is always shown, never a bare "blocked"). The allow-once /
 * whitelist actions are Batch C's §7.5 UI — this page carries the
 * rule + URL that those actions need.
 *
 * Pure string building (no Android dependency) so it is unit-tested
 * without Robolectric. The colours are NeoDM's own theme tokens
 * (cream surface, ink text), matching the error-page theming the
 * client already uses — no 1DM markup or strings are copied.
 */
object BlockPageHtml {

    /**
     * The block page for [url].
     *
     * @param rule the rule that blocked it ("hostname-list" from the
     *   Batch B list adapter; the filter rule name from Batch C's
     *   engine; "block-website" for a per-site blocked site).
     * @param blockWebsite true when the whole site is blocked
     *   (§2 step 6), false when one request was blocked (step 14).
     */
    fun forBlocked(rule: String, url: String, blockWebsite: Boolean): String {
        val title = if (blockWebsite) "Site blocked" else "Page blocked"
        val reason = if (blockWebsite) {
            "This site is blocked in your per-site settings."
        } else {
            "This page was blocked by the ad-blocker rule \"${escapeHtml(rule)}\"."
        }
        // Spec 025 Batch C (§7.5): the blocked page carries the
        // actions — allow this page once (a session-only exception)
        // or whitelist the whole site (and reload). The links are
        // `neodm://adblock/…` actions, handled by the client
        // (`shouldOverrideUrlLoading`) — never a real navigation.
        // A per-site blocked page has no ad-block action (it is not
        // an ad-block decision).
        val actions = if (blockWebsite) {
            ""
        } else {
            val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty()
            val allowOnce = "neodm://adblock/allow-once?u=" +
                java.net.URLEncoder.encode(url, Charsets.UTF_8.name())
            val whitelist = "neodm://adblock/whitelist?host=" +
                java.net.URLEncoder.encode(host, Charsets.UTF_8.name())
            """<p><a href="$allowOnce">Allow once</a> &middot; <a href="$whitelist">Always allow this site</a></p>"""
        }
        return """
            <!DOCTYPE html>
            <html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>$title</title>
            <style>body{background:#F5F1EA;color:#15110F;font-family:sans-serif;margin:0;padding:32px 24px}
            h1{font-size:20px;margin:0 0 12px} p{font-size:15px;line-height:1.5;margin:0 0 8px;color:#4A443C}
            a{color:#F2501B;font-weight:600}
            code{word-break:break-all;color:#15110F}</style>
            </head><body>
            <h1>$title</h1>
            <p>$reason</p>
            <p><code>${escapeHtml(url)}</code></p>
            <p>Rule: <code>${escapeHtml(rule)}</code></p>
            $actions
            </body></html>
        """.trimIndent()
    }

    private fun escapeHtml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}

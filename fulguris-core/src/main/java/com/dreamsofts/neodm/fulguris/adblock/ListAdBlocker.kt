package com.dreamsofts.neodm.fulguris.adblock

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import javax.inject.Inject

/**
 * A list-based ad/tracker blocker behind the fork's [AdBlocker]
 * interface.
 *
 * The vendored Yuzu engine Fulguris shipped (`jp/hazuki/`) was
 * deliberately NOT copied (spec 019 §3.3). This blocker uses NeoDM's
 * own curated hostname list instead — the same list `:feature-browser`
 * enforces today, loaded by the host app and passed in as
 * [blockedHosts]. Matching is the same label walk NeoDM's blocker
 * uses: the request host, then each parent suffix, against the set —
 * a listed host blocks its subdomains.
 *
 * The global on/off arrives as [enabled] and the per-site off as
 * [isSiteExempt]; the host wires both to NeoDM's settings. A blocked
 * request is answered with an empty 200 response (the page sees a
 * resource that loaded with no body), never an error.
 *
 * NeoDM code; not forked from Fulguris.
 */
class ListAdBlocker @Inject constructor(
    blockedHosts: Set<String>,
    /** Per-site off: true when this host's ad blocker is disabled. */
    private val isSiteExempt: (host: String) -> Boolean = { false },
    /** Global on/off — production reads the ad-blocker setting. */
    private val enabled: () -> Boolean = { true },
) : AdBlocker {

    private val blocked: Set<String> = blockedHosts
        .map { it.lowercase().trim() }
        .filter { it.isNotEmpty() }
        .toSet()

    override fun shouldBlock(request: WebResourceRequest, pageUrl: String): WebResourceResponse? {
        if (!enabled()) return null
        val url = request.url.toString()
        val host = hostOf(url) ?: return null
        if (isSiteExempt(host)) return null
        var candidate: String? = host
        while (candidate != null) {
            if (candidate in blocked) return emptyResponse()
            val dot = candidate.indexOf('.')
            candidate = if (dot < 0) null else candidate.substring(dot + 1)
        }
        return null
    }

    private fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    companion object {
        /**
         * Host of an http(s) URL, lower-cased, or null for any other
         * scheme / unparseable URL. Never throws.
         */
        fun hostOf(url: String): String? {
            val lower = url.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
            val afterScheme = lower.substringAfter("://")
            val hostPort = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            val host = hostPort.substringBefore(':')
            if (host.isEmpty()) return null
            if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' }) return null
            if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return null
            return host
        }
    }
}

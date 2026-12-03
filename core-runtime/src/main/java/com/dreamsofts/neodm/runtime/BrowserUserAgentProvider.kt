package com.dreamsofts.neodm.runtime

/**
 * The browser's User-Agent (CI-fix-30, F09).
 *
 * Some hosts 403 requests with no (or a non-browser) User-Agent —
 * curl-verified 2026-12-03 against thinkbroadband: 403 for no UA or
 * a Java / Dalvik UA, 200/206 for a browser UA. The engine must
 * therefore never send a probe or transfer request with no UA: the
 * row's UA wins, then the site rule's, then this provider — the
 * live WebView UA (`WebSettings.getDefaultUserAgent`, implemented
 * in `:app` as `AppBrowserUserAgentProvider`). When no provider is
 * registered (unit tests), the fallback is absent and the old
 * behaviour holds (no UA sent when the row and rule have none).
 */
fun interface BrowserUserAgentProvider {
    /** The WebView User-Agent, or null when it cannot be determined. */
    fun userAgent(): String?
}

package com.dreamsofts.neodm.vsengine

/**
 * Decides whether a URL belongs to a blocked (ad/tracker) host.
 *
 * Fresh code written for NeoDM. The sniffer itself ships with no blocklist:
 * the default [ALLOW_ALL] never blocks, and the app injects its own filter
 * lists at integration time (the same lists the browser ad-blocker uses).
 * Keeping this an interface — instead of vendoring KesTrel's
 * AdBlockerEngine — keeps the module free of ad-blocking policy and of the
 * 500-line rule engine the app already owns elsewhere.
 */
fun interface VsBlocklist {
    fun isBlocked(url: String): Boolean

    companion object {
        /** No blocking. Used by tests and by hosts without a filter list. */
        val ALLOW_ALL: VsBlocklist = VsBlocklist { false }
    }
}

/**
 * Supplies the browser's cookies for a URL, so probes carry the same session
 * as the page that produced the URL.
 *
 * Fresh code written for NeoDM. The default returns no cookies (the module
 * never touches `android.webkit.CookieManager` itself, which keeps every
 * module test runnable on the plain JVM). The app injects a CookieManager
 * backed implementation at integration time.
 */
fun interface VsCookieProvider {
    fun getCookie(url: String): String

    companion object {
        /** No cookies. Used by tests and by hosts without a WebView session. */
        val NONE: VsCookieProvider = VsCookieProvider { "" }
    }
}

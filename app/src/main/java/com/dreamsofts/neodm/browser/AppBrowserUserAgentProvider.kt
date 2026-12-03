package com.dreamsofts.neodm.browser

import android.content.Context
import android.webkit.WebSettings
import com.dreamsofts.neodm.neo.FulgurisBrowserHost
import com.dreamsofts.neodm.runtime.BrowserUserAgentProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The browser's User-Agent for the engine (CI-fix-30, F09).
 *
 * The engine's probe/transfer requests must never go out with no
 * User-Agent — some hosts 403 UA-less clients (curl-verified
 * 2026-12-03 against thinkbroadband). This is the same default UA
 * the browser itself sends (`FulgurisBrowserHost`'s
 * `FulgurisCorePreferences.userAgent` reads it the same way), cached
 * once: `WebSettings.getDefaultUserAgent` is a static utility (not
 * annotated `@UiThread`, unlike the WebView constructors — see the
 * Android WebView docs' "Call WebView methods on the UI thread"),
 * so reading it from the engine's worker threads is safe. When the
 * lookup fails, the desktop UA is the last resort rather than no UA
 * at all.
 */
@Singleton
class AppBrowserUserAgentProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : BrowserUserAgentProvider {

    private val cached: String by lazy {
        runCatching { WebSettings.getDefaultUserAgent(context) }
            .getOrNull()?.takeIf { it.isNotBlank() }
            ?: FulgurisBrowserHost.DESKTOP_USER_AGENT
    }

    override fun userAgent(): String? = cached
}

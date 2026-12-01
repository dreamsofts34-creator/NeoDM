/*
 * The contents of this file are subject to the Common Public Attribution License Version 1.0.
 * (the "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * https://github.com/Slion/Fulguris/blob/main/LICENSE.CPAL-1.0.
 * The License is based on the Mozilla Public License Version 1.1, but Sections 14 and 15 have been
 * added to cover use of software over a computer network and provide for limited attribution for
 * the Original Developer. In addition, Exhibit A has been modified to be consistent with Exhibit B.
 *
 * Software distributed under the License is distributed on an "AS IS" basis, WITHOUT WARRANTY OF
 * ANY KIND, either express or implied. See the License for the specific language governing rights
 * and limitations under the License.
 *
 * The Original Code is Fulguris.
 *
 * The Original Developer is the Initial Developer.
 * The Initial Developer of the Original Code is Stéphane Lenclud.
 *
 * All portions of the code written by Stéphane Lenclud are Copyright © 2020 Stéphane Lenclud.
 * All Rights Reserved.
 *
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.view. Adaptations:
 * - The HTML page factories (HomePageFactory, BookmarkPageFactory,
 *   DownloadPageFactory, HistoryPageFactory, IncognitoPageFactory)
 *   are NOT forked — NeoDM renders those screens in Compose. The
 *   home / incognito initializers therefore load nothing into the
 *   WebView: a new tab stays lazy and the host shows the Compose NTP
 *   until the user navigates.
 * - RxJava is gone (the factory initializers used it); nothing here
 *   needs a scheduler anymore.
 * - PermissionInitializer asks through the host
 *   (FulgurisHost.showBlockedLocalFileDialog) instead of building a
 *   Material dialog against an Activity.
 * - Timber calls route to FulgurisLog.
 */

package com.dreamsofts.neodm.fulguris.view

import android.os.Bundle
import android.webkit.WebView
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.browser.TabModel
import com.dreamsofts.neodm.fulguris.constant.Uris
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import dagger.Reusable
import javax.inject.Inject

/**
 * An initializer that is run on a [WebPageTab] after it is created.
 */
interface TabInitializer {

    /**
     * Initialize the [WebView] instance held by the [WebPageTab]. If a url is loaded, the
     * provided [headers] should be used to load the url.
     */
    fun initialize(webView: WebView, headers: Map<String, String>)

    /**
     * Tab can't be initialized without a URL.
     * That's just how browsers work: one tab, one URL.
     */
    fun url(): String
}

/**
 * An initializer that loads a [url].
 */
class UrlInitializer(private val url: String) :
    TabInitializer {

    override fun initialize(webView: WebView, headers: Map<String, String>) {
        webView.loadUrl(url, headers)
    }

    override fun url(): String {
        return url
    }
}

/**
 * An initializer for a new (home) tab. Loads nothing into the WebView:
 * the tab stays lazy and the host shows the Compose new-tab page
 * until the user navigates. (Fulguris rendered its home page as
 * generated HTML via HomePageFactory; the fork renders the NTP in
 * Compose instead.)
 */
@Reusable
class HomePageInitializer @Inject constructor() : TabInitializer {

    override fun initialize(webView: WebView, headers: Map<String, String>) = Unit

    override fun url(): String {
        return Uris.FulgurisHome
    }
}

/**
 * An initializer for a new incognito tab. Same lazy behaviour as
 * [HomePageInitializer]; the host shows the incognito NTP.
 */
@Reusable
class IncognitoPageInitializer @Inject constructor() : TabInitializer {

    override fun initialize(webView: WebView, headers: Map<String, String>) = Unit

    override fun url(): String {
        return Uris.FulgurisIncognito
    }

}

/**
 * An initializer that sets the [WebView] as the target of the [resultMessage]. Used for
 * `target="_blank"` links.
 *
 * Used when creating a new tab in response from [WebChromeClient.onCreateWindow].
 *
 * Delivery is DEFERRED (spec 020): [initialize] is the delivery
 * primitive — it sets the transport's WebView and sends the message —
 * but [WebPageTab] does NOT call it at construction. Sending it
 * there stranded the destination: the new tab's WebView had never
 * been hosted, so the URL never landed and the tab opened empty.
 * The tab holds this initializer as pending and calls [initialize]
 * exactly once, from [WebPageTab.deliverPendingTransport], when its
 * view is hosted.
 */
class ResultMessageInitializer(private val resultMessage: android.os.Message) :
    TabInitializer {

    override fun initialize(webView: WebView, headers: Map<String, String>) {
        resultMessage.apply {
            (obj as WebView.WebViewTransport).webView = webView
        }.sendToTarget()
    }

    override fun url(): String {
        /** We don't know our URL at this stage, it will only be loaded in the WebView by whatever is handling the message sent above.
         * That's ok though as we implemented a special case to handle this situation in [WebPageTab.initializeContent]
         */
        return ""
    }
}

/**
 * An initializer that restores the [WebView] state using the [bundle].
 */
abstract class BundleInitializer(private val bundle: Bundle?) :
    TabInitializer {

    override fun initialize(webView: WebView, headers: Map<String, String>) {
        if (bundle == null) {
            loadUrlFallback(webView, headers)
            return
        }

        // Verify bundle is readable (can fail after WebView upgrade)
        try {
            bundle.keySet()
        } catch (e: Exception) {
            FulgurisLog.w(e, "Bundle incompatible, falling back to URL")
            loadUrlFallback(webView, headers)
            return
        }

        // Try to restore WebView state
        val restored = try {
            webView.restoreState(bundle) != null
        } catch (e: Exception) {
            FulgurisLog.w(e, "WebView.restoreState() failed")
            false
        }

        if (!restored) {
            loadUrlFallback(webView, headers)
        }
    }

    /**
     * Fallback method to load URL directly when bundle restore fails
     */
    private fun loadUrlFallback(webView: WebView, headers: Map<String, String>) {
        if (url().isNotEmpty()) {
            webView.loadUrl(url(), headers)
        }
    }
}

/**
 * An initializer that can be delayed until the view is attached. [initialTitle] is the title that
 * should be initially set on the tab.
 */
class FreezableBundleInitializer(
    val tabModel: TabModel
) : BundleInitializer(tabModel.webView) {
    override fun url(): String {
        return tabModel.url
    }
}

/**
 * An initializer that does not load anything into the [WebView].
 */
@Reusable
class NoOpInitializer @Inject constructor() :
    TabInitializer {

    override fun initialize(webView: WebView, headers: Map<String, String>) = Unit

    override fun url(): String {
        return Uris.FulgurisNoop
    }
}

/**
 * Ask the user's permission before loading the [url] and load the homepage instead if they deny
 * permission. Useful for scenarios where another app may attempt to open a malicious URL in the
 * browser via an intent.
 *
 * Fork adaptation: the dialog is the host's (FulgurisHost), not a
 * Material dialog built against an Activity.
 */
class PermissionInitializer(
    private val url: String,
    private val host: FulgurisHost,
    private val homePageInitializer: HomePageInitializer
) : TabInitializer {

    override fun initialize(webView: WebView, headers: Map<String, String>) {
        host.showBlockedLocalFileDialog(
            onPositiveClick = { UrlInitializer(url).initialize(webView, headers) },
            onNegativeClick = { homePageInitializer.initialize(webView, headers) }
        )
    }

    override fun url(): String {
        return url
    }

}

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
 * - No Activity, no Hilt entry point: the constructor takes the tab,
 *   the host, the core prefs, the per-domain settings, the favicon
 *   model and the WebRTC permissions model directly.
 * - The meta theme-color extraction is dropped entirely (no toolbar
 *   theme-color adaptation in NeoDM; `ThemeColor.js` was not embedded
 *   and `onConsoleMessage` no longer parses `fulguris:` messages).
 * - Console messages are forwarded to the log only; the tab's
 *   console-message collection is dropped (Fulguris dev-console UI).
 * - Geolocation / WebRTC permission flows go through the host: the
 *   host shows the dialog, requests the Android permissions, and
 *   reports the final decision. The core never touches
 *   PermissionsManager or shows a Material dialog.
 * - `onCreateWindow` returns the host's answer (true only once the
 *   new tab exists) — Fulguris returned true unconditionally, the
 *   known wart, which the fork does NOT copy.
 * - `getDefaultVideoPoster` returns null (the WebView's own default
 *   poster) and `getVideoLoadingProgressView` returns a programmatic
 *   ProgressBar (the fork has no layouts).
 * - Favicon caching is a plain call: the model owns its own IO scope
 *   (RxJava `subscribeOn(diskScheduler)` is gone).
 * - JS dialogs (alert / confirm / prompt / before-unload) keep the
 *   default WebView behaviour (super), as Fulguris did.
 */

package com.dreamsofts.neodm.fulguris.view

import android.annotation.TargetApi
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Message
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.ProgressBar
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.R
import com.dreamsofts.neodm.fulguris.favicon.FaviconModel
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import com.dreamsofts.neodm.fulguris.view.webrtc.WebRtcPermissionsModel
import com.dreamsofts.neodm.fulguris.view.webrtc.WebRtcPermissionsView

/**
 * We have one instance of this per [WebView].
 */
class WebPageChromeClient(
    private val webPageTab: WebPageTab,
    private val host: FulgurisHost,
    private val prefs: FulgurisCorePreferences,
    @Suppress("unused") private val domainSettings: DomainSettings,
    private val faviconModel: FaviconModel,
    private val webRtcPermissionsModel: WebRtcPermissionsModel
) : WebChromeClient(),
    WebRtcPermissionsView {

    /**
     * The password-manager hook for external browsing contexts (spec
     * 025 Batch C, §8 step a — 1DM's
     * `PasswordAutofillManager.onExternalBrowsingContextRequested`
     * call site). The manager itself is Batch K1; the no-op default
     * keeps the browser working until it lands.
     */
    var externalBrowsingContextHook: (WebView) -> Unit = {}

    override fun onProgressChanged(view: WebView, newProgress: Int) =
        // Fail-open (crash-hardening, spec 025 re-audit R2): see
        // [failOpenCallback] — a throw here must not kill the
        // process. Progress is best-effort UI state.
        failOpenCallback("onProgressChanged", Unit) {
            FulgurisLog.v("onProgressChanged: $newProgress")

            host.onProgressChanged(webPageTab, newProgress)
        }

    /**
     * Called once the favicon is ready
     */
    override fun onReceivedIcon(view: WebView, icon: Bitmap) =
        // Fail-open (re-audit R2): see [failOpenCallback]. A lost
        // favicon is harmless; a dead process is not.
        failOpenCallback("onReceivedIcon", Unit) {
            FulgurisLog.d("onReceivedIcon")
            webPageTab.titleInfo.setFavicon(icon)
            host.onTabChangedIcon(webPageTab)
            cacheFavicon(view.url, icon)
        }

    /**
     * Naive caching of the favicon according to the domain name of the URL
     *
     * @param icon the icon to cache
     */
    private fun cacheFavicon(url: String?, icon: Bitmap?) {
        if (icon == null || url == null) {
            return
        }

        faviconModel.cacheFaviconForUrl(icon, url)
    }

    /**
     * From [WebChromeClient.onReceivedTitle]
     * Not called when going through page history on YouTube between entries with the same title.
     */
    override fun onReceivedTitle(view: WebView?, title: String?) =
        // Fail-open (re-audit R2): see [failOpenCallback]. A lost
        // title update is harmless; a dead process is not.
        failOpenCallback("onReceivedTitle", Unit) {
        FulgurisLog.i("onReceivedTitle: $title")

        // First update web page property
        if (title?.isNotEmpty() == true) {
            webPageTab.titleInfo.setTitle(title)
        } else {
            webPageTab.titleInfo.setTitle(webPageTab.context.getString(R.string.untitled))
        }

        // Then notify the browser
        host.onTabChangedTitle(webPageTab)
        if (view != null && view.url != null) {
            // Spec 021 A-02: the tab carries the incognito state, so
            // the host can refuse to record an incognito visit.
            host.updateHistory(webPageTab, title, view.url as String)
        }
    }

    /**
     * This is some sort of alternate favicon. F-Droid and Wikipedia have one for instance.
     * BBC has lots of them.
     * Possibly higher resolution than your typical favicon?
     */
    override fun onReceivedTouchIconUrl(view: WebView?, url: String?, precomposed: Boolean) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onReceivedTouchIconUrl", Unit) {
        FulgurisLog.d("onReceivedTouchIconUrl: $url")
        super.onReceivedTouchIconUrl(view, url, precomposed)
    }

    /**
     *
     */
    override fun onRequestFocus(view: WebView?) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onRequestFocus", Unit) {
        FulgurisLog.d("onRequestFocus")
        super.onRequestFocus(view)
    }

    /**
     * Spec 021 A-14: JS dialogs go through the host's themed dialog
     * (BrowserJsDialog) instead of the WebView system default, so the
     * browser has one consistent UI. Returning true means we handle
     * the dialog; the JsResult is answered when the user answers.
     */
    override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean =
        // Fail-open (re-audit R2): see [failOpenCallback] — false
        // lets the WebView show its own default dialog, which
        // answers the JsResult itself. Returning true after a
        // throw would hang the page's script on an unanswered
        // result, so the default here is deliberately false, not
        // the true the success path returns.
        failOpenCallback("onJsAlert", false) {
            FulgurisLog.d("onJsAlert")
            host.showJsDialog("alert", url.orEmpty(), message.orEmpty(), "") { result?.confirm() }
            true
        }

    /**
     * Spec 021 A-14: see [onJsAlert]. Confirm: OK confirms, Cancel /
     * dismiss cancels.
     */
    override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean =
        // Fail-open (re-audit R2): false falls back to the
        // WebView's own default dialog — see [onJsAlert].
        failOpenCallback("onJsConfirm", false) {
            FulgurisLog.d("onJsConfirm")
            host.showJsDialog("confirm", url.orEmpty(), message.orEmpty(), "") { value ->
                if (value != null) result?.confirm() else result?.cancel()
            }
            true
        }

    /**
     * Spec 021 A-14: see [onJsAlert]. Prompt: OK confirms with the
     * typed value, Cancel / dismiss cancels.
     */
    override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?): Boolean =
        // Fail-open (re-audit R2): false falls back to the
        // WebView's own default dialog — see [onJsAlert].
        failOpenCallback("onJsPrompt", false) {
            FulgurisLog.d("onJsPrompt")
            host.showJsDialog("prompt", url.orEmpty(), message.orEmpty(), defaultValue.orEmpty()) { value ->
                if (value != null) result?.confirm(value) else result?.cancel()
            }
            true
        }

    /**
     * Spec 021 A-14: see [onJsAlert]. Before-unload is confirm-shaped
     * (OK = leave the page, Cancel = stay); Chrome shows its own
     * "Leave site?" text when the page supplies no message.
     */
    override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean =
        // Fail-open (re-audit R2): false falls back to the
        // WebView's own default dialog — see [onJsAlert].
        failOpenCallback("onJsBeforeUnload", false) {
            FulgurisLog.d("onJsBeforeUnload")
            host.showJsDialog("beforeunload", url.orEmpty(), message.orEmpty(), "") { value ->
                if (value != null) result?.confirm() else result?.cancel()
            }
            true
        }

    /**
     *
     */
    @Deprecated("Deprecated in Java")
    override fun onJsTimeout(): Boolean =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onJsTimeout", false) {
            // Should never get there
            FulgurisLog.d("onJsTimeout")
            super.onJsTimeout()
        }

    /**
     * From [WebRtcPermissionsView]
     */
    override fun requestPermissions(permissions: Set<String>, onGrant: (Boolean) -> Unit) {
        val missingPermissions = permissions.toTypedArray()
        // The host runs the system permission flow and reports whether
        // ALL requested permissions were granted.
        host.requestAndroidPermissions(missingPermissions) { granted ->
            onGrant(granted)
        }
    }

    /**
     * From [WebRtcPermissionsView]
     */
    override fun requestResources(source: String,
                                  resources: Array<String>,
                                  onGrant: (Boolean) -> Unit) {
        // Ask user to grant resource access (the host shows the dialog,
        // then requests the Android permissions, then reports).
        host.onWebRtcPermissionRequest(source, resources, onGrant)
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    override fun onPermissionRequest(request: PermissionRequest) {
        // Fail-open (re-audit R2): a throw in the permission flow
        // must not kill the process — and must not leave the page
        // hanging on a request that is never answered. Deny is the
        // fail-closed default for a permission: nothing is ever
        // silently granted by a failure.
        try {
            FulgurisLog.d("onPermissionRequest")
            if (prefs.webRtcEnabled) {
                webRtcPermissionsModel.requestPermission(request, this)
            } else {
                //TODO: display warning message as snackbar I guess
                request.deny()
            }
        } catch (t: Throwable) {
            FulgurisLog.e(t, "onPermissionRequest failed open")
            runCatching { request.deny() }
        }
    }

    /**
     * From [WebChromeClient.onGeolocationPermissionsShowPrompt]
     *
     * Called when a domain location permission is requested.
     * The host shows the dialog (with a "don't ask again" option),
     * requests the Android location permissions if the user allows,
     * and reports the final decision.
     */
    override fun onGeolocationPermissionsShowPrompt(origin: String,
                                                    callback: GeolocationPermissions.Callback) {
        // Fail-open (re-audit R2): a throw showing the dialog must
        // not kill the process — and must not leave the page
        // hanging on a prompt that is never answered. Deny (not
        // remembered) is the fail-closed default for a location
        // request: nothing is ever silently granted by a failure.
        try {
            FulgurisLog.d("onGeolocationPermissionsShowPrompt: $origin")

            host.showGeolocationDialog(origin) { granted, remember ->
                callback.invoke(origin, granted, remember)
            }
        } catch (t: Throwable) {
            FulgurisLog.e(t, "onGeolocationPermissionsShowPrompt failed open")
            runCatching { callback.invoke(origin, false, false) }
        }
    }


    override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean =
        // Fail-open (re-audit R2): see [failOpenCallback] — false
        // means "no window created", so the page carries on
        // without a pop-up instead of dying with the process.
        failOpenCallback("onCreateWindow", false) {
            FulgurisLog.d("onCreateWindow")
        // Spec 025 Batch C (§8): the native popup layer, in 1DM's
        // exact 4-step order.
        // (a) The password-manager hook FIRST (Batch K1 owns the
        // manager; the no-op default keeps the browser working until
        // it lands).
        externalBrowsingContextHook(view)
        // (b) The popup token from the JS layer (Batch D installs the
        // §3.4 script; null until then — the host falls back to the
        // opener URL for the notice).
        val popupInfo = webPageTab.takePopupInfo()
        // (c) The one-shot DISABLE_NEW_WINDOW veto (consumed here —
        // one-shot, not sticky).
        val disableNewWindow = webPageTab.disableNewWindow.also { webPageTab.disableNewWindow = false }
        // (d) The host decides (policy + gesture) and opens the tab
        // next to the parent; it returns true only once the tab
        // exists. (Fulguris returned true unconditionally — surely
        // that can't be right.) The gesture flag travels with the
        // request so the host can block unsolicited pop-ups; the
        // opener tab travels too, so the host knows the pop-up's
        // source domain (spec 021 B-09).
        host.onCreateWindow(webPageTab, resultMsg, isUserGesture, popupInfo?.url, disableNewWindow)
    }

    override fun onCloseWindow(window: WebView) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onCloseWindow", Unit) {
            FulgurisLog.d("onCloseWindow")
            host.onCloseWindow(webPageTab)
        }

    @Suppress("unused", "UNUSED_PARAMETER")
    fun openFileChooser(uploadMsg: ValueCallback<Uri>) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("openFileChooser", Unit) { host.openFileChooser(uploadMsg) }

    @Suppress("unused", "UNUSED_PARAMETER")
    fun openFileChooser(uploadMsg: ValueCallback<Uri>, acceptType: String) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("openFileChooser", Unit) { host.openFileChooser(uploadMsg) }

    @Suppress("unused", "UNUSED_PARAMETER")
    fun openFileChooser(uploadMsg: ValueCallback<Uri>, acceptType: String, capture: String) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("openFileChooser", Unit) { host.openFileChooser(uploadMsg) }

    override fun onShowFileChooser(webView: WebView, filePathCallback: ValueCallback<Array<Uri>>,
                                   fileChooserParams: FileChooserParams): Boolean {
        // Fail-open (re-audit R2): a throw forwarding the chooser
        // must not kill the process — and must not leave the file
        // input hanging. Answering null cancels the pick (the
        // WebView treats a null value as "no files chosen"), and
        // false reports that no chooser was shown.
        return try {
            FulgurisLog.d("onShowFileChooser - acceptTypes: ${fileChooserParams.acceptTypes.contentToString()}")

            // Spec 021 A-10: forward the page's accept types and the
            // multiple flag — a page asking for image/* gets an image
            // picker, and a single-file input gets a single picker.
            host.showFileChooser(
                filePathCallback,
                fileChooserParams.acceptTypes,
                fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE,
            )
            true
        } catch (t: Throwable) {
            FulgurisLog.e(t, "onShowFileChooser failed open")
            runCatching { filePathCallback.onReceiveValue(null) }
            false
        }
    }


    /**
     * Obtain an image that is displayed as a placeholder on a video until the video has initialized
     * and can begin loading.
     *
     * @return a Bitmap that can be used as a place holder for videos.
     */
    override fun getDefaultVideoPoster(): Bitmap? =
        // Fail-open (re-audit R2): see [failOpenCallback] — null
        // is the WebView's own default poster, the value this
        // method returns on its success path too.
        failOpenCallback("getDefaultVideoPoster", null) {
            FulgurisLog.d("getDefaultVideoPoster")
            // The WebView's own default poster (same as NeoDM's previous
            // browser, which did not override this).
            null
        }

    /**
     * Inflate a view to send to a [WebPageTab] when it needs to display a video and has to
     * show a loading dialog. Inflates a progress view and returns it.
     *
     * @return A view that should be used to display the state
     * of a video's loading progress.
     */
    override fun getVideoLoadingProgressView(): View {
        // Fail-open (re-audit R2): a throw building the progress
        // view must not kill the process. The WebChromeClient
        // default stands in (null on this platform — the WebView
        // shows no progress view, which is the pre-existing
        // behaviour for a missing view); a plain View is the last
        // resort, since this method must return non-null.
        return try {
            // Not sure that's ever being used anymore
            FulgurisLog.d("getVideoLoadingProgressView")
            ProgressBar(webPageTab.context)
        } catch (t: Throwable) {
            FulgurisLog.e(t, "getVideoLoadingProgressView failed open")
            super.getVideoLoadingProgressView() ?: View(webPageTab.context)
        }
    }


    override fun onHideCustomView() =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onHideCustomView", Unit) {
            FulgurisLog.d("onHideCustomView")
            host.onHideCustomView()
        }

    override fun onShowCustomView(view: View, callback: CustomViewCallback) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onShowCustomView", Unit) {
            FulgurisLog.d("onShowCustomView")
            host.onShowCustomView(view, callback, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        }


    @Deprecated("Deprecated in Java")
    override fun onShowCustomView(view: View, requestedOrientation: Int, callback: CustomViewCallback) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onShowCustomView", Unit) {
            FulgurisLog.d("onShowCustomView: $requestedOrientation")
            host.onShowCustomView(view, callback, requestedOrientation)
        }


    /**
     * Needed to display javascript console message in logcat.
     */
    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean =
        // Fail-open (re-audit R2): see [failOpenCallback] — true
        // (consumed) is the success path's answer; the log line
        // itself is the only thing that can throw here.
        failOpenCallback("onConsoleMessage", true) {
        consoleMessage.apply {
            val tag = "JavaScript"
            val log = "${messageLevel()} - ${message()} -- from line ${lineNumber()} of ${sourceId()}"

            // Here is what we got on HONOR Magic V2:
            // - console.log: LOG
            // - console.info: LOG
            // - console.trace: LOG
            // - console.group: LOG
            // - console.error: ERROR
            // - console.assert: ERROR
            // - console.warn: WARNING
            // - console.debug: TIP
            // - console.timer: TIP

            when (messageLevel()) {
                ConsoleMessage.MessageLevel.DEBUG -> FulgurisLog.tag(tag).d(log)
                ConsoleMessage.MessageLevel.WARNING -> FulgurisLog.tag(tag).w(log)
                ConsoleMessage.MessageLevel.ERROR -> FulgurisLog.tag(tag).e(log)
                ConsoleMessage.MessageLevel.TIP -> FulgurisLog.tag(tag).i(log)
                ConsoleMessage.MessageLevel.LOG -> FulgurisLog.tag(tag).v(log)
                null -> FulgurisLog.tag(tag).d(log)
            }
        }
        true
    }

}

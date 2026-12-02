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
 * Adapted from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.utils. Adaptations:
 * - The helpers take a plain [android.content.Context] instead of an
 *   Activity (the core has no Activity reference). When the context
 *   happens to be an Activity, `startActivityIfNeeded` is used as in
 *   the original; otherwise the intent is started with
 *   FLAG_ACTIVITY_NEW_TASK.
 * - The `file://` FileProvider branch is dropped: local files that
 *   pass the blocked-file dialog load inside the WebView itself
 *   (allowFileAccess is on), so no FileProvider authority is needed.
 * - `mailto:` is answered with a plain ACTION_SENDTO intent carrying
 *   the full mailto: URI (recipients / subject / body are in the URI).
 * - `shareUrl` / `startActivityForUrl` are host concerns (Compose
 *   share sheet / menu) and are not in the core.
 */

package com.dreamsofts.neodm.fulguris.utils

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.MailTo
import android.net.Uri
import android.webkit.URLUtil
import android.webkit.WebView
import com.dreamsofts.neodm.fulguris.constant.INTENT_ORIGIN
import java.net.URISyntaxException

/**
 * Provide the intent corresponding to the give URL.
 * Returns null if the candidate intent would do noop such as when the corresponding app is not available.
 * Exclusively used to launch app associated with a given URL.
 * Notably needed to make hooks with Google login work if I recall well.
 *
 * @param tab
 * @param url
 * @return
 */
fun intentForUrl(context: Context, tab: WebView?, uri: Uri): Intent? {

    // If it's a special scheme provide it
    intentForScheme(context, uri)?.let { return it }

    // Otherwise try build a generic intent
    val intent = try {
        Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
    } catch (ex: URISyntaxException) {
        FulgurisLog.w(ex, "Bad URI: $uri")
        return null
    }
    intent.addCategory(Intent.CATEGORY_BROWSABLE)
    intent.setComponent(null)
    intent.selector = null
    if (tab != null) {
        intent.putExtra(INTENT_ORIGIN, tab.hashCode())
    }

    // Allows us to not ask to launch an app that's not installed on the device
    // To test it you could for instance visit https://t.me/durov while Telegram app is not installed and launch app option set to ASK
    // Skipping HTTP and HTTPS schemes can be useful to debug but is not the expected behaviour
    return if (!isSpecializedHandlerAvailable(context, intent)) {
        null
    } else intent
}

/**
 *
 */
private fun handleUnresolvableIntent(intent: Intent?): Intent? {
    val packageName = intent!!.getPackage()
    if (packageName != null) {
        val marketUri = Uri.parse("market://search?q=pname:$packageName")
        val marketIntent = Intent(Intent.ACTION_VIEW, marketUri)
        marketIntent.addCategory(Intent.CATEGORY_BROWSABLE)
        return marketIntent
    }
    return null
}

/**
 *
 */
private fun startActivityForIntent(context: Context, aIntent: Intent?): Boolean {
    var intent = aIntent
    if (context.packageManager.resolveActivity(intent!!, 0) == null) {
        intent = handleUnresolvableIntent(intent)
    }
    try {
        val activity = context as? Activity
        if (activity != null) {
            if (activity.startActivityIfNeeded(intent!!, -1)) {
                return true
            }
        } else {
            intent!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return true
        }
    } catch (exception: Exception) {
        // Spec 022 (L-8): the stack trace goes to the app log (NeoLog),
        // not logcat-only printStackTrace — a launch failure must be
        // diagnosable from the Debug logs export.
        FulgurisLog.w("Failed to launch intent: ${exception.message}")
        // TODO: 6/5/17 fix case where this could throw a FileUriExposedException due to file:// urls
    }
    return false
}

/**
 * Try launching the given [intent] and fall back to its `browser_fallback_url` if any.
 *
 * Per the Android intent scheme spec, when an `intent://` URL targets an app that is not
 * installed, the `browser_fallback_url` extra (if present) takes precedence over going to
 * the Play Store. This avoids landing on `ERR_UNKNOWN_URL_SCHEME` or a blank tab.
 * See https://github.com/Slion/Fulguris/issues/799
 */
fun startActivityWithFallback(context: Context, tab: WebView?, intent: Intent, onlyFallback: Boolean): Boolean {
    FulgurisLog.d("startActivityWithFallback")
    val fallbackUrl = intent.getStringExtra("browser_fallback_url")

    if (!onlyFallback) {
        // If the intent's target app is not installed and we have a fallback URL,
        // prefer the fallback URL over the Play Store / market intent.
        val canResolve = context.packageManager.resolveActivity(intent, 0) != null
        if (canResolve || fallbackUrl.isNullOrEmpty()) {
            if (startActivityForIntent(context, intent)) {
                FulgurisLog.d("Intent successfully started.")
                return true
            }
        } else {
            FulgurisLog.d("Intent has no resolvable activity, using fallback URL instead of market intent.")
        }
    }

    FulgurisLog.d("Checking for fallback URL.")
    if (!fallbackUrl.isNullOrEmpty()) {
        FulgurisLog.d("Fallback URL found: $fallbackUrl")
        tab?.loadUrl(fallbackUrl)
        return true
    }
    FulgurisLog.d("No fallback URL found.")
    return false
}

/**
 * Search for intent handlers that are specific to this URL, such as specialized apps like google maps or youtube.
 * Notably avoid asking user if she wants to launch an app when we don't have one.
 */
private fun isSpecializedHandlerAvailable(context: Context, intent: Intent): Boolean {
    val pm = context.packageManager
    val handlers = pm.queryIntentActivities(
        intent,
        PackageManager.GET_RESOLVED_FILTER
    )
    if (handlers.isEmpty()) {
        return false
    }
    for (resolveInfo in handlers) {
        val filter = resolveInfo.filter
            ?: // No intent filter matches this intent?
            // Error on the side of staying in the browser, ignore
            continue
        if (filter.isSpecializedFor(intent.data)) {
            return true
        }
    }
    return false
}

/**
 * Whether this intent filter is "specialized" for the given URL, i.e. it refers
 * specifically to this URL rather than to URLs in general (a plain browser).
 * Shared by [isSpecializedHandlerAvailable] (whether to ask the user at all) and
 * by the app-launch dialog's app list so both make the same call.
 *
 * For web URLs (http/https) a filter only counts when at least one of its data
 * authorities actually refers to the URL's host: a filter that merely matched
 * the URL can still declare unrelated or wildcard authorities (e.g. a browser
 * whose filter also covers a custom scheme, or a wildcard authority that matches
 * any host), which would otherwise make every site look launchable.
 * See https://github.com/Slion/Fulguris/issues/542
 *
 * For non-web URLs (mailto, custom schemes) there is no host to match against,
 * so any declared data authority, or any non-web data scheme, counts.
 */
internal fun IntentFilter.isSpecializedFor(url: Uri?): Boolean {
    url?.scheme?.lowercase()?.let { scheme ->
        if (scheme == "http" || scheme == "https") {
            return hasAuthorityMatchingHost(url.host)
        }
    }
    return countDataAuthorities() > 0 ||
            (countDataSchemes() > 0 && !hasDataScheme("http") && !hasDataScheme("https"))
}

private fun IntentFilter.hasAuthorityMatchingHost(host: String?): Boolean {
    if (host.isNullOrEmpty()) return false
    val target = host.lowercase()
    val count = countDataAuthorities()
    for (i in 0 until count) {
        val authority = getDataAuthority(i)?.host ?: continue
        val base = authority.lowercase().removePrefix(".")
        if (base.isNotEmpty() &&
            (target == base || target.endsWith(".$base"))
        ) {
            return true
        }
    }
    return false
}

/**
 * Handles URLs with special schemes by querying the system for apps that can handle them.
 * This dynamically detects which schemes have registered handlers on the device,
 * eliminating the need to hardcode specific schemes like mailto, tel, geo, etc.
 *
 * Special cases handled explicitly:
 * - "intent" scheme: Parsed using Intent.URI_INTENT_SCHEME
 * - "mailto" scheme: Parsed with MailTo and answered with ACTION_SENDTO
 * - Other schemes: Queries system for registered handlers
 *
 * `file:` URLs are intentionally NOT answered here: local files that pass
 * the blocked-file dialog load inside the WebView itself.
 *
 * @param uri The URI to be handled
 * @return An Intent that corresponds to the action required by the URI's scheme,
 * or null if no app can handle the scheme or an error occurs
 */
private fun intentForScheme(context: Context, uri: Uri): Intent? {
    val url = uri.toString()
    val scheme = uri.scheme?.lowercase() ?: return null

    FulgurisLog.d("Handling scheme: $scheme for URL: $uri")

    // Special case: intent scheme requires specific parsing
    // intent:// scheme is how webpages are explicitly requesting app launch, try https://maps.google.com for instance
    if (scheme == "intent") {
        return try {
            FulgurisLog.d("Parsing intent scheme")
            val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.setComponent(null)
            intent.selector = null
            intent
        } catch (e: URISyntaxException) {
            FulgurisLog.e(e, "URISyntaxException for URL: $url")
            null
        }
    }

    // Special case: mailto scheme — answer with ACTION_SENDTO carrying the full URI
    if (scheme == "mailto") {
        FulgurisLog.d("Parsing mailto URL")
        return try {
            MailTo.parse(url)
            Intent(Intent.ACTION_SENDTO, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
        } catch (e: Exception) {
            FulgurisLog.e(e, "Failed to parse mailto URL: $url")
            null
        }
    }

    // file: URLs load inside the WebView (see the file header); do not hand them to an app.
    if (URLUtil.isFileUrl(url)) {
        return null
    }

    // For all other schemes, create a generic intent and check if any specialized app can handle it
    val intent = Intent(Intent.ACTION_VIEW, uri)
    intent.addCategory(Intent.CATEGORY_BROWSABLE)

    // For non-web schemes (tel:, geo:, sms:, etc.), we want to launch any available handler
    // For web schemes (http/https), use isSpecializedHandlerAvailable to filter out browsers
    val isWebScheme = scheme == "http" || scheme == "https"

    if (isWebScheme) {
        // For web schemes, only return intent if there's a specialized (non-browser) handler
        return if (isSpecializedHandlerAvailable(context, intent)) {
            FulgurisLog.d("Found specialized handler for web scheme: $scheme")
            intent
        } else {
            FulgurisLog.d("Only generic browser handlers found for scheme: $scheme, not launching external app")
            null
        }
    } else {
        // For non-web schemes, check if any handler exists (don't filter out browsers)
        val handlers = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        return if (handlers.isNotEmpty()) {
            FulgurisLog.d("Found handler for scheme: $scheme")
            intent
        } else {
            FulgurisLog.d("No handler found for scheme: $scheme")
            null
        }
    }
}

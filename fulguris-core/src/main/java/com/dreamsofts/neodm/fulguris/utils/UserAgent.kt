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
 * Adapted from Fulguris into NeoDM (spec 019): the engine-version
 * helpers and the reduced client-hints setup from Fulguris's
 * `UserPreferencesExtensions.kt`, re-packaged to
 * com.dreamsofts.neodm.fulguris.utils. The user-agent CHOICE switch
 * (default / desktop / Linux / macOS / Android / iOS / system / WebView
 * / custom / hide-device) is NOT in the core: the host's
 * FulgurisCorePreferences implementation supplies the effective
 * `userAgent` string, and the core only needs the engine version to
 * build the desktop user-agent for a tab in desktop mode.
 */

package com.dreamsofts.neodm.fulguris.utils

import android.app.Application
import android.os.Build
import android.webkit.WebSettings
import androidx.annotation.RequiresApi

// On WSA our WebView user-agent looks like that:
// Mozilla/5.0 (Linux; Android 12; Subsystem for Android(TM) Build/SQ3A.220705.003.A1; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/104.0.5112.97 Safari/537.36

fun webViewEngineVersion(application: Application) =
        WebSettings.getDefaultUserAgent(application).substringAfter("wv)").replace("Version/.+? ".toRegex(), "")

fun webViewEngineVersionDesktop(application: Application) =
        webViewEngineVersion(application).replace(" Mobile ", " ")

/**
 * Configure Client Hints to match our reduced User-Agent for privacy.
 * Client Hints are HTTP headers that provide information about the user's device.
 * We reduce them to match our privacy-focused User-Agent string.
 * This uses androidx.webkit.WebSettingsCompat for compatibility.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Suppress("DEPRECATION")
@android.annotation.SuppressLint("RequiresFeature")
fun WebSettings.setReducedClientHints() {
    // Check if User-Agent Metadata (Client Hints) is supported
    if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.USER_AGENT_METADATA)) {
        FulgurisLog.d("Client Hints not supported on this device/WebView version")
        return
    }

    try {
        // Get the current UserAgentMetadata from WebSettingsCompat
        val metadata = androidx.webkit.WebSettingsCompat.getUserAgentMetadata(this)

        // Extract Chrome major version from the first brand (use getMajorVersion() method)
        val chromeMajorVersion = metadata.brandVersionList.firstOrNull()?.getMajorVersion() ?: "120"

        // Build reduced brand list matching our User-Agent
        val reducedBrandList = listOf(
            androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Chromium")
                .setMajorVersion(chromeMajorVersion)
                .setFullVersion("$chromeMajorVersion.0.0.0")
                .build(),
            androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Google Chrome")
                .setMajorVersion(chromeMajorVersion)
                .setFullVersion("$chromeMajorVersion.0.0.0")
                .build(),
            androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Not_A Brand")
                .setMajorVersion("99")
                .setFullVersion("99.0.0.0")
                .build()
        )

        // Create reduced metadata matching our User-Agent: Android 10, model "K"
        val reducedMetadata = androidx.webkit.UserAgentMetadata.Builder()
            .setPlatform("Android")
            // Hardcode Android 10.0.0 to match our reduced User-Agent
            .setPlatformVersion("10.0.0")
            // Zero out the full version to match our reduced UA
            .setFullVersion("$chromeMajorVersion.0.0.0")
            // Generic model "K" matching our User-Agent
            .setModel("K")
            // Don't expose bitness
            .setBitness(0)
            // Remove architecture info for privacy
            .setArchitecture("")
            .setWow64(false)
            .setMobile(true)
            .setBrandVersionList(reducedBrandList)
            .build()

        androidx.webkit.WebSettingsCompat.setUserAgentMetadata(this, reducedMetadata)
    } catch (e: Exception) {
        FulgurisLog.e(e, "Failed to set Client Hints")
    }
}

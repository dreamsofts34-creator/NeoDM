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
 * Build the `UserAgentMetadata` (Sec-CH-UA) for [ua], the user-agent
 * the tab will actually send (gap fix 2026-12-03, A11 — 1DM's
 * `LightningView.buildUserAgentMetadata`, dexdump, 1DM 20.0):
 * the Chromium full version parsed from the UA (major version +
 * the greased brand list), the platform from the UA, Wow64, the
 * platform version, architecture, model and bitness — all parsed
 * from the UA string, so the metadata always matches the UA.
 * Returns null when the full version or the platform is blank
 * (1DM returns null there too — the metadata is then left alone,
 * never half-built). Pure, so it is unit-testable.
 */
fun buildUserAgentMetadataFromUa(
    ua: String,
    isDesktop: Boolean,
): androidx.webkit.UserAgentMetadata? {
    val fullVersion = CHROME_VERSION_REGEX.find(ua)?.groupValues?.getOrNull(1)
        ?.takeIf { it.isNotBlank() } ?: return null
    val platform = platformValueFromUa(ua).takeIf { it.isNotBlank() } ?: return null
    val major = fullVersion.substringBefore('.')
    val brands = listOf(
        androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
            .setBrand("Chromium").setMajorVersion(major).setFullVersion(fullVersion).build(),
        androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
            .setBrand("Google Chrome").setMajorVersion(major).setFullVersion(fullVersion).build(),
        androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
            .setBrand("Not_A Brand").setMajorVersion("99").setFullVersion("99.0.0.0").build(),
    )
    return androidx.webkit.UserAgentMetadata.Builder()
        .setPlatform(platform)
        .setPlatformVersion(platformVersionFromUa(ua))
        .setFullVersion(fullVersion)
        .setModel(modelFromUa(ua))
        .setBitness(bitnessFromUa(ua))
        .setArchitecture(architectureFromUa(ua))
        .setWow64(ua.contains("WOW64"))
        .setMobile(!isDesktop)
        .setBrandVersionList(brands)
        .build()
}

private val CHROME_VERSION_REGEX = Regex("Chrome/(\\d+\\.\\d+\\.\\d+\\.\\d+)")

/** `"Windows"` / `"macOS"` / `"Android"` / `"iOS"` / `"Linux"` — the platform value, from the UA (blank when unparseable). Note the order: iOS UAs contain "like Mac OS X", so the iPhone/iPad/iPod tokens must be checked BEFORE "Mac OS X". */
fun platformValueFromUa(userAgent: String?): String {
    if (!userAgent.isNullOrEmpty()) {
        if (userAgent.contains("Windows NT")) return "Windows"
        if (userAgent.contains("Android")) return "Android"
        if (userAgent.contains("iPhone") || userAgent.contains("iPad") || userAgent.contains("iPod")) return "iOS"
        if (userAgent.contains("Macintosh") || userAgent.contains("Mac OS X")) return "macOS"
        if (userAgent.contains("Linux") || userAgent.contains("X11")) return "Linux"
    }
    return ""
}

/** The platform version, from the UA (`Android 10` → `10.0.0`, `Windows NT 10.0` → `10.0.0`, macOS `10_15_7` → `10.15.7`); "" when unparseable. */
fun platformVersionFromUa(userAgent: String?): String {
    if (userAgent.isNullOrEmpty()) return ""
    Regex("Android (\\d+(?:\\.\\d+)*)").find(userAgent)?.groupValues?.getOrNull(1)?.let {
        return padVersion(it)
    }
    Regex("Windows NT (\\d+\\.\\d+)").find(userAgent)?.groupValues?.getOrNull(1)?.let {
        return padVersion(it)
    }
    Regex("Mac OS X (\\d+[._]\\d+(?:[._]\\d+)?)").find(userAgent)?.groupValues?.getOrNull(1)?.let {
        return padVersion(it.replace('_', '.'))
    }
    return ""
}

private fun padVersion(version: String): String {
    val parts = version.split('.')
    return (parts + listOf("0", "0", "0")).take(3).joinToString(".")
}

/** `"x86"` for 64-bit/32-bit Intel, `"arm"` for ARM, "" when unknown. */
fun architectureFromUa(userAgent: String?): String {
    if (userAgent.isNullOrEmpty()) return ""
    if (userAgent.contains("x86_64") || userAgent.contains("Win64") ||
        userAgent.contains("WOW64") || userAgent.contains("x86")
    ) return "x86"
    if (userAgent.contains("aarch64") || userAgent.contains("arm")) return "arm"
    return ""
}

/** The Android model token (`; <model> Build/`), "" when absent (desktop UAs have no model). */
fun modelFromUa(userAgent: String?): String {
    if (userAgent.isNullOrEmpty()) return ""
    return Regex("; ([^;()]+) Build/").find(userAgent)?.groupValues?.getOrNull(1)?.trim().orEmpty()
}

/** 64 for 64-bit UAs, 32 for 32-bit, 0 when unknown (the "don't expose" value). */
fun bitnessFromUa(userAgent: String?): Int {
    if (userAgent.isNullOrEmpty()) return 0
    if (userAgent.contains("x86_64") || userAgent.contains("aarch64") ||
        userAgent.contains("Win64") || userAgent.contains("WOW64")
    ) return 64
    if (userAgent.contains("x86") || userAgent.contains("arm")) return 32
    return 0
}

/**
 * Apply the UA-derived metadata to these settings (A11): the
 * feature-gated, best-effort equivalent of 1DM's
 * `applyUserAgentMetadata` (feature check first, build from the
 * UA + desktop flag, apply, everything in try/catch). Returns true
 * when metadata was applied. A null build (no Chromium version or
 * no platform in the UA) leaves the settings untouched, as in 1DM.
 */
fun WebSettings.setUserAgentMetadataFromUa(ua: String, isDesktop: Boolean): Boolean {
    if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.USER_AGENT_METADATA)) {
        return false
    }
    return try {
        val metadata = buildUserAgentMetadataFromUa(ua, isDesktop) ?: return false
        androidx.webkit.WebSettingsCompat.setUserAgentMetadata(this, metadata)
        true
    } catch (e: Exception) {
        FulgurisLog.e(e, "Failed to set User-Agent metadata")
        false
    }
}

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

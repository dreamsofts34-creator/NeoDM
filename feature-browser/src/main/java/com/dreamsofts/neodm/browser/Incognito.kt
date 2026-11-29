package com.dreamsofts.neodm.browser

import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import java.util.UUID

/**
 * Multi-profile incognito (Phase 4.2, FR-405/FR-406, contracts §1.6).
 *
 * Incognito is androidx.webkit multi-profile only: one `Profile` per
 * session, deleted on close (cookies, history, cache). `CookieManager`
 * is process-global, so a "separate cookie store" can never be faked —
 * there is no pseudo-incognito anywhere in this file.
 *
 * Testability pin: [IncognitoManager] takes an injectable
 * [WebViewFeatureGate] and [IncognitoProfileStore]; the real
 * implementations delegate to `WebViewFeature` / `ProfileStore`.
 * Production code never calls `WebViewFeature` directly from a testable
 * unit. `IncognitoTest` drives the manager with fakes.
 */
interface WebViewFeatureGate {
    fun isMultiProfileSupported(): Boolean
}

/** Creates and deletes one incognito `Profile` per session. The id is the profile name. */
interface IncognitoProfileStore {
    fun createSessionProfile(name: String): String
    fun deleteSessionProfile(profileId: String)
}

/** The real gate: delegates to `WebViewFeature.isFeatureSupported(MULTI_PROFILE)`. */
class RealWebViewFeatureGate : WebViewFeatureGate {
    override fun isMultiProfileSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
}

/** The real store: delegates to `ProfileStore` (one `Profile` per session). */
class RealIncognitoProfileStore : IncognitoProfileStore {
    override fun createSessionProfile(name: String): String =
        ProfileStore.getInstance().getOrCreateProfile(name).name

    override fun deleteSessionProfile(profileId: String) {
        ProfileStore.getInstance().deleteProfile(profileId)
    }
}

/**
 * One incognito session. The [profileId] is the androidx.webkit
 * `Profile` name; the session's cookies/history/cache live in that
 * profile and die with it.
 */
data class IncognitoSession(val id: String, val profileId: String)

class IncognitoManager(
    private val gate: WebViewFeatureGate,
    private val store: IncognitoProfileStore,
    private val newSessionId: () -> String = { UUID.randomUUID().toString() },
) {
    /** True when this device's WebView supports multi-profile incognito. */
    fun isIncognitoAvailable(): Boolean = gate.isMultiProfileSupported()

    /**
     * The user-visible reason incognito is unavailable (FR-406). Shown
     * with the disabled option — never a silent absence.
     */
    fun unsupportedReason(): String =
        "Incognito is not available: this device's WebView does not support multiple profiles."

    /**
     * Opens an incognito session: creates one `Profile` for it. Returns
     * null when multi-profile is unsupported — no session can open, and
     * no pseudo-incognito is created (FR-406).
     */
    fun openSession(): IncognitoSession? {
        if (!gate.isMultiProfileSupported()) return null
        val sessionId = newSessionId()
        val profileId = store.createSessionProfile("incognito-$sessionId")
        return IncognitoSession(id = sessionId, profileId = profileId)
    }

    /** Closes a session: deletes its `Profile` (cookies, history, cache). */
    fun closeSession(session: IncognitoSession) {
        store.deleteSessionProfile(session.profileId)
    }

    /** Returns the `Profile` for a session (used by the engine to bind a WebView to it). */
    fun profileFor(session: IncognitoSession): Profile =
        ProfileStore.getInstance().getOrCreateProfile(session.profileId)

    companion object {
        /** The default (normal) profile name — never deleted. */
        const val DEFAULT_PROFILE_NAME: String = Profile.DEFAULT_PROFILE_NAME
    }
}

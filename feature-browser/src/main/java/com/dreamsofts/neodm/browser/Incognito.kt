package com.dreamsofts.neodm.browser

import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

/**
 * Multi-profile incognito (Phase 4.2, FR-405/FR-406, contracts §1.6) —
 * WebView edition (spec 015).
 *
 * Incognito is a named WebView profile (`ProfileStore`): one profile
 * (`"neodm-incognito"`) shared by every incognito tab, bound with
 * `WebViewCompat.setProfile`. The profile's cookies, history and cache
 * live apart from the normal profile and are deleted when the last
 * incognito tab closes ([deleteProfile] — Chrome's behaviour).
 *
 * The profile API is gated on `WebViewFeature.MULTI_PROFILE`. When
 * the device's WebView does not support it, incognito is UNAVAILABLE
 * ([isIncognitoAvailable] false, [unsupportedReason] shown — FR-406).
 * There is NO pseudo-incognito anywhere in this file: a normal WebView
 * that clears its data on close is not private browsing and is never
 * offered as one.
 *
 * The feature gate is an injected lambda so JVM tests can drive both
 * branches — on the JVM there is no WebView at all, so the default
 * gate is wrapped in `runCatching` (a failure to even ask the
 * WebView means "not supported", never a crash).
 *
 * The old GeckoView edition (private-mode GeckoSession, always
 * available) is deleted with `GeckoViewEngine` — the owner chose the
 * native WebView (spec 015).
 */
data class IncognitoSession(val id: String, val profileId: String)

class IncognitoManager(
    private val newSessionId: () -> String = { UUID.randomUUID().toString() },
    /** The multi-profile gate (injected for tests; the default asks the real WebView). */
    private val multiProfileSupported: () -> Boolean = {
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
    },
) {
    /**
     * True when this device's WebView supports multi-profile
     * incognito. False on old WebViews (and on the JVM, where there
     * is no WebView at all) — the host refuses to open an incognito
     * tab then, with [unsupportedReason].
     */
    fun isIncognitoAvailable(): Boolean = multiProfileSupported()

    /**
     * The user-visible reason incognito is unavailable (FR-406).
     * Shown when [isIncognitoAvailable] is false.
     */
    fun unsupportedReason(): String =
        "Incognito needs a newer WebView (multi-profile support)."

    /**
     * Opens an incognito session record. Always succeeds when the
     * gate allows it (the profile is created on first use). The
     * [profileId] is the named profile — every incognito tab shares
     * the one profile, and the engine binds each incognito WebView to
     * it. The session id is the record's own id (the engine does not
     * need it — the profile is the identity).
     */
    // Spec 022 (L-10): RequiresFeature is a false positive here — the
    // host opens an incognito tab only after isIncognitoAvailable()
    // passes, and the ProfileStore call is runCatching-guarded for
    // old WebViews anyway.
    @Suppress("RequiresFeature")
    fun openSession(): IncognitoSession {
        val sessionId = newSessionId()
        runCatching {
            ProfileStore.getInstance().getOrCreateProfile(INCOGNITO_PROFILE)
        }
        return IncognitoSession(id = sessionId, profileId = INCOGNITO_PROFILE)
    }

    /**
     * Closes a session. No-op per tab: the profile is shared by every
     * incognito tab, so it is deleted only when the LAST incognito tab
     * closes ([deleteProfile], called by the engine).
     */
    fun closeSession(session: IncognitoSession) {
        // Intentional no-op — see the class KDoc.
    }

    /** Deletes the incognito profile and all its data (the last incognito tab closed). Best effort. */
    // Spec 022 (L-10): RequiresFeature is a false positive — see openSession (gated + runCatching).
    @Suppress("RequiresFeature")
    fun deleteProfile() {
        runCatching { ProfileStore.getInstance().deleteProfile(INCOGNITO_PROFILE) }
    }

    /** The normal profile's cookie manager is the engine's default; this is the incognito profile's. Null when unavailable. */
    // Spec 022 (L-10): RequiresFeature is a false positive — see openSession (gated + runCatching).
    @Suppress("RequiresFeature")
    fun profileCookieManager(): android.webkit.CookieManager? =
        runCatching { ProfileStore.getInstance().getProfile(INCOGNITO_PROFILE)?.cookieManager }.getOrNull()

    /** The incognito profile's WebStorage (local storage / databases). Null when unavailable. */
    // Spec 022 (L-10): RequiresFeature is a false positive — see openSession (gated + runCatching).
    @Suppress("RequiresFeature")
    fun profileWebStorage(): android.webkit.WebStorage? =
        runCatching { ProfileStore.getInstance().getProfile(INCOGNITO_PROFILE)?.webStorage }.getOrNull()

    companion object {
        /** The named incognito profile (shared by every incognito tab). */
        const val INCOGNITO_PROFILE: String = "neodm-incognito"
    }
}

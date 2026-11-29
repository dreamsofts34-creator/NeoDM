package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Permission-state-machine + scheme-classification unit tests
 * (Phase 4.7, T066–T067; FR-445–FR-453, contracts §6.3–§6.4).
 * Pure JVM — policy only. WebView behaviour (prompts, fullscreen,
 * uploads, cert interstitial rendering) is proven on-device (Phase 8.2),
 * never claimed from these tests.
 */
class WebPlatformTest {

    // T066 — permission state machine.

    @Test
    fun cameraMicLocationNeverDefaultAllow() {
        for (permission in listOf(SitePermission.CAMERA, SitePermission.MICROPHONE, SitePermission.LOCATION)) {
            assertEquals(
                "no stored grant must never default to ALLOW",
                PermissionOutcome.PROMPT,
                WebPlatform.decidePermission(permission, stored = null),
            )
        }
    }

    @Test
    fun notificationsAlsoPromptWhenUndecided() {
        assertEquals(PermissionOutcome.PROMPT, WebPlatform.decidePermission(SitePermission.NOTIFICATIONS, null))
    }

    @Test
    fun storedAllowIsHonoured() {
        assertEquals(PermissionOutcome.ALLOW, WebPlatform.decidePermission(SitePermission.CAMERA, PermissionGrant.ALLOW))
    }

    @Test
    fun storedDenyIsHonoured() {
        assertEquals(PermissionOutcome.DENY, WebPlatform.decidePermission(SitePermission.LOCATION, PermissionGrant.DENY))
    }

    @Test
    fun storedAskPromptsAgain() {
        assertEquals(PermissionOutcome.PROMPT, WebPlatform.decidePermission(SitePermission.MICROPHONE, PermissionGrant.ASK))
    }

    // T067 — scheme classification + external-app confirmation.

    @Test
    fun everyIntentUrlNeedsConfirmation() {
        assertEquals(
            ExternalUrlAction.CONFIRM,
            WebPlatform.classifyExternalUrl("intent://scan/#Intent;scheme=zxing;package=com.google.zxing.client.android;end"),
        )
    }

    @Test
    fun customSchemeNeedsConfirmation() {
        assertEquals(ExternalUrlAction.CONFIRM, WebPlatform.classifyExternalUrl("myapp://open/item/42"))
        assertEquals(ExternalUrlAction.CONFIRM, WebPlatform.classifyExternalUrl("tel:+123456789"))
        assertEquals(ExternalUrlAction.CONFIRM, WebPlatform.classifyExternalUrl("mailto:hello@example.com"))
    }

    @Test
    fun appLinkHttpsNeedsConfirmationEveryTime() {
        // FR-451: app-links open only after user confirmation, every time.
        assertEquals(ExternalUrlAction.CONFIRM, WebPlatform.classifyExternalUrl("https://youtube.com/watch?v=x", isAppLink = true))
    }

    @Test
    fun plainHttpsOpensInApp() {
        assertEquals(ExternalUrlAction.OPEN_IN_APP, WebPlatform.classifyExternalUrl("https://example.com/page"))
    }

    @Test
    fun certErrorNeverSilentlyBypasses() {
        assertEquals(CertAction.SHOW_INTERSTITIAL, WebPlatform.onCertError())
    }

    @Test
    fun httpsOnlyUpgradesHttp() {
        val action = WebPlatform.httpsOnlyAction("http://example.com/page", httpsOnlyEnabled = true)
        assertTrue(action is HttpsOnlyAction.UpgradeToHttps)
        assertEquals("https://example.com/page", (action as HttpsOnlyAction.UpgradeToHttps).httpsUrl)
    }

    @Test
    fun httpsOnlyAllowsHttpsAndDisabledModeAllowsHttp() {
        assertEquals(HttpsOnlyAction.Allow, WebPlatform.httpsOnlyAction("https://example.com/", true))
        assertEquals(HttpsOnlyAction.Allow, WebPlatform.httpsOnlyAction("http://example.com/", false))
    }

    @Test
    fun safeBrowsingFlagGatesUrlChecks() {
        assertTrue(WebPlatform.shouldCheckUrl("https://example.com/", safeBrowsingEnabled = true))
        assertFalse(WebPlatform.shouldCheckUrl("https://example.com/", safeBrowsingEnabled = false))
    }

    @Test
    fun dntAndGpcHeadersAreOptIn() {
        val headers = WebPlatform.trackingHeaders(dntEnabled = true, gpcEnabled = true)
        assertEquals("1", headers["DNT"])
        assertEquals("1", headers["Sec-GPC"])
        assertTrue(WebPlatform.trackingHeaders(dntEnabled = false, gpcEnabled = false).isEmpty())
    }

    @Test
    fun perSiteJsToggleOverridesGlobal() {
        assertFalse(WebPlatform.javaScriptEnabled(siteOverride = false, globalDefault = true))
        assertTrue(WebPlatform.javaScriptEnabled(siteOverride = true, globalDefault = false))
        assertTrue(WebPlatform.javaScriptEnabled(siteOverride = null, globalDefault = true))
        assertFalse(WebPlatform.javaScriptEnabled(siteOverride = null, globalDefault = false))
    }

    @Test
    fun popupWithoutUserGestureIsBlockedAndReported() {
        assertEquals(WindowOpenAction.BLOCK_AND_REPORT, WebPlatform.windowOpenAction(isUserGesture = false))
        assertEquals(WindowOpenAction.NEW_TAB, WebPlatform.windowOpenAction(isUserGesture = true))
    }

    @Test
    fun fileChooserOffersAllThreeSources() {
        assertEquals(
            listOf(ChooserSource.CAMERA, ChooserSource.GALLERY, ChooserSource.FILES),
            WebPlatform.chooserOptions(hasCamera = true),
        )
        assertEquals(
            listOf(ChooserSource.GALLERY, ChooserSource.FILES),
            WebPlatform.chooserOptions(hasCamera = false),
        )
    }

    @Test
    fun beforeUnloadConfirmsOnlyWithUnsavedChanges() {
        assertEquals(BeforeUnloadAction.SHOW_CONFIRM, WebPlatform.beforeUnloadAction(hasUnsavedChanges = true))
        assertEquals(BeforeUnloadAction.ALLOW_NAVIGATION, WebPlatform.beforeUnloadAction(hasUnsavedChanges = false))
    }

    @Test
    fun httpAuthAlwaysPromptsNeverAutoFills() {
        assertEquals(HttpAuthAction.PROMPT, WebPlatform.httpAuthAction())
    }

    @Test
    fun fullscreenExitRestoresThePage() {
        assertEquals(FullscreenState.SHOWING, WebPlatform.enterFullscreen())
        assertEquals(FullscreenState.HIDDEN, WebPlatform.exitFullscreen())
        assertEquals(FullscreenState.PICTURE_IN_PICTURE, WebPlatform.enterPictureInPicture())
    }
}

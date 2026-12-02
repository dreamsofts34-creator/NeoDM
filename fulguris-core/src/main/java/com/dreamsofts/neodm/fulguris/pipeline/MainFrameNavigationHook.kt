package com.dreamsofts.neodm.fulguris.pipeline

/**
 * The main-frame navigation hook (spec 025 Batch B, §2.2 —
 * 1DM's `PasswordAutofillManager.createMainFrameNavigationRequest`
 * call site in `LightningWebClient.shouldOverrideUrlLoading`).
 *
 * 1DM calls the password manager for a main-frame navigation on the
 * current WebView, with the server-redirect flag
 * (`isServerRedirectRequest` = feature-gated `request.isRedirect()`).
 * The manager itself is Batch K1 (§17); Batch B builds the call
 * site, so the hook point exists and is tested, and the no-op
 * default keeps the browser working until K1 lands.
 */
interface MainFrameNavigationHook {
    /**
     * A main-frame navigation is about to load in this WebView.
     * [isServerRedirect] is true when the navigation was issued by a
     * server redirect.
     */
    fun onMainFrameNavigation(url: String, isServerRedirect: Boolean)
}

/** The no-op hook: no password manager until Batch K1. */
object NoOpMainFrameNavigationHook : MainFrameNavigationHook {
    override fun onMainFrameNavigation(url: String, isServerRedirect: Boolean) = Unit
}

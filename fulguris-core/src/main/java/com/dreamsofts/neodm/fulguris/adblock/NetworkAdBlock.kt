package com.dreamsofts.neodm.fulguris.adblock

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint

/**
 * The §7 ad-block engine, as seen by the §2 request pipeline (spec
 * 025 Batch B).
 *
 * 1DM's facade is `acr.browser.lightning.utils.AdBlock`
 * (`getNetworkResponse`, `getUrlSkipTarget`, `getCosmeticsFilters`,
 * `isBlockAd`, …). This interface is the same shape in our own
 * words, reduced to what the pipeline calls. Batch C's
 * [FilterEngineAdBlock] implements it over the real three-engine
 * AdBlock (base / manual / temp, compiled filter lists, loadurl
 * rules, cosmetics); the pipeline never changes.
 */
interface NetworkAdBlock {

    /** Step 8: is ad-blocking on for this page (`mAdBlock.isBlockAd(pageUrl)`)? */
    fun isBlockAd(pageUrl: String): Boolean

    /** Step 11: the resource-type hint for a URL (extension-based until Batch C/D). */
    fun getResourceTypeHint(url: String): ResourceTypeHint

    /**
     * Step 12: the engine's decision for this request. Never null —
     * an allowed request returns [NetworkDecision.blocked] = false,
     * so the pipeline always has a record to file (§2 step 14).
     */
    fun getNetworkResponse(
        request: WebResourceRequest,
        pageUrl: String,
        isMainFrame: Boolean,
        isSubdocument: Boolean,
        xhrConsumed: Boolean,
        resourceTypeHint: ResourceTypeHint?,
    ): NetworkDecision

    /**
     * Step 12 with the tab id (spec 025 Batch C): the engine records
     * the block on the tab's page state (§7.5 counter). The default
     * delegates to the tab-less overload, so existing fakes keep
     * working — only the real engine overrides this.
     */
    fun getNetworkResponse(
        tabId: String,
        request: WebResourceRequest,
        pageUrl: String,
        isMainFrame: Boolean,
        isSubdocument: Boolean,
        xhrConsumed: Boolean,
        resourceTypeHint: ResourceTypeHint?,
    ): NetworkDecision = getNetworkResponse(
        request, pageUrl, isMainFrame, isSubdocument, xhrConsumed, resourceTypeHint,
    )

    /**
     * Step 13: the loadurl/skip target for a main-frame navigation,
     * or null when no skip rule matches. [blocked] is the step 12
     * decision's blocked flag (false when there was no decision).
     */
    fun getUrlSkipTarget(tabId: String, url: String, blocked: Boolean): String?

    /** Step 15: cache the cosmetic filters for a page (no-op until Batch C). */
    fun cacheCosmeticFiltersInfo(pageUrl: String)

    /**
     * §7.5 block-page action — allow this URL once: a session-only
     * exception (temp engine), then the page reloads. The default is
     * a no-op so fakes keep working; only the real engine overrides
     * it.
     */
    fun allowOnce(url: String) = Unit

    /**
     * §7.5 block-page action — whitelist this site (persisted), then
     * the page reloads. The default is a no-op so fakes keep
     * working; only the real engine overrides it.
     */
    fun whitelistSite(host: String) = Unit

    /**
     * The AJAX allow check (spec 025 Batch D, §3.1 — 1DM's
     * `getAjaxResponse`, the `isAjaxConnectionAllowed` bridge
     * method): is this XHR/fetch connection allowed to proceed?
     * False → the AJAX script neuters the request (rewrites
     * `open()` to a blob `about:blank` URL / rejects the fetch
     * with `TypeError("Failed to fetch")`). The default allows
     * everything, so existing fakes keep working — only the real
     * engine overrides it.
     */
    fun isAjaxAllowed(tabId: String, pageUrl: String, url: String, method: String): Boolean = true

    /**
     * The WebSocket allow check (spec 025 Batch D, §3.8 — 1DM's
     * `isWebSocketConnectionAllowed` bridge method): is this
     * WebSocket connection allowed? False → the script throws
     * `DOMException("The WebSocket connection was blocked.",
     * "SecurityError")`. The default allows everything, so
     * existing fakes keep working — only the real engine
     * overrides it.
     */
    fun isWebSocketAllowed(tabId: String, pageUrl: String, url: String): Boolean = true
}

/**
 * The engine's decision for one request (§2 step 12 — 1DM's `i.m70`
 * network response).
 *
 * [response] is the response the engine wants returned when the
 * request is blocked ("own response" in 1DM). Null when the engine
 * blocked without one — the pipeline then answers with the block
 * page (main frame) or the notify path (subresource).
 */
data class NetworkDecision(
    val blocked: Boolean,
    val response: WebResourceResponse?,
    /** The rule that blocked it, null when allowed. Shown on the block page / notice. */
    val rule: String?,
)

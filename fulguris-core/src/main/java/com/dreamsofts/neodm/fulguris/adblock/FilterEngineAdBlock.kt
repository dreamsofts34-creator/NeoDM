package com.dreamsofts.neodm.fulguris.adblock

import android.webkit.WebResourceRequest
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint

/**
 * The Batch C [NetworkAdBlock]: the real three-engine AdBlock
 * (base / manual / temp, compiled filter lists, loadurl rules,
 * cosmetics) behind the §7 engine seam (spec 025 Batch C).
 *
 * This REPLACES Batch B's [ListAdBlockNetworkAdapter] (the hostname-
 * list stopgap) — the pipeline never changes. The engine itself lives
 * in `:feature-browser` (`com.dreamsofts.neodm.browser.adblock.AdBlock`),
 * which this module cannot see, so the adapter is a thin delegate:
 * the host (`:app`, which sees both modules) supplies the decision
 * lambda (which calls the facade and maps its `AdBlockDecision` to a
 * [NetworkDecision], building the redirect / noopframe / empty
 * responses), the skip target, the cosmetic cache, and the hint
 * waiter.
 *
 * Behaviour (the pipeline's contract, unchanged from Batch B):
 * - A blocked subresource is answered with the engine's own response
 *   (the redirect resource, `noopframe`, or an empty response) — the
 *   page sees a resource that loaded, never an error.
 * - A blocked MAIN-FRAME request carries NO own response, so the
 *   pipeline answers with the block page (§2 step 14) instead of a
 *   blank white load.
 * - When ad-blocking is off for the page (`isBlockAd` false) the
 *   engine is not consulted at all (1DM's step 8 gate).
 */
class FilterEngineAdBlock(
    /** Step 8: is ad-blocking on for this page URL? */
    private val isBlockAdForPage: (String) -> Boolean,
    /** Step 12: the engine's decision (the host maps the facade's answer to a [NetworkDecision]). */
    private val decide: (
        tabId: String,
        request: WebResourceRequest,
        pageUrl: String,
        isMainFrame: Boolean,
        isSubdocument: Boolean,
        xhrConsumed: Boolean,
        resourceTypeHint: ResourceTypeHint?,
    ) -> NetworkDecision,
    /** Step 13: the loadurl/skip target for a main-frame navigation, or null. */
    private val skipTarget: (tabId: String, url: String, blocked: Boolean) -> String?,
    /** Step 15: cache the cosmetic filters for a page. */
    private val cacheCosmetics: (String) -> Unit,
    /** Step 11: the resource-type hint waiter (engine generation ≥ 0, else the extension hint). */
    private val hintWaiter: ResourceTypeHintWaiter,
    /** §7.5 block-page action: allow this URL once (session-only exception + reload). */
    private val allowOnceAction: (String) -> Unit = {},
    /** §7.5 block-page action: whitelist this site (persisted + reload). */
    private val whitelistSiteAction: (String) -> Unit = {},
    /**
     * Batch D (§3.1): the AJAX allow check (the host maps the
     * facade's `getAjaxResponse` answer to a Boolean). Default
     * allows everything (the engine is off for the page).
     */
    private val ajaxAllowed: (tabId: String, pageUrl: String, url: String, method: String) -> Boolean =
        { _, _, _, _ -> true },
    /**
     * Batch D (§3.8): the WebSocket allow check (the host maps
     * the facade's `getNetworkResponse` with
     * `FilterResourceType.WEBSOCKET` to a Boolean). Default allows
     * everything.
     */
    private val webSocketAllowed: (tabId: String, pageUrl: String, url: String) -> Boolean =
        { _, _, _ -> true },
    /**
     * Gap fix 2026-12-03 (Gap 4): apply the cosmetic filters for
     * a page (the host maps this to the facade's
     * `cosmetics.applyCosmeticFilters(pageUrl, evaluateJavascript)`
     * — the hiding-CSS injector). Default no-op (nothing to
     * inject until the host wires it). Last parameter on purpose:
     * the existing positional callers (tests, host) pass the first
     * five positionally.
     */
    private val applyCosmetics: (String, (String) -> Unit) -> Unit = { _, _ -> },
    /**
     * Gap fix 2026-12-03 (Gap 12): the step-13 skip target with
     * the REAL page URL (the host maps this to the facade's
     * 4-arg `getUrlSkipTarget(tabId, url, pageUrl, blocked)`).
     * Null until the host wires it — then the 3-arg [skipTarget]
     * (which can only pass the URL as its own page) is the
     * fallback. Last parameter on purpose: the existing positional
     * callers pass the first five positionally.
     */
    private val skipTargetWithPage: ((String, String, String, Boolean) -> String?)? = null,
) : NetworkAdBlock {

    override fun isBlockAd(pageUrl: String): Boolean = isBlockAdForPage(pageUrl)

    override fun getResourceTypeHint(url: String): ResourceTypeHint = hintWaiter.hintFor(url)

    override fun getNetworkResponse(
        request: WebResourceRequest,
        pageUrl: String,
        isMainFrame: Boolean,
        isSubdocument: Boolean,
        xhrConsumed: Boolean,
        resourceTypeHint: ResourceTypeHint?,
    ): NetworkDecision {
        if (!isBlockAd(pageUrl)) {
            return NetworkDecision(blocked = false, response = null, rule = null)
        }
        return decide("", request, pageUrl, isMainFrame, isSubdocument, xhrConsumed, resourceTypeHint)
    }

    override fun getNetworkResponse(
        tabId: String,
        request: WebResourceRequest,
        pageUrl: String,
        isMainFrame: Boolean,
        isSubdocument: Boolean,
        xhrConsumed: Boolean,
        resourceTypeHint: ResourceTypeHint?,
    ): NetworkDecision {
        if (!isBlockAd(pageUrl)) {
            return NetworkDecision(blocked = false, response = null, rule = null)
        }
        return decide(tabId, request, pageUrl, isMainFrame, isSubdocument, xhrConsumed, resourceTypeHint)
    }

    override fun getUrlSkipTarget(tabId: String, url: String, blocked: Boolean): String? =
        getUrlSkipTarget(tabId, url, url, blocked)

    override fun getUrlSkipTarget(tabId: String, url: String, pageUrl: String, blocked: Boolean): String? =
        skipTargetWithPage?.invoke(tabId, url, pageUrl, blocked)
            ?: skipTarget(tabId, url, blocked)

    override fun cacheCosmeticFiltersInfo(pageUrl: String) {
        cacheCosmetics(pageUrl)
    }

    override fun applyCosmeticFilters(pageUrl: String, evaluateJavascript: (String) -> Unit) {
        applyCosmetics(pageUrl, evaluateJavascript)
    }

    override fun allowOnce(url: String) {
        allowOnceAction(url)
    }

    override fun whitelistSite(host: String) {
        whitelistSiteAction(host)
    }

    override fun isAjaxAllowed(tabId: String, pageUrl: String, url: String, method: String): Boolean =
        ajaxAllowed(tabId, pageUrl, url, method)

    override fun isWebSocketAllowed(tabId: String, pageUrl: String, url: String): Boolean =
        webSocketAllowed(tabId, pageUrl, url)
}

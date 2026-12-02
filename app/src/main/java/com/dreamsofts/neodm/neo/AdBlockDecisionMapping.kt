package com.dreamsofts.neodm.neo

import android.webkit.WebResourceResponse
import com.dreamsofts.neodm.browser.adblock.AdBlockDecision
import com.dreamsofts.neodm.browser.adblock.BlockResponseKind
import com.dreamsofts.neodm.browser.adblock.FilterResourceType
import com.dreamsofts.neodm.fulguris.adblock.NetworkDecision
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import java.io.ByteArrayInputStream

/**
 * Maps the `:feature-browser` facade's decision to the pipeline's
 * [NetworkDecision] (spec 025 Batch C, §7). This mapping lives in
 * `:app` because it is the only module that sees both sides: the
 * facade (`:feature-browser`) and the pipeline (`:fulguris-core`).
 *
 * - Allowed → not blocked.
 * - Blocked (block page) → blocked with NO own response, so the
 *   pipeline answers with the block page (rule name + allow once /
 *   whitelist).
 * - Blocked (noopframe) → blocked with the empty-frame response.
 * - Blocked (empty) → blocked with the CORS-wrapped empty response.
 * - Redirect → blocked with the catalog resource (`$redirect=`
 *   name). An unknown redirect name never fails open to the ad — it
 *   answers empty.
 */
fun AdBlockDecision.toNetworkDecision(
    redirectResource: (String) -> Pair<ByteArray, String>?,
): NetworkDecision = when (this) {
    AdBlockDecision.Allowed -> NetworkDecision(blocked = false, response = null, rule = null)
    is AdBlockDecision.Blocked -> when (responseKind) {
        BlockResponseKind.BLOCK_PAGE -> NetworkDecision(blocked = true, response = null, rule = rule)
        BlockResponseKind.NOOP_FRAME -> NetworkDecision(blocked = true, response = noopFrameResponse(), rule = rule)
        BlockResponseKind.EMPTY -> NetworkDecision(blocked = true, response = corsEmptyResponse(), rule = rule)
    }
    is AdBlockDecision.Redirect -> {
        val resource = redirectResource(resourceName)
        val response = if (resource != null) {
            val (bytes, mime) = resource
            WebResourceResponse(
                mime, "utf-8", 200, "OK",
                mapOf("Access-Control-Allow-Origin" to "*"),
                ByteArrayInputStream(bytes),
            )
        } else {
            corsEmptyResponse()
        }
        NetworkDecision(blocked = true, response = response, rule = rule)
    }
}

/** An empty HTML document: the frame renders nothing (1DM's `noopframe`). */
fun noopFrameResponse(): WebResourceResponse = WebResourceResponse(
    "text/html",
    "utf-8",
    ByteArrayInputStream(ByteArray(0)),
)

/** An empty text/plain response with `Access-Control-Allow-Origin: *`. */
fun corsEmptyResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "utf-8",
    200,
    "OK",
    mapOf("Access-Control-Allow-Origin" to "*"),
    ByteArrayInputStream(ByteArray(0)),
)

/** The pipeline's hint → the engine's resource type. */
fun ResourceTypeHint.toFilterResourceType(): FilterResourceType = when (this) {
    ResourceTypeHint.DOCUMENT -> FilterResourceType.DOCUMENT
    ResourceTypeHint.SCRIPT -> FilterResourceType.SCRIPT
    ResourceTypeHint.STYLESHEET -> FilterResourceType.STYLESHEET
    ResourceTypeHint.IMAGE -> FilterResourceType.IMAGE
    ResourceTypeHint.MEDIA -> FilterResourceType.MEDIA
    ResourceTypeHint.FONT -> FilterResourceType.FONT
    ResourceTypeHint.OTHER -> FilterResourceType.OTHER
}

/** The engine's resource type → the pipeline's hint. */
fun FilterResourceType.toResourceTypeHint(): ResourceTypeHint = when (this) {
    FilterResourceType.DOCUMENT -> ResourceTypeHint.DOCUMENT
    FilterResourceType.SCRIPT -> ResourceTypeHint.SCRIPT
    FilterResourceType.STYLESHEET -> ResourceTypeHint.STYLESHEET
    FilterResourceType.IMAGE -> ResourceTypeHint.IMAGE
    FilterResourceType.MEDIA -> ResourceTypeHint.MEDIA
    FilterResourceType.FONT -> ResourceTypeHint.FONT
    else -> ResourceTypeHint.OTHER
}

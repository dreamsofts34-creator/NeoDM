package com.dreamsofts.neodm.harness

import com.dreamsofts.neodm.harness.RangeSupport.RangeDecision

/**
 * Shared serving helpers for scenario handlers. Every handler returns a
 * transport-independent [ServeResult] plan; the Ktor and raw-Netty h2
 * adapters execute it.
 */

/** Common file headers (contracts/http-api.md §1). */
internal fun fileHeaders(
    ctx: ServeContext,
    etag: String,
    acceptRanges: String = "bytes",
): LinkedHashMap<String, String> = linkedMapOf(
    "Accept-Ranges" to acceptRanges,
    "ETag" to etag,
    "Last-Modified" to ctx.lastModifiedHttpDate,
    "Content-Type" to "application/octet-stream",
)

/** A JSON error body: `{"error": "<code>", "message": "..."}`. */
internal fun jsonError(
    status: Int,
    code: String,
    message: String,
    scenario: String? = null,
    extraJson: String? = null,
): ServeResult {
    val sb = StringBuilder()
    sb.append("{\"error\":").append(RequestLog.jsonString(code))
    sb.append(",\"message\":").append(RequestLog.jsonString(message))
    if (extraJson != null) sb.append(',').append(extraJson)
    sb.append('}')
    return ServeResult(
        status = status,
        headers = linkedMapOf("Content-Type" to "application/json"),
        body = Body.Raw(sb.toString().toByteArray(Charsets.UTF_8)),
        scenario = scenario,
    )
}

/** A plain-text body (the `disk-full` 507). */
internal fun textResult(
    status: Int,
    text: String,
    scenario: String?,
): ServeResult = ServeResult(
    status = status,
    headers = linkedMapOf("Content-Type" to "text/plain; charset=utf-8"),
    body = Body.Raw(text.toByteArray(Charsets.UTF_8)),
    scenario = scenario,
)

/**
 * Single-range serving with `If-Range` semantics (research.md Decision 11):
 * valid Range → 206 + `Content-Range`; no/ignorable Range → 200 full;
 * out-of-range → 416 + `Content-Range: bytes * / <size>`; `If-Range` with a
 * weak or stale validator → 200 full.
 *
 * [ifRangeEtag] is the current STRONG ETag the `If-Range` is checked
 * against (for `weak-etag` this differs from the served weak ETag).
 * [sliceBody]/[fullBody] let the same logic serve deterministic bytes and
 * the gzip stream.
 */
internal fun serveRanged(
    ctx: ServeContext,
    req: HarnessRequest,
    scenario: String,
    size: Long,
    etag: String,
    ifRangeEtag: String,
    acceptRanges: String = "bytes",
    honorRange: Boolean = true,
    extraHeaders: Map<String, String> = emptyMap(),
    sliceBody: (RangeSupport.ByteRange) -> Body,
    fullBody: Body,
): ServeResult {
    val headers = fileHeaders(ctx, etag, acceptRanges)
    headers.putAll(extraHeaders)
    if (!honorRange) return ServeResult(200, headers, fullBody, scenario)
    return when (val decision = RangeSupport.parseRange(req.range, size)) {
        RangeDecision.Full -> ServeResult(200, headers, fullBody, scenario)
        RangeDecision.NotSatisfiable -> {
            headers["Content-Range"] = "bytes */$size"
            ServeResult(416, headers, Body.Empty, scenario)
        }
        is RangeDecision.Serve -> {
            if (!RangeSupport.ifRangeAllows(req.ifRange, ifRangeEtag, ctx.startedAt)) {
                ServeResult(200, headers, fullBody, scenario)
            } else {
                val range = decision.range
                headers["Content-Range"] =
                    "bytes ${range.start}-${range.endInclusive}/$size"
                ServeResult(206, headers, sliceBody(range), scenario)
            }
        }
    }
}

/** Range serving over the deterministic file (generation [generation]). */
internal fun serveDeterministic(
    ctx: ServeContext,
    req: HarnessRequest,
    scenario: String,
    generation: Int = 1,
    weak: Boolean = false,
    acceptRanges: String = "bytes",
    honorRange: Boolean = true,
): ServeResult {
    val size = ctx.config.fileSize
    val strong = RangeSupport.strongEtag(size, generation)
    val etag = if (weak) RangeSupport.weakEtag(size, generation) else strong
    return serveRanged(
        ctx = ctx,
        req = req,
        scenario = scenario,
        size = size,
        etag = etag,
        ifRangeEtag = strong,
        acceptRanges = acceptRanges,
        honorRange = honorRange,
        sliceBody = { range -> Body.Bytes(range.start, range.endInclusive, generation) },
        fullBody = Body.Bytes(0, size - 1, generation),
    )
}

package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.RequestLog
import com.dreamsofts.neodm.harness.ServeContext
import com.dreamsofts.neodm.harness.ServeResult
import com.dreamsofts.neodm.harness.jsonError
import com.dreamsofts.neodm.harness.serveDeterministic
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 18. `signed-url-expiry` + the issuance endpoint `GET /__harness/sign`
 * (contracts/http-api.md §3, data-model.md §6).
 *
 * The token is HMAC-SHA256 over `path + "?" + exp` with a per-run random
 * 256-bit key (held in [ServeContext.signingKey], in memory only, never
 * logged — the `sig` query value is redacted in the request log).
 */
object SignedUrl {

    private const val PATH = "/signed-url-expiry/file.bin"

    fun signedUrlExpiry(): Scenario = Scenario(
        name = "signed-url-expiry",
        handler = { ctx, req ->
            val expText = req.query["exp"]
            val sig = req.query["sig"]
            val nowSeconds = Instant.now().epochSecond
            when {
                expText == null || sig == null ->
                    jsonError(
                        403, "invalid_signature",
                        "this URL requires a valid exp and sig query",
                        scenario = "signed-url-expiry",
                    )
                !isValidSignature(ctx, expText, sig) ->
                    jsonError(
                        403, "invalid_signature",
                        "signature does not match this URL",
                        scenario = "signed-url-expiry",
                    )
                else -> {
                    val exp = expText.toLongOrNull()
                    if (exp == null || nowSeconds > exp) {
                        jsonError(
                            410, "link_expired",
                            "this signed URL has expired",
                            scenario = "signed-url-expiry",
                        )
                    } else {
                        serveDeterministic(ctx, req, "signed-url-expiry")
                    }
                }
            }
        },
        serverBehavior = "Requests without a valid signature answer 403 " +
            "{\"error\":\"invalid_signature\"}; expired URLs answer 410 " +
            "{\"error\":\"link_expired\"}; in-window requests behave as " +
            "range-ok. URLs are issued by GET /__harness/sign and are valid " +
            "--signed-url-ttl (default 30 s).",
        expectedEngineBehavior = "The engine downloads inside the validity " +
            "window; after expiry it re-issues (or re-probes for) a fresh " +
            "signed URL instead of retrying the dead one forever.",
        usedByPhase = "Phase 1.4 signed URLs (expiry handling)",
    )

    /** HMAC-SHA256 over `path + "?" + exp`, hex-encoded. */
    fun sign(ctx: ServeContext, exp: Long): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ctx.signingKey, "HmacSHA256"))
        val bytes = mac.doFinal("$PATH?$exp".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun isValidSignature(ctx: ServeContext, expText: String, sig: String): Boolean {
        val exp = expText.toLongOrNull() ?: return false
        val expected = sign(ctx, exp)
        // Constant-time comparison: the token is not a secret, but there is
        // no reason to leak its prefix through timing.
        if (sig.length != expected.length) return false
        var diff = 0
        for (i in sig.indices) diff = diff or (sig[i].code xor expected[i].code)
        return diff == 0
    }

    /**
     * Issues a signed URL (contracts/http-api.md §3): the URL is bound to
     * the listener it was issued for (same scheme/host/port as the `sign`
     * request) and valid for `signedUrlTtl` seconds from issuance.
     */
    fun issue(ctx: ServeContext, req: com.dreamsofts.neodm.harness.HarnessRequest): ServeResult {
        val scenarioName = req.query["scenario"]
        val file = req.query["file"]
        if (scenarioName == null || ctx.registry.lookup(scenarioName) == null) {
            return jsonError(
                400, "unknown_scenario",
                "unknown scenario '${scenarioName ?: ""}'",
            )
        }
        if (file == null) {
            return jsonError(400, "missing_file", "query parameter 'file' is required")
        }
        val exp = Instant.now().epochSecond + ctx.config.signedUrlTtl
        val sig = sign(ctx, exp)
        val url = "${req.scheme}://${req.host}:${req.localPort}$PATH?exp=$exp&sig=$sig"
        val body = "{\"url\":${RequestLog.jsonString(url)}}"
        return ServeResult(
            status = 200,
            headers = linkedMapOf("Content-Type" to "application/json"),
            body = Body.Raw(body.toByteArray(Charsets.UTF_8)),
            scenario = null,
        )
    }
}

package com.dreamsofts.neodm.engine

/**
 * Site-rule evaluation (Phase 3.14, T102, FR-3.14-08).
 *
 * Pure: given the rules for one host and a URL, decides whether the
 * browser/extractor may auto-capture the link and which folder, UA
 * profile and credential the download inherits. The Room access lives
 * in [SiteRuleRepository] (feature-downloads); this evaluator is the
 * testable decision.
 *
 * A rule matches by host suffix: a rule for `example.com` also matches
 * `cdn.example.com` (subdomains inherit the site's rule, the same
 * reading as the browser's site settings).
 */
object SiteRuleEvaluator {

    /** The capture decision for one URL. */
    data class CaptureDecision(
        /** ASK / AUTO / NEVER, from the matching rule or ASK by default. */
        val captureMode: String,
        /** Folder reference from the rule, or null (default folder). */
        val folderRef: String?,
        /** UA profile name from the rule, or null (default UA). */
        val uaProfile: String?,
        /** Credential alias from the rule, or null (no site auth). */
        val credentialRef: String?,
        /** Per-site connection cap, or null (tier default). */
        val maxConnections: Int?,
    )

    /**
     * Evaluates [url] against [rules] (all rules for the URL's host,
     * most specific first). No rule matches → ASK with no overrides.
     * A NEVER rule always wins over an AUTO rule for the same host:
     * an explicit block is never outranked by a broader allow.
     */
    fun evaluate(url: String, rules: List<com.dreamsofts.neodm.data.SiteRuleEntity>): CaptureDecision {
        val host = hostOf(url) ?: return CaptureDecision(
            captureMode = "ASK",
            folderRef = null,
            uaProfile = null,
            credentialRef = null,
            maxConnections = null,
        )
        val matching = rules.filter { ruleHostMatches(it.host, host) }
        if (matching.isEmpty()) {
            return CaptureDecision("ASK", null, null, null, null)
        }
        // Most specific host first (longest match); a NEVER anywhere in
        // the match set wins — an explicit block is never outranked.
        val sorted = matching.sortedByDescending { it.host.length }
        val never = sorted.firstOrNull { it.captureMode == "NEVER" }
        val rule = never ?: sorted.first()
        return CaptureDecision(
            captureMode = rule.captureMode,
            folderRef = rule.folderRef,
            uaProfile = rule.uaProfile,
            credentialRef = rule.credentialRef,
            maxConnections = rule.maxConnections,
        )
    }

    /** True when auto-capture may proceed for [url] under [rules]. */
    fun shouldAutoCapture(url: String, rules: List<com.dreamsofts.neodm.data.SiteRuleEntity>): Boolean =
        evaluate(url, rules).captureMode == "AUTO"

    /** Host of [url], lower-cased, or null when unparseable. */
    fun hostOf(url: String): String? = try {
        java.net.URI(url).host?.lowercase()
    } catch (_: Exception) {
        null
    }

    /** True when [ruleHost] matches [host] exactly or as a parent domain. */
    fun ruleHostMatches(ruleHost: String, host: String): Boolean {
        val rule = ruleHost.lowercase()
        val target = host.lowercase()
        return target == rule || target.endsWith(".$rule")
    }
}

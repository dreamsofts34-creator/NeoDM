package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.SiteRuleDao
import com.dreamsofts.neodm.data.SiteRuleEntity
import com.dreamsofts.neodm.engine.SiteRuleEvaluator

/**
 * Per-site rules repository (Phase 3.14, T102, FR-3.14-08).
 *
 * The Room access behind the Power screen's site-rules list and the
 * add-time evaluation: when a link is added, the rule for its host
 * decides whether it auto-captures, which folder it lands in, which
 * UA profile it sends, and which site credential it authenticates
 * with. The pure decision is [SiteRuleEvaluator]; this class is the
 * storage + lookup around it.
 *
 * Hosts are lower-cased on write and on lookup (one row per host).
 * A rule for `example.com` also matches `cdn.example.com` — the
 * evaluator's suffix rule — so the lookup loads the whole table (it
 * is user-created and tiny, dozens of rows at most) rather than one
 * exact-host row.
 */
class SiteRuleRepository(private val dao: SiteRuleDao) {

    /** The rule for [host] exactly, or null. */
    suspend fun ruleFor(host: String): SiteRuleEntity? =
        dao.getByHost(host.lowercase())

    /** All rules, for the Power screen list. */
    suspend fun all(): List<SiteRuleEntity> = dao.all()

    /** Inserts or replaces a rule (host is lower-cased). */
    suspend fun upsert(rule: SiteRuleEntity) {
        dao.upsert(rule.copy(host = rule.host.lowercase()))
    }

    /** Deletes the rule for [host]. */
    suspend fun delete(host: String) {
        dao.deleteByHost(host.lowercase())
    }

    /**
     * The capture decision for [url] under the current rules — what
     * the add flow consults before showing the ASK dialog or
     * auto-capturing. A NEVER rule always wins over an AUTO rule for
     * the same host.
     */
    suspend fun captureDecision(url: String): SiteRuleEvaluator.CaptureDecision =
        SiteRuleEvaluator.evaluate(url, dao.all())

    /** True when [url] may auto-capture under the current rules. */
    suspend fun shouldAutoCapture(url: String): Boolean =
        captureDecision(url).captureMode == SiteRuleEntity.CAPTURE_AUTO
}

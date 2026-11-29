package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.network.HealthProbeClient
import com.dreamsofts.neodm.runtime.LinkHealth
import com.dreamsofts.neodm.runtime.LinkHealthStore
import com.dreamsofts.neodm.runtime.LinkHealthVerdict
import kotlinx.coroutines.flow.first

/**
 * Phase 6.4 (spec 011, FR-641–FR-649; contracts §5): the dead-link
 * health check. The periodic worker calls [runCheck]; the list reads
 * the verdicts from [LinkHealthStore].
 *
 * Opt-in is the NIA toggle (FR-602: NIA ON ⇒ 6.1–6.4 active): with
 * NIA OFF the check is skipped entirely — zero probes (FR-648). Only
 * QUEUED / PAUSED rows are checked (a running download is already
 * proving its link; a finished one needs no check). Each checked link
 * costs one `GET Range: bytes=0-0` (under 1 KiB on the wire, T008) —
 * the worker's run is Wi-Fi-only by its WorkManager constraint, so no
 * mobile data is ever spent on probes (FR-641/FR-649).
 *
 * Single-use signed URLs (FR-643) are NEVER probed: a URL carrying
 * `expires=` / `signature=` / `token=` / `auth=` query params gets
 * verdict NOT_CHECKED ("not checked — single-use link") — the check
 * itself must not kill the link. The expiry-pattern score (FR-644)
 * only feeds that reason text: it never triggers a probe and never
 * auto-refreshes. There is no "host flagged single-use" source in
 * the tree (no host list exists), so the param rule is the whole
 * exclusion — a host flag would be a new data source, not something
 * this check invents.
 *
 * Verdicts (FR-646): 2xx → HEALTHY; 404/410 → DEAD; anything else —
 * 401/403/5xx, unreachable host, timeout — → UNKNOWN, never a false
 * DEAD. A 403 is deliberately UNKNOWN: it is ambiguous (auth-gated
 * vs expired), and the engine's 2.4 LINK_EXPIRED path is what
 * settles a 403 on an actual download attempt.
 *
 * Refresh (FR-645) is OFFERED, never automatic: a DEAD verdict
 * carries `refreshAvailable`, the list shows the refresh action, and
 * tapping it resumes the download — the engine's 2.4 refresh-await
 * (LinkRefresher, 4.4) then refreshes the link. This service never
 * calls the refresher itself (FR-649: no auto-refresh without the
 * user).
 */
class HealthCheckService(
    private val repository: DownloadRepository,
    private val probeClient: HealthProbeClient,
    private val store: LinkHealthStore,
    private val engineSettings: EngineSettings,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        /** Query params that mark a URL single-use (FR-643). */
        val SINGLE_USE_PARAMS = setOf("expires", "signature", "token", "auth")

        /** Score contributed by one expiry-ish param (FR-644, warns only). */
        const val EXPIRY_SCORE_PER_PARAM = 25
    }

    sealed interface Outcome {
        /** One run's accounting (the T008 budget, surfaced in the worker result). */
        data class Checked(val probed: Int, val dead: Int, val notChecked: Int) : Outcome
        data class Skipped(val reason: String) : Outcome
    }

    /**
     * One health-check run: probes every queued/paused link (except
     * single-use ones) and records the verdicts. Returns the run's
     * accounting. Never throws for a probe failure — a failed probe
     * is an UNKNOWN verdict; a repository/settings failure propagates
     * so the worker can report it.
     */
    suspend fun runCheck(): Outcome {
        if (!engineSettings.niaEnabled.first()) {
            return Outcome.Skipped("NIA off — health check never opted in")
        }
        val rows = repository.getByStatuses(
            listOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED),
        )
        var probed = 0
        var dead = 0
        var notChecked = 0
        for (row in rows) {
            if (isSingleUse(row.url)) {
                store.update(
                    LinkHealth(
                        downloadId = row.id,
                        verdict = LinkHealthVerdict.NOT_CHECKED,
                        reason = "not checked — single-use link (expiry score ${expiryScore(row.url)})",
                        checkedAtMs = nowMs(),
                    ),
                )
                notChecked++
                continue
            }
            val result = probeClient.probe(row.url)
            val verdict = verdictFor(result.status)
            if (verdict == LinkHealthVerdict.DEAD) dead++
            probed++
            store.update(
                LinkHealth(
                    downloadId = row.id,
                    verdict = verdict,
                    reason = reasonFor(verdict, result.status),
                    checkedAtMs = nowMs(),
                ),
            )
        }
        return Outcome.Checked(probed = probed, dead = dead, notChecked = notChecked)
    }

    /**
     * Whether the URL must never be probed (FR-643): it carries a
     * single-use query param. The check is on the query string only —
     * a param in the path or fragment is not a signing param.
     */
    fun isSingleUse(url: String): Boolean = singleUseParamNames(url).isNotEmpty()

    /**
     * The expiry-pattern score (FR-644): 0–100, one
     * [EXPIRY_SCORE_PER_PARAM] per single-use param, capped at 100.
     * Warns only — it never triggers a probe and never auto-refreshes.
     */
    fun expiryScore(url: String): Int =
        (singleUseParamNames(url).size * EXPIRY_SCORE_PER_PARAM).coerceAtMost(100)

    /** The verdict for a probe status (FR-646): null (no response) is UNKNOWN, never DEAD. */
    fun verdictFor(status: Int?): LinkHealthVerdict = when (status) {
        in 200..299 -> LinkHealthVerdict.HEALTHY
        404, 410 -> LinkHealthVerdict.DEAD
        else -> LinkHealthVerdict.UNKNOWN
    }

    private fun reasonFor(verdict: LinkHealthVerdict, status: Int?): String = when (verdict) {
        LinkHealthVerdict.HEALTHY -> "link alive"
        LinkHealthVerdict.DEAD -> "link dead (${status ?: "no response"}) — refresh available"
        LinkHealthVerdict.UNKNOWN -> "could not check link"
        LinkHealthVerdict.NOT_CHECKED -> "not checked — single-use link"
    }

    private fun singleUseParamNames(url: String): Set<String> {
        val query = try {
            java.net.URI(url).rawQuery
        } catch (_: Exception) {
            null
        } ?: return emptySet()
        return query.split('&')
            .mapNotNull { part -> part.substringBefore('=', "").lowercase().takeIf { it.isNotEmpty() } }
            .filter { it in SINGLE_USE_PARAMS }
            .toSet()
    }
}

package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.HostHistoryDao
import com.dreamsofts.neodm.data.HostHistoryEntity
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.util.Locale

/**
 * Per-host learned limits (Phase 2.6, contracts §2, research Decisions
 * 2.6-1 / 2.6-2). The read/write side of the one `host_history` table —
 * the launch gate (Phase C, 2.6 wiring) reads [startingLimit]; the
 * evidence consumer and the completion path write through here. Nothing
 * else writes the learned limit: no learning from stalls, pauses, heals,
 * or non-limit failures (contracts §2.7).
 *
 * Steps are ±1, bounded by the tier: evidence lowers the limit by exactly
 * 1 (floor 1); a completed download raises it by exactly 1 (ceiling =
 * tier max, or 128 with many-connections on) — but only when the run
 * served cleanly. A completion that shed connections on host-limit
 * evidence in the same run does NOT raise the limit (the engine passes
 * `raiseLimit = false` for those runs): without that rule the row would
 * read 5 after a run that settled at 4 (SC-6.1), and the next download
 * would re-probe with 5 and get refused again instead of starting at 4.
 * A later clean completion raises it again (US-6.2) — the classic
 * add-one-on-clean-success / minus-one-per-refusal convergence. A slow
 * host is not a limited host — only the 2.4 evidence rule lowers the
 * limit.
 *
 * Throughput is an EWMA (newest sample 25%) over completed downloads'
 * unthrottled segments only. Throttled segments are skipped, never
 * recorded: pass null for [recordCompletion]'s throughput when the
 * download ran throttled. `avgThroughput` stays 0 until the first
 * unthrottled completion. Throughput is recorded even on an
 * evidence run (the sample is real data); only the limit raise is
 * suppressed for those runs.
 */
class HostHistory(
    private val dao: HostHistoryDao,
    private val tier: DeviceTier,
    /** Live read of the many-connections toggle (lifts the ceiling, never the floor). */
    private val manyConnections: suspend () -> Boolean = { false },
) {
    companion object {
        /** EWMA weight of the newest throughput sample (contracts §2.4). */
        const val EWMA_NEWEST_WEIGHT: Double = 0.25

        /** The learned limit never drops below 1 connection. */
        const val MIN_LIMIT: Int = 1
    }

    /**
     * Tier default starting count for a host with no row (LOW 4, MID/HIGH 8).
     * Phase 2.13: read from the tier knob table, not a second copy of it.
     */
    fun tierDefaultLimit(): Int = DeviceProfile.forTier(tier).connectionsDefault

    /**
     * Ceiling for the learned limit: tier max, or the advanced max with
     * many-connections on (HIGH 128). Phase 2.13: read from the tier knob table.
     */
    private suspend fun ceilingLimit(): Int {
        val profile = DeviceProfile.forTier(tier)
        return if (manyConnections()) profile.connectionsAdvancedMax else profile.connectionsMax
    }

    /**
     * Starting connection count for the next download of [host]: the
     * learned limit for a known host (clamped to the current ceiling — the
     * tier or the toggle may have changed since the row was written), the
     * tier default for an unknown host.
     */
    suspend fun startingLimit(host: String): Int {
        val row = dao.get(normalize(host)) ?: return tierDefaultLimit()
        return row.learnedConnectionLimit.coerceIn(MIN_LIMIT, ceilingLimit())
    }

    /**
     * The learned limit for a known host (clamped to the current ceiling),
     or null when the host has no row. The supervisor launch gate uses
     this — not [startingLimit] — so an unknown host is never capped at
     the tier default: the planner already applies the tier default, and
     * capping an unknown host at 8 would break the 128-connection
     * advanced path (2.1 SC-003). A null result means "no learned cap".
     */
    suspend fun knownLimit(host: String): Int? {
        val row = dao.get(normalize(host)) ?: return null
        return row.learnedConnectionLimit.coerceIn(MIN_LIMIT, ceilingLimit())
    }

    /**
     * Applies one 2.4 `HostLimitEvidence` event: the learned limit drops by
     * exactly 1 (floor 1). `lastOutcome` becomes LIMITED. Throughput is
     * untouched — evidence is not a throughput sample.
     */
    suspend fun recordEvidence(host: String, nowMs: Long) {
        val key = normalize(host)
        val row = dao.get(key)
        val limit = ((row?.learnedConnectionLimit ?: tierDefaultLimit()) - 1)
            .coerceAtLeast(MIN_LIMIT)
        dao.upsert(
            (row ?: newRow(key, nowMs)).copy(
                learnedConnectionLimit = limit,
                lastOutcome = HostHistoryEntity.OUTCOME_LIMITED,
                updatedAt = nowMs,
            ),
        )
    }

    /**
     * Applies one completed download: the learned limit rises by exactly 1
     * (ceiling = tier max / 128) — unless [raiseLimit] is false, which the
     * engine passes when host-limit evidence fired during this run
     * (SC-6.1: the row must still read the settled limit after such a
     * run). `raiseLimit` controls ONLY the +1 step. `lastOutcome` is
     * always SUCCESS on a clean completion: it is the last event that
     * touched the row (data-model.md §1.3), and the completion is the
     * last event — the evidence already wrote LIMITED at evidence time
     * (T033), so the limited signal is not lost. The settled limit is
     * what T031/SC-6.1 require the row to still read after an evidence
     * run, and it is preserved in `learnedConnectionLimit`, which stays
     * at the settled value when the raise is suppressed. (Gate decision
     * 2026-11-27: the earlier code wrote LIMITED here when raiseLimit
     * was false, mis-citing T031 — T031 says nothing about lastOutcome,
     * and T034/ChaosTest already assert SUCCESS after clean completions.)
     * [unthrottledThroughputBps] is the download's bytes/sec when it ran
     * unthrottled, or null when it ran throttled (throttled segments are
     * skipped, never recorded). The first unthrottled sample sets
     * `avgThroughput` directly; later samples blend at 25% newest.
     * Throughput is recorded even when the raise is suppressed — the
     * sample is real data; only the limit step is skipped.
     */
    suspend fun recordCompletion(
        host: String,
        unthrottledThroughputBps: Double?,
        nowMs: Long,
        raiseLimit: Boolean = true,
    ) {
        val key = normalize(host)
        val row = dao.get(key)
        val limit = if (raiseLimit) {
            ((row?.learnedConnectionLimit ?: tierDefaultLimit()) + 1)
                .coerceAtMost(ceilingLimit())
        } else {
            row?.learnedConnectionLimit ?: tierDefaultLimit()
        }
        val avgThroughput = when {
            unthrottledThroughputBps == null -> row?.avgThroughput ?: 0.0
            row == null || row.avgThroughput == 0.0 -> unthrottledThroughputBps
            else -> (1.0 - EWMA_NEWEST_WEIGHT) * row.avgThroughput +
                EWMA_NEWEST_WEIGHT * unthrottledThroughputBps
        }
        // Gate decision 2026-11-27 (see the KDoc above): a clean
        // completion always reports SUCCESS — the completion is the last
        // event that touched the row. `raiseLimit` suppresses only the
        // +1 step; the settled limit is preserved in
        // `learnedConnectionLimit` above.
        val lastOutcome = HostHistoryEntity.OUTCOME_SUCCESS
        dao.upsert(
            (row ?: newRow(key, nowMs)).copy(
                learnedConnectionLimit = limit,
                avgThroughput = avgThroughput,
                lastOutcome = lastOutcome,
                updatedAt = nowMs,
            ),
        )
    }

    /**
     * Records a failed download: `lastOutcome` becomes FAILED. The learned
     * limit is untouched — a failure is not limit evidence (contracts
     * §2.2: only evidence and completions write the limit).
     */
    suspend fun recordFailure(host: String, nowMs: Long) {
        val key = normalize(host)
        val row = dao.get(key) ?: return
        dao.upsert(
            row.copy(
                lastOutcome = HostHistoryEntity.OUTCOME_FAILED,
                updatedAt = nowMs,
            ),
        )
    }

    private fun newRow(host: String, nowMs: Long): HostHistoryEntity =
        HostHistoryEntity(
            host = host,
            learnedConnectionLimit = tierDefaultLimit(),
            avgThroughput = 0.0,
            lastOutcome = HostHistoryEntity.OUTCOME_SUCCESS,
            updatedAt = nowMs,
        )

    /** Hosts are keyed lower-cased (Locale.ROOT — no Turkish-i surprise). */
    private fun normalize(host: String): String = host.lowercase(Locale.ROOT)
}

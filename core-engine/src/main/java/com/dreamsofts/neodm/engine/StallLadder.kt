package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.runtime.HealLog

/**
 * The stall ladder (Phase 2.12, T083, contracts §8.2–§8.3/§8.11,
 * research Decision 2.12-1, FR-1201, SC-12.1).
 *
 * Steps, in order, one attempt per step per stall episode:
 * 1. recycle the connection (a fresh probe for the download),
 * 2. reduce connections for that host (a run-local cap — never a
 *    learned-limit change, never host-limit evidence; see below),
 * 3. refresh the link via [LinkRefresher],
 * 4. the mirror hook ([MirrorProvider] — no implementor in this
 *    phase, skipped with a HealLog entry),
 * 5. FAILED with the recorded reason.
 *
 * A step that succeeds stops the ladder; a step that throws is
 * recorded as failed and the ladder moves on — a throwing heal never
 * crashes the healer. Every step and its outcome goes to the HealLog
 * (module `core-engine`, event `STALL`, action `RECYCLE_CONNECTION` /
 * `REDUCE_CONNECTIONS` / `LINK_REFRESH` / `MIRROR_SKIPPED` /
 * `STALL_FAILED`, outcome `RECOVERED` / `FAILED` / `SKIPPED`).
 *
 * The reduce step is deliberately run-local: it calls
 * [reduceConnections], which the engine implements as a per-run cap
 * on the supervisor's fan-out. It never writes `host_history` and
 * never emits `HostLimitEvidence` — a heal-driven reduction is not
 * host-limit evidence (FR-603: evidence comes only from the 2.4
 * rule), and a run that shed connections must not raise the limit
 * it just lowered. The 2.6 chaos leg (T036 split) pins exactly that.
 *
 * The ladder is a pure coordinator over injected step functions, so
 * the chaos tests drive it with fakes (each step forced to fail or
 * succeed) while the engine wires the real steps. The engine owns
 * the episode rule — the ladder runs at most once per stall
 * detection — and calls [run] only when that rule allows.
 */
enum class StallStep {
    RECYCLE_CONNECTION,
    REDUCE_CONNECTIONS,
    LINK_REFRESH,
    MIRROR,
}

sealed interface StallLadderResult {
    /** A step recovered the download; later steps never ran. */
    data class Recovered(val step: StallStep) : StallLadderResult

    /** Every step failed or was skipped; the recorded reason fails the download. */
    data class Failed(val reason: String) : StallLadderResult
}

class StallLadder(
    private val healLog: HealLog,
    /**
     * One fresh-connection probe for the download: true when the
     * download's URL answers again (the connection could be
     * re-established). One attempt, bounded by the probe's own
     * timeouts — never a retry loop.
     */
    private val recycleProbe: suspend (DownloadEntity) -> Boolean,
    /**
     * Applies the run-local connection reduction for the download's
     * host (halves the run's fan-out cap, floor 1). Never touches
     * `host_history`, never emits evidence.
     */
    private val reduceConnections: suspend (DownloadEntity) -> Unit,
    /** The link refresher, or null when none is wired (Phase 4.4/5.5 own implementors). */
    private val linkRefresher: LinkRefresher?,
    /** The mirror hook, or null when no implementor exists (this phase). */
    private val mirrorProvider: MirrorProvider?,
    /**
     * Applies a refreshed link to the row and re-probes it: true when
     * the fresh link answers. Null when the engine cannot apply a
     * refresh (no refresher) — the step is then skipped.
     */
    private val applyRefreshedLink: (suspend (DownloadEntity, RefreshedLink) -> Boolean)? = null,
    /**
     * Phase 3.14 (T100): persists a probed-good mirror as the row's
     * `finalUrl`, so the next attempt actually uses it. Null keeps the
     * pre-3.14 probe-only semantics (the step reports the probe); the
     * production engine always passes this, because a recovery that
     * does not switch would re-stall on the primary forever.
     */
    private val applyMirror: (suspend (DownloadEntity, String) -> Boolean)? = null,
) {
    suspend fun run(download: DownloadEntity): StallLadderResult {
        // Step 1 — recycle: a fresh connection answers again.
        val recycled = runStep(download, StallStep.RECYCLE_CONNECTION, "RECYCLE_CONNECTION") {
            recycleProbe(download)
        }
        if (recycled) return StallLadderResult.Recovered(StallStep.RECYCLE_CONNECTION)

        // Step 2 — reduce: shed connections for the host, then probe again.
        val reduced = runStep(download, StallStep.REDUCE_CONNECTIONS, "REDUCE_CONNECTIONS") {
            reduceConnections(download)
            recycleProbe(download)
        }
        if (reduced) return StallLadderResult.Recovered(StallStep.REDUCE_CONNECTIONS)

        // Step 3 — refresh: a fresh link, applied and re-probed.
        val refreshed = runStep(download, StallStep.LINK_REFRESH, "LINK_REFRESH") {
            val refresher = linkRefresher ?: return@runStep false
            val apply = applyRefreshedLink ?: return@runStep false
            val fresh = refresher.refresh(download) ?: return@runStep false
            apply(download, fresh)
        }
        if (refreshed) return StallLadderResult.Recovered(StallStep.LINK_REFRESH)

        // Step 4 — mirror: call the hook when an implementor exists.
        // In this phase there is none, so the step is skipped with a
        // HealLog entry — never faked as a recovery.
        val mirrored = if (mirrorProvider == null) {
            healLog.log("core-engine", "STALL", "MIRROR_SKIPPED", "SKIPPED: no mirror provider")
            false
        } else {
            runStep(download, StallStep.MIRROR, "MIRROR") {
                val alternate = mirrorProvider.alternateUrl(download) ?: return@runStep false
                if (!recycleProbe(download.copy(finalUrl = alternate))) return@runStep false
                applyMirror?.invoke(download, alternate) ?: true
            }
        }
        if (mirrored) return StallLadderResult.Recovered(StallStep.MIRROR)

        // Step 5 — FAILED with the recorded reason.
        healLog.log("core-engine", "STALL", "STALL_FAILED", "FAILED: stall unrecovered")
        return StallLadderResult.Failed("STALL_UNRECOVERED")
    }

    /**
     * Runs one step, logging it. A step that throws is recorded as
     * failed and the ladder moves on (contracts §8.11) — the return
     * is false, never an exception.
     */
    private suspend fun runStep(
        download: DownloadEntity,
        step: StallStep,
        action: String,
        body: suspend () -> Boolean,
    ): Boolean {
        return try {
            val ok = body()
            healLog.log(
                "core-engine", "STALL", action,
                if (ok) "RECOVERED" else "FAILED",
            )
            ok
        } catch (e: Exception) {
            healLog.log(
                "core-engine", "STALL", action,
                "FAILED: ${(e.message ?: e.javaClass.simpleName).take(120)}",
            )
            false
        }
    }
}

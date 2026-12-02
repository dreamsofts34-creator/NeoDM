package com.dreamsofts.neodm.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Startup Doctor (Phase 2.12, T086, contracts §8.4–§8.5, FR-1203–
 * FR-1206, SC-12.2).
 *
 * Runs at startup without blocking the UI, time-budgeted:
 * `quick_check` → state invariants → DB↔`.part`↔MediaStore reconcile
 * → orphan `IS_PENDING` resolution → stuck-state repair. A corrupt
 * database is rebuilt from the journal snapshot + `.part` scan; a
 * rebuild that cannot be completed fails safe (affected downloads go
 * FAILED with `DB_CORRUPT`, nothing is deleted, the user is told, no
 * restart loop). Large repairs run in the background.
 *
 * The Doctor is an orchestrator, not a database: every step is an
 * injected suspend function, so the Doctor itself never touches Room,
 * the filesystem, or the MediaStore — the engine wires the real
 * implementations ([com.dreamsofts.neodm.data.DatabaseHealthGate],
 * `Recovery.reconcile()`, the engine's snapshot rebuild), and the
 * unit tests wire fakes. That is also why the Doctor lives in
 * `:core-runtime` while its steps live in `:core-engine` /
 * `:core-data`: the module direction forbids runtime from depending
 * on either.
 *
 * Order is the contract: the health check runs first; reconcile runs
 * only on a healthy database, or after a successful rebuild; a timed
 * out check never reconciles (the database state is unknown, and
 * reconciling against an unknown database could discard good bytes).
 */
enum class DoctorHealth {
    HEALTHY,
    CORRUPT,
    CHECK_TIMED_OUT,
}

/** What the reconcile step found (mapped from `RecoveryReport`). */
data class DoctorReconcileOutcome(
    val downloadsChecked: Int,
    val downloadsRepaired: Int,
    /** VERIFYING ids whose `.part` is complete and must re-publish. */
    val republishIds: List<Long>,
    /**
     * Spec 025 G2 (§11): ids reconcile rested at PAUSED because the
     * download was killed mid-flight (`KILLED_RUNNING`) — the
     * smart-download step re-queues these when the pref is on.
     */
    val killedRunningIds: List<Long> = emptyList(),
)

/** What the snapshot-rebuild step did. */
sealed interface DoctorRebuildOutcome {
    /** The database was rebuilt; rows restored from the snapshot. */
    data class Rebuilt(val downloadsRestored: Int) : DoctorRebuildOutcome

    /**
     * The rebuild could not be completed (no snapshot, corrupt
     * snapshot, or the rebuild itself failed): fail safe — nothing
     * was deleted, the caller must stay in fail-safe mode and tell
     * the user. No restart loop: the next start sees the same
     * corrupt database and the same outcome.
     */
    data class FailedSafe(val reason: String) : DoctorRebuildOutcome

    /** The database was corrupt but there was nothing to rebuild from. */
    data object NothingToRebuild : DoctorRebuildOutcome
}

/** One startup run of the Doctor. */
data class DoctorReport(
    val health: DoctorHealth,
    /** Null unless the health check found a corrupt database. */
    val rebuilt: DoctorRebuildOutcome?,
    /** Null when reconcile did not run (fail-safe) or went to background. */
    val reconcile: DoctorReconcileOutcome?,
    /** True when the reconcile is still running in the background. */
    val backgroundRepair: Boolean,
    val durationMs: Long,
)

class Doctor(
    private val healthCheck: suspend () -> DoctorHealth,
    private val reconcile: suspend () -> DoctorReconcileOutcome,
    private val rebuildFromSnapshot: suspend () -> DoctorRebuildOutcome,
    private val healLog: HealLog,
    /** Scope large repairs continue on when the budget is exceeded (null = no background handoff). */
    private val backgroundScope: CoroutineScope? = null,
    private val timeBudgetMs: Long = DOCTOR_TIME_BUDGET_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        /**
         * Adopted startup budget for the Doctor's synchronous part
         * (30 s): the quick check is already bounded at 2 s and a
         * reconcile is Room reads + file stats, so 30 s is generous;
         * anything slower is a large repair and continues in the
         * background instead of blocking startup.
         */
        const val DOCTOR_TIME_BUDGET_MS: Long = 30_000L
    }

    suspend fun runAtStartup(): DoctorReport {
        val startedAt = clockMs()
        val health = try {
            healthCheck()
        } catch (e: Exception) {
            healLog.log("core-runtime", "DOCTOR_HEALTH_CHECK_FAILED", "REPORTED", "FAILED: ${e.message}")
            DoctorHealth.CHECK_TIMED_OUT
        }
        healLog.log("core-runtime", "DOCTOR_HEALTH_CHECK", "CHECK", health.name)
        when (health) {
            DoctorHealth.CHECK_TIMED_OUT -> {
                // Unknown database state: reconcile nothing, rebuild
                // nothing — the caller stays in fail-safe mode.
                return DoctorReport(health, null, null, false, clockMs() - startedAt)
            }
            DoctorHealth.CORRUPT -> {
                val rebuilt = try {
                    rebuildFromSnapshot()
                } catch (e: Exception) {
                    DoctorRebuildOutcome.FailedSafe(e.message ?: e.javaClass.simpleName)
                }
                when (rebuilt) {
                    is DoctorRebuildOutcome.Rebuilt -> {
                        healLog.log(
                            "core-runtime", "DB_REBUILD", "REBUILD_FROM_SNAPSHOT",
                            "RECOVERED: ${rebuilt.downloadsRestored} restored",
                        )
                    }
                    is DoctorRebuildOutcome.FailedSafe -> {
                        healLog.log("core-runtime", "DB_REBUILD", "REBUILD_FROM_SNAPSHOT", "FAILED: ${rebuilt.reason}")
                        return DoctorReport(health, rebuilt, null, false, clockMs() - startedAt)
                    }
                    DoctorRebuildOutcome.NothingToRebuild -> {
                        healLog.log("core-runtime", "DB_REBUILD", "REBUILD_FROM_SNAPSHOT", "SKIPPED: no snapshot")
                        return DoctorReport(health, rebuilt, null, false, clockMs() - startedAt)
                    }
                }
                val reconciled = runReconcile()
                return DoctorReport(health, rebuilt, reconciled.first, reconciled.second, clockMs() - startedAt)
            }
            DoctorHealth.HEALTHY -> {
                val reconciled = runReconcile()
                return DoctorReport(health, null, reconciled.first, reconciled.second, clockMs() - startedAt)
            }
        }
    }

    /**
     * Runs the reconcile inside the time budget. On timeout the
     * repair continues in [backgroundScope] (when one exists) and the
     * report flags it — startup never blocks on a large repair, and
     * the repair is never dropped silently.
     */
    private suspend fun runReconcile(): Pair<DoctorReconcileOutcome?, Boolean> {
        if (backgroundScope == null) {
            return reconcile() to false
        }
        val outcome = withTimeoutOrNull(timeBudgetMs) { reconcile() }
        if (outcome != null) return outcome to false
        healLog.log("core-runtime", "DOCTOR_RECONCILE", "CONTINUE_IN_BACKGROUND", "ESCALATED: budget exceeded")
        backgroundScope.launch {
            runCatching { reconcile() }
        }
        return null to true
    }
}

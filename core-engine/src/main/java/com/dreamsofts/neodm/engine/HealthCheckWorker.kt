package com.dreamsofts.neodm.engine

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

/**
 * Phase 6.4 (spec 011, FR-641–FR-649; contracts §5): the periodic
 * dead-link health-check worker. Thin glue over [HealthCheckService]
 * (the DownloadChunkWorker pattern): it reads nothing from the input
 * `Data`, runs one check, and reports the run's accounting in the
 * result (the T008 budget — probe count × 1-byte ranged GET).
 *
 * Schedule (FR-641): periodic work, 6-hour interval (far above the
 * 15-minute platform floor), Doze-deferrable by construction (periodic
 * work never runs in Doze), Wi-Fi-only by default
 * (`NetworkType.UNMETERED` — on mobile-data-only the run defers and
 * never spends mobile data on probes). The worker is constructed by
 * WorkManager's default factory (plain `(Context,
 * WorkerParameters)` constructor); the service comes from the Hilt
 * entry point below, so no `Configuration.Provider` wiring is needed
 * in the application class. Enqueued once from `NeoDMApplication`
 * (`KEEP` — a second enqueue never duplicates the work).
 *
 * The service itself gates on the NIA toggle, so with health check
 * never opted in the worker runs, probes nothing, and reports
 * `skipped` (FR-648). A repository/settings failure is
 * `Result.failure()` (WorkManager retries on its backoff); a probe
 * failure is never a worker failure — it is an UNKNOWN verdict.
 */
class HealthCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                HealthCheckWorkerEntryPoint::class.java,
            )
            resultFor(entryPoint.healthCheckService().runCheck())
        } catch (_: Exception) {
            Result.failure()
        }
    }

    companion object {
        /** Unique periodic work name (one schedule for the whole app). */
        const val WORK_NAME = "health-check"

        /** How often the worker runs (FR-641: the 15-minute floor is the platform minimum). */
        const val PERIODIC_INTERVAL_HOURS = 6L

        fun buildRequest() =
            PeriodicWorkRequestBuilder<HealthCheckWorker>(
                PERIODIC_INTERVAL_HOURS,
                TimeUnit.HOURS,
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.UNMETERED)
                        .build(),
                )
                .build()

        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                buildRequest(),
            )
        }

        /**
         * Maps one check outcome to a worker result (test-visible: the
         * mapping is the worker's only decision logic). The accounting
         * rides in the output data — the T008 budget, recorded per run.
         */
        internal fun resultFor(outcome: HealthCheckService.Outcome): Result = when (outcome) {
            is HealthCheckService.Outcome.Checked -> Result.success(
                workDataOf(
                    "probed" to outcome.probed,
                    "dead" to outcome.dead,
                    "not_checked" to outcome.notChecked,
                ),
            )
            is HealthCheckService.Outcome.Skipped -> Result.success(
                workDataOf("skipped" to outcome.reason),
            )
        }
    }
}

/** Hilt entry point for [HealthCheckWorker] (the check service). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface HealthCheckWorkerEntryPoint {
    fun healthCheckService(): HealthCheckService
}

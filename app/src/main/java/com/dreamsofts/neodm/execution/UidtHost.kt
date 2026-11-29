package com.dreamsofts.neodm.execution

import android.os.Build
import com.dreamsofts.neodm.engine.ExecutionHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Phase 2.8 (T072, US-8.1, FR-801/FR-802): rung 1 on API 34+ — one
 * user-initiated job ([JobScheduler], `RUN_USER_INITIATED_JOBS`) for
 * the whole engine, never one job per file (contract §4.2). A second
 * `start()` is a no-op; the engine calls `start()` once per worker
 * start, so the guard is what makes "one job" true.
 *
 * The estimate: the job is first scheduled without one (the probe has
 * not run yet), then re-scheduled with `setEstimatedNetworkBytes`
 * whenever the remaining-bytes figure changes — scheduling the same
 * id replaces the job, which is the platform's update mechanism. The
 * figure comes from [DownloadTotalsSource] (Room rows), because the
 * engine cannot report the probe through [ExecutionHost] — the
 * interface is unchanged by design (plan.md).
 *
 * Stop: cancels the job, finishes the [JobService] through
 * [UidtJobState], cancels the totals collector and the progress
 * notification. It never reads `onStopJob` ([UidtJobCallbacks] is a
 * no-op by design — a user Stop kills the process outright, and the
 * 2.3 durable checkpoints are the protection).
 *
 * `sdkInt` is a constructor parameter (default: the device's) so the
 * API-34 guard is unit-testable on the plain JVM, where
 * `Build.VERSION.SDK_INT` is 0. The host is provided by `AppModule`
 * (not an `@Inject` constructor) because Dagger cannot provide the
 * test seams (`sdkInt`, `scope`).
 */
class UidtHost(
    private val scheduler: UidtScheduler,
    private val totals: DownloadTotalsSource,
    private val jobState: UidtJobState,
    private val notifier: UidtProgressNotifier,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : ExecutionHost {

    /** True between a successful schedule and [stop]. */
    @Volatile
    var isSubmitted: Boolean = false
        private set

    private var lastEstimate: Long? = null
    private var collectorJob: Job? = null

    override fun start() {
        if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        if (isSubmitted) return
        if (!scheduler.schedule(UIDT_JOB_ID, null)) return
        isSubmitted = true
        lastEstimate = null
        notifier.post()
        collectorJob = scope.launch {
            totals.observeRemainingBytes().collect { remaining ->
                if (!isSubmitted || remaining <= 0L || remaining == lastEstimate) return@collect
                lastEstimate = remaining
                scheduler.schedule(UIDT_JOB_ID, remaining)
            }
        }
    }

    override fun stop() {
        if (!isSubmitted) return
        isSubmitted = false
        collectorJob?.cancel()
        collectorJob = null
        scheduler.cancel(UIDT_JOB_ID)
        jobState.finish()
        notifier.cancel()
    }

    companion object {
        /** The one UIDT job id for the whole engine. */
        const val UIDT_JOB_ID = 1
    }
}

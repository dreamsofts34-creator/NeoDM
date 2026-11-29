package com.dreamsofts.neodm.execution

import android.app.job.JobParameters
import android.app.job.JobService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phase 2.8 (T072, US-8.1, FR-801/FR-804): the one UIDT job's
 * [JobService]. The job hosts the whole engine while a user-visible
 * download runs — it is the exemption, not the work: the engine is
 * already running in this process (it submitted the job), so
 * [onStartJob] only registers the finish callback and returns true
 * (work ongoing). [UidtHost.stop] finishes the job through
 * [UidtJobState]; a user Stop in Task Manager kills the process
 * outright and no callback runs at all (contract §4.3).
 */
@AndroidEntryPoint
class DownloadJobService : JobService() {

    @Inject
    lateinit var jobState: UidtJobState

    override fun onStartJob(params: JobParameters): Boolean {
        jobState.register { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean =
        UidtJobCallbacks.onStopJob()

    override fun onDestroy() {
        jobState.clear()
        super.onDestroy()
    }
}

/**
 * In-process holder for the running UIDT job's finish callback. The
 * [JobService] registers it in `onStartJob`; [UidtHost.stop] invokes
 * it. Held as a `@Singleton` because the service and the host are
 * separate components that must agree on the one job.
 */
@Singleton
class UidtJobState @Inject constructor() {

    private var onFinish: (() -> Unit)? = null

    /** True between `onStartJob` and the finish call. */
    @Volatile
    var isRunning: Boolean = false
        private set

    @Synchronized
    fun register(onFinish: () -> Unit) {
        this.onFinish = onFinish
        isRunning = true
    }

    /** Calls the registered finish callback exactly once, then clears it. A no-op when nothing is registered. */
    @Synchronized
    fun finish() {
        val action = onFinish ?: return
        onFinish = null
        isRunning = false
        action()
    }

    /** Drops the callback without invoking it (service destroyed). */
    @Synchronized
    fun clear() {
        onFinish = null
        isRunning = false
    }
}

/**
 * The UIDT `onStopJob` contract (FR-804, contract §4.3): a UIDT Stop
 * from Task Manager kills the process with no `onStopJob` — crash
 * safety (2.3: durable Room checkpoints, at most one checkpoint
 * interval lost), not this callback, is the protection. So the
 * callback is deliberately a no-op returning false (never reschedule):
 * the stop path never reads it, and no checkpoint is attempted here.
 */
object UidtJobCallbacks {
    fun onStopJob(): Boolean = false
}

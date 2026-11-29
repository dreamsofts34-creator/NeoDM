package com.dreamsofts.neodm.execution

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Phase 2.8 (T072, US-8.1, FR-801/FR-802): seam over
 * `android.app.job.JobScheduler` so the one-job rule is unit-testable
 * on the plain JVM (no Robolectric in `:app` tests). The production
 * implementation only ever runs on API 34+, where `UidtHost` is
 * selected ([HostSelector]) — the platform calls below are API 34
 * (`setUserInitiated`, `setEstimatedNetworkBytes`).
 */
interface UidtScheduler {
    /**
     * Schedules (or replaces — same id) the one UIDT job for the whole
     * engine. [estimatedNetworkBytes] null means the probe has not run
     * yet and no estimate is known. Returns false when the system
     * refuses the job.
     */
    fun schedule(jobId: Int, estimatedNetworkBytes: Long?): Boolean

    /** Cancels the UIDT job, if one is scheduled. */
    fun cancel(jobId: Int)
}

/** Production [UidtScheduler] (API 34+ only — see [UidtHost]). */
class RealUidtScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : UidtScheduler {

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun schedule(jobId: Int, estimatedNetworkBytes: Long?): Boolean {
        return try {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
            val service = ComponentName(context, DownloadJobService::class.java)
            val builder = JobInfo.Builder(jobId, service)
                .setUserInitiated(true)
            if (estimatedNetworkBytes != null) {
                // (downloadBytes, uploadBytes): a download manager only
                // downloads — the upload figure is 0. The estimate is
                // the remaining bytes of the queued downloads.
                builder.setEstimatedNetworkBytes(estimatedNetworkBytes, 0L)
            }
            scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS
        } catch (_: Exception) {
            // Missing permission, no JobScheduler, or a rejected job:
            // the engine still runs, it just has no UIDT job behind it.
            false
        }
    }

    override fun cancel(jobId: Int) {
        try {
            context.getSystemService(JobScheduler::class.java)?.cancel(jobId)
        } catch (_: Exception) {
            // Already gone — nothing to do.
        }
    }
}

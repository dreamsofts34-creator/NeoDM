package com.dreamsofts.neodm.execution

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Spec 025 UX-15 (gap audit, 2026-12-03): the inexact fallback
 * driver for the schedule runners.
 *
 * When `SCHEDULE_EXACT_ALARM` is not granted, [ScheduleDriver] cannot
 * arm an exact alarm for the next window start, so this periodic
 * WorkManager tick re-evaluates the schedules instead. 15 minutes is
 * the platform minimum for periodic work, so a window edge can fire
 * up to ~15 min late while the service is dead — stated honestly,
 * never presented as exact. The tick is cancelled again as soon as an
 * exact arm succeeds, so the two drivers never run together.
 *
 * The worker itself is thin glue over [ScheduleDriver.evaluate]
 * (same pattern as [DownloadChunkWorker]): it carries no ids and no
 * records — the driver reads its rows from Room.
 */
class ScheduleTickWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                ScheduleTickWorkerEntryPoint::class.java,
            )
            entryPoint.scheduleDriver().evaluate()
            Result.success()
        } catch (_: Exception) {
            // A failed tick is not retried blindly: the next periodic
            // tick (or the next service start) re-evaluates. Failing
            // here would only spin the backoff against a Room/engine
            // fault the tick cannot fix.
            Result.failure()
        }
    }
}

/** Hilt entry point for [ScheduleTickWorker]. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ScheduleTickWorkerEntryPoint {
    fun scheduleDriver(): ScheduleDriver
}

/** Production [ScheduleFallbackWork] over WorkManager periodic work. */
class RealScheduleFallbackWork @Inject constructor(
    @ApplicationContext private val context: Context,
) : ScheduleFallbackWork {

    override fun ensurePeriodicTick() {
        val request = PeriodicWorkRequestBuilder<ScheduleTickWorker>(
            PERIODIC_INTERVAL_MINUTES,
            TimeUnit.MINUTES,
        ).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            SCHEDULE_TICK_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    override fun cancelPeriodicTick() {
        // WorkManager has one cancel call for unique work, one-time or
        // periodic: cancelUniqueWork covers the periodic tick enqueued
        // by ensurePeriodicTick (there is no cancelUniquePeriodicWork).
        WorkManager.getInstance(context).cancelUniqueWork(SCHEDULE_TICK_WORK_NAME)
    }

    companion object {
        /** Unique name for the periodic schedule tick. */
        const val SCHEDULE_TICK_WORK_NAME = "neodm-schedule-tick"

        /** WorkManager's platform minimum for periodic work. */
        const val PERIODIC_INTERVAL_MINUTES: Long = 15L
    }
}

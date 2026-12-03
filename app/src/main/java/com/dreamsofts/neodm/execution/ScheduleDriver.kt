package com.dreamsofts.neodm.execution

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.dreamsofts.neodm.data.QueueEntity
import com.dreamsofts.neodm.downloads.SchedulerEngine
import com.dreamsofts.neodm.runtime.HealLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Spec 025 UX-15 (gap audit, 2026-12-03): the production driver for
 * BOTH schedule runners — [DownloadScheduleRunner] (per-download
 * schedules) and [SchedulerRunner] (queue schedules).
 *
 * Root cause it fixes: both runners existed with complete evaluation
 * logic and no production caller — no Hilt provider, no service, no
 * tick, no network callback, no alarm ever drove `evaluate()`, so a
 * persisted schedule never fired. This class is the single caller:
 * [DownloadService] drives it on service start, on a periodic tick,
 * and on network change, and [BootHandler] re-arms it at boot.
 *
 * One evaluation runs both runners, then re-arms the next window
 * start. The re-arm is the out-of-process driver: the exact alarm
 * ([ExactAlarmHost.scheduleExact]) wakes the service at the next
 * window start when the `SCHEDULE_EXACT_ALARM` grant exists, and the
 * armed fire action is the FGS start — the alarm firing restarts the
 * service, which evaluates. The runners' own [AlarmSource.setExact]
 * calls (inside their `openWindow`) arm the same `PendingIntent`
 * (request code 3001) but never arm the fire holder, so on their own
 * the alarm would fire and do nothing; this driver's re-arm — which
 * always runs after the runners inside one evaluation — is the
 * authoritative arm (last writer wins on the shared `PendingIntent`),
 * and it also covers windows that have not opened yet, which the
 * runners never arm for.
 *
 * No grant, no pretence: when the grant is missing, `scheduleExact`
 * returns false and the driver falls back to the inexact
 * [ScheduleFallbackWork] periodic tick (WorkManager, 15 min minimum
 * interval — the platform floor, so a window can start up to ~15 min
 * late and a Wi-Fi-only schedule can close up to ~15 min late while
 * the service is dead; the in-service tick + network callback still
 * react within a minute while the service runs). The fallback is
 * cancelled again as soon as an exact arm succeeds, so the two
 * drivers never run together.
 *
 * Serialized: the runners hold in-memory transition state
 * (`openDownloads` / `openQueues`), so overlapping triggers (tick +
 * network change + service start) must not interleave — one [Mutex]
 * guards the whole evaluate + re-arm. A runner failure never blocks
 * the other runner or the re-arm: each step is best-effort and logged.
 */
class ScheduleDriver(
    private val perDownloadRunner: DownloadScheduleRunner,
    private val queueRunner: SchedulerRunner,
    private val alarmHost: ExactAlarmHost,
    /** Earliest next window start across both schedule sets, or null when no future window exists. */
    private val nextWindowStart: suspend (nowMs: Long) -> Long?,
    private val fallbackWork: ScheduleFallbackWork,
    private val healLog: HealLog? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    /** Service started (or re-started by an intent / alarm fire): evaluate now, then re-arm. */
    suspend fun onServiceStart() = evaluate()

    /** The in-service periodic tick: evaluate now, then re-arm. */
    suspend fun onTick() = evaluate()

    /** Network changed (Wi-Fi on/off, capabilities changed): evaluate now, then re-arm. */
    suspend fun onNetworkChanged() = evaluate()

    /** Runs both runners, then re-arms the next window start. */
    suspend fun evaluate() {
        mutex.withLock {
            try {
                perDownloadRunner.evaluate()
            } catch (_: Exception) {
                healLog?.log("app", "SCHEDULE_EVALUATE", "PER_DOWNLOAD_FAILED", "APP_ALIVE")
            }
            try {
                queueRunner.evaluate()
            } catch (_: Exception) {
                healLog?.log("app", "SCHEDULE_EVALUATE", "QUEUE_FAILED", "APP_ALIVE")
            }
            rearmLocked()
        }
    }

    /**
     * Boot-safe re-arm: arms the exact alarm (or the fallback work)
     * for the next window start WITHOUT evaluating — boot re-schedules,
     * it never starts a download, so no runner runs here.
     */
    suspend fun rearmAlarms() {
        mutex.withLock { rearmLocked() }
    }

    private suspend fun rearmLocked() {
        val next = runCatching { nextWindowStart(nowMs()) }.getOrNull()
        if (next == null) {
            // No future window: nothing to wake for — drop the
            // fallback tick too, so no periodic work runs with no
            // schedules to drive.
            runCatching { fallbackWork.cancelPeriodicTick() }
            return
        }
        val exact = alarmHost.scheduleExact(next) {
            // No exact-alarm grant: the inexact WorkManager tick is
            // the driver until the grant exists.
            runCatching { fallbackWork.ensurePeriodicTick() }
        }
        if (exact) {
            runCatching { fallbackWork.cancelPeriodicTick() }
            healLog?.log("app", "SCHEDULE_REARM", "EXACT_ALARM", "APP_ALIVE")
        } else {
            healLog?.log("app", "SCHEDULE_REARM", "WORK_FALLBACK", "APP_ALIVE")
        }
    }

    companion object {
        /**
         * In-service tick interval. Windows are minute-granular, so
         * 60 s bounds the lateness of a window edge while the service
         * runs to about a minute; the exact alarm (when granted) gives
         * the precise edge, and the network callback covers Wi-Fi
         * transitions immediately.
         */
        const val TICK_INTERVAL_MS: Long = 60_000L
    }
}

/**
 * The inexact fallback driver ([ScheduleDriver]): a periodic
 * WorkManager tick that re-evaluates the schedules when the exact
 * alarm cannot be armed. Separated so the driver is unit-testable on
 * the plain JVM without WorkManager.
 */
interface ScheduleFallbackWork {
    /** Ensures the periodic schedule tick exists (KEEP — a no-op when already enqueued). */
    fun ensurePeriodicTick()

    /** Cancels the periodic schedule tick, if one exists. */
    fun cancelPeriodicTick()
}

/** The per-download runner's Wi-Fi check over [ConnectivityManager] (no radio toggling — read-only). */
internal fun isWifiNow(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return manager.getNetworkCapabilities(manager.activeNetwork)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
}

/** [QueueEntity] → [SchedulerEngine.QueueSchedule], mirroring the queue row (cap accounting is not kept per queue). */
internal fun QueueEntity.toQueueSchedule(): SchedulerEngine.QueueSchedule =
    SchedulerEngine.QueueSchedule(
        queueId = id,
        queueName = name,
        scheduleEnabled = scheduleEnabled,
        scheduleStartMinutes = scheduleStartMinutes,
        scheduleStopMinutes = scheduleStopMinutes,
        scheduleDays = scheduleDays,
        scheduleOnceDate = scheduleOnceDate,
        capEnabled = capEnabled,
        capBytes = capBytes,
        capHours = capHours,
        // No period accounting is kept per queue — null means the
        // period has not started.
        capPeriodStartMs = capPeriodStartMs,
        capBytesUsed = capBytesUsed,
    )

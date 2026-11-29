package com.dreamsofts.neodm.execution

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.dreamsofts.neodm.engine.ExecutionHost
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phase 2.8 (T077, US-8.3, FR-807/FR-808): seam over `AlarmManager`
 * so the grant logic is unit-testable on the plain JVM. The production
 * implementation only ever sets an exact alarm when the user granted
 * it; below API 31 there is no grant to check (exact alarms were
 * freely schedulable), so the grant reads as true there.
 */
interface AlarmSource {
    /** True when the user granted exact-alarm access (or no grant exists on this API level). */
    fun canScheduleExactAlarms(): Boolean

    /** Sets a one-shot exact alarm (wakes the device) for [triggerAtMs]. */
    fun setExact(triggerAtMs: Long)

    /** Cancels the pending exact alarm, if one is set. */
    fun cancel()
}

/** Production [AlarmSource] over `AlarmManager`. */
class RealAlarmSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : AlarmSource {

    private val alarmManager: AlarmManager?
        get() = context.getSystemService(AlarmManager::class.java)

    override fun canScheduleExactAlarms(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return alarmManager?.canScheduleExactAlarms() ?: false
    }

    override fun setExact(triggerAtMs: Long) {
        alarmManager?.setExactAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerAtMs,
            pendingIntent(),
        )
    }

    override fun cancel() {
        alarmManager?.cancel(pendingIntent())
    }

    private fun pendingIntent(): PendingIntent {
        val intent = Intent(context, ExactAlarmReceiver::class.java)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val REQUEST_CODE = 3001
    }
}

/**
 * In-process holder for the alarm's fire action. [ExactAlarmHost]
 * arms it when the alarm is scheduled; [ExactAlarmReceiver] fires it
 * when the alarm goes off. The action fires at most once — a second
 * fire is a no-op — so a duplicated alarm delivery can never start
 * the foreground service twice.
 */
@Singleton
class ExactAlarmFireHolder @Inject constructor() {

    private var onFire: (() -> Unit)? = null

    @Synchronized
    fun arm(action: () -> Unit) {
        onFire = action
    }

    /** Runs the armed action once and disarms. Returns false when nothing was armed. */
    @Synchronized
    fun fire(): Boolean {
        val action = onFire ?: return false
        onFire = null
        action()
        return true
    }

    @Synchronized
    fun disarm() {
        onFire = null
    }

    @Synchronized
    fun isArmed(): Boolean = onFire != null
}

/**
 * Phase 2.8 (T077, US-8.3, FR-807/FR-808): rung 3 — optional
 * precision. An exact alarm fires and the engine may start its
 * foreground service from the exemption. Also an [ExecutionHost]:
 * `start()` is the fire path (called by [ExactAlarmReceiver] when the
 * alarm goes off — the FGS starts through [FgsHost]), `stop()`
 * cancels the pending alarm.
 *
 * - `SCHEDULE_EXACT_ALARM` only: the alarm/clock-apps permission is
 *   never requested (contract §4.5, asserted by
 *   [ForbiddenPermissionsTest]), and the battery-optimization
 *   exemption is never requested directly — the user is guided to the
 *   system settings screen ([ExactAlarmGuide]).
 * - Without the grant, no exact start is attempted: [scheduleExact]
 *   returns false and runs the caller's fallback (WorkManager chunks
 *   or tap-to-resume) instead.
 * - The exact-alarm grace (spec §2.8): an alarm fires a one-shot
 *   window; the window's work runs under the FGS rung, and the engine
 *   checkpoints and stops rather than holding the service open when
 *   the window ends — the [FgsHost]/[DownloadService] timeout path
 *   owns that end.
 */
@Singleton
class ExactAlarmHost @Inject constructor(
    private val alarms: AlarmSource,
    private val fgsHost: ExecutionHost,
    private val fireHolder: ExactAlarmFireHolder,
) : ExecutionHost {

    /**
     * Arms an exact alarm for [triggerAtMs]. Returns true when the
     * alarm was set. Returns false — and runs [onFallback] — when the
     * grant is missing; no exact start is attempted then.
     */
    fun scheduleExact(triggerAtMs: Long, onFallback: () -> Unit): Boolean {
        if (!alarms.canScheduleExactAlarms()) {
            onFallback()
            return false
        }
        fireHolder.arm { fgsHost.start() }
        alarms.setExact(triggerAtMs)
        return true
    }

    /** Alarm fired: starts the foreground service from the exemption. A no-op when nothing is armed. */
    override fun start() {
        fireHolder.fire()
    }

    /** Cancels the pending alarm and disarms the fire action. */
    override fun stop() {
        alarms.cancel()
        fireHolder.disarm()
    }
}

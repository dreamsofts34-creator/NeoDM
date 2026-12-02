package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * One download's scheduler (spec 025 G2, §11 — 1DM's
 * `com.aspsine.multithreaddownload.util.Scheduler`).
 *
 * One row per download; `downloadId = 0` is the GLOBAL default
 * schedule (Settings → Scheduler) — a per-download row wins over it,
 * and a download without its own row falls back to the global row.
 *
 * Field meanings (1DM's exact field set):
 * - [enabled]: the schedule is active at all.
 * - [startMinutes] / [stopMinutes]: the window, minutes after
 *   midnight. A stop at or before the start wraps past midnight
 *   (overnight window) — the same rule as the queue scheduler
 *   (`SchedulerEngine.inWindow`).
 * - [wifi]: run only on Wi-Fi. [wifiOn]: start when Wi-Fi connects
 *   (inside the window); [wifiOff]: pause when Wi-Fi disconnects.
 *   (1DM's flags are Wi-Fi actions; on Android 10+ an app cannot
 *   toggle Wi-Fi, so the NeoDM reading is "react to Wi-Fi state",
 *   never "toggle the radio".)
 * - [speedLimitEnabled] / [downLimit]: the schedule's own speed
 *   limit (bytes/sec) while the window is open.
 * - [retryCount]: retries for a download started by this schedule.
 * - [alarmClock]: arm an exact alarm for the next window start
 *   (needs the `SCHEDULE_EXACT_ALARM` grant — without it the window
 *   runs via the chunk ladder and the UI states the precision).
 * - [sound] / [ringtone] / [vibration] / [notificationDisabled]:
 *   the completion actions — play a sound (with [ringtone] URI when
 *   set), vibrate, and whether the completion notification is
 *   suppressed.
 */
@Entity(tableName = "download_schedules")
data class DownloadScheduleEntity(
    /** The download this schedule belongs to; 0 = the global default. */
    @PrimaryKey
    val downloadId: Long,
    val enabled: Boolean = false,
    /** Window start, minutes after midnight; null = no window. */
    val startMinutes: Int? = null,
    /** Window stop, minutes after midnight; null = no window. */
    val stopMinutes: Int? = null,
    val wifi: Boolean = false,
    val wifiOn: Boolean = false,
    val wifiOff: Boolean = false,
    val speedLimitEnabled: Boolean = false,
    /** The schedule's speed limit, bytes/sec; null = no limit. */
    val downLimit: Long? = null,
    /** Retries for a download started by this schedule. */
    val retryCount: Int = 0,
    val alarmClock: Boolean = false,
    val sound: Boolean = false,
    /** Ringtone URI for the completion sound; null = the default. */
    val ringtone: String? = null,
    val vibration: Boolean = false,
    val notificationDisabled: Boolean = false,
    /** Epoch ms of the last write. */
    val updatedAt: Long = 0,
) {
    companion object {
        /** The global default schedule's id (Settings → Scheduler). */
        const val GLOBAL_SCHEDULE_ID: Long = 0
    }
}

/** `download_schedules` access (spec 025 G2). */
@Dao
interface DownloadScheduleDao {

    @Query("SELECT * FROM download_schedules WHERE downloadId = :downloadId")
    suspend fun get(downloadId: Long): DownloadScheduleEntity?

    @Query("SELECT * FROM download_schedules")
    suspend fun getAll(): List<DownloadScheduleEntity>

    /** Spec 025 UX-15: the row menu's "Scheduled" indicator observes all rows. */
    @Query("SELECT * FROM download_schedules")
    fun observeAll(): Flow<List<DownloadScheduleEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadScheduleEntity)

    @Query("DELETE FROM download_schedules WHERE downloadId = :downloadId")
    suspend fun delete(downloadId: Long)
}

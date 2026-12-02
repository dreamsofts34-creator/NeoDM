package com.dreamsofts.neodm.notifications

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.RingtoneManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.dreamsofts.neodm.MainActivity
import com.dreamsofts.neodm.R
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.privacy.NotificationTitles
import com.dreamsofts.neodm.service.DownloadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/**
 * Phase 3.3.2 download notifications (T029, FR-3.3-04/05/06, contracts §3).
 *
 * One combined progress notification plus one per-download notification, on
 * the existing `neodm_downloads` channel (LOW, created by
 * [DownloadService]) — no new channel is created, and the ids never collide
 * with the foreground service (id 1) or the UIDT notifier (id 2).
 *
 * Actions are callbacks, wired by the caller through `DownloadCommands`
 * (contracts §3.3/§8.2) — the notifier never imports the command layer, so
 * it compiles before lane A T006 lands and the test needs no command fake.
 * The Pause/Cancel receiver is registered dynamically by this class (never
 * a manifest entry): it lives exactly as long as the notifier, and its
 * actions dispatch the callback at once — the row state follows through the
 * command, and the next `updateActive` rebuilds the shade from it.
 *
 * Notification ids (fixed, never 1 or 2): combined = [COMBINED_ID];
 * per-download = [FIRST_PER_DOWNLOAD_ID] + a stable per-download slot from
 * an in-memory map. Ids are process state, never persisted — a restart
 * re-allocates them, and the shade is rebuilt from `observeAll()` anyway.
 *
 * Only transferring downloads (RUNNING / PROBING) get a notification. A
 * PAUSED or QUEUED row lives in the list, not in the shade.
 *
 * The class is `open` with an `open` [updateActive] so the test can count
 * shade rebuilds (the T031 tick leg) without a production hook.
 */
open class DownloadNotifications(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPause: (Long) -> Unit,
    private val onCancel: (Long) -> Unit,
    private val notificationManager: NotificationManager =
        context.getSystemService(NotificationManager::class.java)!!,
    /**
     * Phase 3.3.3 (T031): whether notifications may be posted. Defaults to
     * the real permission state (`NotificationManagerCompat` — the
     * POST_NOTIFICATIONS grant on API 33+, the app-level switch below it).
     * A denied permission posts nothing; the shade is cleared and the
     * download still completes (FR-3.3-07/08) — the banner (T030) is what
     * tells the user. Injectable so the test can fake the denied state.
     */
    private val isEnabled: () -> Boolean =
        { NotificationManagerCompat.from(context).areNotificationsEnabled() },
    /**
     * Phase 3.13 (T092, FR-3.13-08): the lock-screen privacy toggle.
     * When set, the cached flag hides every filename from the shade
     * (generic title instead). The setting is observed live in
     * [scope]; null keeps the old behaviour (filenames shown).
     */
    private val settings: EngineSettings? = null,
) {
    @Volatile
    private var hideFilenamesCached: Boolean = false

    init {
        settings?.let { s ->
            scope.launch {
                s.hideFilenamesOnLockscreen.collect { hideFilenamesCached = it }
            }
        }
    }
    private val slots = mutableMapOf<Long, Int>()
    private var nextSlot = 0

    /** Completed-notification slots (FR-3.8-05), separate id range. */
    private val completedSlots = mutableMapOf<Long, Int>()
    private var nextCompletedSlot = 0

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getLongExtra(EXTRA_DOWNLOAD_ID, -1L)
            if (id < 0L) return
            // goAsync: the callback may suspend (the command joins the
            // worker's checkpoint); the dispatch itself must be at once.
            val pending = goAsync()
            scope.launch {
                try {
                    when (intent.action) {
                        ACTION_PAUSE -> onPause(id)
                        ACTION_CANCEL -> onCancel(id)
                    }
                } finally {
                    pending.finish()
                }
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            context,
            actionReceiver,
            IntentFilter().apply {
                addAction(ACTION_PAUSE)
                addAction(ACTION_CANCEL)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** Stops the receiver and clears every notification this class posted. */
    fun close() {
        runCatching { context.unregisterReceiver(actionReceiver) }
        cancelAll()
    }

    /**
     * Rebuilds the shade from the current active set. Called by the owner
     * (the foreground service collects `engine.observeAll()` and passes it
     * here) on every emission; the notifier itself owns no collector.
     */
    open fun updateActive(summaries: List<DownloadSummary>) {
        // T031: a denied permission posts nothing and clears the shade.
        // The download itself is untouched — it still completes.
        if (!isEnabled()) {
            cancelAll()
            return
        }
        val active = summaries.filter {
            it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.PROBING
        }
        val activeIds = active.map { it.id }.toSet()
        // Downloads that are no longer active lose their notification.
        val stale = slots.keys - activeIds
        for (id in stale) {
            notificationManager.cancel(slots.getValue(id))
            slots.remove(id)
        }
        if (active.isEmpty()) {
            notificationManager.cancel(COMBINED_ID)
            return
        }
        notificationManager.notify(COMBINED_ID, buildCombined(active))
        for (summary in active) {
            val notificationId = slots.getOrPut(summary.id) { FIRST_PER_DOWNLOAD_ID + nextSlot++ }
            notificationManager.notify(notificationId, buildPerDownload(summary))
        }
    }

    /** Cancels every notification this class posted (never ids 1 or 2). */
    fun cancelAll() {
        notificationManager.cancel(COMBINED_ID)
        for (notificationId in slots.values) notificationManager.cancel(notificationId)
        slots.clear()
        for (notificationId in completedSlots.values) notificationManager.cancel(notificationId)
        completedSlots.clear()
    }

    /** Cancels one download's notification (never ids 1 or 2). */
    fun cancel(id: Long) {
        slots.remove(id)?.let { notificationManager.cancel(it) }
    }

    /**
     * On-complete notification (Phase 3.8, FR-3.8-05): "Download
     * complete" with an Open action. The Open action views the
     * published MediaStore URI (`publishedUri`) when present — the
     * finished file lives there — and falls back to the detail screen
     * when the row was never published. Ids live in the completed
     * range (never 1, 2, or the active ranges).
     *
     * Spec 025 G2 (§11): the schedule's completion actions ride on
     * [schedule] — the effective schedule for this download (its own
     * row, else the global default). `notificationDisabled` suppresses
     * the notification entirely; `sound` plays the schedule's
     * ringtone (the default notification sound when none is set);
     * `vibration` vibrates. Null (no schedule) keeps the old
     * behaviour: the notification posts with the channel defaults.
     */
    fun notifyCompleted(
        downloadId: Long,
        fileName: String,
        publishedUri: String?,
        schedule: DownloadScheduleEntity? = null,
    ) {
        if (schedule?.notificationDisabled == true) return
        val notificationId = completedSlots.getOrPut(downloadId) {
            FIRST_COMPLETED_ID + nextCompletedSlot++
        }
        val builder = NotificationCompat.Builder(context, DownloadService.CHANNEL_ID)
            .setContentTitle(NotificationTitles.completedTitle(fileName, hideFilenamesCached))
            .setContentText(context.getString(R.string.notifications_completed_text))
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setGroup(GROUP_KEY)
            .setContentIntent(detailPendingIntent(downloadId))
        if (schedule?.sound == true) {
            builder.setSound(scheduleRingtoneUri(schedule.ringtone))
        }
        if (schedule?.vibration == true) {
            builder.setVibrate(longArrayOf(0, 250, 250, 250))
        }
        if (publishedUri != null) {
            builder.addAction(
                android.R.drawable.ic_menu_view,
                context.getString(R.string.notifications_action_open),
                openFilePendingIntent(downloadId, publishedUri),
            )
        }
        notificationManager.notify(notificationId, builder.build())
    }

    /**
     * Spec 025 G2 (§11): the completion sound — the schedule's
     * ringtone URI when it parses, the default notification sound
     * otherwise (no ringtone set, or a stale URI the system cannot
     * resolve — never a crash, never silence by accident).
     */
    private fun scheduleRingtoneUri(ringtone: String?): Uri =
        runCatching { ringtone?.let { Uri.parse(it) } }
            .getOrNull()?.takeIf { it != Uri.EMPTY }
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    /** Cancels one download's completed notification. */
    fun cancelCompleted(downloadId: Long) {
        completedSlots.remove(downloadId)?.let { notificationManager.cancel(it) }
    }

    private fun openFilePendingIntent(downloadId: Long, publishedUri: String): PendingIntent {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            data = android.net.Uri.parse(publishedUri)
            type = mimeTypeOf(publishedUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return PendingIntent.getActivity(
            context,
            downloadId.toInt() + FIRST_COMPLETED_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Collects [summaries] and rebuilds the shade on every emission.
     *
     * T031: when [tickIntervalMs] is > 0 the flow is sampled at that
     * interval first (the tier tick from `DeviceProfile` — LOW 1000 / MID
     * 500 / HIGH 250 ms) so a chatty producer cannot make the shade post
     * faster than the tier allows. `observeAll()` is a Room Flow (emits on
     * row changes, not per progress tick), so the sample is a guard, not
     * the primary throttle — the list ViewModel (T032) samples the same
     * way for its per-frame rendering.
     */
    fun bind(summaries: Flow<List<DownloadSummary>>, tickIntervalMs: Long = 0L): Job =
        scope.launch {
            val sampled = if (tickIntervalMs > 0) {
                summaries.sample(tickIntervalMs.milliseconds)
            } else {
                summaries
            }
            sampled.collect { updateActive(it) }
        }

    private fun buildCombined(active: List<DownloadSummary>): Notification {
        val downloaded = active.sumOf { it.downloadedBytes }
        val total = active.mapNotNull { it.totalBytes }.sum()
        val allKnown = active.all { it.totalBytes != null }
        // Phase 3.2 (FR-3.2-03): the summaries carry the live rate, so the
        // combined notification shows the aggregate speed.
        val aggregateSpeed = active.sumOf { it.bytesPerSecond }
        val speedText = if (aggregateSpeed > 0) {
            " · ${formatSpeed(aggregateSpeed)}"
        } else {
            ""
        }
        val text = if (allKnown && total > 0) {
            val percent = (downloaded * 100 / total).coerceIn(0, 100)
            context.getString(R.string.notifications_combined_progress, active.size, percent) + speedText
        } else {
            context.getString(R.string.notifications_combined_running, active.size) + speedText
        }
        return NotificationCompat.Builder(context, DownloadService.CHANNEL_ID)
            .setContentTitle(context.getString(R.string.notifications_combined_title))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setGroup(GROUP_KEY)
            .setGroupSummary(true)
            .build()
    }

    private fun buildPerDownload(summary: DownloadSummary): Notification {
        val total = summary.totalBytes
        val text = if (total == null) {
            context.getString(
                R.string.notifications_per_download_bytes,
                formatBytes(summary.downloadedBytes),
            )
        } else {
            val percent = (summary.downloadedBytes * 100 / total.coerceAtLeast(1)).coerceIn(0, 100)
            context.getString(
                R.string.notifications_per_download_progress,
                formatBytes(summary.downloadedBytes),
                formatBytes(total),
                percent,
            )
        }
        val builder = NotificationCompat.Builder(context, DownloadService.CHANNEL_ID)
            .setContentTitle(NotificationTitles.progressTitle(summary.fileName, hideFilenamesCached))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setGroup(GROUP_KEY)
            .setContentIntent(detailPendingIntent(summary.id))
            .addAction(
                android.R.drawable.ic_media_pause,
                context.getString(R.string.notifications_action_pause),
                actionPendingIntent(ACTION_PAUSE, summary.id),
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.notifications_action_cancel),
                actionPendingIntent(ACTION_CANCEL, summary.id),
            )
        if (total != null && total > 0) {
            // Per-mille progress: the bar takes Ints, and a multi-GiB
            // total overflows an Int outright.
            val progress = ((summary.downloadedBytes * 1_000L) / total).toInt().coerceIn(0, 1_000)
            builder.setProgress(1_000, progress, false)
        }
        return builder.build()
    }

    private fun actionPendingIntent(action: String, downloadId: Long): PendingIntent {
        val intent = Intent(action).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_DOWNLOAD_ID, downloadId)
        }
        return PendingIntent.getBroadcast(
            context,
            downloadId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun detailPendingIntent(downloadId: Long): PendingIntent =
        PendingIntent.getActivity(
            context,
            downloadId.toInt(),
            detailIntent(context, downloadId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        /** Combined notification id — never 1 (FGS) or 2 (UIDT). */
        const val COMBINED_ID = 100

        /** First per-download id; slots count up from here. */
        const val FIRST_PER_DOWNLOAD_ID = 10_000

        /** First completed-notification id; slots count up from here. */
        const val FIRST_COMPLETED_ID = 20_000

        const val GROUP_KEY = "neodm_downloads_group"

        /** Broadcast actions for the Pause / Cancel notification actions. */
        const val ACTION_PAUSE = "com.dreamsofts.neodm.notifications.ACTION_PAUSE"
        const val ACTION_CANCEL = "com.dreamsofts.neodm.notifications.ACTION_CANCEL"

        /** Extra: the download id an action / deep link targets. */
        const val EXTRA_DOWNLOAD_ID = "download_id"

        /** Intent action the launcher activity handles as "open the detail screen". */
        const val ACTION_VIEW_DETAIL = "com.dreamsofts.neodm.notifications.ACTION_VIEW_DETAIL"

        /**
         * The tap deep link for a download (FR-3.3-06): an explicit intent
         * to the launcher activity carrying the download id. MainActivity's
         * NavHost (lane A T004/T005) routes it to `detail(id)`; this
         * function is pure so the test can assert the link without a
         * PendingIntent shadow.
         */
        fun detailIntent(context: Context, downloadId: Long): Intent =
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_VIEW_DETAIL
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            }

        /** Bytes-only when the total is unknown; never a fabricated percentage. */
        internal fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
            var value = bytes.toDouble()
            var unit = 0
            while (value >= 1024 && unit < units.size - 1) {
                value /= 1024
                unit++
            }
            return "%.1f %s".format(value, units[unit])
        }

        /** Bytes per second, same units as [formatBytes]. */
        internal fun formatSpeed(bytesPerSecond: Long): String =
            "${formatBytes(bytesPerSecond)}/s"

        /** MIME type for the Open action, from the URI's extension; falls back to the wildcard type. */
        internal fun mimeTypeOf(uri: String): String {
            val extension = android.webkit.MimeTypeMap.getFileExtensionFromUrl(uri)
            return android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(extension) ?: "*/*"
        }
    }
}

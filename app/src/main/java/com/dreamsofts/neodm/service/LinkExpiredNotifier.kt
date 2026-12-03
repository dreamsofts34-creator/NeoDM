package com.dreamsofts.neodm.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dreamsofts.neodm.MainActivity
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import com.dreamsofts.neodm.R

/**
 * Phase 2.4 (T034, FR-012): posts a notification when a download's link
 * expires. Observes the engine: a download whose row is (or becomes)
 * `REFRESHING_LINK` gets a notification. Expiries that arrive in one
 * engine emission post as ONE batch notification (spec 025 §4/§9, gap
 * fix 2026-12-03, Gap 15 — the batch launch intent): one tap opens a
 * referer tab per expired download, instead of one notification per
 * expiry. A lone expiry posts the same single notification as before
 * (same title, same tap extras + the ids array). `POST_NOTIFICATIONS`
 * denied is a silent no-op, never a crash.
 *
 * Deduplication is by `(downloadId, updatedAt)`: the row's `updatedAt`
 * bumps on every fresh entry into `REFRESHING_LINK`, so a second expiry
 * of the same download posts again, while a single expiry posts only
 * once. The set is in-memory per notifier instance, so a fresh app
 * start re-posts once per parked download — matching the engine
 * re-emitting `LinkExpired` once per start (T033).
 */
@Singleton
class LinkExpiredNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: DownloadEngine,
    private val repository: DownloadRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val notifiedFor = Collections.synchronizedSet(mutableSetOf<Pair<Long, Long>>())
    private val observedIds = mutableSetOf<Long>()
    private var started = false

    fun start() {
        if (started) return
        started = true
        createChannel()
        scope.launch {
            engine.observeAll().collect { summaries ->
                // Gap 15 (2026-12-03): the batch launch intent —
                // expiries that arrive in one emission post as ONE
                // notification (one tap opens a referer tab per
                // expired download), instead of one notification per
                // expiry. A lone expiry posts the same single
                // notification as before.
                val freshIds = ArrayList<Long>()
                for (summary in summaries) {
                    if (summary.status != DownloadStatus.REFRESHING_LINK) continue
                    if (observedIds.add(summary.id)) freshIds += summary.id
                }
                if (freshIds.isNotEmpty()) notifyBatch(freshIds)
            }
        }
    }

    /**
     * Posts ONE notification for a batch of expired links (spec 025
     * §4/§9, gap fix 2026-12-03, Gap 15). The tap intent carries
     * every download id ([EXTRA_DOWNLOAD_IDS]) plus the first item's
     * referrer/id as the legacy single extras, so the single reader
     * still works. A one-item batch posts the same single
     * notification as the old per-expiry post (same title, same
     * tap). Items already notified (the dedup key) are skipped; an
     * empty batch posts nothing. The notification id is the first
     * item's download id, so a batch and its single replace each
     * other rather than stacking.
     */
    suspend fun notifyBatch(downloadIds: List<Long>) {
        val rows = downloadIds.mapNotNull { repository.get(it) }
            .filter { it.status == DownloadStatus.REFRESHING_LINK }
            .filter { notifiedFor.add(it.id to it.updatedAt) }
        if (rows.isEmpty()) return
        if (!canPostNotifications()) return
        val intent = batchIntent(context, rows)
        val pending = PendingIntent.getActivity(
            context,
            rows.first().id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(pending)
            .setAutoCancel(true)
        if (rows.size == 1) {
            builder.setContentTitle(rows.first().fileName)
                .setContentText("Link expired — tap to refresh")
        } else {
            builder.setContentTitle("${rows.size} links expired")
                .setContentText("Tap to refresh")
        }
        context.getSystemService(NotificationManager::class.java)
            ?.notify(rows.first().id.toInt(), builder.build())
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Link expired",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply { description = "Link expired — tap to refresh" }
        context.getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "neodm_link_expired"
        const val ACTION_LINK_EXPIRED = "com.dreamsofts.neodm.action.LINK_EXPIRED"
        const val EXTRA_REFERRER_URL = "neodm_referrer_url"
        const val EXTRA_DOWNLOAD_ID = "neodm_download_id"
        /**
         * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 15): the batch
         * launch intent's ids — a `LongArray` of every expired
         * download the tap refreshes. The single extras above stay
         * as the first item's (the single reader still works).
         */
        const val EXTRA_DOWNLOAD_IDS = "neodm_download_ids"

        /**
         * Builds the batch launch intent for [downloads] (Gap 15):
         * one tap opens a referer tab per expired download. The ids
         * array is the batch; the first item's referrer/id ride as
         * the legacy single extras, so the single reader still works
         * on a batch intent.
         */
        fun batchIntent(context: Context, downloads: List<DownloadEntity>): Intent =
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_LINK_EXPIRED
                putExtra(EXTRA_DOWNLOAD_IDS, downloads.map { it.id }.toLongArray())
                downloads.firstOrNull()?.let { first ->
                    putExtra(EXTRA_REFERRER_URL, first.referrer)
                    putExtra(EXTRA_DOWNLOAD_ID, first.id)
                }
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

        /**
         * Reads the batch from a launch intent (Gap 15): the ids
         * array when present, else the legacy single id (a
         * single-expiry notification, or an old intent). Empty when
         * neither is set.
         */
        fun parseBatch(intent: Intent): List<Long> {
            val ids = intent.getLongArrayExtra(EXTRA_DOWNLOAD_IDS)
            // F-TABS-CRASH cross-lane unblock (2026-12-03): the
            // stdlib has no `isNullOrEmpty()` for primitive
            // `LongArray?` (only for Array<T>? / CharSequence? /
            // Collection?) — the explicit null + empty check is
            // the same condition. Behaviour-neutral.
            if (ids != null && ids.isNotEmpty()) return ids.toList()
            val single = intent.getLongExtra(EXTRA_DOWNLOAD_ID, -1L)
            return if (single >= 0) listOf(single) else emptyList()
        }
    }
}

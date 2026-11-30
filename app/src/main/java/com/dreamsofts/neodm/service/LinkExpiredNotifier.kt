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
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadEvent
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
 * `REFRESHING_LINK` — the `LinkExpired` event, or the row's own
 * `StateChanged(REFRESHING_LINK)` first emission, which is what a
 * subscriber that starts after the event still sees — gets one
 * notification per expiry. The tap `PendingIntent` carries the stored
 * referrer URL for the Phase 4.4 handler (which will open the referrer
 * page in the in-app browser); this phase only carries it, never acts
 * on it. `POST_NOTIFICATIONS` denied is a silent no-op, never a crash.
 *
 * Deduplication is by `(downloadId, updatedAt)`: the row's `updatedAt`
 * bumps on every fresh entry into `REFRESHING_LINK`, so a second expiry
 * of the same download posts again, while the event and the state
 * emission of a single expiry post only once. The set is in-memory per
 * notifier instance, so a fresh app start re-posts once per parked
 * download — matching the engine re-emitting `LinkExpired` once per
 * start (T033).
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
                for (summary in summaries) {
                    if (summary.status != DownloadStatus.REFRESHING_LINK) continue
                    if (!observedIds.add(summary.id)) continue
                    scope.launch {
                        engine.observe(summary.id).collect { event ->
                            when (event) {
                                is DownloadEvent.LinkExpired -> notify(summary.id)
                                is DownloadEvent.StateChanged ->
                                    if (event.status == DownloadStatus.REFRESHING_LINK) {
                                        notify(summary.id)
                                    }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun notify(downloadId: Long) {
        val row = repository.get(downloadId) ?: return
        if (row.status != DownloadStatus.REFRESHING_LINK) return
        val key = downloadId to row.updatedAt
        if (!notifiedFor.add(key)) return
        if (!canPostNotifications()) return
        val intent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_LINK_EXPIRED
            putExtra(EXTRA_REFERRER_URL, row.referrer)
            putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            downloadId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(row.fileName)
            .setContentText("Link expired — tap to refresh")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java)
            ?.notify(downloadId.toInt(), notification)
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
    }
}

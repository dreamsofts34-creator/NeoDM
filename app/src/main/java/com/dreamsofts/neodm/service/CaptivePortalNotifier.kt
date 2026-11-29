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
 * Phase 2.11 (T067, FR-1106): posts a notification when a download parks
 * behind a captive portal. Observes the engine: a download whose row is
 * (or becomes) `WAITING_NETWORK` with reason `CAPTIVE_PORTAL` — the
 * `StateChanged(WAITING_NETWORK, "CAPTIVE_PORTAL")` emission, which is
 * what a subscriber that starts after the park still sees (the first
 * emission carries the row's current status + reason) — gets one
 * notification per portal park.
 *
 * The tap `PendingIntent` opens the app (MainActivity); the portal
 * sign-in itself is a Phase 4.4 concern (like LinkExpired's referrer
 * handling, this phase only carries the download id, never acts on it).
 * `POST_NOTIFICATIONS` denied is a silent no-op, never a crash.
 *
 * Deduplication is by `(downloadId, updatedAt)`: the row's `updatedAt`
 * bumps on every fresh entry into `WAITING_NETWORK`, so a second portal
 * park of the same download posts again, while repeat emissions of a
 * single park post only once. The notification id is the download id
 * (same convention as [LinkExpiredNotifier]) — one notification per
 * download at a time, the newest state wins.
 */
@Singleton
class CaptivePortalNotifier @Inject constructor(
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
                    if (summary.status != DownloadStatus.WAITING_NETWORK) continue
                    if (!observedIds.add(summary.id)) continue
                    scope.launch {
                        engine.observe(summary.id).collect { event ->
                            if (event is DownloadEvent.StateChanged &&
                                event.status == DownloadStatus.WAITING_NETWORK &&
                                event.reason == "CAPTIVE_PORTAL"
                            ) {
                                notify(summary.id)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun notify(downloadId: Long) {
        val row = repository.get(downloadId) ?: return
        if (row.status != DownloadStatus.WAITING_NETWORK) return
        if (row.errorReason != "CAPTIVE_PORTAL") return
        val key = downloadId to row.updatedAt
        if (!notifiedFor.add(key)) return
        if (!canPostNotifications()) return
        val intent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_CAPTIVE_PORTAL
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
            .setContentText("Wi-Fi sign-in required — tap to sign in")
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
            "Captive portal",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply { description = "Wi-Fi sign-in required — tap to sign in" }
        context.getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "neodm_captive_portal"
        const val ACTION_CAPTIVE_PORTAL = "com.dreamsofts.neodm.action.CAPTIVE_PORTAL"
        const val EXTRA_DOWNLOAD_ID = "neodm_download_id"
    }
}

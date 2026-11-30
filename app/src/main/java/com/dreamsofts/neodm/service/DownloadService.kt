package com.dreamsofts.neodm.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.dreamsofts.neodm.R
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadEngine
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Minimal dataSync foreground service (T035, FR-021).
 *
 * Hosts the download while the app is backgrounded or killed so "app
 * killed mid-download" is tested for real rather than assumed. The
 * service owns no download state: the engine keeps state in Room and
 * checkpoints are fsynced before they are committed, so a service kill
 * costs at most one checkpoint interval of re-downloaded work.
 *
 * Android 15 caps a dataSync foreground service at 6 h: [onTimeout]
 * stops the service cleanly (the durable Room state lets the download
 * resume later from its offset). Proof downloads are minutes long, so
 * the cap is never approached in Phase 1.
 */
@AndroidEntryPoint
class DownloadService : Service() {

    @Inject
    lateinit var engine: DownloadEngine

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        return START_NOT_STICKY
    }

    /**
     * Android 15 dataSync 6 h cap (Phase 2.8, T073, contract §4.3):
     * checkpoint + clean stop. The checkpoint goes through the engine
     * — every RUNNING download is paused, and a pause commits its
     * fsync + checkpoint first (FR-024) — then the service stops. The
     * engine never pretends the budget does not exist: the downloads
     * rest at PAUSED for the user to resume (a fresh budget starts a
     * fresh service). If the engine cannot be reached, the durable
     * cadence checkpoints (2.3) still bound the loss to one interval.
     */
    override fun onTimeout(timeout: Int) {
        scope.launch {
            try {
                val running = engine.observeAll().first()
                    .filter { it.status == DownloadStatus.RUNNING }
                for (summary in running) {
                    try {
                        engine.pause(summary.id)
                    } catch (_: Exception) {
                        // One unpausable download must not block the stop.
                    }
                }
            } catch (_: Exception) {
                // No engine to checkpoint through — the cadence
                // checkpoints (2.3) still bound the loss.
            } finally {
                stopSelf()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun createChannel() {
        // minSdk is 29 (Android 10); NotificationChannel (API 26+) always exists.
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.download_service_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.download_service_channel_desc)
            // Phase 3.13 (T092, FR-3.13-08): the lock screen shows
            // the notification without its content — no filename
            // ever leaks onto the lock screen.
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.download_service_title))
            .setContentText(getString(R.string.download_service_text))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()

    companion object {
        const val CHANNEL_ID = "neodm_downloads"
        const val NOTIFICATION_ID = 1
    }
}

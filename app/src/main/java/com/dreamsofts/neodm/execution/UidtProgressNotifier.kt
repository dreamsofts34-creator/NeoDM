package com.dreamsofts.neodm.execution

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import com.dreamsofts.neodm.R
import com.dreamsofts.neodm.service.DownloadService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Phase 2.8 (T072, US-8.1, FR-801): the UIDT job's progress
 * notification — the user-visible proof the job is running. The job
 * itself is a JobScheduler job, not a foreground service, so the app
 * posts its own ongoing notification on the same channel the download
 * service uses. A seam so tests can assert post/cancel without Android.
 */
interface UidtProgressNotifier {
    fun post()
    fun cancel()
}

/** Production [UidtProgressNotifier] over `NotificationManager`. */
class SystemUidtProgressNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
) : UidtProgressNotifier {

    override fun post() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                DownloadService.CHANNEL_ID,
                context.getString(R.string.download_service_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = context.getString(R.string.download_service_channel_desc) },
        )
        val notification = NotificationCompat.Builder(context, DownloadService.CHANNEL_ID)
            .setContentTitle(context.getString(R.string.download_service_title))
            .setContentText(context.getString(R.string.download_service_text))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    override fun cancel() {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    companion object {
        const val NOTIFICATION_ID = 2
    }
}

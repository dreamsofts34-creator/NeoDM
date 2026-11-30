package com.dreamsofts.neodm.execution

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
import com.dreamsofts.neodm.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phase 2.8 (T075/T079, US-8.2/US-8.4, FR-806/FR-809): the two
 * "resume" notifications — tap-to-resume when a background chunk was
 * refused (the tap is the exemption that opens rung 1), and the boot
 * resume prompt after a reboot. Both taps open the app; the resume
 * itself is a user action in the app, never an auto-start from the
 * notification. `POST_NOTIFICATIONS` denied is a silent no-op, never a
 * crash (same convention as the other notifiers).
 */
interface ResumeNotifier {
    /** A background chunk was refused: tell the user, with a tap that opens the app to resume. */
    fun postTapToResume()

    /** After a reboot: the queue survived — prompt the user to resume it. */
    fun postBootResume()
}

/** Production [ResumeNotifier] over `NotificationManager`. */
@Singleton
class SystemResumeNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
) : ResumeNotifier {

    override fun postTapToResume() {
        post(
            NOTIFICATION_ID_TAP_TO_RESUME,
            R.string.resume_tap_to_resume_title,
            R.string.resume_tap_to_resume_text,
        )
    }

    override fun postBootResume() {
        post(
            NOTIFICATION_ID_BOOT_RESUME,
            R.string.resume_boot_title,
            R.string.resume_boot_text,
        )
    }

    private fun post(id: Int, titleRes: Int, textRes: Int) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.resume_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = context.getString(R.string.resume_channel_desc) },
        )
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(titleRes))
            .setContentText(context.getString(textRes))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        manager.notify(id, notification)
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val CHANNEL_ID = "neodm_resume"
        const val NOTIFICATION_ID_TAP_TO_RESUME = 1001
        const val NOTIFICATION_ID_BOOT_RESUME = 1002
    }
}

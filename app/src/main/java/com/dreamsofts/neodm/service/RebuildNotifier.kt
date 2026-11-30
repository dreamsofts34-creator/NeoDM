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
import com.dreamsofts.neodm.runtime.Health
import com.dreamsofts.neodm.runtime.HealthBus
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import com.dreamsofts.neodm.R

/**
 * Phase 2.12 (T094, FR-1209): posts a notification when the Doctor
 * rebuilds the database from the journal snapshot. Observes the
 * [HealthBus] for the engine's DEGRADED report with reason
 * `DB_REBUILT` (see [com.dreamsofts.neodm.engine.EngineImpl.ready]) —
 * one notification per rebuild, deduplicated by the report's
 * `reportedAt`. The tap opens the app; the rebuild is also surfaced
 * on the Self-heal activity screen (the Doctor's `DB_REBUILD` HealLog
 * entry). `POST_NOTIFICATIONS` denied is a silent no-op, never a
 * crash. Follows the [LinkExpiredNotifier] pattern.
 */
@Singleton
class RebuildNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val healthBus: HealthBus,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val notifiedAt = mutableSetOf<Long>()
    private var started = false

    fun start() {
        if (started) return
        started = true
        createChannel()
        scope.launch {
            healthBus.observe().collect { reports ->
                val report = reports["core-engine"] ?: return@collect
                if (report.health != Health.DEGRADED) return@collect
                if (report.reason != REASON_DB_REBUILT) return@collect
                if (!notifiedAt.add(report.reportedAt)) return@collect
                if (!canPostNotifications()) return@collect
                val intent = Intent(context, MainActivity::class.java).apply {
                    action = ACTION_DB_REBUILT
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val pending = PendingIntent.getActivity(
                    context,
                    NOTIFICATION_ID,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setContentTitle("Database rebuilt")
                    .setContentText("Your downloads were restored from the journal snapshot.")
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build()
                context.getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIFICATION_ID, notification)
            }
        }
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
            "Database rebuilt",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply { description = "The database was rebuilt from its journal snapshot" }
        context.getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "neodm_rebuild"
        const val ACTION_DB_REBUILT = "com.dreamsofts.neodm.action.DB_REBUILT"
        const val REASON_DB_REBUILT = "DB_REBUILT"
        const val NOTIFICATION_ID = 1003
    }
}

package com.dreamsofts.neodm.service

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dreamsofts.neodm.R
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadServiceCommand
import com.dreamsofts.neodm.engine.DownloadServiceCommandDispatcher
import com.dreamsofts.neodm.execution.ScheduleDriver
import com.dreamsofts.neodm.runtime.CredentialStore
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The download foreground service (T035, FR-021; reworked spec 025
 * G2 §11 on 1DM's service shape).
 *
 * Hosts the download while the app is backgrounded or killed so "app
 * killed mid-download" is tested for real rather than assumed. The
 * service owns no download state: the engine keeps state in Room and
 * checkpoints are fsynced before they are committed, so a service kill
 * costs at most one checkpoint interval of re-downloaded work.
 *
 * OnCreate order (1DM's service): init -> foreground setup ->
 * register receivers -> load/resume routine (the engine's startup —
 * reconcile + smart-download resume + promotion — runs at engine
 * construction; awaiting it here is the service's resume step).
 *
 * Dynamic receivers (all NOT_EXPORTED; none is manifest-registered,
 * because BATTERY_CHANGED is sticky-only and the media/system
 * receivers must live only while the service does):
 * - MEDIA_MOUNTED / MEDIA_REMOVED / MEDIA_EJECT: the publish target
 *   lives on public storage, so a removed volume pauses every
 *   RUNNING download (the part files themselves live in internal
 *   storage — the pause is a safety net for the publish step); a
 *   mounted volume tries the space-available resume.
 * - BATTERY_CHANGED: when power-save turns on and the
 *   `pauseOnBatterySaver` pref is on, every RUNNING download pauses.
 * - DOWNLOAD_COMPLETE (the system DownloadManager): resolves the
 *   row by its system download id and completes / imports it, or
 *   fails it — through the command protocol, never inline.
 *
 * Commands arrive as intents ([onStartCommand] maps the action to a
 * [DownloadServiceCommand] and dispatches it). The service never
 * starts a download by itself: every start comes from an intent, and
 * the boot resume comes from the engine's startup (BootHandler seam).
 *
 * Spec 025 UX-15 (gap audit, 2026-12-03): the service is also the
 * schedule driver host — it drives [ScheduleDriver] (both the
 * per-download and the queue runner) on service start, on a 60 s
 * periodic tick, and on network change (Wi-Fi on/off, via a
 * [ConnectivityManager.NetworkCallback]); the driver re-arms the exact
 * alarm (or the WorkManager fallback tick when the grant is missing)
 * for the next window start, so a window also fires when the service
 * is dead. A schedule edge while the service runs is therefore at
 * most ~60 s late (less on a network change); the exact alarm gives
 * the precise edge when granted.
 *
 * Android 15 caps a dataSync foreground service at 6 h: [onTimeout]
 * stops the service cleanly (the durable Room state lets the download
 * resume later from its offset). Proof downloads are minutes long, so
 * the cap is never approached in Phase 1.
 *
 * Deliberate divergences from 1DM (spec 025 plan):
 * - Torrent commands answer Unsupported (Batch M is plan-only until
 *   the owner gives the go-ahead).
 * - The userscript-download command answers Unsupported (Batch J).
 * - The merge command waits for both A/V legs (Batch I owns FFmpeg).
 */
@AndroidEntryPoint
class DownloadService : Service() {

    @Inject
    lateinit var engine: DownloadEngine

    @Inject
    lateinit var repository: DownloadRepository

    @Inject
    lateinit var settings: EngineSettings

    /** Spec 025 UX-15: the production driver for both schedule runners. */
    @Inject
    lateinit var scheduleDriver: ScheduleDriver

    /**
     * Spec 025 §9.1 (re-audit R-5, 2026-12-03): the credential store
     * behind the rows' session-cookie aliases — the service dispatcher
     * removes a row's alias when it deletes the row.
     */
    @Inject
    lateinit var credentialStore: CredentialStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val dispatcher by lazy {
        DownloadServiceCommandDispatcher(engine, repository, credentialStore = credentialStore)
    }

    /** Spec 025 UX-15: the schedule tick loop (cancelled with [scope] in [onDestroy]). */
    private var scheduleTickJob: Job? = null

    /**
     * Spec 025 UX-15: network-change callback — a Wi-Fi connect /
     * disconnect (or capabilities change) re-evaluates the schedules,
     * so a Wi-Fi-only window starts when Wi-Fi connects and pauses
     * when it drops, without waiting for the tick.
     */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onNetworkChanged()
        override fun onLost(network: Network) = onNetworkChanged()
        override fun onCapabilitiesChanged(
            network: Network,
            capabilities: NetworkCapabilities,
        ) = onNetworkChanged()

        private fun onNetworkChanged() {
            scope.launch { runCatching { scheduleDriver.onNetworkChanged() } }
        }
    }

    /** MEDIA_MOUNTED / MEDIA_REMOVED / MEDIA_EJECT (§11). */
    private val mediaReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_EJECT ->
                    scope.launch { pauseAllRunning() }
                Intent.ACTION_MEDIA_MOUNTED ->
                    scope.launch { runCatching { engine.resumeIfSpaceAvailable() } }
            }
        }
    }

    /** BATTERY_CHANGED (§11): power-save on + pref on -> pause all. */
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // BATTERY_CHANGED carries no power-save extra — the state
            // lives on PowerManager. The receiver fires once at
            // registration (sticky) with the current state, so a
            // device already in power-save pauses on service start.
            val powerSave = context.getSystemService(PowerManager::class.java)
                ?.isPowerSaveMode == true
            if (!powerSave) return
            scope.launch {
                if (!settings.pauseOnBatterySaver.first()) return@launch
                pauseAllRunning()
            }
        }
    }

    /** The system DownloadManager's DOWNLOAD_COMPLETE (§11). */
    private val systemDownloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val systemDownloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (systemDownloadId < 0) return
            scope.launch {
                runCatching {
                    dispatcher.dispatch(DownloadServiceCommand.SystemDownloadComplete(systemDownloadId))
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // 1. Foreground setup.
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        // 2. Dynamic receivers (NOT_EXPORTED).
        registerReceivers()
        registerNetworkCallback()
        // 3. Load/resume routine: the engine's startup (reconcile +
        //    smart-download resume + promotion) runs at construction;
        //    awaiting it is the service's resume step.
        scope.launch {
            runCatching { engine.awaitReady() }
            // Spec 025 UX-15: the service start is a schedule trigger
            // — a window whose start passed while the service was dead
            // fires now, and the next window start is re-armed.
            runCatching { scheduleDriver.onServiceStart() }
        }
        // Spec 025 UX-15: the periodic schedule tick — a window edge
        // while the service runs is at most one tick late.
        scheduleTickJob = scope.launch {
            while (true) {
                delay(ScheduleDriver.TICK_INTERVAL_MS)
                runCatching { scheduleDriver.onTick() }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        val command = intent?.let { parseDownloadServiceCommand(it) }
        if (command != null) {
            scope.launch { runCatching { dispatcher.dispatch(command) } }
        }
        // Spec 025 UX-15: a re-start (e.g. the exact-alarm fire while
        // the service is already alive) is a schedule trigger too.
        scope.launch { runCatching { scheduleDriver.onServiceStart() } }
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
            pauseAllRunning()
            stopSelf()
        }
    }

    /**
     * Spec 025 G2 (§11): the task was swiped away — checkpoint +
     * stop, the same as the timeout path. A pause commits its fsync +
     * checkpoint first, so the loss is bounded to one interval; the
     * durable Room state lets the download resume later.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        scope.launch {
            pauseAllRunning()
            stopSelf()
        }
    }

    /**
     * Spec 025 G2 (§11): critical memory pressure — pause RUNNING
     * downloads to shed load (the durable state lets them resume
     * later). Non-critical levels leave the downloads alone.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            scope.launch { pauseAllRunning() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { unregisterReceiver(mediaReceiver) }
        runCatching { unregisterReceiver(batteryReceiver) }
        runCatching { unregisterReceiver(systemDownloadReceiver) }
        runCatching {
            getSystemService(ConnectivityManager::class.java)
                ?.unregisterNetworkCallback(networkCallback)
        }
        scheduleTickJob?.cancel()
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    /** Pauses every RUNNING download (best-effort per row). */
    private suspend fun pauseAllRunning() {
        val running = try {
            engine.observeAll().first().filter { it.status == DownloadStatus.RUNNING }
        } catch (_: Exception) {
            return
        }
        for (summary in running) {
            try {
                engine.pause(summary.id)
            } catch (_: Exception) {
                // One unpausable download must not block the stop.
            }
        }
    }

    private fun registerReceivers() {
        val mediaFilter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(
            this,
            mediaReceiver,
            mediaFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            this,
            systemDownloadReceiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** Spec 025 UX-15: the network-change callback behind the schedule driver. */
    private fun registerNetworkCallback() {
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            getSystemService(ConnectivityManager::class.java)
                ?.registerNetworkCallback(request, networkCallback)
        }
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

        /** The id list for the list commands (long array extra). */
        const val EXTRA_IDS = "ids"

        const val ACTION_AUTO_DOWNLOAD = "com.dreamsofts.neodm.service.action.AUTO_DOWNLOAD"
        const val ACTION_FORCE_DOWNLOAD_LIST = "com.dreamsofts.neodm.service.action.FORCE_DOWNLOAD_LIST"
        const val ACTION_DOWNLOAD_LIST = "com.dreamsofts.neodm.service.action.DOWNLOAD_LIST"
        const val ACTION_MERGE_FILES = "com.dreamsofts.neodm.service.action.MERGE_FILES"
        const val ACTION_PAUSE = "com.dreamsofts.neodm.service.action.PAUSE"
        const val ACTION_DOWNLOAD = "com.dreamsofts.neodm.service.action.DOWNLOAD"
        const val ACTION_USERSCRIPT_DOWNLOAD = "com.dreamsofts.neodm.service.action.USERSCRIPT_DOWNLOAD"
        const val ACTION_FORCE_DOWNLOAD = "com.dreamsofts.neodm.service.action.FORCE_DOWNLOAD"
        const val ACTION_DELETE_LIST = "com.dreamsofts.neodm.service.action.DELETE_LIST"
        const val ACTION_TORRENT_APPLY_CHANGE = "com.dreamsofts.neodm.service.action.TORRENT_APPLY_CHANGE"
        const val ACTION_REMOVE_NON_RUNNING_TORRENTS = "com.dreamsofts.neodm.service.action.REMOVE_NON_RUNNING_TORRENTS"
        const val ACTION_REMOVE_FILENAME_FROM_CACHE = "com.dreamsofts.neodm.service.action.REMOVE_FILENAME_FROM_CACHE"
        const val ACTION_DOWNLOAD_ROW_INSERTED = "com.dreamsofts.neodm.service.action.DOWNLOAD_ROW_INSERTED"
        const val ACTION_SYSTEM_DOWNLOAD_COMPLETE = "com.dreamsofts.neodm.service.action.SYSTEM_DOWNLOAD_COMPLETE"
    }
}

/**
 * Maps a service intent to its command, or null for an unknown
 * action (spec 025 G2 §11). File-scope (not a member) so the mapping
 * is unit-testable without a service instance.
 */
internal fun parseDownloadServiceCommand(intent: Intent): DownloadServiceCommand? {
    val ids = intent.getLongArrayExtra(DownloadService.EXTRA_IDS)?.toList() ?: emptyList()
    // The single-download commands take the FIRST id: an intent
    // carries one download (the caller sends one id); a missing id
    // maps to null, never a half-built command.
    val firstId = ids.firstOrNull()
    return when (intent.action) {
        DownloadService.ACTION_AUTO_DOWNLOAD -> DownloadServiceCommand.AutoDownload
        DownloadService.ACTION_FORCE_DOWNLOAD_LIST -> DownloadServiceCommand.ForceDownloadList(ids)
        DownloadService.ACTION_DOWNLOAD_LIST -> DownloadServiceCommand.DownloadList
        DownloadService.ACTION_MERGE_FILES -> DownloadServiceCommand.MergeFiles(ids)
        DownloadService.ACTION_PAUSE -> DownloadServiceCommand.Pause(ids)
        DownloadService.ACTION_DOWNLOAD -> DownloadServiceCommand.Download(firstId ?: return null)
        DownloadService.ACTION_USERSCRIPT_DOWNLOAD ->
            DownloadServiceCommand.UserscriptDownload(firstId ?: return null)
        DownloadService.ACTION_FORCE_DOWNLOAD ->
            DownloadServiceCommand.ForceDownload(firstId ?: return null)
        DownloadService.ACTION_DELETE_LIST -> DownloadServiceCommand.DeleteList(ids)
        DownloadService.ACTION_TORRENT_APPLY_CHANGE -> DownloadServiceCommand.TorrentApplyChange
        DownloadService.ACTION_REMOVE_NON_RUNNING_TORRENTS -> DownloadServiceCommand.RemoveNonRunningTorrents
        // NeoDM has no filename cache (duplicate detection is
        // query-based), so the command carries no filename — the
        // dispatcher answers Unsupported with the reason.
        DownloadService.ACTION_REMOVE_FILENAME_FROM_CACHE ->
            DownloadServiceCommand.RemoveFilenameFromCache
        DownloadService.ACTION_DOWNLOAD_ROW_INSERTED ->
            DownloadServiceCommand.DownloadRowInserted(firstId ?: return null)
        DownloadService.ACTION_SYSTEM_DOWNLOAD_COMPLETE,
        DownloadManager.ACTION_DOWNLOAD_COMPLETE -> {
            val systemDownloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (systemDownloadId < 0) null
            else DownloadServiceCommand.SystemDownloadComplete(systemDownloadId)
        }
        else -> null
    }
}

package com.dreamsofts.neodm.execution

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Phase 2.8 (T079, US-8.4, FR-809/FR-810): boot is a re-schedule +
 * a prompt, never a start. The handler re-schedules the last
 * scheduled chunk through [WorkChunkHost.start] (KEEP — a no-op when
 * WorkManager already holds it) and posts a resume notification.
 * It holds no engine reference at all: by construction it cannot
 * start a download. The queue itself survives in Room (2.3), and the
 * user resumes it with a tap.
 *
 * Spec 025 G2 (§11): the smart-download resume is an OPTIONAL seam
 * ([smartResume] + [smartDownloadEnabled]) — the handler itself
 * still holds no engine reference (the seam is a lambda the caller
 * supplies), and with no seam wired the behaviour is exactly the
 * old one: re-schedule + prompt, never a start. With the seam wired
 * (AppModule: the engine's `awaitReady`) and the pref on, the boot
 * also resumes the downloads killed mid-flight — the engine's
 * startup reconcile rests them PAUSED and its smart-download step
 * re-queues them. With the pref off, the seam never runs.
 *
 * Provided by `AppModule` (not an `@Inject` constructor) because
 * Dagger cannot provide the test seam (`scope`).
 */
class BootHandler(
    private val chunkHost: WorkChunkHost,
    private val notifier: ResumeNotifier,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val smartResume: (suspend () -> Unit)? = null,
    private val smartDownloadEnabled: (suspend () -> Boolean) = { false },
    /**
     * Spec 025 UX-15 (gap audit, 2026-12-03): the schedule re-arm
     * seam — boot re-arms the exact alarm (or the fallback periodic
     * tick) for the next schedule window WITHOUT evaluating: boot
     * re-schedules, it never starts a download, so no runner runs
     * here. With no seam wired the behaviour is exactly the old one.
     */
    private val rearmSchedules: (suspend () -> Unit)? = null,
) {
    /** Runs the boot work; [onDone] fires when it finishes (the receiver uses it to finish the broadcast). */
    fun onBoot(onDone: () -> Unit = {}) {
        scope.launch {
            try {
                chunkHost.start()
            } catch (_: Exception) {
                // A failed re-schedule must not swallow the notification.
            }
            // Spec 025 G2 (§11): the smart-download resume — only
            // with the seam wired and the pref on. A failed resume
            // must not swallow the notification either.
            if (smartResume != null && runCatching { smartDownloadEnabled() }.getOrDefault(false)) {
                try {
                    smartResume()
                } catch (_: Exception) {
                    // The notification below still posts.
                }
            }
            // Spec 025 UX-15 (gap audit, 2026-12-03): re-arm the
            // schedule alarm / fallback tick for the next window —
            // a re-schedule, never a start. A failed re-arm must not
            // swallow the notification either.
            if (rearmSchedules != null) {
                try {
                    rearmSchedules()
                } catch (_: Exception) {
                    // The notification below still posts.
                }
            }
            try {
                notifier.postBootResume()
            } catch (_: Exception) {
                // A failed notification must not fail the boot path.
            } finally {
                onDone()
            }
        }
    }
}

/**
 * Phase 2.8 (T079, US-8.4): the boot receiver. Thin glue: ignores
 * every action except `BOOT_COMPLETED`, then hands the broadcast to
 * [BootHandler] and keeps it alive with `goAsync()` until the handler
 * finishes. `BOOT_COMPLETED` is a protected broadcast — only the
 * system can send it — so the receiver is exported for the system
 * alone.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        val handler = EntryPointAccessors.fromApplication(
            context,
            BootHandlerEntryPoint::class.java,
        ).bootHandler()
        handler.onBoot { pending.finish() }
    }
}

/** Hilt entry point for [BootReceiver]. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface BootHandlerEntryPoint {
    fun bootHandler(): BootHandler
}

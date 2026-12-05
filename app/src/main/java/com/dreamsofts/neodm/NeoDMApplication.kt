package com.dreamsofts.neodm

import android.app.Application
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.logging.CrashHandler
import com.dreamsofts.neodm.logging.MemoryCallbacks
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.onboarding.OnboardingStore
import com.dreamsofts.neodm.runtime.ModuleDescriptor
import com.dreamsofts.neodm.runtime.ModuleRegistry
import com.dreamsofts.neodm.runtime.SafeMode
import com.dreamsofts.neodm.runtime.Supervisor
import com.dreamsofts.neodm.service.CaptivePortalNotifier
import com.dreamsofts.neodm.service.LinkExpiredNotifier
import com.dreamsofts.neodm.service.RebuildNotifier
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * NeoDM application class (T051, FR-040, contracts/health.md).
 *
 * Registers the engine's [ModuleDescriptor] at app start — before the
 * first download can start — so the [com.dreamsofts.neodm.runtime.HealthBus]
 * accepts the engine's health reports (an unregistered module reporting
 * health is ignored). The recovery policy is declared now and enforced
 * by the Supervisor in Phase 2.12; nothing in this phase acts on it.
 */
@HiltAndroidApp
class NeoDMApplication : Application() {

    @Inject
    lateinit var moduleRegistry: ModuleRegistry

    @Inject
    lateinit var linkExpiredNotifier: LinkExpiredNotifier

    @Inject
    lateinit var captivePortalNotifier: CaptivePortalNotifier

    @Inject
    lateinit var safeMode: SafeMode

    @Inject
    lateinit var supervisor: Supervisor

    @Inject
    lateinit var engine: DownloadEngine

    @Inject
    lateinit var rebuildNotifier: RebuildNotifier

    /**
     * First-run store (Phase 3.9, FR-3.9-01, T066): a dedicated
     * `:app` DataStore, owned here so it survives activity recreation
     * and is a singleton for the process. The gate in `MainActivity`
     * reads it; nothing else needs it.
     */
    val onboardingStore: OnboardingStore by lazy { OnboardingStore(this) }

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // Spec 017 (§2): the debug-log file sink starts at cold start,
        // so a download failure is in the rotating log file even if the
        // Debug logs screen was never opened. The memory buffer is always on.
        NeoLog.init(this)
        // Phone verdict #3 §D: install the uncaught-exception
        // handler first — a crash anywhere after this point writes
        // its stack trace synchronously to NeoLog (buffer + file),
        // so the next Debug-logs export contains it. The handler
        // chains to the previous default, so the process still dies
        // normally.
        CrashHandler.install()
        // Phone verdict #3, Bug A diagnostics (Lane C): the
        // application-level low-memory callbacks log one NeoLog line
        // per trim-memory / low-memory event, from cold start. An
        // LMK kill fires nothing in-process — these warnings are the
        // only in-process trace that precedes one, which is what
        // tells it apart from a renderer crash (Lane A) in the next
        // export. Logging only: no behaviour change, and every write
        // is runCatching-guarded inside MemoryCallbacks.
        registerComponentCallbacks(MemoryCallbacks())
        // Phase 2.12 (T089): the crash-loop guard runs first, so a
        // marker surviving from the previous process is recorded as a
        // crash and Safe Mode is entered before the engine's startup
        // recovery can run.
        safeMode.onProcessStart()
        moduleRegistry.register(
            ModuleDescriptor(
                id = "core-engine",
                dependsOn = listOf("core-data", "core-network", "core-runtime"),
                safeModeEligible = true,
                maxRestarts = 3,
                restartBackoffMs = 1_000,
                breakerThreshold = 3,
            ),
        )
        // Phase 2.12 (T089/T096): the Supervisor owns the engine's
        // start/restart (breaker + backoff); the starter is the
        // engine's restartModule (awaits ready(), re-runs recovery —
        // idempotent). startEligibleModules enforces the Safe Mode
        // gate: only safeModeEligible modules start when Safe Mode is
        // on. A module with no starter is reported FAILED by the
        // Supervisor, never silently skipped.
        supervisor.registerStarter("core-engine") { engine.restartModule() }
        // Phase 4.1 (T023): the browser module is registered so the
        // Supervisor owns it like every other module — but the browser
        // has no restartable runtime (its process starts lazily on
        // first open), so its starter is a documented no-op. The
        // Supervisor requires a starter: a module with none is
        // reported FAILED, never silently skipped (see the comment
        // above). safeModeEligible=false: the browser never starts in
        // Safe Mode.
        moduleRegistry.register(
            ModuleDescriptor(
                id = "feature-browser",
                dependsOn = listOf("core-engine"),
                safeModeEligible = false,
            ),
        )
        supervisor.registerStarter("feature-browser") { /* no-op: lazy :browser process */ }
        // Phase 5.1 (T099): the extractor module is registered so the
        // Supervisor owns it like every other module — but the
        // extractor has no restartable runtime (it is a pure library
        // the app calls on demand), so its starter is a documented
        // no-op, like the browser's. The Supervisor requires a
        // starter: a module with none is reported FAILED, never
        // silently skipped. safeModeEligible=false: the extractor
        // never starts in Safe Mode.
        moduleRegistry.register(
            ModuleDescriptor(
                id = "feature-extractor",
                dependsOn = listOf("core-engine"),
                safeModeEligible = false,
            ),
        )
        supervisor.registerStarter("feature-extractor") { /* no-op: pure library, called on demand */ }
        applicationScope.launch {
            supervisor.startEligibleModules(safeMode.isSafeMode())
        }
        // Phase 2.4 (T034): the link-expired notifier observes the engine
        // from app start, so an expiry is notified even when the app was
        // backgrounded. Injecting it also creates the engine (a
        // @Singleton with an application-wide scope), whose ready() runs
        // recovery at startup.
        linkExpiredNotifier.start()
        // Phase 2.11 (T067): the captive-portal notifier observes the
        // engine from app start, so a portal park is notified even when
        // the app was backgrounded.
        captivePortalNotifier.start()
        // Phase 2.12 (T094): the rebuild notifier observes the HealthBus
        // from app start, so a rebuild is notified even when the app was
        // backgrounded.
        rebuildNotifier.start()
    }
}

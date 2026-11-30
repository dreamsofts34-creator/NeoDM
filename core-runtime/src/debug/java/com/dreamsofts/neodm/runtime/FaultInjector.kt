package com.dreamsofts.neodm.runtime

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Debug-only fault-injection hooks (T053, FR-039, SC-008).
 *
 * This file lives in the `debug` source set ONLY: release builds contain
 * no injector code and the engine runs with `null` hooks (the
 * [com.dreamsofts.neodm.engine.EngineImpl] `faultHooks` parameter is
 * nullable, and the Hilt `Optional<FaultHooks>` is absent in release).
 *
 * Each flag makes one failure happen on demand — fail `.part` open, fail
 * DB open, throw inside the worker — the three hooks SC-008 drives via
 * the debug Health screen's proof path. Flags are off by default and are
 * only ever flipped from a debug build (a debug UI toggle or a test).
 *
 * Phase 2.12 (T095) adds the chaos flags: stall a read until the
 * watchdog fires (`stallReads`), throw a transient error in the worker
 * (`killWorker`), damage the `.part` file before the transfer starts
 * (`deletePart` / `truncatePart`), fail a read with a disk-full error
 * (`diskFull`), fail a connection open with a transient error
 * (`flapNetwork`), or force the Doctor's health check to report a
 * corrupt database (`corruptDb`). Each flag fires at most once per download run —
 * the engine's `WorkerHandle` guards enforce that — so a chaos run is
 * deterministic (a test asserts the single healing response, not a
 * loop). `throwInModuleStart` makes the Supervisor's starter throw
 * (breaker transitions in tests).
 */
object FaultInjector : FaultHooks {

    @Volatile
    override var failPartOpen: Boolean = false

    @Volatile
    override var failDbOpen: Boolean = false

    @Volatile
    override var throwInWorker: Boolean = false

    @Volatile
    override var stallReads: Boolean = false

    @Volatile
    override var killWorker: Boolean = false

    @Volatile
    override var deletePart: Boolean = false

    @Volatile
    override var truncatePart: Boolean = false

    @Volatile
    override var diskFull: Boolean = false

    @Volatile
    override var flapNetwork: Boolean = false

    @Volatile
    override var corruptDb: Boolean = false

    @Volatile
    override var throwInModuleStart: Boolean = false

    /** Clears every flag — call after a fault-injection run. */
    fun reset() {
        failPartOpen = false
        failDbOpen = false
        throwInWorker = false
        stallReads = false
        killWorker = false
        deletePart = false
        truncatePart = false
        diskFull = false
        flapNetwork = false
        corruptDb = false
        throwInModuleStart = false
    }
}

/** Debug-only Hilt wiring: the engine's `Optional<FaultHooks>` is present in debug builds. */
@Module
@InstallIn(SingletonComponent::class)
object DebugFaultModule {

    @Provides
    @Singleton
    fun provideFaultHooks(): FaultHooks = FaultInjector
}

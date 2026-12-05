package com.dreamsofts.neodm.runtime

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Singleton

/**
 * Hilt bindings for `:core-runtime` (Phase 1.6, T015): the module registry,
 * the health bus, the device-profile provider, and the heal-log writer.
 * Observe-only — no Supervisor/Doctor/Safe Mode (FR-041). Replaces the
 * Phase 0 placeholder object.
 */
@Module
@InstallIn(SingletonComponent::class)
object RuntimeModule {
    /** Package marker for the module shell. */
    const val MODULE_NAME: String = "core-runtime"

    @Provides
    @Singleton
    fun provideModuleRegistry(): ModuleRegistry = InMemoryModuleRegistry()

    @Provides
    @Singleton
    fun provideHealthBus(registry: ModuleRegistry): HealthBus =
        DefaultHealthBus(registry, onLog = { Log.w("HealthBus", it) })

    /**
     * Phase 6.4 (T042): the dead-link health verdicts — one in-memory
     * store shared by the health-check worker (writes) and the
     * downloads list (reads). In-memory only, never persisted: a
     * process death clears the verdicts and the next worker run
     * re-probes.
     */
    @Provides
    @Singleton
    fun provideLinkHealthStore(): LinkHealthStore = LinkHealthStore()

    @Provides
    @Singleton
    fun provideDeviceProfileProvider(
        @ApplicationContext context: Context,
    ): DeviceProfileProvider {
        val activityManager =
            context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = activityManager.isLowRamDevice,
            memoryClassMb = activityManager.memoryClass,
            totalRamBytes = memoryInfo.totalMem,
            cpuCores = Runtime.getRuntime().availableProcessors(),
        )
        return FixedDeviceProfileProvider(profile)
    }

    /**
     * Heal-log writer. The Room-backed sink is provided by `:core-data`
     * ([com.dreamsofts.neodm.data.DataModule]); when it is absent (tests)
     * writes are dropped, never crash.
     *
     * Note: injecting `Optional<HealLogSink>` requires an explicit
     * `@BindsOptionalOf` declaration — a plain `@Provides HealLogSink`
     * alone does not satisfy an `Optional` injection point in Dagger.
     *
     * Engine-power (2026-12-05): the export sink is the same pattern
     * for [HealLogExportSink] — `:app`'s `AppModule` binds it to
     * NeoLog, so diagnostic lines reach the owner's Debug export.
     */
    @Provides
    @Singleton
    fun provideHealLog(
        sink: Optional<HealLogSink>,
        exportSink: Optional<HealLogExportSink>,
    ): HealLog =
        HealLog(
            if (sink.isPresent) sink.get() else null,
            // CI-fix-30 (F09): the logcat mirror for redacted
            // probe/transfer diagnostics (status + UA presence only).
            logcat = { tag, message -> Log.i(tag, message) },
            // Engine-power (2026-12-05): the same lines into NeoLog,
            // so the Debug export carries them (logcat alone never
            // reaches the owner).
            exportLog = if (exportSink.isPresent) {
                { tag, message -> exportSink.get().export(tag, message) }
            } else {
                null
            },
        )

    /**
     * Phase 2.12 (T089): the crash-loop guard — a marker file +
     * sliding window in the app-private files dir. The application
     * calls [SafeMode.onProcessStart] before any module starts and
     * [SafeMode.markCleanStartup] once startup has completed.
     */
    @Provides
    @Singleton
    fun provideSafeMode(
        @ApplicationContext context: Context,
    ): SafeMode = SafeMode(context.filesDir)

    /**
     * Phase 2.13 (T104, contracts §9.5): the live device signals —
     * trim memory, thermal status, battery saver, charging. One
     * `@Singleton` for the app lifetime; the engine reads the flows,
     * never the Android APIs directly.
     */
    @Provides
    @Singleton
    fun provideDeviceSignals(
        @ApplicationContext context: Context,
    ): DeviceSignals = AndroidDeviceSignals(context)

    /**
     * Phase 2.12 (T096): the module supervisor — restart + backoff +
     * breaker over the registry. Starters are registered by the
     * application (the engine's starter re-runs startup recovery);
     * a module with no starter is reported, never silently skipped.
     */
    @Provides
    @Singleton
    fun provideSupervisor(
        registry: ModuleRegistry,
        healLog: HealLog,
        healthBus: HealthBus,
    ): Supervisor = Supervisor(registry, healLog, healthBus)

    /**
     * Phase 2.12 (T087): the journal snapshot — an atomically-written
     * JSON file in the app-private files dir. The engine writes it on
     * state change (throttled to 5 minutes) and the Doctor reads it
     * only when Room is corrupt.
     */
    @Provides
    @Singleton
    fun provideJournalSnapshot(
        @ApplicationContext context: Context,
    ): JournalSnapshot = JournalSnapshot(context.filesDir)
}

/**
 * Declares the heal-log sink as optional: present when `:core-data`
 * provides its Room-backed sink, absent (writes dropped) otherwise.
 * The export sink is the same shape: present when `:app` binds it
 * to NeoLog (engine-power fix 2026-12-05), absent otherwise.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class RuntimeOptionalModule {

    @BindsOptionalOf
    abstract fun optionalHealLogSink(): HealLogSink

    @BindsOptionalOf
    abstract fun optionalHealLogExportSink(): HealLogExportSink
}

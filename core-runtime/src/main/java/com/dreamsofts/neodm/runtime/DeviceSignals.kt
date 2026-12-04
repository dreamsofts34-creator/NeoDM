package com.dreamsofts.neodm.runtime

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Thermal status, mirroring `PowerManager` thermal constants
 * (API 29+, the project's minSdk). Ordered cold → hot so a
 * "≥ moderate" check is a single comparison.
 */
enum class ThermalStatus {
    NONE,
    LIGHT,
    MODERATE,
    SEVERE,
    CRITICAL,
    SHUTDOWN,
    EMERGENCY,
    ;

    companion object {
        fun fromPowerManager(status: Int): ThermalStatus = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> NONE
            PowerManager.THERMAL_STATUS_LIGHT -> LIGHT
            PowerManager.THERMAL_STATUS_MODERATE -> MODERATE
            PowerManager.THERMAL_STATUS_SEVERE -> SEVERE
            PowerManager.THERMAL_STATUS_CRITICAL -> CRITICAL
            PowerManager.THERMAL_STATUS_SHUTDOWN -> SHUTDOWN
            PowerManager.THERMAL_STATUS_EMERGENCY -> EMERGENCY
            else -> NONE
        }
    }
}

/**
 * Live device signals (Phase 2.13, contracts §9.5, FR-1305).
 *
 * The engine reads these — never the Android APIs directly — so the
 * reactions are unit-testable with [FakeDeviceSignals] and the engine
 * stays free of platform calls. Every flow replays its current value on
 * collect, so a late collector sees the live state immediately.
 */
interface DeviceSignals {
    /** Last `onTrimMemory` level received (0 = none yet). */
    val memoryPressure: StateFlow<Int>

    /** Current thermal status. */
    val thermalStatus: StateFlow<ThermalStatus>

    /** True while the system battery saver is on. */
    val batterySaver: StateFlow<Boolean>

    /** True while the device is charging (any source). */
    val isCharging: StateFlow<Boolean>

    /**
     * Phase 3.14 (T103): battery level, 0–100. The network policy's
     * BATTERY_LOW rule reads it; 100 when unknown (never blocks).
     */
    val batteryPct: StateFlow<Int>
}

/** Test double for [DeviceSignals]: the test drives every signal directly. */
class FakeDeviceSignals(
    thermal: ThermalStatus = ThermalStatus.NONE,
    batterySaver: Boolean = false,
    isCharging: Boolean = true,
    batteryPct: Int = 100,
) : DeviceSignals {
    private val memoryPressureState = MutableStateFlow(0)
    private val thermalState = MutableStateFlow(thermal)
    private val batterySaverState = MutableStateFlow(batterySaver)
    private val isChargingState = MutableStateFlow(isCharging)
    private val batteryPctState = MutableStateFlow(batteryPct)

    override val memoryPressure: StateFlow<Int> = memoryPressureState
    override val thermalStatus: StateFlow<ThermalStatus> = thermalState
    override val batterySaver: StateFlow<Boolean> = batterySaverState
    override val isCharging: StateFlow<Boolean> = isChargingState
    override val batteryPct: StateFlow<Int> = batteryPctState

    fun setMemoryPressure(level: Int) {
        memoryPressureState.value = level
    }

    fun setThermal(status: ThermalStatus) {
        thermalState.value = status
    }

    fun setBatterySaver(on: Boolean) {
        batterySaverState.value = on
    }

    fun setCharging(charging: Boolean) {
        isChargingState.value = charging
    }

    fun setBatteryPct(pct: Int) {
        batteryPctState.value = pct.coerceIn(0, 100)
    }
}

/**
 * Production [DeviceSignals] (Android APIs, minSdk 29).
 *
 * - Trim: `ComponentCallbacks2.onTrimMemory` on the application context.
 * - Thermal: `PowerManager.addThermalStatusListener` (API 29+).
 * - Battery saver: `ACTION_POWER_SAVE_MODE_CHANGED` broadcast.
 * - Charging: sticky `ACTION_BATTERY_CHANGED` broadcast.
 *
 * A `@Singleton` for the app lifetime: registered once, never
 * unregistered (the process owns the callbacks until it dies).
 */
class AndroidDeviceSignals(context: Context) : DeviceSignals, ComponentCallbacks2 {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager

    private val memoryPressureState = MutableStateFlow(0)
    private val thermalState = MutableStateFlow(
        ThermalStatus.fromPowerManager(powerManager.currentThermalStatus),
    )
    private val batterySaverState = MutableStateFlow(powerManager.isPowerSaveMode)
    private val isChargingState = MutableStateFlow(readCharging())
    private val batteryPctState = MutableStateFlow(readBatteryPct())

    override val memoryPressure: StateFlow<Int> = memoryPressureState
    override val thermalStatus: StateFlow<ThermalStatus> = thermalState
    override val batterySaver: StateFlow<Boolean> = batterySaverState
    override val isCharging: StateFlow<Boolean> = isChargingState
    override val batteryPct: StateFlow<Int> = batteryPctState

    init {
        appContext.registerComponentCallbacks(this)
        powerManager.addThermalStatusListener(
            Executor { it.run() },
        ) { status ->
            thermalState.value = ThermalStatus.fromPowerManager(status)
        }
        appContext.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    when (intent.action) {
                        PowerManager.ACTION_POWER_SAVE_MODE_CHANGED ->
                            batterySaverState.value = powerManager.isPowerSaveMode
                        Intent.ACTION_BATTERY_CHANGED -> {
                            isChargingState.value = readCharging(intent)
                            batteryPctState.value = readBatteryPct(intent)
                        }
                    }
                }
            },
            IntentFilter().apply {
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(Intent.ACTION_BATTERY_CHANGED)
            },
        )
    }

    override fun onTrimMemory(level: Int) {
        memoryPressureState.value = level
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit

    override fun onLowMemory() {
        memoryPressureState.value = ComponentCallbacks2.TRIM_MEMORY_COMPLETE
    }

    private fun readCharging(intent: Intent? = null): Boolean {
        val batteryIntent = intent ?: appContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        ) ?: return false
        val plugged = batteryIntent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return plugged != 0
    }

    private fun readBatteryPct(intent: Intent? = null): Int {
        val batteryIntent = intent ?: appContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        ) ?: return 100
        val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return 100
        return (level * 100 / scale).coerceIn(0, 100)
    }
}

/**
 * The pressure/thermal/battery reaction policy (Phase 2.13, FR-1305).
 *
 * Pure decisions over [DeviceSignals] + the [BufferPool] — the engine
 * applies the numbers, this class only computes them, so the policy is
 * unit-testable without an engine:
 *
 * - `onTrimMemory` → the pool shrinks within one trim cycle.
 * - Thermal ≥ MODERATE → connections halve (SEVERE+ quarters) and new
 *   starts stop until the device cools.
 * - Battery saver on → concurrency halves.
 * - Factors compose multiplicatively and never drop a cap below 1.
 * - No reaction ever touches a checked-out buffer or a downloaded byte:
 *   the pool trim only drops idle buffers; the connection caps only
 *   bound *future* launches/steals, never kill an in-flight worker.
 *
 * The engine drives it two ways: [collectIn] wires the signal flows
 * (production), and the explicit `on*` methods let tests drive it
 * directly. Both paths funnel through the same apply methods, so a
 * tested decision is the shipped decision.
 */
class PressureReactor(
    private val pool: BufferPool,
    private val signals: DeviceSignals,
) {
    /** Live thermal factor: 1.0 cool, 0.5 moderate, 0.25 severe+. */
    @Volatile
    var thermalFactor: Double = 1.0
        private set

    /** Live battery-saver factor: 1.0 off, 0.5 on. */
    @Volatile
    var batteryFactor: Double = 1.0
        private set

    /**
     * False while thermal ≥ MODERATE — the reactor's own view of
     * whether new starts are allowed (kept for the policy's unit
     * tests). CI-fix-35: the engine's start gate does NOT read this
     * flag — it reads the live thermal signal instead, because this
     * flag is updated by the reactor's collector, which can lag the
     * signal change that lifts the pressure and strand a deferred
     * resume. See `EngineImpl.canStartNewDownloads`.
     */
    @Volatile
    var newStartsAllowed: Boolean = true
        private set

    /** The connection cap under the current factors (never below 1). */
    fun connectionCap(baseCap: Int): Int {
        val factored = (baseCap * thermalFactor * batteryFactor).toInt()
        return maxOf(1, factored)
    }

    /** One trim cycle: the pool shrinks now, not eventually. */
    fun onTrimMemory(@Suppress("UNUSED_PARAMETER") level: Int) {
        pool.trim()
    }

    /** Thermal ≥ MODERATE halves (SEVERE+ quarters) connections and stops new starts. */
    fun onThermal(status: ThermalStatus) {
        thermalFactor = when {
            status >= ThermalStatus.SEVERE -> 0.25
            status >= ThermalStatus.MODERATE -> 0.5
            else -> 1.0
        }
        newStartsAllowed = status < ThermalStatus.MODERATE
    }

    /** Battery saver halves concurrency while it is on. */
    fun onBatterySaver(on: Boolean) {
        batteryFactor = if (on) 0.5 else 1.0
    }

    /** Wires the signal flows to the apply methods. Returns the collector job. */
    fun collectIn(scope: CoroutineScope): Job = scope.launch {
        launch { signals.memoryPressure.collect { level -> if (level != 0) onTrimMemory(level) } }
        launch { signals.thermalStatus.collect { onThermal(it) } }
        launch { signals.batterySaver.collect { onBatterySaver(it) } }
    }
}

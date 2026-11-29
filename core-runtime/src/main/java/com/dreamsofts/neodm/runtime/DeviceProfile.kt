package com.dreamsofts.neodm.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Device tier (contracts/health.md, architecture §14.1). */
enum class DeviceTier {
    LOW,
    MID,
    HIGH,
}

/**
 * Device profile — the single source of the tier knob table
 * (architecture §14.1, contracts §9.1, research Decision 2.13-1).
 *
 * Every performance-sensitive number in the engine reads a knob here —
 * connection counts, copy-buffer size, progress tick, checkpoint
 * interval, queue cap, dispatcher bound. A calibration run changes this
 * one table, never ten call sites. 2.1's proven connection numbers are
 * the table's starting values and do not change without measurement.
 *
 * All knob fields default from [tier], so existing constructions
 * (`DeviceProfile(tier, checkpointMs)`) keep compiling and keep their
 * tier's knobs. The checkpoint interval stays an explicit constructor
 * parameter (Phase 1 seam: tests pass `Long.MAX_VALUE` to suppress
 * checkpointing) — its value always equals the tier default unless a
 * test overrides it.
 */
data class DeviceProfile(
    val tier: DeviceTier,
    /** LOW 3000 / MID 2000 / HIGH 1000 ms. */
    val checkpointIntervalMs: Long,
    /** Connections/file default: LOW 4, MID/HIGH 8. */
    val connectionsDefault: Int = when (tier) {
        DeviceTier.LOW -> 4
        DeviceTier.MID, DeviceTier.HIGH -> 8
    },
    /** Connections/file normal ceiling: LOW 16, MID/HIGH 32. */
    val connectionsMax: Int = when (tier) {
        DeviceTier.LOW -> 16
        DeviceTier.MID, DeviceTier.HIGH -> 32
    },
    /** Connections/file ceiling with the many-connections toggle: LOW 16, MID 32, HIGH 128. */
    val connectionsAdvancedMax: Int = when (tier) {
        DeviceTier.LOW -> 16
        DeviceTier.MID -> 32
        DeviceTier.HIGH -> 128
    },
    /** Parallel files (queue cap): LOW 2, MID 3, HIGH 4. */
    val parallelFiles: Int = when (tier) {
        DeviceTier.LOW -> 2
        DeviceTier.MID -> 3
        DeviceTier.HIGH -> 4
    },
    /** Pooled copy-buffer size: LOW 32 KiB, MID 64 KiB, HIGH 128 KiB. */
    val bufferSizeBytes: Int = when (tier) {
        DeviceTier.LOW -> 32 * 1024
        DeviceTier.MID -> 64 * 1024
        DeviceTier.HIGH -> 128 * 1024
    },
    /**
     * Progress-emit interval: LOW 1 Hz (1000 ms), MID 2 Hz (500 ms),
     * HIGH 4 Hz (250 ms — the top of the architecture's 2–4 Hz range,
     * pending reference-device calibration).
     */
    val progressTickIntervalMs: Long = when (tier) {
        DeviceTier.LOW -> 1_000L
        DeviceTier.MID -> 500L
        DeviceTier.HIGH -> 250L
    },
    /** Live browser tabs: LOW 2, MID 4, HIGH 8 (Phase 4 consumer). */
    val browserTabs: Int = when (tier) {
        DeviceTier.LOW -> 2
        DeviceTier.MID -> 4
        DeviceTier.HIGH -> 8
    },
    /** HLS parallel segments: LOW 3, MID 6, HIGH 8 (Phase 5 consumer). */
    val hlsParallelSegments: Int = when (tier) {
        DeviceTier.LOW -> 3
        DeviceTier.MID -> 6
        DeviceTier.HIGH -> 8
    },
    /**
     * Worker-dispatcher bound: parallel files × normal connection
     * ceiling (LOW 32, MID 96, HIGH 128). The dispatcher never runs
     * more segment workers than this, however many downloads run —
     * and HIGH's 128 keeps the 2.1 SC-003 128-connection proof intact.
     */
    val maxConcurrentWorkers: Int = parallelFiles * connectionsMax,
) {
    companion object {
        /**
         * Pure tier mapping, unit-testable without Android:
         * LOW when the device reports low-RAM, has ≤ 2 GiB RAM, or a small
         * memory class; HIGH only on ample RAM + cores + memory class.
         * Tier thresholds are Phase 2.13's calibration; Phase 1 only needs
         * the tier to exist and to select the checkpoint interval.
         *
         * FR-1309: when the signals are unavailable (zeroed — no
         * ActivityManager answer), the tier defaults to MID, never LOW:
         * a device we know nothing about must not be throttled as a
         * low-end one.
         */
        fun fromSignals(
            isLowRamDevice: Boolean,
            memoryClassMb: Int,
            totalRamBytes: Long,
            cpuCores: Int,
        ): DeviceProfile {
            if (memoryClassMb <= 0 || totalRamBytes <= 0L || cpuCores <= 0) {
                return forTier(DeviceTier.MID)
            }
            val twoGiB = 2L * 1024 * 1024 * 1024
            val sixGiB = 6L * 1024 * 1024 * 1024
            val tier = when {
                isLowRamDevice || totalRamBytes <= twoGiB || memoryClassMb <= 128 ->
                    DeviceTier.LOW
                totalRamBytes >= sixGiB && cpuCores >= 8 && memoryClassMb >= 256 ->
                    DeviceTier.HIGH
                else -> DeviceTier.MID
            }
            return forTier(tier)
        }

        /** A profile carrying exactly [tier]'s knob table. */
        fun forTier(tier: DeviceTier): DeviceProfile {
            val intervalMs = when (tier) {
                DeviceTier.LOW -> 3_000L
                DeviceTier.MID -> 2_000L
                DeviceTier.HIGH -> 1_000L
            }
            return DeviceProfile(tier, intervalMs)
        }
    }
}

interface DeviceProfileProvider {
    fun current(): StateFlow<DeviceProfile>
}

/** Fixed profile (tests / non-Android hosts). */
class FixedDeviceProfileProvider(profile: DeviceProfile) : DeviceProfileProvider {
    private val flow = MutableStateFlow(profile)
    override fun current(): StateFlow<DeviceProfile> = flow
}

package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier

/**
 * Effective per-file connection count (spec FR-017–FR-019, contract
 * `segment-planner.md`). Pure Kotlin, no Android / network / UI imports.
 *
 * Phase 2.13 (research Decision 2.13-1): the numbers live in the
 * [DeviceProfile] tier table — this object only applies the policy over
 * them. There is no second copy of the table here: the old `const`
 * values are gone, and the tier overload below delegates to the profile
 * overload via `DeviceProfile.forTier`. 2.1's proven numbers are the
 * table's starting values and do not change without measurement.
 *
 * Defaults: 8 per file (LOW 4). Normal ceiling 32 (LOW 16). With the
 * "many connections" advanced toggle: 128 HIGH / 32 MID / 16 LOW.
 * The tier cap always wins over the toggle.
 */
object ConnectionPolicy {
    /**
     * Effective per-file worker count.
     * requested == null -> tier default (8, LOW 4).
     * requested <= 0 -> clamped to 1 (never throws: the policy is the
     * user-input boundary — the debug-trigger field can supply 0/negative;
     * plan() still throws for requestedConnections < 1).
     * Ceiling: normal 32 (LOW 16); with manyConnections: 128 HIGH / 32 MID / 16 LOW.
     * Tier cap always wins over the toggle. Result is always >= 1.
     */
    fun effectiveConnections(
        requested: Int?,
        manyConnections: Boolean,
        profile: DeviceProfile,
    ): Int {
        val base = when {
            requested == null -> profile.connectionsDefault
            requested <= 0 -> 1
            else -> requested
        }
        val ceiling = if (manyConnections) profile.connectionsAdvancedMax else profile.connectionsMax
        return minOf(base, ceiling).coerceAtLeast(1)
    }

    /** Tier overload: the profile is exactly the tier's knob table. */
    fun effectiveConnections(
        requested: Int?,
        manyConnections: Boolean,
        tier: DeviceTier,
    ): Int = effectiveConnections(requested, manyConnections, DeviceProfile.forTier(tier))
}

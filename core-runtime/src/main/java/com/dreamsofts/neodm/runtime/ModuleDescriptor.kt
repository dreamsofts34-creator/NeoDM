package com.dreamsofts.neodm.runtime

/**
 * A module's identity + recovery policy (contracts/health.md, FR-039).
 * The policy is *declared* in Phase 1 and *enforced* by the Supervisor in
 * Phase 2.12 — nothing in this phase acts on it.
 */
data class ModuleDescriptor(
    /** e.g. `"core-engine"`. */
    val id: String,
    val dependsOn: List<String> = emptyList(),
    /** Engine = true. */
    val safeModeEligible: Boolean,
    /** Declared now, enforced in Phase 2.12. */
    val maxRestarts: Int = 3,
    /** Declared now, enforced in Phase 2.12. */
    val restartBackoffMs: Long = 1_000,
    /** Failures / 10 min → OPEN (Phase 2.12). */
    val breakerThreshold: Int = 3,
)

# Contract: Segment Planner (pure Kotlin)

**Feature**: `004-phase-2-1-segment-planner-parallel-workers` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Research**: `research.md` (§ Decision 1–2)

Pure Kotlin, `:core-engine`, no Android / network / UI imports. All
functions are deterministic and JVM-unit-testable.

## `SegmentPlanner`

```kotlin
package com.dreamsofts.neodm.engine

data class PlannedSegment(
    val segmentIndex: Int,   // 0..N-1
    val startByte: Long,     // inclusive
    val endByteExclusive: Long, // exclusive; last segment == totalBytes
) {
    val lengthBytes: Long get() = endByteExclusive - startByte
}

object SegmentPlanner {
    /** Minimum segment size, FR-009. */
    const val MIN_SEGMENT_BYTES: Long = 1L * 1024 * 1024
    /** Minimum file size that splits at all, FR-008 (= 2 × MIN_SEGMENT_BYTES). */
    const val MIN_SPLIT_BYTES: Long = 2L * 1024 * 1024

    /**
     * Builds the initial segment table, or returns emptyList() when the file
     * must stay single-stream: [totalBytes] < MIN_SPLIT_BYTES, or the
     * effective segment count is 1 (requestedConnections == 1, or the
     * 1 MiB floor caps it at 1). Never returns a 1-segment table.
     * Requires totalBytes > 0 and requestedConnections >= 1.
     * Effective segment count = min(requestedConnections, totalBytes / MIN_SEGMENT_BYTES),
     * always >= 2 when a table is returned. First N-1 segments are exactly
     * floor(totalBytes / N) bytes; the last takes the remainder.
     */
    fun plan(totalBytes: Long, requestedConnections: Int): List<PlannedSegment>

    /**
     * Coverage invariant for RANGE plans only: contiguous, non-overlapping,
     * covers [0, totalBytes) exactly once; every segment >= MIN_SEGMENT_BYTES.
     * Used by the randomized simulation tests after every step.
     * Scope (Repair round 2): this function validates RANGE tables, not the
     * STREAM decision. When [expectedStream] is true (the scenario's
     * effective connection count is 1, so plan() correctly returned
     * emptyList()), an empty list is VALID and a non-empty list is invalid.
     * When [expectedStream] is false, an empty list is valid only for
     * totalBytes < MIN_SPLIT_BYTES (the by-size STREAM case) and invalid
     * for totalBytes >= MIN_SPLIT_BYTES (a splittable file with no table
     * is a bug). Callers must pass the scenario's expectedStream; the
     * default (false) preserves the by-size rule for callers that only
     * test RANGE scenarios.
     */
    fun validate(
        segments: List<PlannedSegment>,
        totalBytes: Long,
        expectedStream: Boolean = false,
    ): Boolean
}
```

**Contract rules**:
- `plan` throws `IllegalArgumentException` for `totalBytes <= 0` or
  `requestedConnections < 1` (programmer error, never a server outcome).
- `plan` returns `emptyList()` — never a 1-segment table — when the file
  must not split; the caller treats that as STREAM mode.
- `validate` is scoped to RANGE plans (Repair round 2 — it cannot
  distinguish "missing table = bug" from "STREAM = valid" without the
  scenario's expected mode): `validate(empty, totalBytes, expectedStream = true)`
  is **true** and `validate(nonEmpty, totalBytes, expectedStream = true)` is
  **false**; with `expectedStream = false`, `validate` is false for an empty
  list when `totalBytes >= MIN_SPLIT_BYTES` (a splittable file with no table
  is a bug, not a valid state).
- `validate` is **true** for an empty list when `totalBytes < MIN_SPLIT_BYTES`
  (that is exactly the STREAM case `plan()` returns `emptyList()` for) — with
  either value of `expectedStream`, since the by-size STREAM case is valid
  in both modes.

## `ConnectionPolicy`

```kotlin
package com.dreamsofts.neodm.engine

object ConnectionPolicy {
    const val DEFAULT_CONNECTIONS: Int = 8
    const val DEFAULT_CONNECTIONS_LOW: Int = 4
    const val NORMAL_MAX_CONNECTIONS: Int = 32
    const val NORMAL_MAX_CONNECTIONS_LOW: Int = 16
    const val ADVANCED_MAX_CONNECTIONS_HIGH: Int = 128
    const val ADVANCED_MAX_CONNECTIONS_MID: Int = 32
    const val ADVANCED_MAX_CONNECTIONS_LOW: Int = 16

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
        tier: DeviceTier,
    ): Int
}
```

## `EngineSettings`

```kotlin
package com.dreamsofts.neodm.data

interface EngineSettings {
    /** Flow of the persisted "many connections" toggle; false when unset. */
    val manyConnections: Flow<Boolean>
    /** Persists the toggle; survives app restarts. */
    suspend fun setManyConnections(enabled: Boolean)
}
```

Backed by Preferences DataStore, key `"many_connections"`, file
`neodm_settings`. Hilt `@Singleton` from `DataModule`.

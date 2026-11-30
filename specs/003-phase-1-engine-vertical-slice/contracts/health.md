# Contract: Health + runtime skeleton (`:core-runtime`)

**Feature**: `003-phase-1-engine-vertical-slice` | **Spec**: FR-039–FR-042
| **Research**: `../research.md` Decision 16 | **Architecture**: §13.1, §14.1

Phase 1 **observes only** — no Supervisor restarts, no Doctor repair,
no Safe Mode (FR-041). This contract is the observation surface that
Phase 2.12 builds on.

## Interface (Kotlin, `:core-runtime`)

```kotlin
enum class Health { OK, DEGRADED, FAILED }

data class HealthReport(
    val moduleId: String,
    val health: Health,
    val reason: String?,
    val reportedAt: Long, // epoch ms
)

data class ModuleDescriptor(
    val id: String,                       // e.g. "core-engine"
    val dependsOn: List<String> = emptyList(),
    val safeModeEligible: Boolean,        // engine = true
    val maxRestarts: Int = 3,             // declared now, enforced in Phase 2.12
    val restartBackoffMs: Long = 1_000,
    val breakerThreshold: Int = 3,        // failures / 10 min → OPEN (Phase 2.12)
)

interface ModuleRegistry {
    fun register(descriptor: ModuleDescriptor)
    fun all(): List<ModuleDescriptor>
}

interface HealthBus {
    fun report(report: HealthReport)
    fun observe(): StateFlow<Map<String, HealthReport>>
    fun observe(moduleId: String): StateFlow<HealthReport?>
}

enum class DeviceTier { LOW, MID, HIGH }

data class DeviceProfile(
    val tier: DeviceTier,
    // Live signals (memory pressure, thermal, battery saver) are Phase 2.13.
    // Phase 1 needs the tier only — it selects the checkpoint interval.
    val checkpointIntervalMs: Long, // LOW 3000 / MID 2000 / HIGH 1000–2000
)

interface DeviceProfileProvider {
    fun current(): StateFlow<DeviceProfile>
}
```

## Behavioural contract

1. Every module registers its `ModuleDescriptor` at app start
   (`NeoDMApplication`); the engine's descriptor is registered before
   the first download can start (FR-040). An unregistered module
   reporting health is a bug — `HealthBus.report` for an unknown id is
   ignored and logged.
2. The engine reports `OK` while running normally and `FAILED` /
   `DEGRADED` + reason when a `.part` open, DB open, or worker
   exception occurs — and the app stays alive (FR-040, SC-008).
   Reporting health never throws.
3. `HealLog` (`heal_log` table, see `../data-model.md`) records health
   events with redaction (no URLs/tokens/cookies). Ring buffer, newest
   500 rows.
4. `FaultInjector` hooks exist **only in the `debug` source set**.
   Release builds contain no injector code (verified by a test that
   the release source set has no `FaultInjector` reference — or by
   inspection at review). The Phase 1 hooks: fail `.part` open, fail
   DB open, throw inside the worker. Each hook is what SC-008 drives.
5. The debug Health screen (FR-042) reads `HealthBus.observe()` and
   shows each registered module + tier. It is the only consumer of the
   bus in Phase 1 besides the engine itself.

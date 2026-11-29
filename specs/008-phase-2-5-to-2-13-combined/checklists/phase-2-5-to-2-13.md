# Checklist: Phase 2.5–2.13 Combined — Full Engine

**Purpose**: Track the combined spec's cross-cutting requirements through implementation
**Created**: 2026-11-27
**Feature**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md) | **Tasks**: [tasks.md](tasks.md)

## Scope boundaries (one combined spec, nine micro-phases)

- [ ] CHK001: No separate spec per micro-phase exists — `specs/008-phase-2-5-to-2-13-combined/` is the only spec dir for 2.5–2.13
- [ ] CHK002: 2.1–2.3 are not rebuilt; 2.4's verification folds into the combined gate (spec 007 stays the 2.4 authority)
- [ ] CHK003: The data cap / `WAITING_LIMIT` is not built anywhere in 2.5–2.13
- [ ] CHK004: No second host-history table, second refresh path, second speed limiter, or second supervisor exists
- [ ] CHK005: Torrent is excluded from the HTTP buckets (G-12) and the Phase 9 arbiter is recorded as the handoff
- [ ] CHK006: No silent background WebView refresh exists anywhere in the build

## Cross-micro-phase interactions

- [ ] CHK007: 2.5 throttle heartbeat feeds the stall watchdog (FR-510) — no false stalls, no weakened watchdog
- [ ] CHK008: Throttled segments are excluded from 2.6 `avgThroughput` (FR-514/FR-605)
- [ ] CHK009: 2.6's table is the one table 6.1 reuses (G-22) — no second table in the 6.1 handoff
- [ ] CHK010: 2.12 owns the corrupt-DB UI surfacing 2.3 did not build (FR-1209)
- [ ] CHK011: 2.12's heal-driven connection reduction emits no host-limit evidence and changes no learned limit (FR-603)
- [ ] CHK012: 2.11's `WAITING_NETWORK` is the state 2.12's heal matrix consumes for network loss
- [ ] CHK013: 2.8's T048 auto-start rule is enforced (recovery/boot never auto-start; FR-808/FR-810)
- [ ] CHK014: 2.7 defines the PUBLISHING-crash row states; 2.12's Doctor runs the resolution (FR-705)
- [ ] CHK015: 2.13 does not change 2.1's proven connection numbers without measurement (FR-1301)

## Workflow (owner decision 2026-11-27)

- [ ] CHK016: No per-micro-phase suite run, gate, or proof.md — compile checks only during the build
- [ ] CHK017: Tests are written first per story and compile-checked; execution waits for the combined gate
- [ ] CHK018: The combined gate's commands are listed in `quickstart.md` §2; gate logs go under `specs/008-.../logs/`, never `/tmp`
- [ ] CHK019: Test names attribute failures to their micro-phase (e.g. `SpeedLimiterHarnessTest` = 2.5)
- [ ] CHK020: No GitHub push and no CI run — the perf CI job (2.13) is defined as a file only

## Honesty rules

- [ ] CHK021: Every success criterion is proven in the combined gate or listed as an open on-device row — never claimed without evidence
- [ ] CHK022: `perf-budgets.md` marks every budget as target or measured — no target presented as a measurement
- [ ] CHK023: The 2.0 spike measurements are listed as open rows; the ladder takes the conservative branch where unmeasured
- [ ] CHK024: No credential value appears in Room, in any log, or in any error string (SC-9.3 / SC-10.2 / SC-12.5 greps)
- [ ] CHK025: "World's first most intelligent" and any other unverified superiority claim appears nowhere in user-facing copy

## Constitution

- [ ] CHK026: Android-only, native Kotlin; minSdk 29, targetSdk 36
- [ ] CHK027: New dependencies pass the license check (Commons Net 3.12.x, WorkManager — both Apache-2.0)
- [ ] CHK028: Room is the single source of truth; the journal snapshot is a rebuild source only
- [ ] CHK029: Statuses show only what the engine reports; no guessed stage
- [ ] CHK030: Zero visible defects is the standing bar for the one new screen (2.12 diagnostics)

## Notes

- Items are checked during the implement chunks and the combined gate; an unchecked item at gate time blocks the proof, not the build.

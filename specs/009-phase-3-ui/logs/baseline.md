# Baseline (Phase 3, T001)

- **Date:** 2026-11-27
- **Status:** NOT verified green by this lane — see below. The task's intent
  (confirm the tree builds before Phase 3 changes) is covered by the
  Phase 2 gate's final verification instead.

## What happened

The baseline compile (quickstart §2 command: `compileDebugKotlin` +
`compileDebugUnitTestKotlin` for `:feature-downloads`, `:app`,
`:automation`, `:core-engine`, `:core-data`, `:core-network`,
`:core-runtime`, plus `assembleDebug`) was attempted **twice** on the
untouched tree and killed both times by **concurrent lane builds on the
shared sandbox**, not by a code error:

1. First attempt (~19:00 UTC): the exec call was interrupted by a service
   restart mid-build; the log ends at `:build-logic` tasks.
2. Second attempt (~19:02 UTC): died silently right after the
   `:build-logic` tasks (EXIT=1, no error in the log). A concurrent
   `run-build.sh` from another lane (`:feature-browser:compileDebugKotlin`,
   started 19:03 UTC) was running: its step 4c (`./gradlew --stop`) kills
   the shared daemon and its rsync `--delete` replaces the sandbox copy
   mid-build. Log: `logs/baseline-compile.log`.

Per the task brief ("wait 2–5 min and retry that compile once — do not
spam retries"), no further baseline retries were made.

## What stands in place of the baseline

- The Phase 2 follow-up verification is complete (proof §12: 60/65,
  compiles green) — the last green proof of the pre-Phase-3 tree.
- By the time a third attempt could run, the real tree had already been
  edited by the parallel Phase 3/4 lanes (MIGRATION_3_4, QueuePromotion,
  SchedulerEngine, the browser module), so an "untouched tree" baseline
  no longer exists to measure.
- The Chunk 1 compile (after T004–T011) is the first green check on the
  merged tree; any failure there is triaged as a merge issue, not a
  baseline regression.

## Lesson recorded

With five lanes sharing one sandbox, a baseline compile needs a quiet
window that does not exist during parallel Phase B. Future phases should
take the baseline BEFORE the parallel lanes start, or accept the gate's
last green run as the baseline.

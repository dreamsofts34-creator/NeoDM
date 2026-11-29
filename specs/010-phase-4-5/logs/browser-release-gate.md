# Browser release gate — flag-flip decision rule (T148, FR-482)

## The rule

The browser ships behind the `browser_enabled` feature flag
(default OFF, FR-479) until the release gate passes. The gate
(FR-480) runs three legs as one gate, on-device (Phase 8.2):

1. **Web-compat suite** — FR-454, `logs/web-compat-checklist.md`
   (top ~50 sites + video + OAuth + upload/payment/PDF).
2. **Perf** — tab-switch, scroll, memory against the 2.13 budgets.
3. **Chaos** — renderer-gone ×N, browser-process kill.

The runner + committed pass/fail table shape is
`feature-browser/src/test/java/com/dreamsofts/neodm/browser/ReleaseGateTest.kt`
(T145). A leg with zero items is INCOMPLETE, never a pass.

**Flip rule (FR-481):** any gate failure keeps the flag OFF and
names the failing item in the gate log; the flag flips only on a
full pass — all three legs green, no failing items. The flip is a
deliberate, recorded decision (FR-482): the gate report is
committed under `specs/010-phase-4-5/logs/`, this file records the
decision (date, gate report, who flipped it), and only then is
`setBrowserEnabled(true)` called. No silent flips, no flips from a
partial pass, no flips from the JVM/harness gate — the JVM gate
only checks the runner + table shape.

## Current state (Phase 5 gate, 2026-11-28)

- **Flag: OFF.** The on-device release gate has NOT run (it runs
  in Phase 8.2). Nothing in this gate flips it.
- **Failing items named by this gate:** none for the release gate
  itself — the JVM/harness gate is a different gate. Its own
  failures are recorded in `specs/010-phase-4-5/proof.md`, not
  here. The release gate's failing-items list is empty until the
  on-device run fills it.
- **Decision:** no flip. Recorded here so the OFF state is
  deliberate, not forgotten.

## Flip log

| Date | Gate report | Decision | By |
|------|-------------|----------|----|
| 2026-11-28 | (on-device gate not run) | NO FLIP — flag stays OFF | Phase 5 gate |

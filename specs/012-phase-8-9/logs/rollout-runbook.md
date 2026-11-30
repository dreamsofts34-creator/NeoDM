# Rollout Runbook — NeoDM (spec 012, US-8.11, T026)

Staged rollout through Google Play + rollback. The release train is
Alpha → v1.0 → v1.1 → v1.2 → v2 (torrent). This runbook is the procedure
for every release; the per-release percentages and dates are filled in
at the release gate.

## Staged percentages

| Stage | Cohort | Hold |
|---|---|---|
| 1 — Internal | Dreamsofts testers only | Until the internal cohort reports no blocking issue |
| 2 — Closed (Alpha) | Closed-test track, 14-day clock | 14 days (plan §8.3 — needs the owner's Play account decision, OQ-1) |
| 3 — 10% | 10% of production | 48 h, crash-free sessions watched |
| 4 — 50% | 50% of production | 48 h, crash-free sessions watched |
| 5 — 100% | Full production | — |

A stage advances only when the crash-free-sessions number (below) is
at or above the threshold AND no blocking issue is open. Never skip a
stage to "catch up" — a skipped stage is a skipped safety check.

## Stop threshold — 99.0% crash-free sessions (FR-830)

- **Threshold:** the rollout STOPS when crash-free sessions fall below
  **99.0%** on the rollout cohort.
- **Source:** Google Play vitals (Android vitals → Crashes and ANRs).
  The number is quoted from Play vitals, never estimated (FR-832).
- **Who watches:** the release owner (Ali / Dreamsofts) watches vitals
  at every stage hold; the number is recorded per stage in the release
  notes.
- **Who stops:** the release owner halts the rollout in Play Console
  (Release → Halt rollout). Anyone on the team who sees the number
  below threshold raises it immediately — stopping is never "someone
  else's job".

## Pre-rollout gate (T027 — wired here, owned by the readiness checklist T035)

Before ANY rollout stage starts, on the release build:

1. **Safe Mode works** — trigger Safe Mode on the release build;
   only `safeModeEligible` modules run, the banner shows.
2. **Diagnostics export works** — export diagnostics from the release
   build and confirm the file is produced and readable.
3. **Release build run on the reference device** — downloads, resume,
   publish end-to-end (SC-8.10).

These three are checklist items in the readiness checklist (T035);
a red item there blocks the rollout, not just the release. The gate
runs them; this runbook does not re-run them — it requires their pass.

## Rollback steps

1. **Halt the rollout** in Play Console (stops new users getting the
   build; users already on it stay on it).
2. **Assess:** read the crash record (Play vitals) + the diagnostics
   exports from affected users. Name the defect, its scope, and
   whether it is data-loss, a crash loop, or a functional regression.
3. **Decide — fix or revert:**
   - **Fix forward** if the defect is small, the fix is verified on
     the reference device, and the fixed build passes the readiness
     checklist again. The fixed build restarts at stage 1.
   - **Revert** if the defect is data-loss, a crash loop, or the fix
     is not verifiable the same day: promote the previous production
     build (previous versionCode) to 100% in Play Console. A revert
     never needs a new versionCode — Play accepts the previous build.
4. **Record:** the halt, the defect, the decision (fix/revert), and
   the build numbers, in the release notes + the known-issues list
   (T036). A rollback without a record is a rollback that will be
   repeated.

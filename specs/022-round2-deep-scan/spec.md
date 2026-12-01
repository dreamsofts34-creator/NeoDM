# Spec 022 — Deep analysis round 2 (different methods)

Owner order (2026-12-01 13:48 PKT): after the spec 020 fixes land, run a SECOND deep-analysis round using DIFFERENT methods from round 1, fix what it finds, then build the APK (Beta.4).

Round 1 (spec 021) methods — DO NOT repeat these as the primary method: manual code reading, Chrome web research, Fulguris source comparison. Round 1 found 35 findings (5 P0, 13 P1, 14 P2, 3 P3).

## Round 2 methods (all four, in order)
1. **Static analysis** — Android Lint + detekt on the browser modules (`:app` browser UI, `:fulguris-core`, `:feature-browser`). Automated: real code defects (leaks, wrong API use, missing null-safety, unused/dead code, performance). Record each finding with the lint rule + file + line.
2. **Behavioral test sweep** — Robolectric tests that DRIVE each browser flow end-to-end (navigation, tabs, omnibox, downloads, find, history, bookmarks, incognito, error pages, long-press, site info) and record what FAILS. Dynamic proof, not reading. New tests live in the test tree; the sweep result is a pass/fail table per flow.
3. **Edge-state review** — states round 1 did not systematically cover: rotation / config change, process death + restore, low memory, offline / slow network, permission denied, empty history/bookmarks, first-run (no data). For each state, what breaks or looks wrong?
4. **Round 1 verification** — re-check each of the 35 round-1 findings against the FIXED code (spec 020 landed): still present / already fixed / false positive. Do not re-list fixed ones; carry the still-present ones (especially Wave 1 P0) into the round 2 fix list.

## This lane: scan, then fix, in one pass
Runs ONLY after the spec 021 fixes land AND the gate is final + CI is green (owner order 2026-12-01 13:50 PKT: fix the 35 spec 021 bugs first, gate final + CI green, THEN round 2). It scans the fixed, CI-green code, so there is no file conflict with the spec 020 / spec 021 fix lanes. The lane runs all four methods, writes the findings into this spec, fixes them in one batch, and proves the fixes with delta tests. The Beta.4 build (R2-F3) is parent-run, not this lane's.

## Verification
- Delta tests only (owner rule). New tests for the behavioral sweep stay in the tree.
- `:fulguris-core` + `:feature-browser` + `:app` green on the changed surfaces, verified from JUnit XMLs on disk. Lint/detekt reports on disk. Do NOT re-run unchanged suites.
- The phone is the proof (owner's Poco M3) — Beta.4, parent-run.

# Spec 022 — tasks (deep analysis round 2)

Status key: [ ] open / [x] done. Nothing is VERIFIED until the owner confirms it on his Poco M3.

## Round 2 scan (four different methods — run after spec 020 lands)
- [ ] R2-1 Static analysis: Android Lint + detekt on the browser modules; record each finding (rule + file + line).
- [ ] R2-2 Behavioral test sweep: Robolectric tests driving each browser flow; pass/fail table per flow.
- [ ] R2-3 Edge-state review: rotation, process death, low memory, offline/slow network, permission denied, empty states, first-run.
- [ ] R2-4 Round 1 verification: re-check all 35 spec 021 findings against the fixed code (still present / fixed / false positive).

## Round 2 fixes (one batch)
- [ ] R2-F1 Fix the round 2 findings (grouped by method, in fix order) + still-present spec 021 Wave 1 (P0) items.
- [ ] R2-F2 Delta tests green on the changed surfaces (`:fulguris-core` + `:feature-browser` + `:app`, JUnit XMLs on disk) + lint/detekt clean on the changed files. Do NOT re-run unchanged suites.
- [ ] R2-F3 Beta.4 build on the VPS for the owner's Poco M3 (parent-run; the phone is the proof).

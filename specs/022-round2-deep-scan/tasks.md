# Spec 022 — tasks (deep analysis round 2)

Status key: [ ] open / [x] done. Nothing is VERIFIED until the owner confirms it on his Poco M3.

## Round 2 scan (four different methods — run after spec 020 lands)
- [x] R2-1 Static analysis: Android Lint + detekt on the browser modules; record each finding (rule + file + line).
- [x] R2-2 Behavioral test sweep: Robolectric tests driving each browser flow; pass/fail table per flow.
- [x] R2-3 Edge-state review: rotation, process death, low memory, offline/slow network, permission denied, empty states, first-run.
- [x] R2-4 Round 1 verification: re-check all 35 spec 021 findings against the fixed code (still present / fixed / false positive).

## Round 2 fixes (one batch)
- [x] R2-F1 Fix the round 2 findings (grouped by method, in fix order) + still-present spec 021 Wave 1 (P0) items. DONE 2026-12-02 — all R2-1/R2-2/R2-4 findings + R2-3 E-1–E-5, plus R2-F1b (D1, L2) from the late R2-3 full table; deferred with cause in spec.md: D2, D4, D5, L1, L3, O1, P-2, P-3 (each needs a design/spec, not a one-liner). C-01 still blocked on the owner asset (out of scope).
- [x] R2-F2 Delta tests green on the changed surfaces (`:fulguris-core` + `:feature-browser` + `:app`, JUnit XMLs on disk) + lint/detekt clean on the changed files. Do NOT re-run unchanged suites. DONE 2026-12-02 — :feature-browser 136/0, :fulguris-core 54/0, :core-engine EngineTest 12/0, :app 20/0 (Batch A) + 3/3 (EdgeState) + 29/0 (Handoff, incl. L2) + 37/0 (NeoState) + 10/0 (TabStore) + 1/1 (HostEdge); lint :app 0 errors, :feature-browser 0 errors, :fulguris-core 10 pre-existing ThreadConstraint errors (present at CI-green, abortOnError=false) + 49 warnings; detekt actionable rules all zero on the 19 changed files. Logs in ~/workspace/r22-f2-*.log + detekt-report-f2c.txt.
- [x] R2-F3 Beta.4 build on the VPS for the owner's Poco M3 (parent-run; the phone is the proof). DONE 2026-12-02 09:48 PKT — APK neodm-beta-1.0.0-beta.4-webview.apk, 24,789,951 bytes, md5 df1db48a076516e36174d901e81c312f, v2 signature TRUE, versionCode 1000006, versionName 1.0.0-beta.4, ABIs arm64-v8a + armeabi-v7a, dev-signed.

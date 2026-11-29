# Baseline compile — lane 4A setup (T001)

**Date**: 2026-11-27 (Phase B, lane 4A). **Command** (quickstart §1):
`run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin
:core-network:compileDebugKotlin :core-runtime:compileDebugKotlin
:feature-browser:compileDebugKotlin :feature-extractor:compileDebugKotlin
:app:compileDebugKotlin assembleDebug` (truststore refreshed first).

**Result**: BUILD SUCCESSFUL in 1m (376 actionable tasks: 5 executed,
8 from cache, 363 up-to-date). Full log: `baseline-compile.log`.

**Scope note**: the sandbox rsync ran at script start, before any lane 4A
file was written — the log contains zero mentions of `BrowserEngine` /
`FakeExtractor` and the feature modules' tasks are UP-TO-DATE. This is a
clean pre-4A baseline: the Phase 2 follow-up verification tree (proof
§12: 60/65, 5 remaining failures — none blocking this lane's GO) compiles
and assembles green.

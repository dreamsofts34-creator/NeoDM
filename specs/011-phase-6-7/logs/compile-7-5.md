# Compile gate — Chunk 7, story 7.5 pairing (T067)

**Result: BUILD SUCCESSFUL in 5m 55s** (attempt 3, 02:50–02:56 UTC
2026-11-29). Raw log: `logs/compile-7-5-attempt3.log`
(`LANE7B_GATE_ATTEMPT3_EXIT:0`). Zero `e:` lines.

Task set (same as 7A's T052/T061 gates):
`sandbox/run-build-lane7b.sh assembleDebug :mcp:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin`

## Attempts

| Attempt | Result | Cause |
|---|---|---|
| 1 (00:30–00:50 UTC) | FAILED | Gradle daemon OOM-killed at `:app:mergeExtDexDebug` — ran concurrently with 7A attempt 7 (launched 4 min after my last cell check). Zero `e:` lines; `:mcp`/`:app` main compiles passed, reached dex merge. |
| 2 (02:39–02:47 UTC) | FAILED in 8m 23s | D8 `OutOfMemoryError: GC overhead limit exceeded` at `:app:mergeExtDexDebug` (log lines 224/279). Ran ALONE — heap size, not contention. |
| 3 (02:50–02:56 UTC) | **BUILD SUCCESSFUL in 5m 55s** | Daemon heap raised 1280m → 2048m in `sandbox/run-build-lane7b.sh` only (the script's own documented solo-build size). |

## What this build proves (7.5)

- `:mcp:compileDebugKotlin` (UP-TO-DATE — proven in attempts 1–2):
  `PairingManager.kt` (T064+T066) compiles.
- `:app:compileDebugKotlin`: `MuseConnectScreen.kt` (T065),
  `MainActivity.kt` wiring, `SettingsScreen.kt` row,
  `DownloadsNav.kt` `MuseConnect` destination all compile.
- `:mcp:compileDebugUnitTestKotlin` (executed): `PairingTest.kt`
  (T062, 14 tests) compiles.
- `:app:compileDebugUnitTestKotlin` (executed):
  `MuseConnectScreenTest.kt` (T063, 5 tests) compiles — after the
  two fixes from Lane 6's gate (rule passed into the non-inner
  `Harness`; `waitUntil` no longer calls the suspend
  `pairedDevices()`).
- `:app:assembleDebug`: APK built —
  `sandbox-test-7b/app/build/outputs/apk/debug/app-debug.apk`,
  **104,378,345 bytes** (02:54 UTC).

## ZXing licence (T003 requirement)

Verified from the resolved POM in my Gradle home
(`gradle-home-7b/caches/modules-2/files-2.1/com.google.zxing/core/3.5.4/…/core-3.5.4.pom`):
**Apache License, Version 2.0**
(`http://www.apache.org/licenses/LICENSE-2.0`) — matches
`logs/qr-license-check.md`. `core` only, no `javase`.

## Non-blocking warnings (follow-up cleanup, not failures)

- `MuseConnectScreen.kt:79` — `LocalClipboardManager` deprecated;
  use `LocalClipboard` (suspend API).
- `MuseConnectScreenTest.kt:39` — `createComposeRule` deprecated;
  use the `v2` API (`StandardTestDispatcher`).

## Cross-lane note

7A attempt 9 (01:15 UTC) went BUILD SUCCESSFUL on the same task
set and tree — including 7A's one-line fix to my two `:mcp`
test files (`import kotlinx.serialization.json.add` — the
`add(Long)` overload is an extension function that must be
imported). My test logic is untouched. This gate is my own
independent proof on my own lane script + Gradle home.

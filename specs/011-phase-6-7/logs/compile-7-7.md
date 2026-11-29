# Compile gate — Chunk 7, stories 7.7 permissions + 7.8 audit (T075)

**Result: BUILD SUCCESSFUL in 5m 55s** (same build as the T067
gate — one build proves both chunks). Raw log:
`logs/compile-7-5-attempt3.log` (`LANE7B_GATE_ATTEMPT3_EXIT:0`).
Zero `e:` lines.

Task set (same as 7A's T052/T061 gates):
`sandbox/run-build-lane7b.sh assembleDebug :mcp:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin`

## Attempts

Same three attempts as `logs/compile-7-5.md`: attempt 1 daemon
OOM-killed (concurrent with 7A attempt 7), attempt 2 D8
`OutOfMemoryError: GC overhead limit exceeded` at
`:app:mergeExtDexDebug`, attempt 3 green after the daemon heap
was raised 1280m → 2048m in `sandbox/run-build-lane7b.sh` only.

## What this build proves (7.7 / 7.8)

- `:mcp:compileDebugKotlin`: `SettingsPermissionGate.kt` (T071)
  and `RoomAuditLogger.kt` (T073) compile; the `McpModule`
  bindings (`providePermissionGate`,
  `provideRoomAuditLogger` + `provideAuditLogger` delegate)
  resolve — Hilt codegen (KSP) ran clean, so a missing binding
  would have failed here.
- `:app:compileDebugKotlin`: `AuditLogScreen.kt` (T074),
  `MainActivity.kt` audit wiring, `SettingsScreen.kt` audit-log
  row, `DownloadsNav.kt` `AuditLog` destination, and the
  `AiAccessSettingsSection` (T072) in `NiaSettings.kt` all compile.
- `:mcp:compileDebugUnitTestKotlin` (executed):
  `McpPermissionsTest.kt` (T068, 7 tests) and `McpAuditTest.kt`
  (T069, 8 tests) compile.
- `:app:assembleDebug`: APK built, 104,378,345 bytes (see
  `logs/compile-7-5.md`).

## Notes

- **Runtime injection is NOT proven by this gate** (compile +
  Hilt codegen only): `MainActivity`'s `RoomAuditLogger` /
  `AuditLogDao` fields and the `McpModule` singleton wiring are
  proven at runtime in the combined Phase 6–7 gate, like every
  other Hilt injection in the project.
- **Manifest (T074, D-6):** `android:allowBackup="false"` was
  already set — no manifest edit; asserted by the T069 test,
  which reads the real manifest file.
- **Pen-test checklist (T070):** `logs/pen-test-checklist.md` —
  manual run in the combined gate, not here.

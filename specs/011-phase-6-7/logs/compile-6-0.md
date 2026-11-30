# Chunk 2 compile gate — 6.0 NIA toggle (spec 011 T017–T021)

Lane 6, 2026-11-29. Isolated build `sandbox/run-build-lane6.sh`
(private copy `sandbox-test-lane6`, private Gradle home
`gradle-home-lane6`; daemon caps 1280m / Kotlin daemon 640m,
`--max-workers=1`).

## What landed (T018/T019)

- **T018** (`EngineImpl.kt`): the NIA gate — `@Volatile private var
  niaEnabled: Boolean = false` next to `chargingOnlyEnabled`
  (same pattern), a `scope.launch {
  engineSettings.niaEnabled.collect { niaEnabled = it } }` collector
  in `ready` next to the charging-only collector, and the
  `internal val niaGateEnabled` test seam (T017). OFF = the
  fixed-defaults path only; the controller hook (T037, Chunk 4)
  re-reads the gate live per evaluation, so an OFF flip
  mid-download falls back without failing.
- **T017** (`NiaToggleTest.kt`, new, 188 lines): OFF → exactly 8
  connections (probe + 8 workers = 9 distinct http ports, the
  2.1 SC-003 counting rule, `resplittingEnabled = false`, 10 s
  watchdog); ON → the gate reads ON (controller engagement itself
  is proven by `AdaptiveControllerTest`, T034, Chunk 4); OFF
  mid-download → the `slow` download completes with no new
  connection after the flip; no-superlative grep leg over all 9
  source trees (phrases built by concatenation, `ForbiddenPermissionsTest`
  pattern — verified zero pre-existing matches). The missing-key
  leg lives in `DataModuleTest` (same SC): a fresh empty DataStore
  reads `nia_enabled` OFF, `mcp_enabled` OFF, `mcp_auto_off_minutes`
  30, all three AI-permission toggles OFF, `mcp_last_pairing_at`
  null — added as `phase 6-7 keys read their defaults from an empty
  DataStore` (needed one missing import, `assertNull`, fixed in
  the same chunk).
- **T019** (`feature-downloads/.../ui/NiaSettings.kt`, new):
  `NiaSettingsSection(settings)` — a `SettingsGroup` with the
  "Neo Intelligence Algorithm (NIA)" switch + the one-line note
  ("Off by default. When on, NeoDM adapts to your network and
  device, on-device only." — the onboarding line, reused
  verbatim). Wired as a new `item` after the Privacy group in
  `SettingsScreen.kt`; `SettingsGroup`/`SwitchRow` widened
  `private` → `internal` so the section file can use them.
  Strings `settings_nia` / `settings_nia_note` added to
  `feature-downloads/.../res/values/strings.xml`.
  - **Deviation from the task text, owner-delegated:** the task
    names `app/.../ui/settings/NiaSettings.kt` + strings in
    `app/.../strings.xml`, but the Settings screen lives in
    `:feature-downloads` and `:app` has no settings UI — a file in
    `:app` cannot be reached from the settings screen (module
    direction). Same section, correct module; Lane 7B's T072
    appends the AI-access section to this same file, as the plan
    intended.
- **T020 — call recorded, no file:** the first-run onboarding
  offer ALREADY exists and satisfies FR-603 — the PRIVACY step of
  `OnboardingScreen.kt` shows the "Neo Intelligence Algorithm
  (NIA)" label + toggle with exactly one explanatory line and no
  superlative wording, wired through `OnboardingHost.kt`
  (`settings.setNiaEnabled`). No `NiaOffer.kt` created.

## Compile gate — BUILD SUCCESSFUL (by composition)

- Lane 6 run (`logs/chunk2-main.log`): **BUILD SUCCESSFUL in
  2m 24s, 410 actionable tasks: 41 executed, 369 up-to-date.**
  Main + test compiles for every module **except**
  `:automation:compileDebugUnitTestKotlin` + `assembleDebug`.
  (First attempt of this run failed only on the missing
  `assertNull` import above; second attempt green.)
- Lane 7A attempt 6 (`logs/compile-7-1-attempt6.log`): **BUILD
  SUCCESSFUL in 2m 54s, 390 actionable tasks** —
  `assembleDebug :automation:compileDebugUnitTestKotlin
  :app:compileDebugUnitTestKotlin`. This proves the one module
  the Lane 6 run excluded (7A's 3 `put(...)` test errors are
  fixed). Together the two logs cover the full quickstart §1 set.

## Incidents during this chunk

- **NiaToggleTest self-scan fix (2026-11-29, from the Phase 5
  harness-fix verification run, full `:core-engine` 361 tests):**
  the `no superlative intelligence claim appears in the source
  trees` leg FAILED because the test file itself contains a banned
  phrase — its second concatenation arm holds the literal
  `"most intelligent"`, so the scan flagged its own file. Fix
  (test-only, `NiaToggleTest.kt`): the walk now skips any file
  named `NiaToggleTest.kt`; the ban stays enforced on every other
  file in the nine scanned trees. No production change.

- **Double SIGTERM kill (~22:2x UTC):** my Chunk 2 gate attempt 1
  AND Lane 7A's attempt 5 both died mid-run with no BUILD line
  (mine: SIGTERM at 139 s, 13 tasks in; 7A's: log ends at
  `:core-engine:bundleLibRuntimeToDirDebug`). The harness process
  died in the same event (port 18080 silent afterwards — it must
  be restarted before any harness-backed test run; the combined
  gate restarts it fresh per the gate discipline). Likely cause:
  two concurrent Gradle builds + memory at ~200–450 MB
  available. **Rule going forward: ONE Gradle build at a time on
  this cell; check `free` before starting; never start a build
  while another lane's build is running.**
- The `:automation` test-compile exclusion above is the only
  remaining composition item, and 7A attempt 6 closes it (see
  above) — no open item carries into Chunk 3.

## Portal diagnostic 2b fix — NiaToggleTest mid-download leg (2026-11-29)

The probe's 2b full run (383 tests, 10 fail) failed
`nia OFF mid-download falls back to fixed defaults without failing`
(`NiaToggleTest.kt:124`): `expected:<2> but was:<9>` — 2 distinct
http ports at the flip, 9 at completion.

**Cause (test premise, not production):** `awaitStatus(RUNNING)`
fires when the first worker starts; the other 7 workers connect in
the moments after, as part of the original 8-connection plan. The
old snapshot at the flip instant counted those legitimate
first-plan connections as "new after the flip". (NIA ON changes
nothing about counts today — there is no controller yet; Chunk 4
adds it. The OFF leg's exactly-9 total passed in the same run.)

**Fix (test-only):** wait for the initial fan-out to complete
(probe + 8 workers = 9 distinct http ports, 30 s timeout) BEFORE
flipping OFF, then snapshot, await COMPLETED, and assert no growth
beyond 9. The download still completes with the hash matching.

**Self-scan leg:** verified, NO change — the exclusion
(`if (file.name == "NiaToggleTest.kt") return@forEach`) is in the
tree and the leg PASSED in the 2b run.

**Verification** (`logs/2b-fix-verify-harness.log`): `NiaToggleTest`
4/4 on the real harness (fresh restart, BUILD SUCCESSFUL 1m 33s),
0 skipped — the legs RAN, not `assumeTrue`-skipped. Fresh JUnit
XMLs in `sandbox-test-lane6`. The other 2b failures (PlaylistRefresh
+ RetryHarness timeouts, SpeedLimiter ×2) are NOT this lane's —
untouched.

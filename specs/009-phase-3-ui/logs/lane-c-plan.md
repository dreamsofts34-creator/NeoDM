# Lane C plan — Phase 3, stories 3.5 onwards (T040–T106)

**Lane**: C (stories 3.5 → 3.14). **Owner order**: 5am PKT 2026-11-28 deadline for Phase 3 + Phase 4; full team in parallel, fast — nothing missed, no gaps.
**Phase A status**: READ-ONLY prep. No production/test code written. This plan is the Phase A deliverable. Phase B starts only on the parent's GO signal.
**Workflow**: per-story chunks, compile checks only (`compileDebugKotlin` + `compileDebugUnitTestKotlin` + `assembleDebug` via `sandbox/run-build.sh`; see `quickstart.md` §2). NO test execution per chunk; tests written as part of building, executed once in the combined Phase 3 gate. No GitHub/CI. Do NOT edit spec/plan/research/contracts/proof/PHASES.md/MEMORY.md.

## 0. Scope (mine: 69 tasks, T040–T106)

| Micro-phase | Tasks | Stories | FRs |
|---|---|---|---|
| 3.5 Scheduler | T040–T046 (7) | 3.5.1–3.5.3 | FR-3.5-01–08 |
| 3.6 Settings + per-download options | T047–T054 (8) | 3.6.1–3.6.3 | FR-3.6-01–10 |
| 3.7 Full speed when away | T055–T057 (3) | 3.7.1 | FR-3.7-01–03 |
| 3.8 Batch + bulk + commands | T058–T063 (6) | 3.8.1–3.8.3 | FR-3.8-01–09 |
| 3.9 Onboarding + Help + Diagnostics | T064–T068, T067a, T068a (7) | 3.9.1–3.9.3 | FR-3.9-01–06 |
| 3.10 History + storage | T069–T073 (5) | 3.10.1–3.10.2 | FR-3.10-01–06 |
| 3.11 Post-processing + preview | T074–T079 (6) | 3.11.1–3.11.2 | FR-3.11-01–06 |
| 3.12 Quick-access | T080–T084 (5) | 3.12.1–3.12.2 | FR-3.12-01–06 |
| 3.13 Personalization/a11y/privacy | T085–T093 (9) | 3.13.1–3.13.3 | FR-3.13-01–10 |
| 3.14 Power features | T094–T106 (13) | 3.14.1–3.14.5 | FR-3.14-01–15 |

T107–T110 (combined-gate readiness: quickstart check, test inventory, on-device rows, handoffs) are SHARED, not lane-owned — done jointly after all lanes' build work, before the gate.

**Not mine**: lane A owns Setup (T001–T003) + Foundational (T004–T011) + 3.1 (T012–T018) + 3.2 (T019–T024); lane B owns 3.3 (T025–T032) + 3.4 (T033–T039).

## 1. Cross-lane prerequisites (must be compiled before my chunks start)

These are lane A/B artifacts; my stories build against their spec contracts. Phase B must not start my chunks until they compile (parent coordinates the GO):

- **T007 migration v3→v4** (lane A): tables `queues`, `categories`, `site_rules`, `download_mirrors`, `download_tags`, `downloads_fts`; `downloads` columns `incognito`, `sequential`, `requiresCharging`, `minBatteryPct`, `requiresVpn`, `conflictPolicy`; `queueId` NULL backfilled to Main; seeds Main/Sync + six categories. My stories consume all of these — T044 (cap columns on `queues`), T070 (FTS), T079 (`sequential`), T093 (`incognito`), T095/T102 (`conflictPolicy`, `site_rules`), T100 (`download_mirrors`), T103 (`requiresCharging`/`minBatteryPct`/`requiresVpn`) all fail to compile without T007.
- **T008 EngineSettings keys** (lane A): `theme_mode`, `lite_mode`, `nia_enabled`, `analytics_opt_in`, `crash_reporting_opt_in`, `app_lock_enabled`, `hide_filenames_on_lockscreen`, `auto_delete_*`, `conflict_policy`, `bandwidth_profiles_*`, `night_*`, `doh_*`. I only READ them via Flows/setters — I do NOT append keys to `EngineSettings.kt`.
- **T006 DownloadCommands** (lane A, `:automation`): `list/add/pause/resume/remove/startQueue/stopQueue`; `startQueue`/`stopQueue` implemented via queue promotion control (contracts §8.2 — no engine method exists). My consumers: T061 (bulk actions), T063 (migration audit), T083 (tile), T084 (shortcuts deep-link into flows that call it).
- **T004 DownloadsNav + T005 token bottom nav** (lane A): my screens register as destinations/routes through these; I do not rewrite navigation.
- **T002 Robolectric pin** (lane A Setup): my Robolectric UI tests compile only after the version is pinned in the catalog.
- **Lane B screens I append to**: `AddDownloadSheet.kt` (T013/T014/T016 → my T054 per-download options), `DownloadsListScreen.kt` (T020/T030/T032 → my T061 bulk actions), `QueueScreen.kt` (T035/T037 → my T095 reads queue state; PowerScreen is separate), `EngineImpl.kt`/`QueuePromotion.kt` (T034/T039 → my T044 cap park, T100 mirror wiring, T095 promotion changes). Sequence my appends AFTER lane B's chunks for those files compile.

## 2. Chunk order inside my lane (dependency order)

`3.5 → 3.6 → 3.7 → 3.8 (incl. T063) → 3.9 → 3.10 → 3.11 → 3.12 → 3.13 → 3.14`

Per tasks.md Dependencies: T063 (migrate all UI writes to `DownloadCommands`) runs after 3.1–3.7 are built and before 3.9 starts — so T063 is my 3.8 chunk's last step. 3.14 runs last (consumes the 3.6 store, the 2.12 mirror hook, the 2.11 policy engine). Within each story: test file first (compile-checked only), then implementation. Check off MY tasks in tasks.md only after compile green for that chunk.

## 3. Per-story implementation plan

### 3.5 Scheduler — T040–T046

**Contracts**: §5 (window = permission, never an exact-minute promise; scheduler drives `WorkChunkHost`/`ExactAlarmHost` only, never the engine; window close checkpoints + pauses; cap accounting in the checkpoint transaction; exact-alarm rung only with grant).

**Verified groundwork (read 2026-11-27)**:
- `WorkChunkHost.scheduleChunk(ids) / cancelChunk() / rescheduleAfterBoot()` exist (`app/.../execution/WorkChunkHost.kt`); `ExactAlarmHost` = `AlarmSource` (`canScheduleExactAlarms() / setExact(triggerAtMs) / cancel()`).
- `WAITING_LIMIT`: ONLY the enum value (`DownloadStatus.kt`) + the state-machine transition row (`WAITING_LIMIT → RUNNING/PAUSED/CANCELLED/FAILED`, `DownloadStateMachine.kt:54`) exist — **no code assigns it today** (grep, excluding the state machine, finds no other reference). T044 must ADD the entry path (cap spent → park rows). The state-machine header comment claiming WAITING_LIMIT "have been entered since Phase 2.11" is wrong per that grep — verify and correct the comment inside T044; do not trust it.
- Queue row schedule/cap columns arrive with T007 (`scheduleEnabled`, `scheduleStartMinutes/StopMinutes`, `scheduleDays`, `scheduleOnceDate`, `capEnabled`, `capBytes`, `capHours`, `capPeriodStartMs`, `capBytesUsed`).

**Files**:
- NEW `feature-downloads/.../SchedulerEngine.kt` — pure `nextWindowStart(queue, now)`, `isWindowOpen(queue, now)`, `capSpent(queue, now)` over queue rows + clock; no engine call (T041).
- NEW `feature-downloads/.../ui/SchedulerScreen.kt` — windows (start/stop, once/daily, ticked days), data-cap row (N MB / H hours, default OFF, suggestion 200/5), honest-precision copy ("window, not an exact minute") (T041, T044, T046).
- NEW `app/.../execution/SchedulerRunner.kt` — window open → `WorkChunkHost.scheduleChunk` / `ExactAlarmHost.setExact`; window close → checkpoint + pause via `cancelChunk`; grant check before any `setExact` (T042, T046 reuses the 2.8 `ExactAlarmGuide`).
- EDIT `core-engine/.../engine/EngineImpl.kt` — cap accounting in the checkpoint transaction (`capBytesUsed` += bytes actually written, `capPeriodStartMs` rollover) + park into `WAITING_LIMIT` when spent + auto-resume at next period (T044). This WAKES `WAITING_LIMIT` (spec 008 left it dormant).
- EDIT `app/.../execution/ExactAlarmGuide.kt` — reuse the 2.8 guide (T046); no new guide class.
- Tests: `SchedulerTest.kt` (T040, T043 — pure evaluator + cap legs), `SchedulerRunnerTest.kt` (T045 — grant-denied leg, honest copy).

**Order inside 3.5**: T040 test → T041 evaluator+screen → T042 runner → T043 test → T044 cap → T045 test → T046 guide+copy. Compile after T042 and after T044 (engine touch).

### 3.6 Settings + per-download options — T047–T054

**Contracts**: §6 (every 2.5/2.10/2.11 hook surfaced, minimal professional English, no extra labels; Keystore+Tink, no `security-crypto`; credential value never in Room/log/error/backup/export; per-download beats global per 2.11 rules).

**Verified groundwork**: 2.5/2.10/2.11 keys already exist in `EngineSettings` (Flows + setters): `globalSpeedLimitBps` (null = unlimited, floor 1024), `fullSpeedWhenAway`, `proxyHost/Port/CredentialRef/Type`, `wifiOnlyGlobal`, `allowMeteredGlobal`, `chargingOnlyDownloads`. `CredentialStore` interface + `CredentialRef` live in `:core-runtime`; `InMemoryCredentialStore` is test-only. Catalog has NO Tink (verify + pin at T051).

**Files**:
- NEW `feature-downloads/.../ui/SettingsScreen.kt` — speed cap, full-speed-when-away, proxy + `proxy_type` kind selector (HTTP/SOCKS, default HTTP; incomplete config = no proxy), Wi-Fi-only, metered, charging-only, many-connections; all writes through `EngineSettings` setters, engine reacts live (T048). Settings copy rule (FR-3.6-04) reviewed in `logs/settings-copy-review.md` (T049).
- NEW `core-data/.../data/KeystoreTinkCredentialStore.kt` — Keystore AES/GCM key + Tink AEAD, encrypted blob in DataStore, alias as `CredentialRef` (T051). Add Tink to the version catalog (license-checked, version pinned from Maven Central).
- EDIT `DataModule` / `EngineModule` — wire the production store into FTP + proxy `resolve` paths (T052).
- EDIT `feature-downloads/.../ui/AddDownloadSheet.kt` (APPEND, after lane B's 3.1) — per-download options at add time: folder, name, category, checksum (32/40/64 hex validation via existing `DownloadValidation`), Referer, User-Agent, Cookie as `CredentialRef` (T054).
- EDIT `EnqueueRequest` + engine enqueue mapping — research shows `EnqueueRequest` carries `fileNameOverride`, `expectedHash`, `requestedConnections`, `ftpCredentialRef`, `proxy*`, `wifiOnly`, `allowMetered` but does NOT list `referrer`/`userAgent`/`cookieRef` (those fields exist on `DownloadEntity` already). T054 adds them to the request + mapping (T054).
- Tests: `SettingsTest.kt` (T047), `CredentialStoreTest.kt` (T050 — Keystore+Tink round-trip, no-value greps, lost-key fail-safe), `PerDownloadOptionsTest.kt` (T053), `FtpCredentialStoreTest.kt` (T052 — FTP authenticates through the store).

**Order inside 3.6**: T047 test → T048 screen → T049 copy review → T050 test → T051 store → T052 wiring+test → T053 test → T054 options. Compile after T051 (new dep) and after T054 (engine touch).

### 3.7 Full speed when away — T055–T057

**Contracts**: §7 (away = screen OFF or 1 min without interaction; bypass lifts only the global cap, toggle-gated; honest copy).

**Verified groundwork**: `SpeedLimiter.isBypassed()` already = `fullSpeedWhenAway() && !presenceProvider.isPresent.value` (`core-network/.../SpeedLimiter.kt:96-97`) — the bypass exists; what is missing is the interaction timer. `AppPresenceProvider` (`app/.../presence/AppPresenceProvider.kt`) today tracks screen broadcast + activity lifecycle (`onActivityStarted/Stopped`, `updatePresence(screenOn, foregroundDelta)`); there is no interaction timestamp. `PresenceProvider` interface (`core-runtime`) exposes only `isPresent: StateFlow<Boolean>`.

**Files**:
- EDIT `core-runtime/.../runtime/PresenceProvider.kt` + `app/.../presence/AppPresenceProvider.kt` — interaction timer: last-interaction timestamp updated from activity callbacks; `_isPresent` goes false 60 s after the last interaction while screen is on (T056). Screen OFF already flips it. No engine change — the engine only reads `PresenceProvider.isPresent`.
- EDIT `feature-downloads/.../ui/SettingsScreen.kt` (APPEND) — honest-adaptation copy, one line (T057).
- Tests: `AwayDetectionTest.kt` (T055 — screen OFF = away; 1 min no interaction = away; 10 s off = not away; toggle OFF = never lifts; per-download cap still binds).

**Order**: T055 test → T056 timer → T057 copy. Compile after T056.

### 3.8 Batch + bulk + commands — T058–T063

**Contracts**: §8 (batch probes ≤4 concurrent, failed probe listed with reason; `DownloadCommands` is the single write path — no UI file imports engine/Room write paths; no settings access in `:automation`; `remove` pauses first, files deleted only on explicit instruction).

**Verified groundwork**: `DownloadCommands` interface + impl arrive with lane A T006 (`:automation`). Pattern batches reuse this flow (FR-3.8-03; the 3.14 expander in T099 feeds it).

**Files**:
- NEW `feature-downloads/.../ui/BatchAddScreen.kt` — pasted/imported link list, probe progress (probed/total), per-link failure listing, queue-cap respected; probe concurrency capped at 4 (T059). Reuses the 3.1 probe-then-add path (lane B) — no second probe implementation.
- EDIT `feature-downloads/.../ui/DownloadsListScreen.kt` (APPEND, after lane B's 3.3) — bulk Start all / Pause all / Remove all (multi-select or whole branch, confirmation naming the count) + on-complete actions (notify, open file) through `DownloadCommands` (T061).
- T063 migration audit — move EVERY UI write path built in 3.1–3.7 to `DownloadCommands` (lane B's 3.1–3.4 screens + my 3.5–3.7 writes); record the audit in `logs/commands-migration.md`. Runs AFTER 3.1–3.7 built, BEFORE 3.9 starts.
- Tests: `BatchAddTest.kt` (T058), `BulkActionsTest.kt` (T060), architecture test append in `app/.../ArchitectureTest.kt` (T062 — no UI import of engine/Room writes; no settings access in `:automation` via grep; unknown id no-ops).

**Order**: T058 test → T059 batch screen → T060 test → T061 bulk → T062 test → T063 migration audit. Compile after T061 and after T063.

### 3.9 Onboarding + Help + Diagnostics — T064–T068, T067a, T068a

**Contracts**: §9 (≤4 steps, once, no permission before context; NIA offer default OFF; Play vitals only, analytics OFF; battery guide via intent, never `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`; Diagnostics shows latest rebuild + HealLog summary + export with no secrets; RUNNING-at-rebuild rests PAUSED).

**Verified groundwork**: `SelfHealActivityScreen.kt` exists in `app/.../debug/` (HealLog newest-first, Safe Mode card, rebuild cards, diagnostics export to `filesDir/neodm-diagnostics-<ts>.zip`) — T068a REUSES it as the Settings → Diagnostics body (moved under Settings, stays out of release bottom nav). `RebuildNotifier` (`neodm_rebuild`, HIGH) and `HealLogDao.observeRecent(100)/recent()` exist. `EngineSettings` keys `nia_enabled`, `analytics_opt_in`, `crash_reporting_opt_in` arrive with lane A T008.

**Files**:
- NEW `app/.../onboarding/OnboardingHost.kt` + `feature-downloads/.../ui/OnboardingScreen.kt` — ≤4 steps: copyright/user-responsibility note, notification-permission context, privacy-policy link, NIA offer default OFF, crash opt-in (Play vitals only), analytics OFF (T065).
- EDIT `app/.../NeoDMApplication.kt` + `app/.../MainActivity.kt` (APPEND, after lane A T005 nav) — first-run gate: show once, never repeat; skip path reaches Downloads (T066). Do NOT rewrite lane A's nav code.
- NEW `feature-downloads/.../ui/HelpScreen.kt` — Settings → "Help: downloads stop": OEM-wise battery guide, intent to the system battery-optimization screen, honest limits (Doze, OEM killers, force-stop) (T068).
- NEW `feature-downloads/.../ui/DiagnosticsScreen.kt` — Settings → Diagnostics: latest rebuild state from Doctor/HealLog ("Database rebuilt — N downloads restored" / "No rebuilds"), HealLog summary newest first, diagnostics export; body = moved `SelfHealActivityScreen` (T068a). Consumes the 2.12 handoff (spec 008 `logs/handoffs.md` §4).
- Tests: `OnboardingTest.kt` (T064), `HelpScreenTest.kt` (T067 — OEM steps, system-settings intent, no `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` grep), `DiagnosticsTest.kt` (T067a — rebuild shown, list intact, export has no secret).

**Order**: T064 test → T065 onboarding → T066 gate → T067 test → T068 help → T067a test → T068a diagnostics. Compile after T066 (app touch) and after T068a.

### 3.10 History + storage — T069–T073

**Contracts**: §10 (history = `downloads` rows + FTS4 index, rebuilt from truth, never a second truth; results paged; auto-delete opt-in OFF, files-only/files+records choice shown every run, never touches running/queued/paused; duplicates by name+size only — hash index is Phase 6.3).

**Verified groundwork**: `downloads_fts` arrives with lane A T007 (FTS4, external content over `fileName`/`url`/`host`). `download_tags` table arrives with T007. `EngineSettings` keys `auto_delete_enabled/days/files_only` arrive with T008.

**Files**:
- NEW `core-data/.../data/FtsDao.kt` — FTS search + rebuild action; index writes in the same transaction as row writes (T070).
- NEW `feature-downloads/.../ui/HistoryScreen.kt` — FTS search, filters (name/type/site/date/size/status), tags from `download_tags`, paged results (T071).
- NEW `feature-downloads/.../ui/StorageScreen.kt` — space analysis (MediaStore + Room), biggest/oldest/duplicates-by-name+size, opt-in auto-delete with files-only/files+records choice shown every run (T073).
- Tests: `FtsSearchTest.kt` (T069 — 5,000 seeded rows, <200 ms harness-measured, tag filter exact, rebuild matches), `StorageManagerTest.kt` (T072 — 5 biggest correct, auto-delete only completed >30 days files-only, running never cleanable).

**Order**: T069 test → T070 FtsDao → T071 history screen → T072 test → T073 storage screen. Compile after T070 (data touch) and after T073.

### 3.11 Post-processing + preview — T074–T079

**Contracts**: §11 (ZIP stdlib, AES-ZIP zip4j, 7z Commons Compress — license-verified at implement time; RAR not supported, "open with"; path-traversal entries refused; streaming extraction, bounded background job with progress; Media3 preview, never modifies the file; VERIFYING/PUBLISHING preview blocked; never reads `.part`; sequential = planner mode, opt-in, cost stated in one line).

**Verified groundwork**: `SegmentPlanner.plan(totalBytes, requestedConnections)` + `splitFirstHalfBytes`/`pickVictim` exist (`core-engine/.../SegmentPlanner.kt`); 2.2 resplit steals from live segments. Sequential mode constrains the planner to in-order segments — the resplit path must not reorder when `sequential` is set (planner change is confined to segment order, plan Decision 3.11-1). Catalog has NO zip4j / Commons Compress / Media3 — pin + license-check at T076/T078. `downloads.sequential` column arrives with T007. `DownloadEntity` already has `expectedHash`/`actualHash` (2.7).

**Files**:
- NEW `feature-downloads/.../ui/PostProcessScreen.kt` + `feature-downloads/.../ArchiveExtractor.kt` — checksum verify (user-supplied hash), extract (ZIP stdlib / AES-ZIP zip4j / 7z Commons Compress), auto-move/rename rules as bounded background jobs with progress; traversal refusal (T075).
- Catalog: zip4j + Apache Commons Compress (T076 — license-checked, versions pinned from Maven Central).
- NEW `feature-downloads/.../ui/PreviewScreen.kt` — Media3 image/audio/video preview, zip contents listing without extracting; blocked for VERIFYING/PUBLISHING with the reason; never reads `.part` (T078). Add Media3 (`media3-exoplayer`) to the catalog (license-checked, pinned). Image preview uses Coil 3 per research Decision 3.0-2 — add Coil 3 to the catalog too if the preview needs image loading (verify version at implement time).
- EDIT `core-engine/.../engine/SegmentPlanner.kt` — `sequential` flag: in-order segments only; resplit/steal disabled or in-order when set; opt-in toggle with the one-line speed-cost note on the detail/add screen (T079).
- Tests: `PostProcessTest.kt` (T074), `PreviewTest.kt` (T077).

**Order**: T074 test → T075 extractor → T076 catalog → T077 test → T078 preview → T079 sequential. Compile after T075/T076 (new deps) and after T079 (engine touch).

### 3.12 Quick-access — T080–T084

**Contracts**: §12 (no background clipboard read anywhere; prompt foreground-only, never repeats for a dismissed URL; tile calls `DownloadCommands` and reflects real state; Glance widget event-driven, coalesced ≤1 update/5 s, no periodic job; shortcuts deep-link into real flows, never debug screens).

**Verified groundwork**: Manifest today has ONE activity, DownloadService, DownloadJobService, BootReceiver, ExactAlarmReceiver — NO TileService, widget receiver, or `ACTION_SEND`/`ACTION_VIEW` filters (those arrive with lane B T013/T018). `DownloadCommands` arrives with lane A T006.

**Files**:
- NEW `app/.../quickaccess/ClipboardPrompt.kt` + manifest filters — share target ("Add to NeoDM", same probe-then-add flow as 3.1.1) + foreground clipboard prompt (one line, dismiss never repeats for that URL) (T081). NOTE: verify against lane B's T013/T018 manifest work before adding filters — do NOT duplicate the `ACTION_SEND` filter; the share target reuses it.
- NEW `app/.../tile/DownloadTileService.kt` + manifest entry — QS tile pause/resume all through `DownloadCommands`, label reflects real state (T083).
- NEW `app/.../widget/DownloadsWidget.kt` + app shortcuts (Add download, Pause all — deep links into real flows) + `shortcuts.xml` + manifest meta-data (T084). Add Glance (`glance-appwidget`) to the catalog (license-checked, pinned).
- Tests: `ClipboardPromptTest.kt` (T080 — exact URL offered, dismiss never repeats, no background read via grep), `QuickAccessTest.kt` (T082 — tile tap pauses all + flips to "Resume all"; widget shows progress within 5 s of a state change with no timer wake).

**Order**: T080 test → T081 prompt+target → T082 test → T083 tile → T084 shortcuts+widget. Compile after T081 (manifest), T083 (service), T084 (new dep).

### 3.13 Personalization / accessibility / privacy — T085–T093

**Contracts**: §13 (Light/Dark/AMOLED pure-black/Material You, applies without restart; `start`/`end` everywhere, all copy in `strings.xml`, `localeConfig` wired, shipped copy English only; every interactive element labelled, TalkBack add→complete; `WindowSizeClass` adaptive, phone layout unchanged; biometric lock opt-in; `VISIBILITY_PRIVATE`; incognito excluded from history/recents/FTS by every query; analytics OFF, no SDK).

**Verified groundwork**: `Theme.kt:13-18` is `NeoDMTheme(darkTheme = isSystemInDarkTheme())` with a comment promising the Settings override call site — T086 builds it. `Color.kt`/`Type.kt`/`Shape.kt` implement the tokens; `strings.xml` holds 12 strings, all English, and NO `stringResource` usage exists in `app/src/main/java/` — all labels are hardcoded `Text("…")` (T087 moves them). `EngineSettings` keys `theme_mode`, `lite_mode`, `app_lock_enabled`, `hide_filenames_on_lockscreen` arrive with lane A T008. `downloads.incognito` column arrives with T007. Catalog has NO biometric / window-size-class — pin + license-check at T090/T092.

**Files**:
- EDIT `app/.../ui/theme/Theme.kt` — theme override call site (Light/Dark/AMOLED/Material You, applies without restart) (T086).
- EDIT all Phase 3 layouts (mine + lanes A/B screens I touch in T063 audit) — `start`/`end` migration + copy into `strings.xml` + `localeConfig` wiring (T087). Shipped copy stays professional English only.
- EDIT all Phase 3 screens — accessibility labels on every interactive element (content descriptions, progress announced as text) (T089 — labels are part of each component task; this task verifies across screens).
- EDIT layouts — `WindowSizeClass` adaptive (list+detail side by side on large widths; phone unchanged) + animator-off / Lite-mode respect (T090). Add `material3-window-size-class` to the catalog (license-checked, pinned).
- NEW `app/.../privacy/AppLock.kt` — biometric app-lock (opt-in, locks on background, device credential to unlock) + lock-screen privacy toggle (title "NeoDM download running", channel `VISIBILITY_PRIVATE`) (T092). Add `androidx.biometric` to the catalog (license-checked, pinned).
- EDIT `core-data/.../data/DownloadRepository.kt` + `FtsDao.kt` — incognito exclusion honoured by every history/recents/FTS query (T093).
- Tests: `ThemeTest.kt` (T085 — AMOLED pure-black, Material You, RTL mirror, no `left`/`right` grep), `AccessibilityTest.kt` (T088 — TalkBack path, 840dp side-by-side, animator-off), `PrivacyTest.kt` (T091 — biometric prompt, lock-screen no filename, incognito invisible).

**Order**: T085 test → T086 theme → T087 RTL/strings → T088 test → T089 labels → T090 adaptive → T091 test → T092 lock → T093 incognito. Compile after T086, T090 (new dep), T092 (new dep), T093 (data touch). NOTE: 3.13 touches every screen — it runs after 3.5–3.12 screens exist, per tasks.md Dependencies ("last among the UI slices").

### 3.14 Power features — T094–T106

**Contracts**: §14 (priority feeds queue order; per-queue concurrency 1–8 enforced at promotion; conflict default Rename, Skip → FAILED/`FILE_EXISTS`; headers stored as reference, sent on every request incl. retries; site credentials via 3.6 store, wrong credential fails fast, never retries silently; pattern ≤100, reject-with-count past 100; mirrors implement the 2.12 hook — tried only after primary fails, validators must match, mismatch skipped with HealLog entry; site rules evaluated at add time; conditions + VPN-only reuse the 2.11 policy engine, park in `WAITING_NETWORK` with reason named; profiles switch the global cap as a settings change, not a scheduler window; DoH opt-in, no hard-coded endpoint; backup/restore JSON without secrets, restore as QUEUED, never auto-starts).

**Verified groundwork**:
- `MirrorProvider` is a `fun interface` with `alternateUrl(download): String?` (`core-engine/.../MirrorProvider.kt`); the 2.12 ladder skips the step with `MIRROR_SKIPPED` until an implementor exists. `download_mirrors` table arrives with T007.
- `NetworkWaitReason` today has ONLY `WIFI_ONLY`, `METERED_NOT_ALLOWED`, `CAPTIVE_PORTAL` (`NetworkPolicy.kt:55-59`) — T103 adds `CHARGING_REQUIRED`, `BATTERY_LOW`, `THERMAL_LIMIT`, `VPN_REQUIRED` + evaluation. Device signals: charging/battery via `BatteryManager` sticky intent (no permission); VPN via `NetworkCapabilities.hasTransport(TRANSPORT_VPN)`; thermal via the existing 2.13 `DeviceSignals` (check at implement time).
- `QueuePromotion.kt` arrives with lane B T034 — T095 appends priority/conflict/concurrency enforcement there.
- `EngineSettings` keys `conflict_policy`, `bandwidth_profiles_*`, `night_*`, `doh_*` arrive with lane A T008. `downloads` columns `conflictPolicy`, `requiresCharging`, `minBatteryPct`, `requiresVpn` arrive with T007. `site_rules` table arrives with T007.
- HealLog is a free-form string sink (`HealLog.log(module, event, action, outcome)`, redaction at write) — new kinds (`MIRROR_TRIED`, `MIRROR_SKIPPED`, etc.) are string event names, no enum to extend.

**Files**:
- EDIT `core-engine/.../engine/QueuePromotion.kt` (APPEND, after lane B T034) + NEW `feature-downloads/.../ui/PowerScreen.kt` — per-download priority (reorder at once), per-queue concurrency 1–8 enforced at promotion, conflict policy Rename/Overwrite/Skip (T095).
- NEW `core-network/.../network/HeaderProfiles.kt` + PowerScreen sections — custom headers/Referer/UA profiles (reference only), per-site HTTP Basic/Digest via the 3.6 store, `cookies.txt` (Netscape) import with per-line error reporting (T097).
- NEW `feature-downloads/.../PatternExpander.kt` — `[01-20]` ranges, zero-padded, 100 cap, reject-with-count past 100 + batch-add wiring (T099).
- NEW `feature-downloads/.../MirrorProviderImpl.kt` — reads `download_mirrors` ordered; try next mirror on primary failure only when validators match; mismatch skipped with HealLog entry (T100). EDIT `core-engine/.../engine/EngineImpl.kt` — wire the implementor into the stall ladder's mirror step (T100).
- NEW `core-data/.../data/SiteRuleRepository.kt` + PowerScreen sections — per-site rules (capture mode, folder, UA profile, max connections, extra-headers ref), evaluated at add time, shown on the row (T102).
- EDIT `core-engine/.../engine/NetworkPolicy.kt` — "only when" conditions + VPN-only in the 2.11 rule engine (new reasons, staggered-backoff resume; no second policy engine) (T103).
- NEW `core-network/.../network/DohResolver.kt` — opt-in DoH, endpoint from settings, never hard-coded (T105). EDIT `SettingsScreen.kt` (APPEND) — bandwidth profiles (day/night) + DoH rows; current profile shown on the Downloads hero (lane B T021 hero — verify the hero exposes a profile slot; if not, add the one-line profile text in T105).
- NEW `feature-downloads/.../BackupRestore.kt` — settings + list backup/restore (JSON without secrets; restore re-enqueues as QUEUED, never auto-starts — T048; skipped rows reported with reasons) (T106).
- Tests: `PowerFeaturesTest.kt` (T094, T096, T101 — harness legs for headers/mirrors/policy), `PatternMirrorTest.kt` (T098), `PowerProfilesTest.kt` (T104).

**Order**: T094 test → T095 promotion+screen → T096 test → T097 headers → T098 test → T099 pattern → T100 mirrors → T101 test → T102 site rules → T103 policy → T104 test → T105 profiles+DoH → T106 backup. Compile after T095, T097, T100 (engine touch), T103 (engine touch), T105 (network touch), T106.

## 4. Shared files — coordination rules (no merge conflicts with lanes A/B)

| Shared file | Who else touches it | My rule |
|---|---|---|
| `MainActivity.kt` | Lane A T005 (nav) | T066 appends ONLY the first-run gate; never rewrite nav code. Sequence after T005 compiles. |
| `AndroidManifest.xml` | Lane B T013/T018 (intent filters) | T081 verifies against their filters first (no duplicate `ACTION_SEND`); T083 adds the TileService entry; T084 adds shortcuts meta-data. |
| `EngineSettings.kt` | Lane A T008 (adds keys) | READ-ONLY for me (Flows/setters). No key appends. |
| `DownloadCommands.kt` | Lane A T006 (builds it) | I only CALL it (T061/T083/T084) and audit call sites (T063). No interface change. |
| `AddDownloadSheet.kt` | Lane B T013/T014/T016 | T054 appends per-download options AFTER lane B's 3.1 compiles. |
| `DownloadsListScreen.kt` | Lane B T020/T030/T032 | T061 appends bulk actions AFTER lane B's 3.3 compiles. |
| `QueueScreen.kt` | Lane B T035/T037 | I do not edit it; PowerScreen is separate; T095 edits `QueuePromotion.kt` (engine), not the screen. |
| `QueuePromotion.kt` | Lane B T034 (creates it) | T095 appends AFTER T034 compiles. |
| `EngineImpl.kt` | Lane B T034/T039 | T044 (cap) and T100 (mirror wiring) append AFTER lane B's 3.4 compiles. |
| `SettingsScreen.kt` | Mine only (created T048) | T057/T105 append sequentially within my lane. |
| `strings.xml` | All lanes | Append-only at end of file; Settings copy rule (minimal professional English, no extra labels). |
| `gradle/libs.versions.toml` | All lanes (deps) | Append-only; each new dep license-checked + version pinned from Maven Central at the task that adds it. |

## 5. New dependencies to pin at implement time (license check each)

| Task | Library | Expected license | Notes |
|---|---|---|---|
| T051 | `com.google.crypto.tink:tink-android` | Apache-2.0 | Keystore+Tink store. No `security-crypto` (deprecated, G-15). |
| T076 | zip4j + Apache Commons Compress | Apache-2.0 | AES-ZIP + 7z. RAR never added. |
| T078 | `androidx.media3:media3-exoplayer` (+ Coil 3 `io.coil-kt.coil3:coil-compose` if image preview needs it) | Apache-2.0 | Preview. |
| T084 | `androidx.glance:glance-appwidget` | Apache-2.0 | Widget. |
| T090 | `material3-window-size-class` | Apache-2.0 | Adaptive layouts. |
| T092 | `androidx.biometric:biometric` | Apache-2.0 | App lock. |
| T002 (lane A) | Robolectric | MIT | My Robolectric UI tests compile only after this pin. |

Catalog today has NONE of these (verified by grep 2026-11-27). `compose-ui-test-junit4` is already on the classpath.

## 6. Design / library rules for my stories

- **Tokens are the law** (`design-tokens.md`): Geist + Geist Mono, warm cream `#F5F1EA` / card `#FFFDF8` / ink `#15110F` / pri `#F2501B` / ok `#1E8E5A`, 28dp cards, 8-segment bars, mono numbers, dark hero panel. No reskin. Settings copy: minimal professional English, no extra labels.
- **Library-first** (`~/workspace/custom-skills/compose-ui-libraries/SKILL.md`): Composables UI components first (buttons, dialogs, pickers, bottom sheets, lists — copy + adapt to tokens, never hand-roll); Coil 3 for images; official Compose Navigation 2.9.0 (already on classpath — do NOT bump to 2.10.2, needs compileSdk 37); `WindowSizeClass` for adaptive; Composive verify-first only. Hallmark + UI/UX Pro Max are the pre-delivery gates, never the design authority.
- **No invented stages**: rows/screens show only engine-reported state (contracts §2.2/§3.1). No guessed "connecting", no fake percentage when `totalBytes` is null.
- **Secrets**: credential values never in Room/log/error/backup/export; `resolve` never logs (contracts §6.3 — gate greps prove it).

## 7. Compile command (per chunk, from quickstart §2)

```bash
~/workspace/project-neo/sandbox/refresh-truststore.sh
~/workspace/project-neo/sandbox/run-build.sh :feature-downloads:compileDebugKotlin :feature-downloads:compileDebugUnitTestKotlin :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :automation:compileDebugKotlin :automation:compileDebugUnitTestKotlin :core-engine:compileDebugKotlin :core-engine:compileDebugUnitTestKotlin :core-data:compileDebugKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin assembleDebug
```

Read `~/AGENTS.md` first (run-build.sh quoting trap: no single/double quotes, backticks, or bare `$` inside the chroot block). Logs under `specs/009-phase-3-ui/logs/` (never `/tmp`); copy any regenerated schema JSON into the real tree immediately. Check off MY tasks in tasks.md only after compile green for that chunk.

## 8. Known gaps / risks for the combined gate (do not hide)

1. **WAITING_LIMIT entry is new code** (T044) — the state-machine comment claims it was entered since 2.11; grep proves nothing assigns it. T044 adds the entry path and corrects the comment. The gate must prove entry/exit, not trust the comment.
2. **Cap-removal / presence-flip / re-split measurement noise (Phase 2 gate)** — the Phase 2 group-4 failures are being triaged separately; my T044 cap accounting reuses the checkpoint transaction, so a Phase 2 cap-accounting change lands as an engine patch my chunk must re-compile against.
3. **Dependency versions unverified** — Tink/Media3/Glance/biometric/window-size-class/zip4j/Commons Compress/Robolectric versions are pinned from Maven Central at implement time; a pinned version that does not exist stops the chunk (record + pick the nearest verified version, never guess).
4. **Robolectric UI tests** (T002, lane A) gate my UI test compilation — if the pin slips, my UI test files still get written but cannot compile-check until it lands.
5. **On-device rows (never claimed from the sandbox)**: overnight scheduler windows (3.5), TalkBack on a real device (3.13.2), QS tile + Glance widget on a real device (3.12.2), 1 GiB benchmark (carried), FTS <200 ms at 5,000 rows on the reference device (3.10.1), notification tick on device (3.3.3), exact-alarm precision on device (3.5.3). These go to `logs/open-on-device-rows.md` at gate readiness (T109, shared).
6. **T063 audit scope** — it covers UI writes built in 3.1–3.7 across ALL lanes; if lane B's screens are still changing when I run it, re-audit at the end of 3.8. The architecture test (T062) is the enforcement, not the audit doc.
7. **T105 hero slot** — the Downloads hero (lane B T021) must expose a current-profile line; if it does not, T105 adds the one-line profile text rather than redesigning the hero.

## 9. Phase B chunk checklist (what "done" means per chunk)

- [ ] Test file(s) written first (compile-checked only, would fail against unimplemented code by inspection).
- [ ] Implementation written per contracts § for the story; tokens + library-first + English-only copy.
- [ ] Compile green (main + test sources + assembleDebug) via the §7 command; log saved under `specs/009-phase-3-ui/logs/`.
- [ ] Tasks for that story checked off in tasks.md (only mine, only after green).
- [ ] No other lane's files touched; no spec/plan/research/contracts/proof/PHASES.md/MEMORY.md edits; no GitHub/CI.

# Lane 4A implementation plan — Setup + Foundational + 4.1 + 4.2

**Lane**: Phase 4 implement, lane A (parallel lane; owner order 2026-11-27 ~21:01 PKT —
Phase 3 + Phase 4 complete by 05:00 PKT 2026-11-28; full team in parallel, fast,
nothing missed, no gaps).
**Scope (tasks.md)**: T001–T036 — Setup T001–T005, Foundational T006–T014,
4.1 WebView shell T015–T026, 4.2 DownloadListener handoff T027–T036.
**Status**: Phase A (read-only prep) — this plan only. NO production/test code
was written in Phase A. Phase B (implement) starts only on the parent's GO
signal, after the Phase 2 gate closes (clean tree for the gate's final run).
**Spec**: `specs/010-phase-4-5/` (spec.md, plan.md, research.md, data-model.md,
contracts/phase-4-5.md, quickstart.md, tasks.md). Plan.md governs over
automation-design.md's stale "Phase 4–5: scheduler/queue" line (Decision 4-0).

## 1. Verified baseline facts (read from the tree 2026-11-27, not assumed)

- `:feature-browser` + `:feature-extractor` are empty Phase 0.3 shells:
  `BrowserFeature.kt` (`object BrowserFeature`, `MODULE_NAME`), `ExtractorFeature.kt`,
  one trivial test each, empty `<manifest />` in `:feature-browser`.
  build.gradle.kts: browser → `:core-engine`, `:core-network`, `:core-runtime`
  (+ compose plugin), test junit only; extractor → same three + coroutines-core.
- Swapped labels confirmed (T007): `BrowserFeature.kt` "arrives in Phase 5",
  `ExtractorFeature.kt` "arrives in Phase 4", `DeviceProfile.kt:72`
  `browserTabs` KDoc "(Phase 5 consumer)", `:79` `hlsParallelSegments` KDoc
  "(Phase 4 consumer)". Tier knobs already exist: tabs LOW 2 / MID 4 / HIGH 8,
  HLS segments LOW 3 / MID 6 / HIGH 8.
- No `androidx.webkit`, `media3`, `jsoup`, readability in `gradle/libs.versions.toml`
  (grep, T003). ArchUnit IS in the catalog (`archunit = 1.5.1`,
  `archunit-junit4`) — T014 can use `libs.archunit.junit4` (add as test dep to
  `:feature-browser`).
- Harness: `ScenarioRegistry.kt:36` `EXPECTED_COUNT = 28`; `HarnessServer.start
  (config, extraScenarios = emptyList())` builds the registry with extras;
  `Main.kt:126` calls `start(config)` with no extras. New scenarios go via
  `extraScenarios` — NEVER edit `FIRST_LIST`, NEVER bump `EXPECTED_COUNT`.
  `harness/SCENARIOS.md` header prose still says "22 scenarios" (pre-existing
  stale prose from spec 008, not this lane's to fix — T035 adds only its own
  entries).
- `LinkRefresher` contract confirmed: `core-engine/.../LinkRefresher.kt:37`
  `fun interface LinkRefresher { suspend fun refresh(download): RefreshedLink? }`,
  `RefreshedLink(url, fileName?, totalBytes?, etag?)`; cancellable, at most once
  per expiry, never retried by looping. No production implementor ships in
  this lane (browser implementor is 4.4/T051, lane 4B).
- `EnqueueRequest` (`DownloadEngine.kt:51`) has url, fileNameOverride,
  expectedHash, requestedConnections, ftpCredentialRef, proxyHost/Port/
  CredentialRef, wifiOnly, allowMetered — NO referrer/cookieRef/userAgent/
  sourceType. Row DOES have them: `DownloadEntity.kt:30,32,34,113`
  (`referrer: String?`, `cookieRef: String?`, `userAgent: String?`,
  `sourceType: SourceType = DIRECT`); `SourceType` (`DownloadStatus.kt:56`)
  already has `BROWSER`/`EXTRACTOR`. `CredentialRef` is a `@JvmInline value
  class` in `:core-runtime` with `.alias: String`; row stores the alias only
  (same pattern as `ftpCredentialRef?.alias` in `EngineImpl.enqueue`).
  `DownloadValidation` has NO sourceType rule — none needed for T010.
- `EngineImpl.enqueue` (`EngineImpl.kt:1410`), row built at `:1447`: copies
  `ftpCredentialRef?.alias`, proxy fields, `wifiOnly`, `allowMetered` into the
  row. T010 must extend BOTH the request type AND this row construction
  (`referrer`, `cookieRef?.alias`, `userAgent`, `sourceType`) — "request type
  only" in the task text means no schema change, not no mapping code.
- Room: `NeoDMDatabase` v3, entities Download/Segment/HealLog/HostHistory
  (`NeoDMDatabase.kt:59-60`); `MIGRATION_1_2` (`Migrations.kt:29`),
  `MIGRATION_2_3` (`:37`); `DataModule` registers both (`.addMigrations(...)`
  `:52`). Schema JSONs `1.json/2.json/3.json` committed;
  `MigrationTest.kt` has v1→v3 + v2→v3 legs + `host_history` column assertions.
- `EngineSettings` is an interface + `DataStoreEngineSettings` impl in the
  SAME file (`EngineSettings.kt:105+`); pattern per key: `KEY` constant +
  `Flow` + setter (`dataStore.data.map { ... }` / `dataStore.edit { ... }`).
  Current keys: manyConnections, globalSpeedLimitBps, fullSpeedWhenAway,
  proxyHost/Port/CredentialRef/Type, wifiOnlyGlobal, allowMeteredGlobal,
  chargingOnlyDownloads, lastChunkDownloadIds. T013 adds 7 keys in this file.
- `NeoDMApplication.onCreate` registers exactly one descriptor
  (`id="core-engine"`, `safeModeEligible=true`, `:61-70`) + one Supervisor
  starter (`:78`). `ModuleDescriptor` (`core-runtime/.../ModuleDescriptor.kt`)
  is a data class: id, dependsOn, safeModeEligible, maxRestarts=3,
  restartBackoffMs=1000, breakerThreshold=3.
- `MainActivity.kt`: debug NavHost only — routes `download`/`health`/
  `selfheal` (`:153-176`), bottom bar with the same three items (`:99-...`).
  No user nav yet.
- App manifest: NO `:browser` process, NO browser activity, NO CAMERA /
  RECORD_AUDIO / ACCESS_FINE_LOCATION (those three are T074, lane 4B — NOT
  this lane). `LinkExpiredNotifier` exists (`app/.../service/`).
  No `.aidl` file exists anywhere in the project (T018 is the first AIDL).
- `EngineTestKit`/`EngineTestFakes` exist in `:core-engine` tests
  (`FakeEngineSettings`, `InMemoryRepository`, `FakePublisher`, …) — patterns
  to follow for browser test fakes where applicable.

## 2. Stale premises found (correct before/during Phase B)

1. **T004's premise is stale: `specs/009-phase-3-ui` EXISTS** (112 tasks,
   spec completed 2026-11-27). T004 must be re-done against the REAL 009 spec,
   not the assumed contracts. What 009 actually says (verified by grep):
   its scope boundary excludes the browser ("No WebView, no tabs, no omnibox,
   no sniffer, no grabber"); browser-adjacent surfaces are intake ramps
   (share intent, `ACTION_VIEW` chooser, clipboard prompt) + the expired-link
   refresh *trigger*. 009 T005 rebuilds the bottom nav in `MainActivity.kt`
   as the token nav (Browser / Downloads / Settings) and T110 records the
   Phase 4 handoff (intake ramps + `LinkRefresher` host). So at GO time:
   read 009's contracts/tasks for the exact `browser` destination + add-flow
   entry point; T024/T032 adapt to what 009 defines. If 009's nav is not
   yet built, T024 lands the placeholder in the debug NavHost (see §5).
2. **T002's count is confirmed** (28, `EXPECTED_COUNT = 28`); the missing
   hooks for later stories are `media-pages`, `hls-manifests`,
   `dash-manifests`, `signed-playlist-expiry` — only `media-pages` (T035,
   cookie-gated page) is this lane's; the rest belong to lanes 4B/5.x.
3. **Task text vs code, one gap**: T011's text lists no MigrationTest task,
   but the v3→v4 migration must be proven in the combined gate
   (`MigrationTest` runs there). Add v3→v4 legs under T011 (new tables exist,
   `liveRecording` defaults 0, version reads 4) — same file, same patterns
   as the v2→v3 legs. Do NOT invent a separate test task id.

## 3. Phase B chunk plan (dependency order; tests first per story; compile check per chunk)

Workflow (owner decision 2026-11-27): compile checks only per chunk — NO test
execution, NO gates per chunk; testing happens ONCE after the full Phase 3+4
build (combined gate). Compile via `~/workspace/project-neo/sandbox/run-build.sh`
— read `~/AGENTS.md` quoting trap first; refresh truststore before every build;
`JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`. Logs under
`specs/010-phase-4-5/logs/`, never `/tmp`. Copy regenerated schema JSONs into
the real tree immediately. Check off tasks in `tasks.md` only after compile
green. Do NOT edit spec/plan/research/contracts/proof/PHASES.md/MEMORY.md.
No GitHub/CI.

### Chunk 1 — Setup (T001–T005) — logs only + baseline compile, no code
- T001: baseline compile (quickstart §1 three commands) → `logs/baseline.md`.
  Runs in Phase B only (NOT Phase A — the shared sandbox belongs to the
  Phase 2 gate until GO).
- T002: harness inventory → `logs/harness-inventory.md` (28 present; missing
  hooks listed per §2.2).
- T003: dependency gaps → `logs/dependency-check.md` (webkit/media3/jsoup/
  readability absent; versions/licences verified at implement time, never
  claimed; androidx.webkit needed for T021 — see chunk 4a).
- T004: Phase 3 dependency state → `logs/phase3-dependency.md` — re-verify
  against the REAL 009 spec: the `browser` destination + add-flow entry
  point as 009 defines them; record what 4.2/4.10 build against
  (`DownloadEngine.enqueue` + `BrowserBridge` seam) and the UI-wiring
  follow-up if 009 differs.
- T005: known discrepancies → `logs/known-discrepancies.md` (Decision 4-0
  stale automation-design line; four swapped labels — fixed by T007, not
  by editing automation-design.md).

### Chunk 2 — Foundational interfaces (T006–T010, T013–T014)
Order: T006 → T007/T008/T009 (parallel-safe, different files) → T010 →
T013 → T014. Compile check at chunk end (quickstart §1, three commands).
- T006 `BrowserEngine.kt` (NEW, `:feature-browser`): interface only, no
  WebView code. Methods per contracts §1.1: `openTab, loadUrl,
  setDownloadListener, cookiesFor(url), sniffedMedia, suspendTab, closeTab,
  restoreTab, goBack, goForward, reload, findInPage, setDesktopMode`.
  DESIGN PIN: the interface must not reference any `android.webkit.*` type
  (contract §1.1) — tabs are ids (`String`), profiles are an enum
  (`NORMAL`/`INCOGNITO`), media entries are plain data classes. The
  androidx.webkit `Profile` lives only inside `SystemWebViewEngine` /
  `Incognito.kt`.
- T007 label fixes (4 files, KDoc/comment text only): `BrowserFeature.kt`
  ("arrives in Phase 4"), `ExtractorFeature.kt` ("arrives in Phase 5"),
  `DeviceProfile.browserTabs` ("Phase 4 consumer"),
  `DeviceProfile.hlsParallelSegments` ("Phase 5 consumer").
- T008 `Extractor.kt` (NEW, `:feature-extractor`): `Extractor` interface +
  `ExtractResult` types per contracts §9.1 (`supports(url): Boolean`,
  `extract(url, context): ExtractResult` — title, streams
  progressive/video-only/audio-only, manifest URLs, metadata, subtitles
  where native; typed "not supported" result). Pure Kotlin, no Android
  imports (parser rule §9.3 applies to the interface's types too).
- T009 `FakeExtractor.kt` (NEW): deterministic fake per US-5.1 — one
  progressive stream + one HLS manifest URL for a known test URL;
  "not supported" for everything else.
- T010 `DownloadEngine.kt`: extend `EnqueueRequest` with `referrer:
  String?`, `cookieRef: CredentialRef?`, `userAgent: String?`, `sourceType:
  SourceType = SourceType.DIRECT` (add `SourceType` import from
  `com.dreamsofts.neodm.data` if absent) + extend the row construction in
  `EngineImpl.enqueue` (`EngineImpl.kt:1447`) to copy the four fields
  (`cookieRef?.alias`, rest direct). No schema change.
- T013 `EngineSettings.kt` (interface + `DataStoreEngineSettings` impl, same
  file): 7 keys per data-model §1.5 — `browser_enabled` (default false),
  `ad_blocker_enabled` (default true), `search_engine` (default `"google"`),
  `search_suggest_enabled` (default false), `https_only_mode` (default
  false), `data_saver_enabled` (default false), `default_ua_profile`
  (nullable, default null). Follow the existing key-constant + Flow +
  setter pattern exactly.
- T014 tests: `ExtractorContractTest.kt` (NEW, `:feature-extractor` tests —
  contract tests pass against the fake, fail against an unimplemented
  extractor by inspection) + `BrowserArchitectureTest.kt` (NEW,
  `:feature-browser` tests — ArchUnit: no file outside the engine
  implementation references a `WebView` class; follow the `:app`
  `ArchitectureTest.kt` pattern — `ClassFileImporter` + `noClasses` rules).
  Requires adding `testImplementation(libs.archunit.junit4)` to
  `feature-browser/build.gradle.kts`.

### Chunk 3 — Foundational data (T011–T012)
- T011 migration v3→v4 (`Migrations.kt` — add `MIGRATION_3_4`; register in
  `DataModule` alongside 1_2/2_3; `NeoDMDatabase` version 3→4 + entities):
  `CREATE TABLE playlist_segments …` (data-model §1.2 — composite PK
  `downloadId + segmentIndex`, FK cascade delete) + `CREATE TABLE
  site_rules …` (§1.3 — `host` PK) + `ALTER TABLE downloads ADD COLUMN
  liveRecording INTEGER NOT NULL DEFAULT 0` (§1.4). New entities
  `PlaylistSegmentEntity.kt` + `SiteRuleEntity.kt` (NEW, `:core-data`).
  Regenerate schema JSONs; commit `4.json` (copy into the real tree
  immediately — sandbox rsync `--delete` wipes it). Add v3→v4 legs to the
  existing `MigrationTest.kt` (see §2.3).
- T012 `BrowserDb.kt` (NEW, `:feature-browser`): Room skeleton v1 per
  data-model §2 — entities + DAOs only, no UI: tabs, bookmarks, history,
  reading_list, permissions_per_site, site_settings, search_engines.
  Schema JSON committed under the browser module's schemas dir.
  NOTE: `browser.db` is opened ONLY by the `:browser` process; no
  `allowBackup` change (app-wide `false` already).
- Compile check at chunk end (quickstart §1). Schema JSONs verified on disk
  before checking off T011/T012.

### Chunk 4a — 4.1 core (T015–T022)
Tests first, then implementation, per the execution-order rule. Compile
check at chunk end (before app wiring in 4b).
- T015 `TabStateTest.kt` (NEW): tab state-machine unit tests — open/close/
  reorder/group/pin/duplicate/close-others/recently-closed, suspension
  order (LRU, pinned last), restore (URL + scroll + form state).
  DESIGN PIN: the state machine lives in `Tabs.kt` as pure Kotlin (no
  WebView) so this test is JVM-runnable; the live WebView instances live
  in `SystemWebViewEngine` and consult it.
- T016 `IncognitoTest.kt` (NEW): profile-lifecycle tests with a fake
  `WebViewFeature` gate (supported → profile created on open, deleted on
  close; unsupported → option disabled, no session opens).
  DESIGN PIN: `Incognito.kt` takes an injectable gate interface
  (e.g. `WebViewFeatureGate.isMultiProfileSupported()`); the real impl
  delegates to `WebViewFeature.isFeatureSupported(MULTI_PROFILE)`; tests
  use the fake. Production code never calls `WebViewFeature` directly
  from a testable unit.
- T017 `SystemWebViewEngine.kt` (NEW): `BrowserEngine` implementation —
  all interface methods; WebView never leaks outside this file (contract
  §1.1). Uses framework `android.webkit.WebView`; androidx.webkit only
  for `WebViewFeature`/`Profile` paths (see T021). DEPENDENCY FIRST:
  add `androidx.webkit:webkit` to `libs.versions.toml` + `feature-browser`
  `implementation(...)` with version + Apache-2.0 licence VERIFIED from
  Maven Central at implement time (record in `logs/dependency-check.md`);
  never claim a version in advance.
- T018 `BrowserProcess.kt` (NEW) + app manifest entries: `:browser`
  process + bound-service IPC (AIDL) per contracts §1.2
  (`android:process=":browser"`, `WebView.setDataDirectorySuffix(":browser")`,
  lazy start — process opens only when the user opens the browser).
  FIRST AIDL in the project: AIDL file(s) under
  `feature-browser/src/main/aidl/`; verify the Android library plugin
  compiles AIDL (it does by default) — if AIDL fails, report it, do NOT
  silently switch transports (contract §1.3 pins AIDL). Manifest service
  declaration goes in `app/src/main/AndroidManifest.xml` per the task text.
- T019 `Tabs.kt` (NEW): tab model + persistence per contracts §1.5 —
  tab `{id, url, title, favicon, snapshot, scroll/form state, profile,
  group, pinned}` in `browser.db`; restore after process death and
  browser-process kill. Pure state machine (see T015 pin) + Room DAO calls.
- T020 suspension in `Tabs.kt` (same file) per contracts §1.4: live cap
  `DeviceProfile.browserTabs` (LOW 2 / MID 4 / HIGH 8); LRU-first, pinned
  last; snapshot + state saved before WebView destroy; restore on tap.
- T021 `Incognito.kt` (NEW): multi-profile incognito per contracts §1.6
  (`WebViewFeature.MULTI_PROFILE`; one `Profile` per session, deleted on
  close — cookies, history, cache).
- T022 unsupported-WebView path in `Incognito.kt` (same file) per FR-406
  (`isFeatureSupported` false → option disabled with a clear user-visible
  reason; no session can open; no pseudo-incognito).

### Chunk 4b — 4.1 app wiring (T023–T026)
- T023 `NeoDMApplication.kt`: register `ModuleDescriptor(id=
  "feature-browser", safeModeEligible=false, dependsOn=["core-engine"])`
  next to the `core-engine` registration (`:61-70`); health reports to
  `HealthBus`; Supervisor policy from 2.12 applies unchanged. No starter
  is registered for the browser (no `restartModule` equivalent — the
  Supervisor reports it; note this explicitly in the code comment if the
  Supervisor requires a starter, else register none and record why).
  SHARED FILE with the 5.1 lane's T099 (extractor descriptor) — additive
  appends only, sequential by task order (T023 first).
- T024 `MainActivity.kt`: `browser` destination placeholder in the NavHost,
  behind the `browser_enabled` flag (FR-479) — UI shell only; browser
  screens land in 4.6–4.10. COORDINATION (see §5): re-read MainActivity.kt
  at GO time. If Phase 3's token nav (009 T005) exists, the destination
  lands in THEIR nav structure; if not, it lands in the debug NavHost
  alongside `download`/`health`/`selfheal`. Additive-only: one route +
  one nav item; NO restructuring of Phase 3's nav.
- T025 `app/src/main/AndroidManifest.xml`: `:browser` process manifest
  entries (activity/service declarations for the browser UI host) per
  FR-402. Same file as T018 — do T018+T025's manifest edits in one pass
  to avoid churn; keep the Phase 2.8/2.11 comment style.
- T026 compile check for 4.1 (quickstart §1 three commands) →
  `logs/compile-4-1.md`. No suite execution.

### Chunk 5 — 4.2 handoff (T027–T036)
Tests first, then implementation. Compile check T036 at chunk end.
- T027 `DownloadCaptureTest.kt` (NEW): handoff-assembly unit tests —
  cookies-as-reference + referrer + UA + MIME + disposition →
  `EnqueueRequest` (`sourceType=BROWSER`; cookie VALUE never in the
  request/row/log — grep-backed assertion in the test).
  DESIGN PIN: `DownloadCapture.kt` exposes a pure assembly function
  (inputs → `EnqueueRequest`) that tests call directly; the WebView
  `DownloadListener` callback delegates to it. No WebView in the test.
- T028 `BlobDownloadTest.kt` (NEW): URL-classification unit tests —
  `blob:`/`data:` extractable vs not-extractable, POST-form detection.
  DESIGN PIN: pure classifier function in `BlobDownload.kt`
  (`classify(url, method, contentType): BlobOutcome`); no WebView/JS in
  the test.
- T029 `DownloadCapture.kt` (NEW): `DownloadListener` capture per
  contracts §2.1 (URL, user-agent, content-disposition, MIME, length from
  `onDownloadStart`).
- T030 cookie + referrer handoff in `DownloadCapture.kt` (same file) per
  contracts §2.2: cookies from the correct profile's `CookieManager` as
  an opaque `CredentialRef`; referrer browser-tracked; VALUE never in
  Room/logs/IPC extras. (Production cookie resolution rides
  `CredentialStore`; the Keystore+Tink store is Phase 3.6 — until then the
  reference is stored and resolved only by the in-memory test provider in
  tests, never a value in production code.)
- T031 `BrowserBridge.kt` (NEW, `:app`): engine-side `addWithCookies
  (request)` → `DownloadEngine.enqueue` with `sourceType=BROWSER` per
  contracts §2.6 — timeouts + async; a dead browser process fails the
  handoff with a reason, never hangs the engine. DI: `@Inject`
  constructor taking `DownloadEngine` (check `AppModule.kt` for the
  binding pattern at implement time — the engine is `@Singleton`).
  BOUNDARY: FR-415 also names "the `LinkRefresher` implementor for 4.4"
  on the bridge — that implementor is T051 (lane 4B), NOT this lane;
  T031 is `addWithCookies` only.
- T032 add-flow wiring per contracts §2.3: capture → normal add-flow
  (Phase 3 contract assumed per T004; build against
  `DownloadEngine.enqueue` + `BrowserBridge` if Phase 3's contract is
  unavailable — read the REAL 009 spec at GO time first). Record any UI
  wiring follow-up in `logs/phase3-dependency.md`.
- T033 `BlobDownload.kt` (NEW): `blob:`/`data:` handling per contracts
  §2.4 (JS-bridge byte extraction where the page cooperates → enqueue;
  otherwise clear "not supported" UI + reason, no download row).
- T034 POST-form detection + warning in `BlobDownload.kt` (same file) per
  contracts §2.5 (warn: engine will GET, may 403 / wrong bytes;
  confirmation required before the engine tries).
- T035 `MediaScenarios.kt` (NEW, `:harness`): cookie-gated page scenario
  for SC-4.3 — a page whose file needs a session cookie (serves 403
  without it). Follow the `VerifyScenarios.kt` pattern (`object` +
  `fun ...(): Scenario` with name/handler/serverBehavior/
  expectedEngineBehavior). Wire via `HarnessServer.start(config,
  extraScenarios = ...)` in `Main.kt:126` — do NOT touch `FIRST_LIST` /
  `EXPECTED_COUNT`. Add the scenario entry to `harness/SCENARIOS.md`.
  SHARED FILE: lane 4B's T038/T095 append to `MediaScenarios.kt` later —
  T035 creates it; later appends are sequential, not parallel.
- T036 compile check for 4.2 (quickstart §1 three commands) →
  `logs/compile-4-2.md`. No suite execution.

## 4. File-change table (Phase B)

| File | Change | Tasks |
|---|---|---|
| `specs/010-phase-4-5/logs/baseline.md` | NEW (log) | T001 |
| `specs/010-phase-4-5/logs/harness-inventory.md` | NEW (log) | T002 |
| `specs/010-phase-4-5/logs/dependency-check.md` | NEW (log) | T003 (+ webkit version/licence record) |
| `specs/010-phase-4-5/logs/phase3-dependency.md` | NEW (log) | T004, T032 follow-up |
| `specs/010-phase-4-5/logs/known-discrepancies.md` | NEW (log) | T005 |
| `feature-browser/.../browser/BrowserEngine.kt` | NEW | T006 |
| `feature-browser/.../browser/BrowserFeature.kt` | EDIT (KDoc) | T007 |
| `feature-extractor/.../extractor/ExtractorFeature.kt` | EDIT (KDoc) | T007 |
| `core-runtime/.../runtime/DeviceProfile.kt` | EDIT (2 KDocs) | T007 |
| `feature-extractor/.../extractor/Extractor.kt` | NEW | T008 |
| `feature-extractor/.../extractor/FakeExtractor.kt` | NEW | T009 |
| `core-engine/.../engine/DownloadEngine.kt` | EDIT (4 fields) | T010 |
| `core-engine/.../engine/EngineImpl.kt` | EDIT (enqueue row map) | T010 |
| `core-data/.../data/Migrations.kt` | EDIT (MIGRATION_3_4) | T011 |
| `core-data/.../data/NeoDMDatabase.kt` | EDIT (version 4 + entities) | T011 |
| `core-data/.../data/DataModule.kt` | EDIT (register migration) | T011 |
| `core-data/.../data/PlaylistSegmentEntity.kt` | NEW | T011 |
| `core-data/.../data/SiteRuleEntity.kt` | NEW | T011 |
| `core-data/schemas/.../NeoDMDatabase/4.json` | NEW (regenerated) | T011 |
| `core-data/src/test/.../data/MigrationTest.kt` | EDIT (v3→v4 legs) | T011 (see §2.3) |
| `feature-browser/.../browser/BrowserDb.kt` | NEW | T012 |
| `feature-browser/schemas/...` | NEW (schema JSON) | T012 |
| `core-data/.../data/EngineSettings.kt` | EDIT (7 keys, iface+impl) | T013 |
| `feature-extractor/src/test/.../ExtractorContractTest.kt` | NEW | T014 |
| `feature-browser/src/test/.../BrowserArchitectureTest.kt` | NEW | T014 |
| `feature-browser/build.gradle.kts` | EDIT (webkit impl + archunit test dep) | T014, T017 |
| `gradle/libs.versions.toml` | EDIT (webkit version — verified first) | T017 |
| `feature-browser/src/test/.../TabStateTest.kt` | NEW | T015 |
| `feature-browser/src/test/.../IncognitoTest.kt` | NEW | T016 |
| `feature-browser/.../browser/SystemWebViewEngine.kt` | NEW | T017 |
| `feature-browser/.../browser/BrowserProcess.kt` | NEW | T018 |
| `feature-browser/src/main/aidl/...` | NEW (AIDL, first in project) | T018 |
| `app/src/main/AndroidManifest.xml` | EDIT (process + UI host entries) | T018, T025 |
| `feature-browser/.../browser/Tabs.kt` | NEW | T019, T020 |
| `feature-browser/.../browser/Incognito.kt` | NEW | T021, T022 |
| `app/.../neodm/NeoDMApplication.kt` | EDIT (descriptor) | T023 |
| `app/.../neodm/MainActivity.kt` | EDIT (browser destination) | T024 |
| `specs/010-phase-4-5/logs/compile-4-1.md` | NEW (log) | T026 |
| `feature-browser/src/test/.../DownloadCaptureTest.kt` | NEW | T027 |
| `feature-browser/src/test/.../BlobDownloadTest.kt` | NEW | T028 |
| `feature-browser/.../browser/DownloadCapture.kt` | NEW | T029, T030 |
| `app/.../neodm/BrowserBridge.kt` | NEW | T031 |
| `feature-browser/.../browser/BlobDownload.kt` | NEW | T033, T034 |
| `harness/.../scenarios/MediaScenarios.kt` | NEW | T035 |
| `harness/src/main/kotlin/.../harness/Main.kt` | EDIT (extraScenarios) | T035 |
| `harness/SCENARIOS.md` | EDIT (entry) | T035 |
| `specs/010-phase-4-5/logs/compile-4-2.md` | NEW (log) | T036 |

## 5. Coordination / shared-file protocol (read at GO)

- **MainActivity.kt (T024) vs Phase 3 lane (009 T005 nav rebuild)**:
  re-read the file at GO. If 009's token nav exists, land the `browser`
  destination in it; else use the debug NavHost. Additive-only, no nav
  restructuring. If a Phase 3 lane is mid-edit on the file, wait for its
  chunk to land, then append.
- **EngineSettings.kt (T013)**: only this lane ADDS keys in spec 010
  (other lanes read them). Phase 3 lanes may append their own keys —
  append at the end of the key list, never reorder.
- **Migrations.kt / DataModule / NeoDMDatabase (T011)**: only this lane
  touches the v3→v4 migration in spec 010. No other 010 lane writes it.
- **NeoDMApplication.kt (T023)**: the 5.1 lane's T099 appends the
  extractor descriptor to the same registration block — sequential
  appends, T023 first.
- **MediaScenarios.kt (T035)**: created here; lane 4B T038/T095 append
  later. No parallel appends.
- **EngineImpl.kt (T010)**: only the enqueue row map in this lane; other
  010 lanes touch different regions (5.3 T121 publish wiring) — keep the
  edit to the `:1447` construction site.
- **app manifest (T018/T025)**: additive entries only; keep the existing
  Phase 2.8/2.11 comment style. T074's runtime permissions are lane 4B —
  do NOT add them here.
- **Phase 2 gate**: Phase B starts only on GO, after the gate closes.
  If the gate is still running at GO, do NOT start builds — report back
  instead.

## 6. Compile commands (per chunk; quickstart §1)

```bash
~/workspace/project-neo/sandbox/run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :feature-browser:compileDebugKotlin :feature-extractor:compileDebugKotlin :app:compileDebugKotlin
~/workspace/project-neo/sandbox/run-build.sh :core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :core-runtime:compileDebugUnitTestKotlin :feature-browser:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin
~/workspace/project-neo/sandbox/run-build.sh assembleDebug
```
Refresh truststore before every build (`sandbox/refresh-truststore.sh`).
Quoting trap (`~/AGENTS.md`): no single/double quotes, backticks, or bare
`$` inside the chroot block. A compile failure stops the line — the next
chunk does not start on a red build. Test code is compiled by the second
command; test EXECUTION waits for the combined Phases 4–5 gate.

## 7. What this lane does NOT do

- Phase 5 (5.2–5.7) — not in scope; T008/T009/T014 are the only extractor
  files here, and only the interface + fake + contract tests.
- Lane 4B stories: 4.3 sniffer (T037–T042), 4.5 blocker (T043–T048),
  4.4 refresh (T049–T055, incl. T054 `CompositeLinkRefresher`), 4.6 nav UX
  (T056–T065), 4.7 web platform (T066–T075, incl. T074 permissions).
- 4.11 release gate (T145–T148) and readiness T149–T152 (combined-gate
  readiness, separate work after the full phase).
- No WebView behaviour claimed from JVM tests (Decision 4-8) — on-device
  rows stay open for Phase 8.2.
- No YouTube/NewPipe/yt-dlp/DRM, no silent background refresh, no
  pseudo-incognito, no credential VALUES anywhere (references only).
- No GitHub push, no CI.

## 8. Risks / open items for the combined gate

- **R1 — MainActivity coordination**: Phase 3's nav rebuild may land
  before/after T024; the plan handles both, but a mid-edit collision is
  possible — re-read at GO, append only.
- **R2 — AIDL first use**: no AIDL exists in the project; if the library
  plugin needs extra config for AIDL, that surfaces at the chunk-4a
  compile — report, do not silently switch transports.
- **R3 — androidx.webkit version**: verified at implement time from Maven
  Central; if the newest stable needs a higher minSdk or conflicts, record
  and pin the newest compatible version instead — never claim first.
- **R4 — T010 row mapping**: the task text says "request type only" but
  the row construction must copy the fields — done in this plan (§1).
  If `DownloadValidation` gains a rule for these fields later, it is a
  follow-up, not this lane's.
- **R5 — `browser_enabled` gating in T024**: the flag key is added in
  T013; the destination reads it via `EngineSettings.browserEnabled`.
  If Phase 3's nav already gates destinations differently, follow 009.
- **R6 — WebView on-device rows**: SC-4.1 (process-kill restore) and
  SC-4.2 (incognito isolation) are proven on-device only — the JVM tests
  (T015/T016) prove the state machine + lifecycle, never the WebView.

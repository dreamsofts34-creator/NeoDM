# Tasks: Phases 4–5 Combined — Browser Module + Extractor Module

**Input**: Design documents from `/specs/010-phase-4-5/` (spec.md, plan.md, research.md, data-model.md, contracts/phase-4-5.md, quickstart.md)

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/

**Tests**: Tests are included — the spec's success criteria (SC-4.1–SC-4.15, SC-5.1–SC-5.7) explicitly require harness proof in the combined gate, and quickstart.md §2 names the suites. Tests are written first per user story and must FAIL before implementation where they cover new behaviour — **but they are NOT executed during this build**: each test task is compile-checked only (`compileDebugUnitTestKotlin`), and execution waits for the combined Phases 4–5 verification pass (one gate + one proof, owner workflow decision 2026-11-27; 24-hour deadline — one final verification run only, no repeated testing). A test task is done when the test code compiles and would fail against the unimplemented code by inspection (assertions reference behaviour that does not exist yet).

**Organization**: Tasks are grouped by micro-phase, then by user story, to enable independent implementation and testing of each story.

**Execution order rule (binding)**: Within each user story, tasks execute in **section order, not ID order** — the "Tests for User Story N" subsection is written first (tests MUST FAIL before implementation, compile-checked only), then the "Implementation for User Story N" subsection. Task IDs are stable labels for traceability only; a higher ID never means "do this later" when the task sits in an earlier section. Micro-phase order (Setup → Foundational → 4.1 → 4.2 → 4.3 + 4.5 → 4.4 → 4.6 + 4.7 + 4.8 + 4.9 → 4.10 → 5.1 → 5.2 → 5.3 → 5.4 → 5.5 → 5.6 → 5.7 → 4.11 → readiness) governs across micro-phases, per plan.md §Dependencies & Execution Order.

**Project rules (non-negotiable)**: Android only (Kotlin + Jetpack Compose, Material 3, official Compose Navigation first). Research first, never guess — source every external fact; new dependency versions/licences are verified at implement time from Maven Central / official docs, never claimed. Library-first UI: browser screens use the design tokens + library components; Hallmark + UI/UX Pro Max gates on the browser UI. Test only what changed or is new (delta testing) — in this build that means compile checks only; the suites run once, in the combined gate. Report honestly what was verified and what was not. **Local verification only**: every JVM needs `-Djava.net.preferIPv4Stack=true` (JAVA_TOOL_OPTIONS carries it); refresh the truststore before every build (`~/workspace/project-neo/sandbox/refresh-truststore.sh`); stop the host Gradle daemon first (`./gradlew --stop`) if the daemon lock blocks; run builds/tests with `~/workspace/project-neo/sandbox/run-build.sh [task...]`. **NEVER push to GitHub and NEVER run CI** — owner rule: all phases (0–9) complete locally first.

**Carried-forward numbers (do not re-decide)**: live browser tabs LOW 2 / MID 4 / HIGH 8 (`DeviceProfile.browserTabs`); HLS parallel segments LOW 3 / MID 6 / HIGH 8 (`DeviceProfile.hlsParallelSegments`); retryable = timeouts, resets, 408, 429, 5xx except 507; never-retry = 400/401/403/404/405/410/413/415/422/451/507; `Retry-After` honoured on 429 and 503, capped at 300 s; backoff 2 s doubling, capped at 60 s, ±25% jitter; stall threshold 20 s; parser caps: manifest 1 MiB, segments 10,000 per playlist; renderer loop-guard 3 crashes per tab; breaker ≥3 failures/10 min, 10-minute cooldown (2.12).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[P] per shared file**: At most one task appending to a given file keeps `[P]`; the other tasks appending to that same file run sequentially after it (they would otherwise merge-conflict). Shared files in this spec: `EngineSettings.kt` (browser keys), `Migrations.kt` (one migration — sequential by design), `EngineImpl.kt` (playlist wiring), `BrowserHarnessTest.kt` (4.x stories), `PlaylistHarnessTest.kt` (5.3/5.5 stories).
- **[Story]**: Which user story this task belongs to (e.g., US-4.1, US-5.3)
- Include exact file paths in descriptions

## Path Conventions

- Browser: `feature-browser/src/main/java/com/dreamsofts/neodm/browser/`
- Extractor: `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/`
- Engine: `core-engine/src/main/java/com/dreamsofts/neodm/engine/`
- Data: `core-data/src/main/java/com/dreamsofts/neodm/data/`
- Runtime: `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/`
- Harness: `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/`
- App: `app/src/main/java/com/dreamsofts/neodm/`
- Tests: `feature-browser/src/test/java/com/dreamsofts/neodm/browser/`, `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/`, `core-engine/src/test/java/com/dreamsofts/neodm/engine/`, `core-data/src/test/java/com/dreamsofts/neodm/data/`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Confirm the baseline is green and the harness hooks this combined spec needs exist before any code changes.

- [x] T001 Verify baseline green via the sandbox recipe (`~/workspace/project-neo/sandbox/refresh-truststore.sh`, then `~/workspace/project-neo/sandbox/run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :feature-browser:compileDebugKotlin :feature-extractor:compileDebugKotlin :app:compileDebugKotlin assembleDebug`) and record the baseline result in `specs/010-phase-4-5/logs/baseline.md` (create `logs/`; compile checks only — no suite execution, per the workflow rule)
- [x] T002 [P] Confirm which harness scenarios already exist (28 registered, `EXPECTED_COUNT = 28` in `ScenarioRegistry.kt`: range, fault, change, error, redirect, signed-url, slow-range, verify/corrupted-byte, FTP, proxy, captive-portal, …) and list the missing hooks this spec needs (`media-pages`, `hls-manifests`, `dash-manifests`, `signed-playlist-expiry`) that the 4.3/4.5/5.2/5.3/5.5 tasks must add
- [x] T003 [P] Verify the dependency gaps: no `androidx.webkit`, no `media3`, no `jsoup`, no readability entry in `gradle/libs.versions.toml` (verified by grep 2026-11-27) — record in `specs/010-phase-4-5/logs/dependency-check.md` which dependencies each micro-phase needs and that versions/licences are verified at implement time, not assumed
- [x] T004 [P] Confirm the Phase 3 dependency state: no `specs/009-*` dir exists (verified 2026-11-27); record in `logs/phase3-dependency.md` the assumed contracts (a `browser` navigation destination + a browser→add-flow entry point via `DownloadEngine.enqueue`/`BrowserBridge`) and that 4.2/4.10/5.3 build against the engine seam if Phase 3's contracts are unavailable, with UI wiring as a recorded follow-up
- [x] T005 [P] Record the two known doc discrepancies to fix in this spec (research Decisions 4-0/4-1): automation-design.md's stale "Phase 4–5: scheduler/queue" build-order line (OQ-5) and the four swapped phase labels (`BrowserFeature.kt`, `ExtractorFeature.kt`, `DeviceProfile.browserTabs`/`hlsParallelSegments` KDocs) — in `logs/known-discrepancies.md`

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Pure interfaces + data model every micro-phase depends on — `BrowserEngine`, `Extractor`, `EnqueueRequest` extension, Room v3 → v4 migration, `browser.db` skeleton. No engine/browser UI wiring here.

**⚠️ CRITICAL**: No user story work can begin until this phase is complete.

- [ ] T006 Implement the `BrowserEngine` interface in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BrowserEngine.kt` per contracts §1.1 (`openTab`, `loadUrl`, `setDownloadListener`, `cookiesFor(url)`, `sniffedMedia`, `suspendTab`, `closeTab`, `restoreTab`, `goBack`, `goForward`, `reload`, `findInPage`, `setDesktopMode`) — interface only, no WebView code
- [ ] T007 [P] Correct the four swapped phase labels (FR-408): `BrowserFeature.kt` ("arrives in Phase 4"), `ExtractorFeature.kt` ("arrives in Phase 5"), `DeviceProfile.browserTabs` KDoc ("Phase 4 consumer"), `DeviceProfile.hlsParallelSegments` KDoc ("Phase 5 consumer")
- [ ] T008 [P] Implement the `Extractor` interface + `ExtractResult` types in `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/Extractor.kt` per contracts §9.1 (title, streams progressive/video-only/audio-only, manifest URLs, metadata, subtitles where native; typed "not supported" result)
- [ ] T009 [P] Implement `FakeExtractor` in `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/FakeExtractor.kt` per spec US-5.1 (deterministic fake: one progressive stream + one HLS manifest URL for a known test URL; "not supported" for everything else)
- [ ] T010 Extend `EnqueueRequest` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/DownloadEngine.kt` with optional `referrer: String?`, `cookieRef: CredentialRef?`, `userAgent: String?`, `sourceType: SourceType = SourceType.DIRECT` per contracts §2.2 (FR-411) — request type only, no row change (columns already exist on `DownloadEntity`)
- [ ] T011 Implement the Room v3 → v4 migration: `CREATE TABLE playlist_segments …` per data-model §1.2 + `CREATE TABLE site_rules …` per §1.3 + `ALTER TABLE downloads ADD COLUMN liveRecording INTEGER NOT NULL DEFAULT 0` per §1.4, in `core-data/src/main/java/com/dreamsofts/neodm/data/Migrations.kt` (`Migration(3, 4)`), registered in `DataModule`; entities `PlaylistSegmentEntity.kt` + `SiteRuleEntity.kt`; regenerate + commit the schema JSONs under `core-data/schemas/` (copy regenerated JSONs into the real tree immediately — the sandbox rsync `--delete` wipes them from the sandbox copy)
- [ ] T012 [P] Add the `browser.db` Room skeleton in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BrowserDb.kt` per data-model §2 (version 1: tabs, bookmarks, history, reading_list, permissions_per_site, site_settings, search_engines) — entities + DAOs only, no UI; schema JSON committed under the browser module's schemas dir
- [ ] T013 [P] Add the browser DataStore keys in `core-data/src/main/java/com/dreamsofts/neodm/data/EngineSettings.kt` per data-model §1.5 (`browser_enabled` default false, `ad_blocker_enabled` default true, `search_engine`, `search_suggest_enabled` default false, `https_only_mode` default false, `data_saver_enabled` default false, `default_ua_profile` nullable)
- [ ] T014 [P] Add contract tests for the `Extractor` interface in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorContractTest.kt` per spec US-5.1 (pass against the fake; fail against an unimplemented extractor by inspection) + architecture test in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/BrowserArchitectureTest.kt` (no file outside the engine implementation references a `WebView` class — ArchUnit, FR-401)

---

## 4.1 WebView shell

### Tests for User Story 4.1 (multi-tab browsing) + User Story 4.2 (incognito)

- [ ] T015 [P] Add tab state-machine unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/TabStateTest.kt` covering open/close/reorder/group/pin/duplicate/close-others/recently-closed transitions, suspension order (LRU, pinned last), and restore (URL + scroll + form state)
- [ ] T016 [P] Add incognito profile-lifecycle unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/IncognitoTest.kt` with a fake `WebViewFeature` gate (supported → profile created on session open, deleted on close; unsupported → incognito option disabled, no session can open)

### Implementation for User Story 4.1 (multi-tab browsing)

- [ ] T017 Implement `SystemWebViewEngine` (WebView behind `BrowserEngine`) in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/SystemWebViewEngine.kt` per contracts §1.1 (all `BrowserEngine` methods; WebView never leaks outside this file)
- [ ] T018 Implement the `:browser` process + bound-service IPC in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BrowserProcess.kt` + manifest entries in `app/src/main/AndroidManifest.xml` per contracts §1.2 (`android:process=":browser"`, `WebView.setDataDirectorySuffix(":browser")`, lazy start — process opens only when the user opens the browser)
- [ ] T019 Implement the tab model + persistence in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/Tabs.kt` per contracts §1.5 (tab `{id, url, title, favicon, snapshot, scroll/form state, profile, group, pinned}` in `browser.db`; restore after process death and browser-process kill)
- [ ] T020 Implement tab suspension in `Tabs.kt` (same file) per contracts §1.4 (live cap `DeviceProfile.browserTabs` LOW 2 / MID 4 / HIGH 8; LRU-first, pinned last; snapshot + state saved before WebView destroy; restore on tap)

### Implementation for User Story 4.2 (incognito)

- [ ] T021 Implement multi-profile incognito in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/Incognito.kt` per contracts §1.6 (`WebViewFeature.MULTI_PROFILE`; one `Profile` per session, deleted on close — cookies, history, cache)
- [ ] T022 Implement the unsupported-WebView path in `Incognito.kt` (same file) per FR-406 (`isFeatureSupported` false → incognito option disabled with a clear user-visible reason; no session can open; no pseudo-incognito)
- [ ] T023 [P] Register the browser `ModuleDescriptor` (`id="feature-browser"`, `safeModeEligible=false`, depends on `core-engine`) in `app/src/main/java/com/dreamsofts/neodm/NeoDMApplication.kt` per FR-407 (health reports to `HealthBus`; Supervisor policy from 2.12 applies unchanged)
- [ ] T024 [P] Add the browser destination placeholder to the app navigation (a `browser` destination in `MainActivity.kt`'s NavHost, behind the `browser_enabled` flag — FR-479) — UI shell only; the browser screens land in 4.6–4.10
- [ ] T025 [P] Add the `:browser` process manifest entries (activity/service declarations for the browser UI host) in `app/src/main/AndroidManifest.xml` (FR-402)
- [ ] T026 Compile check for 4.1 (`:feature-browser:compileDebugKotlin :feature-browser:compileDebugUnitTestKotlin :app:compileDebugKotlin assembleDebug`) — record in `specs/010-phase-4-5/logs/compile-4-1.md`; no suite execution, per the workflow rule

---

## 4.2 DownloadListener → engine handoff

### Tests for User Story 4.3 (login-protected download) + User Story 4.4 (blob/data/POST)

- [ ] T027 [P] Add handoff-assembly unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/DownloadCaptureTest.kt` covering cookies-as-reference + referrer + UA + MIME + disposition → `EnqueueRequest` (sourceType=BROWSER; cookie VALUE never in the request/row/log — grep-backed assertion)
- [ ] T028 [P] Add URL-classification unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/BlobDownloadTest.kt` covering `blob:`/`data:` extractable vs not-extractable and POST-form detection

### Implementation for User Story 4.3 (login-protected download)

- [ ] T029 Implement `DownloadListener` capture in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/DownloadCapture.kt` per contracts §2.1 (URL, user-agent, content-disposition, MIME, length from `onDownloadStart`)
- [ ] T030 Implement cookie + referrer handoff in `DownloadCapture.kt` (same file) per contracts §2.2 (cookies from the correct profile's `CookieManager` as an opaque `CredentialRef`; referrer browser-tracked; VALUE never in Room/logs/IPC extras)
- [ ] T031 Implement `BrowserBridge` (engine side) in `app/src/main/java/com/dreamsofts/neodm/BrowserBridge.kt` per contracts §2.6 (`addWithCookies(request)` → `DownloadEngine.enqueue` with `sourceType=BROWSER`; timeouts + async — a dead browser process fails the handoff with a reason, never hangs the engine)
- [ ] T032 Wire the capture through the normal add-flow (Phase 3 contract assumed per T004; build against `DownloadEngine.enqueue` + `BrowserBridge` if Phase 3's contract is unavailable and record the UI wiring as a follow-up in `logs/phase3-dependency.md`) per contracts §2.3

### Implementation for User Story 4.4 (blob/data/POST)

- [ ] T033 Implement `blob:`/`data:` handling in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BlobDownload.kt` per contracts §2.4 (JS-bridge byte extraction where the page cooperates → enqueue; otherwise clear "not supported" UI + reason, no download row)
- [ ] T034 Implement POST-form detection + warning in `BlobDownload.kt` (same file) per contracts §2.5 (user warned the engine will GET and may 403 / wrong bytes; confirmation required before the engine tries)
- [ ] T035 [P] Add the harness cookie-gated page scenario in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/MediaScenarios.kt` (new file; a page whose file needs a session cookie — serves 403 without it) for SC-4.3
- [ ] T036 Compile check for 4.2 (same three commands as T026) — record in `logs/compile-4-2.md`; no suite execution

---

## 4.3 Media sniffer

### Tests for User Story 4.5 (media panel)

- [x] T037 [P] Add sniffer-classification unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/MediaSnifferTest.kt` covering extension/MIME → media type, playlist-URL routing, the exclusions (POST / post-redirect / blob / MSE excluded by construction), and per-tab clearing (observations die with the tab, FR-420)
- [x] T038 [P] Add the harness media-page scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/MediaScenarios.kt` (same file as T035): direct-MP4 page, HLS page (playlist URL), MSE/blob page — for SC-4.5

### Implementation for User Story 4.5 (media panel)

- [x] T039 Implement the sniffer in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/MediaSniffer.kt` per contracts §3.1–§3.2 (`shouldInterceptRequest` observer; suffix/MIME match; no body reads; no per-request allocation; POST/redirect/blob/MSE excluded by construction and stated in the panel)
- [x] T040 Implement the "Media on this page" panel (Compose, design tokens, library components first) in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/MediaPanel.kt` per FR-416/FR-418/FR-419 (type + size where known; source stated per entry; playlist → extractor route; blob/MSE page → honest "nothing observable" + extractor suggestion)
- [ ] T041 Wire the panel into the browser UI (per-tab, cleared with the tab, never persisted — FR-420) and apply the Hallmark + UI/UX Pro Max gates to the panel (record the gate result in `logs/hallmark-4-3.md`)
- [x] T042 Compile check for 4.3 — record in `logs/compile-4-3.md`; no suite execution

---

## 4.5 Ad/tracker blocking

### Tests for User Story 4.7 (ads blocked, downloads never blocked)

- [x] T043 [P] Verify the filter-list licence and record it in `specs/010-phase-4-5/logs/filter-list-license-check.md` per contracts §5.1 (licence, attribution, share-alike terms; on conflict use the own/permissive-list fallback — NEVER ship an unchecked GPL/CC-BY-SA list). This task must complete before T045 lands any list.
- [x] T044 [P] Add filter-matching unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/AdBlockerTest.kt` covering list matching, the capture-never-blocked regression (a `DownloadListener` event fires on a page with blocked ads), and list-update failure keeps the old list

### Implementation for User Story 4.7 (ads blocked, downloads never blocked)

- [x] T045 Implement the blocker in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/AdBlocker.kt` per contracts §5.2–§5.5 (`shouldInterceptRequest` matching against the shipped list; compiled matcher — no per-request list scan; ON by default; per-site off via `site_settings`)
- [x] T046 Implement the list updater in `AdBlocker.kt` (same file) per FR-432 (data download only, never executable code; failed update keeps the old list)
- [x] T047 Wire the blocker toggle into the browser settings (DataStore `ad_blocker_enabled`, default true — data-model §1.5) and the per-site off switch into site settings
- [x] T048 Compile check for 4.5 — record in `logs/compile-4-5.md`; no suite execution

---

## 4.4 Expired-link refresh (browser flow)

### Tests for User Story 4.6 (expired link resumes)

- [x] T049 [P] Add refresh match-rule unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/LinkRefreshFlowTest.kt` covering name+size+ETag match → resume, mismatch → restart with reason, no-match → stays FAILED, user cancel ends the wait, null validator is "not observed" (never a match)
- [x] T050 [P] Add the harness short-expiry signed-link scenario reuse note: the 2.4 `signed-url-expiry` scenario covers the engine side; this task adds the browser-side refresh-session driver in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/LinkRefreshFlowTest.kt` (same file — fake listener events matched against a stored row)

### Implementation for User Story 4.6 (expired link resumes)

- [x] T051 Implement the browser `LinkRefresher` in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/LinkRefreshFlow.kt` per contracts §4.1–§4.2 (the 2.4 contract, defined once; at most once per expiry; cancellable; never retried by looping)
- [ ] T052 Implement the refresh notification + referrer-page open in `LinkRefreshFlow.kt` (same file) per FR-423 (posts through the existing `LinkExpiredNotifier` channel; tap opens the stored referrer page in the browser)
- [x] T053 Implement the listener-event matching in `LinkRefreshFlow.kt` (same file) per contracts §4.3–§4.5 (next `DownloadListener` event matched by name+size+ETag → `RefreshedLink`; match → same-offset resume; mismatch → restart with reason; no match → stays FAILED; session bounded by match/mismatch/cancel/tab-close)
- [ ] T054 Implement the `CompositeLinkRefresher` in `app/src/main/java/com/dreamsofts/neodm/CompositeLinkRefresher.kt` (new file) per FR-483 + wire the browser implementor into it (the browser provides its implementor to the composite; the composite is the single `LinkRefresher` bound to the engine's `optionalLinkRefresher` slot — neither implementor binds to the engine directly). Routing by the row's `sourceType` (`BROWSER` → browser, `EXTRACTOR` → extractor, else browser-if-referrer-else-null).
- [ ] T055 Compile check for 4.4 — record in `logs/compile-4-4.md`; no suite execution

---

## 4.6 Chrome-class navigation UX

### Tests for User Story 4.8 (30 tabs on low-end) + User Story 4.9 (omnibox)

- [x] T056 [P] Add tab-cap + suspension-order unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/TabCapTest.kt` covering live cap per tier (LOW 2 / MID 4 / HIGH 8), LRU order, pinned-last, and restore (URL + scroll + form state)
- [x] T057 [P] Add suggestion-ranking unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/OmniboxTest.kt` covering history/bookmark ranking, paged queries, and the suggest opt-in (off by default → no network call)

### Implementation for User Story 4.8 (30 tabs on low-end)

- [x] T058 Implement the tab switcher grid + groups + pinned + reorder + duplicate + close-others + recently-closed in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/TabSwitcher.kt` (Compose, design tokens, library components first) per FR-436/FR-437
- [x] T059 Implement tab suspension enforcement in `TabSwitcher.kt` (same file) + `Tabs.kt` per FR-438/FR-444 (live cap enforced on every tab open; suspension saves snapshot + state first; 30 tabs on LOW tier stay in the 2.13 memory budget — proven on-device, SC-4.8)
- [x] T060 Implement tab restore after process death/crash in `Tabs.kt` per FR-437 (restore from `browser.db`, including recently-closed)

### Implementation for User Story 4.9 (omnibox)

- [x] T061 Implement the omnibox in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/Omnibox.kt` per contracts §6.1 (unified URL+search; suggestions from indexed, paged history/bookmark queries; search-engine suggest opt-in, off by default; search-engine choice from `search_engines`; paste-and-go)
- [x] T062 Implement back/forward long-press history + pull-to-refresh + swipe gestures + per-site zoom/text-size + desktop mode in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BrowserChrome.kt` per FR-439–FR-443 (history menu per tab; zoom/text-size/desktop remembered per site in `site_settings`)
- [x] T063 [P] Apply the Hallmark + UI/UX Pro Max gates to the tab switcher + omnibox (record in `logs/hallmark-4-6.md`)
- [x] T064 [P] Add the 50k-row history performance fixture (seed script / test data builder) in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/HistoryPerfTest.kt` — query latency asserted against the budget (on-device measurement recorded in the gate; JVM asserts the query plan uses the index)
- [x] T065 Compile check for 4.6 — record in `logs/compile-4-6.md`; no suite execution

---

## 4.7 Web-platform completeness

### Tests for User Story 4.10 (uploads, logins, video) + User Story 4.11 (safe links)

- [x] T066 [P] Add permission-state-machine unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/WebPlatformTest.kt` covering per-site prompt → remember → camera/mic/location never default ALLOW, and the intent-confirmation rule (every `intent://` needs confirmation)
- [x] T067 [P] Add scheme-classification unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/WebPlatformTest.kt` (same file) covering `intent://`/custom-scheme/app-links, cert-error handling, HTTPS-only fallback, Safe Browsing flag, DNT/GPC, per-site JS toggle

### Implementation for User Story 4.10 (uploads, logins, video)

- [ ] T068 Implement `onShowFileChooser` (camera/gallery/files) in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/WebPlatform.kt` per FR-445 (chooser offers all three; upload completes)
- [x] T069 Implement the permission manager in `WebPlatform.kt` (same file) per contracts §6.3 (per-site prompt for camera/mic/location/notifications, remembered in `permissions_per_site`; never default ALLOW for camera/mic/location)
- [x] T070 Implement `window.open`/`target=_blank`/multi-window → new tab, popup blocker, JS dialogs, HTTP-auth dialog, `beforeunload` in `WebPlatform.kt` (same file) per FR-447/FR-448
- [x] T071 Implement fullscreen video (`onShowCustomView`) + Picture-in-Picture in `WebPlatform.kt` (same file) per FR-449 (returning restores the page)

### Implementation for User Story 4.11 (safe links)

- [x] T072 Implement cert-error interstitial + `intent://`/custom-scheme/app-link confirmation + print/save-as-PDF in `WebPlatform.kt` (same file) per FR-450–FR-452 (interstitial never silently bypasses; external app opens only after confirmation, every time)
- [x] T073 Implement Safe Browsing flag, HTTPS-only mode (with user-told fallback), third-party-cookie control, DNT/GPC, per-site JS toggle in `WebPlatform.kt` (same file) per FR-453 (each honoured per site from `site_settings` + DataStore keys)
- [ ] T074 Add the manifest runtime permissions in `app/src/main/AndroidManifest.xml` per FR-456 (CAMERA, RECORD_AUDIO, ACCESS_FINE_LOCATION — runtime-granted; denied degrades that one feature with a clear reason)
- [ ] T075 Compile check for 4.7 — record in `logs/compile-4-7.md`; no suite execution. The web-compat checklist (FR-454) is an on-device gate input (T147), not a compile check.

---

## 4.8 Browser data

### Tests for User Story 4.12 (bookmarks, history, autofill)

- [ ] T076 [P] Add history-query + bookmark-tree unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/BrowserDataTest.kt` covering indexed paged queries, range-clear, search, bookmark tree operations, and HTML import/export round-trip (exact)

### Implementation for User Story 4.12 (bookmarks, history, autofill)

- [ ] T077 Implement bookmarks (folders, add/edit/delete, HTML import/export) in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BrowserData.kt` per FR-457 (round-trip exact)
- [ ] T078 Implement history (indexed, paged, range-clear, search) in `BrowserData.kt` (same file) per FR-458 (50k rows keep omnibox suggestions in budget — measured on-device, SC-4.12)
- [ ] T079 Implement speed-dial / new-tab page in `BrowserData.kt` (same file) per FR-459
- [ ] T080 Implement the reading list (offline MHTML saves) in `BrowserData.kt` (same file) per FR-460 (saved page opens offline; MHTML file in app-private storage, path in `reading_list`)
- [ ] T081 Implement the downloads-from-this-site panel in `BrowserData.kt` (same file) per FR-461 (per-site download history from the main DB via IPC — the browser never opens the main DB)
- [ ] T082 Implement form-state restore in `BrowserData.kt` (same file) per FR-463 (tab form input survives suspension and process death)
- [ ] T083 Compile check for 4.8 — record in `logs/compile-4-8.md`; no suite execution. Autofill (FR-462) is Android-framework behaviour — proven on-device with an installed password manager (SC-4.12), not by a unit test.

---

## 4.9 Page tools

### Tests for User Story 4.13 (reader, save, lite)

- [ ] T084 [P] Verify the reader-mode library licence and record it in `specs/010-phase-4-5/logs/reader-license-check.md` per contracts §5.4 (licence, attribution; on conflict use own extraction — NEVER ship an unchecked library). This task must complete before T086 lands any reader library.
- [ ] T085 [P] Add reader-availability classification unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/PageToolsTest.kt` covering article vs non-article classification (non-article → "not available", never a broken extraction), lite-mode data reduction (images blocked), and the page-tools-never-block-capture regression (a capture fires with lite mode on and reader mode open — FR-471)

### Implementation for User Story 4.13 (reader, save, lite)

- [ ] T086 Implement find-in-page + reader mode in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/PageTools.kt` per FR-465/FR-466 (Readability-type extraction with the verified library or the own-extraction fallback; 20 article sites in the gate)
- [ ] T087 Implement save page (MHTML/PDF) + share + page info (security/cert) + view-source in `PageTools.kt` (same file) per FR-467/FR-468 (saved page opens offline)
- [ ] T088 Implement UA switcher + text size + data-saver/lite mode in `PageTools.kt` (same file) per FR-469/FR-470 (per-site, remembered; lite mode blocks images with measured data reduction)
- [ ] T089 Compile check for 4.9 — record in `logs/compile-4-9.md`; no suite execution

---

## 4.10 Link/page grabber + long-press menu

### Tests for User Story 4.14 (grab a gallery)

- [ ] T090 [P] Add grabber-selection + filter unit tests in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/GrabberTest.kt` covering type/size/regex filters, select-all, and the batch-add path (selection → normal add-flow, nothing silently queued)

### Implementation for User Story 4.14 (grab a gallery)

- [ ] T091 Implement the long-press menu in `feature-browser/src/main/java/com/dreamsofts/neodm/browser/Grabber.kt` per contracts §7.1 ("Download with NeoDM", "Open in new tab", "Copy link" on link/image/video)
- [ ] T092 Implement the page grabber in `Grabber.kt` (same file) per contracts §7.2–§7.3 (links/images/media with type/size, filterable by type/size/regex, select-all, virtualized list; selection → normal add-flow 3.8)
- [ ] T093 Implement the download badge + in-browser progress panel in `Grabber.kt` (same file) per FR-476 (live engine progress for browser-captured downloads via the IPC event channel)
- [ ] T094 Implement per-site auto-capture rules in `Grabber.kt` (same file) per contracts §7.4 (`site_rules` ASK/AUTO/NEVER + folder + UA + max connections + extra headers ref; read over IPC, never by opening the main DB)
- [ ] T095 [P] Add the 500-image gallery harness page to `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/MediaScenarios.kt` (same file as T035/T038) for SC-4.14 (grab → select → queue; list virtualized)
- [ ] T096 Compile check for 4.10 — record in `logs/compile-4-10.md`; no suite execution

---

## 5.1 Extractor interface + fake implementation

### Tests for User Story 5.1 (one interface)

- [x] T097 [P] Add the architecture test in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorArchitectureTest.kt` (no feature code calls a parser directly — all extraction goes through `Extractor`, FR-504) — extends the T014 contract tests
- [x] T098 [P] Add the app media-flow end-to-end test with the fake in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/MediaFlowTest.kt` (sniffer → extractor → picker → engine enqueue with the fake; asserts `ExtractResult` shapes)

### Implementation for User Story 5.1 (one interface)

- [x] T099 Register the extractor `ModuleDescriptor` (`id="feature-extractor"`, `safeModeEligible=false`) in `app/src/main/java/com/dreamsofts/neodm/NeoDMApplication.kt` per FR-505 (health reports to `HealthBus`; Supervisor policy from 2.12 applies unchanged; the extractor never downloads, never writes the DB)
- [x] T100 Wire the fake extractor behind a debug/test seam (the app media flow can run end-to-end with the fake before any real parser exists) per FR-502/FR-503
- [x] T101 Compile check for 5.1 — record in `logs/compile-5-1.md`; no suite execution

---

## 5.2 HLS/DASH parsing engine

### Tests for User Story 5.2 (real-world manifests)

- [x] T102 [P] Add recorded manifest fixtures under `feature-extractor/src/test/resources/manifests/` (multi-variant HLS master + variants, live-style playlist, AES-128 with key rotation, byterange playlist, DASH SegmentTemplate MPD, DASH SegmentTimeline/CMAF MPD, malformed m3u8, malformed MPD, DRM manifest) — real-world samples, committed
- [x] T103 [P] Add HLS parser unit tests in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/HlsParserTest.kt` covering variants (quality/bandwidth/codecs), segment lists, `EXT-X-MAP`, `EXT-X-BYTERANGE`, key rotation (explicit + media-sequence IV), relative/redirecting URLs, live (no `ENDLIST`) handling, malformed → typed error
- [x] T104 [P] Add DASH parser unit tests in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/DashParserTest.kt` covering SegmentTemplate, SegmentTimeline, CMAF/fMP4 init + media segments, relative/redirecting URLs, malformed → typed error
- [x] T105 [P] Add DRM + bounds unit tests in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ParserLimitsTest.kt` covering DRM (Widevine/PlayReady/FairPlay) + DRM SAMPLE-AES → clear "DRM not supported" error (no key fetch), and the input bounds (manifest 1 MiB, segments 10,000 → typed error, never OOM)

### Implementation for User Story 5.2 (real-world manifests)

- [x] T106 Implement the HLS parser in `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/HlsParser.kt` per FR-506–FR-508/FR-510–FR-511 (pure Kotlin, no Android imports; variants, segments, MAP, byterange, key rotation, AES-128, URL resolution, live handling)
- [x] T107 Implement the DASH parser in `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/DashParser.kt` per FR-509–FR-510 (pure Kotlin; SegmentTemplate, SegmentTimeline, CMAF/fMP4)
- [x] T108 Implement the DRM exclusion + typed errors in both parsers per FR-512–FR-513 (DRM → "DRM not supported"; malformed → typed error, never a crash)
- [x] T109 Implement the parser input bounds in both parsers per contracts §9.4 (manifest 1 MiB, segments 10,000; exceeding → typed error)
- [x] T110 Add the harness manifest scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ManifestScenarios.kt` (new file: HLS multi-variant + live-style + AES-128 + byterange; DASH Template/Timeline/CMAF) for SC-5.2/SC-5.3
- [x] T111 Compile check for 5.2 — record in `logs/compile-5-2.md`; no suite execution

---

## 5.3 Playlist download mode (engine integration)

### Tests for User Story 5.3 (HLS stream as one file)

- [x] T112 [P] Add playlist state-machine unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistStateTest.kt` covering segment states (PENDING/RUNNING/DONE/FAILED), pause/resume at segment granularity, unknown-total progress (segments done/total, never a faked byte total), the live-recording flag (decided before start, never changed mid-download), and the preflight (short space → `OUT_OF_SPACE` before starting, ~3× rule — FR-524)
- [x] T113 [P] Add the playlist harness test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistHarnessTest.kt` covering the harness HLS stream (multi-variant + one AES case): download → remux → plays; pause mid-download → resume re-fetches only unfinished segments (byte-count proof)

### Implementation for User Story 5.3 (HLS stream as one file)

- [x] T114 Implement the playlist segment source behind `Transport` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/PlaylistTransport.kt` per contracts §10.1 (segments fetched through the engine's worker model; planner/workers/retry/checkpoint/recovery shared with HTTP — no second downloader)
- [x] T115 Implement `playlist_segments` persistence + segment-level resume in `core-engine/src/main/java/com/dreamsofts/neodm/engine/PlaylistDownloader.kt` per contracts §10.2 (composite PK `downloadId + segmentIndex`; finished segments never re-fetched; temp file per segment beside the `.part`, cleaned on cancel/complete)
- [x] T116 Implement playlist parallelism in `PlaylistDownloader.kt` (same file) per contracts §10.3 (cap `DeviceProfile.hlsParallelSegments` LOW 3 / MID 6 / HIGH 8)
- [x] T117 Implement the format/quality selection UI (Compose, design tokens, library components first) in `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/QualityPicker.kt` per FR-522 (shows exactly the formats the extractor returned; the pick is stored on the row before the download starts; live → record-until-stop or reject, decided here)
- [x] T118 Wire playlist downloads through the 2.5 speed limiter + 2.8 execution ladder in `PlaylistDownloader.kt` (same file) per contracts §10.5 (segment reads go through the engine's throttled read sites; ladder governs when playlist work runs)
- [x] T119 Implement the playlist preflight in `PlaylistDownloader.kt` (same file) per FR-524 (free space must cover ~3× the file — part + remux temp + publish copy — or pause with `OUT_OF_SPACE` before starting)
- [x] T120 Implement segment retry per the 2.4 taxonomy in `PlaylistDownloader.kt` (same file) per FR-525 (retryable vs fatal; `Retry-After` honoured; a fatally failed segment fails the download with the reason)
- [x] T121 Wire playlist completion into the existing `publishStep` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` per FR-526 (single-pass verify+publish after remux — one publish path, not two)
- [x] T122 Compile check for 5.3 — record in `logs/compile-5-3.md`; no suite execution

---

## 5.4 Muxing / remux

### Tests for User Story 5.4 (one MP4, or honest)

- [x] T123 [P] Add remux-planner unit tests in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/RemuxTest.kt` covering track selection (video+audio join), the MP4-container codec rule (AAC/H.264/HEVC in, MP3/Opus-in-TS out → original container + reason), and the failure fallback (timestamp/B-frame failure → original container + reason, never empty)

### Implementation for User Story 5.4 (one MP4, or honest)

- [x] T124 Implement the remux step in `core-engine/src/main/java/com/dreamsofts/neodm/engine/RemuxStep.kt` per contracts §10.6 (`MediaExtractor` → `MediaMuxer`, MP4: AAC/H.264/HEVC; `MediaMuxer` alone never asked to read TS)
- [x] T125 Implement video+audio joining in `RemuxStep.kt` (same file) per FR-528 (separate DASH streams join into one MP4)
- [x] T126 Implement the honest fallback in `RemuxStep.kt` (same file) per FR-529/FR-530 (unholdable codec or remux failure → original container (`.ts`) + clear reason; never an empty or corrupt file)
- [x] T127 Implement the "remuxing…" state + temp-space accounting in `RemuxStep.kt` (same file) per FR-531 (one more full pass; preflight from T119 accounts for it; UI shows the state)
- [x] T128 [P] Record the FR-532 decision point in `logs/remux-decision.md`: if the gate proves `MediaMuxer` too narrow, a small own TS→MP4 remuxer becomes a separate micro-phase — decided by gate evidence, never pre-built here
- [x] T129 Compile check for 5.4 — record in `logs/compile-5-4.md`; no suite execution

---

## 5.5 URL expiry + re-resolution

### Tests for User Story 5.5 (expired playlist resumes)

- [x] T130 [P] Add re-resolution match-rule unit tests in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorLinkRefreshTest.kt` covering validators match → resume from the stopped segment, mismatch → restart affected segments with reason, at-most-once-per-expiry, cancellable suspension
- [x] T131 [P] Add the harness short-expiry playlist scenario in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/SignedPlaylistScenarios.kt` (new file) for SC-5.5 (expire mid-download → re-resolve → resume; byte count proves no full re-download)

### Implementation for User Story 5.5 (expired playlist resumes)

- [x] T132 Implement the extractor `LinkRefresher` in `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/ExtractorLinkRefresh.kt` per contracts §4.1–§4.2 (the 2.4 contract, defined once — no new mechanism; at most once per expiry; cancellable)
- [x] T133 Implement the validator check + segment resume/restart in `ExtractorLinkRefresh.kt` (same file) per contracts §4.3–§4.4 (match → resume from the stopped segment; mismatch → restart affected segments, user told why) + register the extractor implementor with the `CompositeLinkRefresher` (FR-483 — the composite routes `EXTRACTOR` rows here; the extractor never binds to the engine directly)
- [x] T134 Compile check for 5.5 — record in `logs/compile-5-5.md`; no suite execution

---

## 5.6 Site-wise extractors (framework + first sites)

### Tests for User Story 5.6 (one small extractor per site)

- [x] T135 [P] Run the site gate for each candidate first site and commit the record per site in `specs/010-phase-4-5/logs/site-gate-<site>.md` per FR-541 (ToS/copyright review, DRM excluded, Play listing wording checked) — NO site ships without its gate record. Sites are chosen by usage demand at implement time (OQ-2); no site is named in this spec.
- [x] T136 [P] Add the site-extractor framework contract tests in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/SiteExtractorTest.kt` covering registration by URL pattern, one extractor per site, and the isolation rule (a simulated site change breaks only its extractor's tests)

### Implementation for User Story 5.6 (one small extractor per site)

- [x] T137 Implement the site-extractor framework in `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/sites/SiteExtractors.kt` per FR-539 (one small `Extractor` per site, registered by URL pattern; adding a site is one extractor + tests, core untouched)
- [x] T138 Implement the first 2–3 site extractors (demand-chosen, each behind its own site gate from T135) in `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/sites/` per FR-540 (each with its own contract tests; no per-site branch in `:core-engine` — FR-545)
- [x] T139 [P] Verify any HTML-parsing dependency the site extractors need (jsoup: MIT expected — verify version + licence from Maven Central at implement time; record in `logs/dependency-check.md`) per research "What already exists" (catalog gap). If the licence fails, the extractor parses with own code — never an unchecked dependency.
- [x] T140 [P] Add the architecture test that no site extractor special-cases the engine (grep-backed: no site host string in `:core-engine`) in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/SiteExtractorTest.kt` (same file as T136)
- [x] T141 Compile check for 5.6 — record in `logs/compile-5-6.md`; no suite execution

---

## 5.7 Extractor maintenance drill

### Tests for User Story 5.7 (fix by rehearsal)

- [x] T142 [P] Add the simulated site-break drill test in `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/MaintenanceDrillTest.kt` (break one site's fixture → only its extractor's tests fail → fix touches that extractor only → contract tests pass)

### Implementation for User Story 5.7 (fix by rehearsal)

- [x] T143 Write the maintenance checklist document in `specs/010-phase-4-5/logs/extractor-maintenance-checklist.md` per FR-546 (report → extractor-only fix → contract tests → spot-check → release) and rehearse it once (real or simulated site break) per FR-547
- [x] T144 Implement separate extractor version tracking (version file / manifest entry, tracked separately from the app version) per FR-548

---

## 4.11 Browser release gate

### Tests for User Story 4.15 (ships only when the gate passes)

- [x] T145 [P] Add the release-gate harness (web-compat suite runner + perf + chaos) in `feature-browser/src/test/java/com/dreamsofts/neodm/browser/ReleaseGateTest.kt` — the gate RUNS on-device (Phase 8.2); this task is the runner + the committed pass/fail table shape, compile-checked only here

### Implementation for User Story 4.15 (ships only when the gate passes)

- [x] T146 Implement the `browser_enabled` feature flag in `core-data/src/main/java/com/dreamsofts/neodm/data/EngineSettings.kt` (key already added in T013) + the gating in the browser destination per FR-479/FR-481 (flag OFF by default; any gate failure keeps it OFF and names the failing item; flips only on a full pass)
- [x] T147 Assemble the web-compat checklist (top ~50 sites + video sites + Google/Microsoft OAuth logins + file upload + payment-redirect flows + PDF) as a committed pass/fail table in `specs/010-phase-4-5/logs/web-compat-checklist.md` per FR-454 (pass/fail per site; "known issues" list per FR-455 for sites WebView cannot run) — the table is FILLED by the on-device run (Phase 8.2), not by this task
- [x] T148 Record the flag-flip decision rule in `logs/browser-release-gate.md` per FR-482 (gate report committed under `specs/010-phase-4-5/logs/`; the flip is a deliberate, recorded decision)

---

## Combined-gate readiness

- [x] T149 Quickstart §2–§3 completeness check: verify the quickstart's setup + test-run instructions match the current tree (harness ports, env vars, module/test paths, the on-device rows that are NOT in the JVM/harness gate); fix the quickstart where it is wrong or stale
- [x] T150 Test-file inventory (`logs/test-inventory.md`): every test file written across T001–T148, with micro-phase, SCs, and harness env (JVM unit / fake / real harness / on-device only)
- [x] T151 Open on-device rows record (`logs/open-on-device-rows.md`): every on-device row in this spec (all WebView behaviour, web-compat table, LOW-tier 30-tab memory, 50k-history latency, lite-mode data, default-player playback) + the carried 008 rows it joins — what is open, why it needs a phone, and that the owner tests on his device after the full plan (owner rule)
- [x] T152 Cross-phase handoffs record (`logs/handoffs.md`): H-1 Phase 7 MCP browser tools drive `BrowserEngine` (open/navigate — exact tool list belongs in the Phase 7 spec); H-2 Phase 6.2 smart filename reads the extractor's title/metadata; H-3 Phase 3 Settings UI writes the §1.5 browser keys + the `browser_enabled` flag rule; H-4 Phase 8.2 owns the on-device release gate (4.11) + web-compat table. Consolidate with sources; invent nothing.

---

## Coverage tables

### FR → task coverage (every FR has ≥1 implementing task; test tasks in brackets)

| FRs | Tasks |
|---|---|
| FR-401–FR-404 (engine, process, tabs, cap) | T006, T017–T020 [T015, T056] |
| FR-405–FR-406 (incognito) | T021–T022 [T016] |
| FR-407 (ModuleDescriptor) | T023 |
| FR-408 (swapped labels) | T007 |
| FR-409–FR-410 (capture, cookies) | T029–T030 [T027] |
| FR-411 (EnqueueRequest) | T010 |
| FR-412 (add-flow) | T032 |
| FR-413–FR-414 (blob/data/POST) | T033–T034 [T028] |
| FR-415 (BrowserBridge) | T031 |
| FR-416–FR-421 (sniffer) | T039–T041 [T037] |
| FR-422–FR-428 (refresh) | T051–T054 [T049–T050] |
| FR-483 (composite router) | T054, T133 [T049, T130] |
| FR-429–FR-434 (blocker) | T043, T045–T047 [T044] |
| FR-435–FR-444 (nav UX) | T058–T062, T064 [T056–T057] |
| FR-445–FR-456 (web platform) | T068–T074 [T066–T067] |
| FR-457–FR-464 (browser data) | T077–T082 [T076] |
| FR-465–FR-471 (page tools) | T086–T088 [T084–T085] |
| FR-472–FR-478 (grabber) | T091–T094 [T090, T095] |
| FR-479–FR-482 (release gate) | T146–T148 [T145] |
| FR-501–FR-505 (extractor interface) | T008–T009, T099–T100 [T014, T097–T098] |
| FR-506–FR-516 (parsers) | T106–T109 [T102–T105] |
| FR-517–FR-526 (playlist mode) | T011 (table), T114–T121 [T112–T113] |
| FR-527–FR-533 (remux) | T124–T128 [T123] |
| FR-534–FR-538 (re-resolution) | T132–T133 [T130–T131] |
| FR-539–FR-545 (site extractors) | T137–T140 [T135–T136] |
| FR-546–FR-548 (drill) | T143–T144 [T142] |

### SC → test-task coverage (every SC has ≥1 proving test task; on-device SCs are marked OD)

| SC | Test tasks | Env |
|---|---|---|
| SC-4.1 | T015, T019-gate (arch test T014) | JVM + OD (process kill) |
| SC-4.2 | T016 | JVM + OD (login isolation) |
| SC-4.3 | T027, T035 | Harness (cookie-gated page) + OD |
| SC-4.4 | T028 | JVM + OD |
| SC-4.5 | T037, T038 | Harness media pages |
| SC-4.6 | T049–T050 | Harness short-expiry + OD |
| SC-4.7 | T044, T043 (licence) | JVM + harness pages |
| SC-4.8 | T056, T064 | JVM + OD (LOW tier) |
| SC-4.9 | T057, T064 | JVM + OD |
| SC-4.10 | T066–T067, T147 (table) | OD (web-compat) |
| SC-4.11 | T066–T067 | JVM + OD |
| SC-4.12 | T076 | JVM + OD |
| SC-4.13 | T085, T084 (licence) | JVM + OD |
| SC-4.14 | T090, T095 | JVM + harness gallery + OD |
| SC-4.15 | T145, T147–T148 | OD gate |
| SC-5.1 | T014, T097–T098 | JVM |
| SC-5.2 | T102–T105, T110 | JVM + harness manifests |
| SC-5.3 | T112–T113 | JVM + harness HLS |
| SC-5.4 | T112, T123 | JVM + harness + OD (player) |
| SC-5.5 | T130–T131 | JVM + harness playlist |
| SC-5.6 | T135–T136, T140 | JVM |
| SC-5.7 | T142 | JVM (simulated break) |

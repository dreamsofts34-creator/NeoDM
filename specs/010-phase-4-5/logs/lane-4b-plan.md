# Lane 4B implementation plan — stories 4.3–4.7 (Phase A, read-only prep)

**Lane**: 4B — stories 4.3 (media sniffer), 4.5 (ad/tracker blocking), 4.4 (expired-link refresh),
4.6 (Chrome-class navigation UX), 4.7 (web-platform completeness).
**Spec**: `specs/010-phase-4-5/` (spec.md, plan.md, research.md, data-model.md, contracts/phase-4-5.md,
quickstart.md, tasks.md). **Phase A written**: 2026-11-27 ~21:05 PKT. **Status**: plan only —
no production or test code was written or modified in Phase A (the Phase 2 gate's final re-run
needs a clean tree). Implementation (Phase B) starts only on the GO signal.

**Task scope (mine only — 39 tasks)**: T037–T042 (4.3), T043–T048 (4.5), T049–T055 (4.4),
T056–T065 (4.6), T066–T075 (4.7). Execution order per tasks.md: **4.3 → 4.5 → 4.4 → 4.6 → 4.7**
(4.3 + 4.5 are independent of each other — both ride `shouldInterceptRequest` — but this lane
runs them sequentially per-story; 4.4 needs 4.2; 4.6/4.7 need 4.1).

**Not mine — do not touch**: lane 4A owns Setup + Foundational (T001–T014) + 4.1 (T015–T026) +
4.2 (T027–T036). Phase 5 (T097–T144), 4.8 (T076–T083), 4.9 (T084–T089), 4.10 (T090–T096),
4.11 (T145–T148), readiness (T149–T152) belong to other lanes. Phase 3 does not exist yet
(no `specs/009-*` at plan time; OQ-1).

## 1. Tree state at plan time (verified read-only, 2026-11-27 ~21:05 PKT)

What **exists** (verified in code):
- `LinkRefresher` contract (`core-engine/.../LinkRefresher.kt`): `fun interface` with
  `suspend fun refresh(download: DownloadEntity): RefreshedLink?`; suspension MUST be
  cancellable; engine calls at most once per expiry; never retried by looping.
- Engine refresh machinery (`EngineImpl.kt:4060–4200`, verified): `launchRefreshAwait` (no
  fixed timeout while the app is alive; ends on fresh link / failed refresh / user cancel);
  `applyRefreshedLink` (every SUPPLIED validator must equal the stored value; null validator
  is "not observed" and skipped; mismatch → restart with `REFRESHED_FILE_CHANGED`, never
  splice; match → resume from the durable offset, 0 bytes re-downloaded);
  `resumeAfterRefresh` (`REFRESHING_LINK → RUNNING`, then `startWorker`).
- `EngineModule.optionalLinkRefresher()` (`@BindsOptionalOf`, single slot — exactly one
  binding allowed). `DownloadEntity` carries `referrer`, `cookieRef`, `userAgent`,
  `fileName`, `mimeType`, `totalBytes`, `etag` (strong only), `etagWeak`.
- `LinkExpiredNotifier` (`app/.../service/LinkExpiredNotifier.kt`, verified): posts one
  notification per expiry on the `neodm_link_expired` channel; tap intent carries
  `ACTION_LINK_EXPIRED` + `EXTRA_REFERRER_URL` + `EXTRA_DOWNLOAD_ID` to `MainActivity`.
  The notification is ALREADY posted by the 2.4 notifier — T052 must NOT post a second one.
- `DeviceProfile.browserTabs` LOW 2 / MID 4 / HIGH 8 (KDoc still says "Phase 5 consumer" —
  T007 fixes it). `SourceType` has `BROWSER`/`EXTRACTOR`. `:app` already depends on
  `:feature-browser` and `:feature-extractor` (no new project dep needed for T054).
- `EngineSettings` pattern: interface with `Flow` + setter per key; no browser keys yet.
- Design tokens (`design-tokens.md`): warm cream `#F5F1EA`, card `#FFFDF8`, ink `#15110F`,
  pri `#F2501B`, ok `#1E8E5A`; cards 28dp, search pill 31dp, tab cards 22dp, buttons 16dp;
  Geist + Geist Mono (SIL OFL 1.1). `MainActivity` hosts debug-only NavHost routes
  (`download` / `health` / `selfheal`) — no user nav yet (Phase 3).

What **does not exist yet** (all lane 4A's scope — my chunks depend on them, see §3):
- `BrowserEngine.kt`, `SystemWebViewEngine.kt`, `Tabs.kt`, `BrowserDb.kt`, `BrowserBridge.kt`,
  `DownloadCapture.kt`, `BlobDownload.kt`, `MediaScenarios.kt`, `CompositeLinkRefresher.kt`.
- No `androidx.webkit` / `media3` / `jsoup` / readability entry in `gradle/libs.versions.toml`.
- No browser keys in `EngineSettings.kt` (`browser_enabled`, `ad_blocker_enabled`,
  `search_engine`, `search_suggest_enabled`, `https_only_mode`, `data_saver_enabled`,
  `default_ua_profile`).
- `:feature-browser` is still the Phase 0.3 placeholder shell (`BrowserFeature.kt` + test only);
  its `build.gradle.kts` has the compose plugin + `:core-engine`/`:core-network`/`:core-runtime`
  deps + junit. No Room / DataStore / webkit dep yet — 4A's Foundational work adds them.

## 2. Seam contracts I consume (from 4A — verify present at GO, per chunk, §5)

| Seam (4A task) | What I consume | Contract citation |
|---|---|---|
| `BrowserEngine` interface (T006) | `openTab`, `loadUrl`, `setDownloadListener`, `cookiesFor`, `sniffedMedia`, `suspendTab`, `closeTab`, `restoreTab`, `goBack`, `goForward`, `reload`, `findInPage`, `setDesktopMode` | contracts §1.1, FR-401 |
| `SystemWebViewEngine` intercept delegation (T017) | `WebViewClient.shouldInterceptRequest` override that delegates to my pure `MediaSniffer` (observe) and `AdBlocker` (decide) — see D-4B-1/D-4B-10 | contracts §3.1, §5.2; FR-416, FR-430 |
| `SystemWebViewEngine` chrome/client hooks (T017) | `WebChromeClient`/`WebViewClient` overrides that translate to my `WebPlatform` policy objects — see D-4B-9 | FR-445–FR-453 |
| `Tabs.kt` tab model + suspension (T019/T020) | Tab `{id, url, title, favicon, snapshot, scroll/form state, profile, group, pinned}`, suspension (LRU, pinned last), restore | contracts §1.4/§1.5, §6.2; FR-403/FR-404 |
| `BrowserDb` + DAOs (T012) | `tabs`, `history` (indexed `visitedAt`), `search_engines`, `permissions_per_site`, `site_settings` (`javaScriptEnabled`, `thirdPartyCookies`, `desktopMode`, `textZoom`, `adBlockerOff`) | data-model §2; FR-464 |
| `EngineSettings` browser keys (T013) | `ad_blocker_enabled` (4.5), `search_engine` + `search_suggest_enabled` (4.6), `https_only_mode` + `default_ua_profile` (4.7) — READ side only; I never edit `EngineSettings.kt` | data-model §1.5 |
| `DownloadCapture` events (T029/T030) | `DownloadListener` event shape: URL, user-agent, content-disposition, MIME, length (+ cookie ref handoff) | contracts §2.1/§2.2; FR-409/FR-410 |
| `BrowserBridge` IPC forwarding (T031) | Listener events + tab-lifecycle signals forwarded to the main process; referrer-page open request from main → browser process | contracts §2.6; FR-415 |
| `MediaScenarios.kt` (T035) | File exists (cookie-gated page) — T038 appends media pages to it | tasks T035/T038 |
| `MainActivity` browser destination (T024) | `browser` NavHost destination placeholder hosting my composables | FR-479; OQ-1 |
| `androidx.webkit` catalog entry (4A) | `WebViewFeature` / `WebSettingsCompat` for multi-profile, Safe Browsing, etc. | research "What already exists" |

## 3. Design decisions (recorded — rationale + rejected alternative)

- **D-4B-1 — Pure-logic files contain no `android.webkit.*` references.** The architecture
  test (T014, 4A) forbids `WebView` references outside the engine implementation.
  `MediaSniffer.kt`, `AdBlocker.kt`, `WebPlatform.kt`, `LinkRefreshFlow.kt` are pure Kotlin
  (data types + policy/state machines, JVM-testable). `SystemWebViewEngine.kt` (4A) owns ALL
  `WebViewClient`/`WebChromeClient` overrides and translates framework params to plain data
  before calling my code. *Rejected:* putting the callbacks in my files (would fail T014).
- **D-4B-2 — Sniffer classification is suffix → type/MIME table at intercept time.**
  `shouldInterceptRequest` exposes URL + method + request headers — NOT the response MIME.
  FR-416's "MIME" is satisfied by the extension→MIME table (known extensions map to known
  MIME types); nothing is fetched to confirm a candidate (Decision 4-3). Size is "where
  known" (unknown until the `DownloadListener` event carries a length).
- **D-4B-3 — The `:browser` process NEVER opens the DataStore file.** DataStore is not
  multi-process safe; the main process owns it. Browser-process settings reads
  (`ad_blocker_enabled`, `https_only_mode`, `search_engine`, `default_ua_profile`) arrive
  as an IPC snapshot pushed by the main-process side on connect + on change, over 4A's
  `BrowserProcess` channel (T018). `browser.db` tables ARE read directly in the `:browser`
  process (that DB is owned by that process). *Rejected:* opening DataStore in `:browser`
  (corruption/lost-write hazard). *Dependency:* if T018's IPC surface has no settings
  channel, T047/T061/T073 need a minimal additive channel (4A-owned file — coordinate,
  never fork a second channel).
- **D-4B-4 — `LinkRefreshFlow` runs in the MAIN process.** The engine calls `refresh()` from
  `EngineImpl`'s scope (main process). Listener events arrive in the `:browser` process and
  reach the session via `BrowserBridge` forwarding (T031). The notification tap is handled
  in `MainActivity` → `LinkRefreshFlow.handleExpiredLinkTap(downloadId, referrerUrl)` →
  asks the browser process (via `BrowserEngine` IPC) to open the referrer page. The session
  ends on match / mismatch-restart / user cancel (engine job cancellation propagates as
  `CancellationException` — never swallowed, per contract §4.2) / referrer-tab close (IPC
  signal). *Rejected:* implementing the session in the `:browser` process (the engine cannot
  call across processes without a second IPC binding; the composite already routes in the
  main process).
- **D-4B-5 — ETag is not observable from `DownloadListener` → `etag = null`.**
  `onDownloadStart` yields URL, UA, disposition, MIME, length — no ETag. The implementor
  returns `RefreshedLink(fileName, totalBytes, etag = null)`; the engine treats null as "not
  observed" and matches on name+size (`applyRefreshedLink`, verified in code). The fileName
  comes from Content-Disposition filename, falling back to the URL's last segment; totalBytes
  from Content-Length, null when -1/unknown. *Rejected:* an extra HEAD fetch for the ETag
  (extra traffic with the user's session, may itself 403/expire, and the contract's null
  rule exists precisely for this).
- **D-4B-6 — `CompositeLinkRefresher` takes NULLABLE implementors.** T054 binds the single
  `LinkRefresher` (the `@BindsOptionalOf` slot allows exactly one binding). Ctor:
  `CompositeLinkRefresher(browser: LinkRefresher?, extractor: LinkRefresher?)`. Routing per
  FR-483 / contracts §4.6: `BROWSER` → browser, `EXTRACTOR` → extractor, else
  browser-if-referrer-else-null. The extractor slot stays null until Phase 5 T133 registers
  it — the composite must not crash on a null extractor (return null = no refresh possible).
  The composite routes only; it never reinterprets the contract rules.
- **D-4B-7 — Filter-list licence is verified FIRST (T043 before T045).** Check the candidate
  list's licence from its official source; record in `logs/filter-list-license-check.md`
  (licence, attribution, share-alike terms). EasyList is expected to be GPL/CC-BY-SA
  dual-licensed — a conflict is likely, so the plan's fallback is a minimal OWN list
  (hostnames we curate ourselves — domain names are facts, not copied expression), shipped
  as a file asset. No list file lands without the licence record. *Rejected:* shipping any
  list unchecked.
- **D-4B-8 — UI: Material 3 + project tokens first; library components only where M3 lacks
  the part.** Verify each library API at implement time (compose-ui-libraries skill, rule 3);
  keep it light (rule 4). Candidates (verify first): FlexibleBottomSheet for the media-panel
  / tab-switcher sheet; official Compose Navigation (already a dependency) for in-browser
  navigation. The theme stays the project's tokens — no library overrides the design system.
  Hallmark + UI/UX Pro Max gates run at T041 (media panel) and T063 (switcher + omnibox),
  results recorded in `logs/hallmark-4-3.md` / `logs/hallmark-4-6.md`.
- **D-4B-9 — `WebPlatform.kt` holds policy/state machine; the engine file holds the
  callbacks.** File chooser, permission prompts, `window.open`, popups, JS dialogs, HTTP
  auth, `beforeunload`, fullscreen/PiP, cert interstitial, `intent://` confirmation,
  print/PDF: the policy (what to allow/ask/remember, per-site) lives in `WebPlatform.kt` as
  pure functions over plain data types; `SystemWebViewEngine.kt` translates framework params
  (`FileChooserParams`, `PermissionRequest`, `SslErrorHandler`, …) to those plain types and
  back. *Flag for Phase B start:* read T014's architecture test text first — if it forbids
  only the `WebView` class (not all `android.webkit.*` types), framework param types may
  live in `WebPlatform.kt`; default to the strict split above.
- **D-4B-10 — Interception order: blocker FIRST, then sniffer.** A blocked request returns
  an empty `WebResourceResponse` and is never observed by the sniffer (a blocked ad must not
  appear in the "Media on this page" panel). The blocker never intercepts a capture:
  `DownloadListener` events bypass the blocker entirely (FR-431 regression test, T044).
- **D-4B-11 — Panel/grabber routing uses callbacks, not the extractor directly.** The media
  panel emits `onPlaylistSelected(url)` / `onDownload(url)`; the host (4A's browser UI /
  Phase 3 add-flow, OQ-1) routes them. In the Phase 4 build the playlist callback routes to
  the extractor entry point (5.1/5.3) when available; if the Phase 3 contract differs, the
  wiring is a recorded follow-up (same pattern as T032) — the panel itself never invents a
  navigation stack or a second enqueue path.

## 4. Per-story chunk plans (Phase B — in execution order)

### 4.3 Media sniffer — T037–T042 · US-4.5 · FR-416–421 · SC-4.5

- **Tests first**: T037 `MediaSnifferTest.kt` — extension/MIME → media type; playlist-URL
  routing; exclusions (POST / post-redirect / blob / MSE excluded by construction);
  per-tab clearing (observations die with the tab, FR-420). T038 append to
  `harness/.../scenarios/MediaScenarios.kt` (direct-MP4 page, HLS page, MSE/blob page) —
  runs AFTER 4A's T035 creates the file.
- **T039** `browser/MediaSniffer.kt` (new, pure): `classify(url, method): MediaKind?` from the
  suffix table (`.mp4/.mp3/.m3u8/.mpd` + media MIME table); per-tab in-memory observation
  store (`tabId → List<MediaObservation>`); `clearTab(tabId)`; no body reads, no per-request
  allocation (precomputed table). Consumes the §2 intercept-delegation seam.
- **T040** `browser/MediaPanel.kt` (new, Compose): list with type + size where known, source
  stated per entry (direct / playlist / unknown), limits stated (FR-417); playlist entry →
  `onPlaylistSelected(url)`; direct file → `onDownload(url)`; blob/MSE page → honest
  "nothing observable" + extractor suggestion (FR-419). Tokens + library-first (D-4B-8).
- **T041** wire the panel into the browser UI (4A's T024 host) + Hallmark + UI/UX Pro Max
  gates → `logs/hallmark-4-3.md`.
- **T042** compile check → `logs/compile-4-3.md`.
- **Seam checks before starting**: `SystemWebViewEngine` intercept delegation exists;
  `MediaScenarios.kt` exists; T024 host exists.

### 4.5 Ad/tracker blocking — T043–T048 · US-4.7 · FR-429–434 · SC-4.7

- **T043 FIRST** (gates T045): verify the candidate filter-list licence from its official
  source; record `logs/filter-list-license-check.md`; on conflict use the own minimal list
  (D-4B-7). No list file lands before this record exists.
- **Tests**: T044 `AdBlockerTest.kt` — list matching; capture-never-blocked regression (a
  `DownloadListener` event fires on a page with blocked ads); list-update failure keeps the
  old list.
- **T045** `browser/AdBlocker.kt` (new, pure): compiled matcher (shipped list file loaded
  once into a hash-set/trie — no per-request scan, FR-434); `shouldBlock(url): Boolean`;
  global ON by default; per-site off read from `site_settings.adBlockerOff` (DAO).
  Consumes the §2 intercept seam; order per D-4B-10.
- **T046** list updater in `AdBlocker.kt` (same file): data download only, never executable
  code; failed update keeps the old list (atomic file swap; versioned).
- **T047** wire the toggle: READ `EngineSettings.ad_blocker_enabled` Flow (T013 key) via the
  IPC settings snapshot (D-4B-3); per-site off switch reads/writes `site_settings`.
- **T048** compile check → `logs/compile-4-5.md`.
- **Seam checks**: intercept delegation; `site_settings` DAO; `ad_blocker_enabled` key.

### 4.4 Expired-link refresh (browser flow) — T049–T055 · US-4.6 · FR-422–428 + FR-483 · SC-4.6

- **Tests first**: T049 `LinkRefreshFlowTest.kt` — match rules: name+size+ETag match → resume;
  mismatch → restart with reason; no-match → stays FAILED; user cancel ends the wait; null
  validator is "not observed" (never a match). T050 same file: browser-side session driver
  with fake listener events matched against a stored row (reuses the 2.4
  `signed-url-expiry` scenario for the engine side — no new harness scenario).
- **T051** `browser/LinkRefreshFlow.kt` (new, main-process): `BrowserLinkRefresher :
  LinkRefresher`. `refresh(download)` suspends on a bounded `RefreshSession` awaiting the
  next forwarded listener event; cancellable (rethrow `CancellationException`); session ends
  on match / mismatch-restart / cancel / referrer-tab-close (D-4B-4).
- **T052** tap + referrer open in `LinkRefreshFlow.kt`: `handleExpiredLinkTap(downloadId,
  referrerUrl)` opens the referrer page in the browser via `BrowserEngine` IPC; wire the
  `ACTION_LINK_EXPIRED` intent handling in `MainActivity` (few lines, coordinated with 4A's
  T024). The notification itself is posted by the existing 2.4 notifier — no second post.
- **T053** listener-event matching in `LinkRefreshFlow.kt`: map the session's first
  `DownloadListener` event from the referrer tab → `RefreshedLink(fileName from
  disposition-or-URL, totalBytes from length-or-null, etag = null)` (D-4B-5); return it and
  let the engine validate (match → resume at the same offset; mismatch → restart with
  `REFRESHED_FILE_CHANGED`). No match within the session → return null (engine fails the
  row `LINK_EXPIRED`). Known behaviour, recorded: if the user taps an unrelated download in
  the referrer tab first, the engine treats that event as the refreshed link (mismatch path
  restarts with that URL and tells the user why) — the bounded session + engine validation
  is the guard; this is the spec's design, not a bug to redesign.
- **T054** `app/.../CompositeLinkRefresher.kt` (new, `:app`): the single bound
  `LinkRefresher` (D-4B-6); wire it in the app DI module (verify the module file at Phase B
  start — `AppModule` location TBD by grep; the slot is `EngineModule.optionalLinkRefresher`).
  Extractor implementor slot stays null until Phase 5 T133.
- **T055** compile check → `logs/compile-4-4.md`.
- **Seam checks**: `DownloadCapture` events + `BrowserBridge` forwarding (T029–T031);
  `LinkExpiredNotifier` (exists, verified); MainActivity intent point (T024 host).

### 4.6 Chrome-class navigation UX — T056–T065 · US-4.8 + US-4.9 · FR-435–444 · SC-4.8 + SC-4.9

- **Tests first**: T056 `TabCapTest.kt` — live cap per tier (LOW 2 / MID 4 / HIGH 8), LRU
  order, pinned-last, restore (URL + scroll + form state). T057 `OmniboxTest.kt` —
  history/bookmark ranking, paged queries, suggest opt-in off → no network call.
- **T058** `browser/TabSwitcher.kt` (new, Compose): grid (`LazyVerticalGrid`, 22dp cards per
  tokens), groups, pinned, reorder, duplicate, close-others, recently-closed.
- **T059** suspension enforcement in `TabSwitcher.kt` + `Tabs.kt` (AFTER 4A's T019/T020 —
  shared file, re-read it at that time): live cap enforced on every tab open; snapshot +
  state saved first; 30 tabs on LOW stay in the 2.13 memory budget (proven on-device,
  SC-4.8).
- **T060** tab restore after process death/crash in `Tabs.kt` (same shared-file rule):
  restore from `browser.db`, including recently-closed.
- **T061** `browser/Omnibox.kt` (new, Compose): unified URL+search; suggestions from indexed,
  paged history/bookmark queries (`browser.db` DAOs); search-engine suggest opt-in (reads
  `search_suggest_enabled` via IPC snapshot, D-4B-3; off → no network); engine choice from
  `search_engines`; paste-and-go.
- **T062** `browser/BrowserChrome.kt` (new, Compose + policy): back/forward long-press history,
  pull-to-refresh, swipe gestures, per-site zoom/text-size/desktop mode (reads/writes
  `site_settings`).
- **T063** Hallmark + UI/UX Pro Max gates (switcher + omnibox) → `logs/hallmark-4-6.md`.
- **T064** `HistoryPerfTest.kt` (new): 50k-row fixture; JVM asserts the query plan uses the
  index (`EXPLAIN QUERY PLAN`); latency is measured on-device (gate).
- **T065** compile check → `logs/compile-4-6.md`.
- **Seam checks**: `Tabs.kt` + suspension (T019/T020); history/bookmarks/`search_engines`
  DAOs (T012); search keys (T013); T024 host.

### 4.7 Web-platform completeness — T066–T075 · US-4.10 + US-4.11 · FR-445–456 · SC-4.10 + SC-4.11

- **Tests first**: T066 `WebPlatformTest.kt` — permission state machine: per-site prompt →
  remember → camera/mic/location never default ALLOW; intent-confirmation rule (every
  `intent://` needs confirmation). T067 same file — scheme classification: `intent://` /
  custom-scheme / app-links, cert-error handling, HTTPS-only fallback, Safe Browsing flag,
  DNT/GPC, per-site JS toggle.
- **T068** file chooser in `WebPlatform.kt` (new, pure policy per D-4B-9): chooser offers
  camera/gallery/files; upload completes. **T069** permission manager in `WebPlatform.kt`:
  per-site prompt for camera/mic/location/notifications, remembered in
  `permissions_per_site`; never default ALLOW. **T070** `window.open`/`target=_blank`/
  multi-window → new tab, popup blocker, JS dialogs, HTTP-auth dialog, `beforeunload`.
  **T071** fullscreen video (`onShowCustomView`) + PiP; returning restores the page.
- **T072** cert-error interstitial + `intent://`/custom-scheme/app-link confirmation +
  print/save-as-PDF in `WebPlatform.kt`. **T073** Safe Browsing flag, HTTPS-only mode (with
  user-told fallback), third-party-cookie control, DNT/GPC, per-site JS toggle — each
  honoured per site from `site_settings` + DataStore keys (via IPC snapshot, D-4B-3).
- **T074** manifest runtime permissions in `app/src/main/AndroidManifest.xml` (CAMERA,
  RECORD_AUDIO, ACCESS_FINE_LOCATION) — additive `<uses-permission>` elements only, applied
  LAST in this lane, re-reading the manifest at that time (4A's T018/T025 entries present).
- **T075** compile check → `logs/compile-4-7.md`. The web-compat checklist (FR-454) is an
  on-device gate input (T147), not a compile check.
- **Seam checks**: `SystemWebViewEngine` hooks (T017); `permissions_per_site` +
  `site_settings` DAOs (T012); `https_only_mode` + `default_ua_profile` keys (T013);
  `androidx.webkit` catalog entry present (4A) before T069/T073 compile.
- **On-device only** (Decision 4-8): uploads, permission prompts, fullscreen/PiP, OAuth,
  cert interstitial behaviour — JVM tests prove the state machine/policy only, never the
  WebView behaviour.

## 5. Phase B execution (on GO)

- **GO-readiness checklist** (run first, before any code write): (1) grep each §2 seam file
  exists (`BrowserEngine.kt`, `SystemWebViewEngine.kt`, `Tabs.kt`, `BrowserDb.kt`,
  `EngineSettings` browser keys, `DownloadCapture.kt`, `BrowserBridge.kt`,
  `MediaScenarios.kt`, MainActivity `browser` destination); (2) `androidx.webkit` present in
  `gradle/libs.versions.toml`; (3) read T014's architecture test text (confirms D-4B-9);
  (4) confirm the Phase 2 gate has closed (the GO signal itself means this — the tree is
  clean to write).
- **Per-story chunks, in §4 order.** Tests first within each story (tests MUST FAIL before
  implementation by inspection — assertions reference behaviour that does not exist yet),
  then implementation. Compile checks only per chunk — NO test execution, NO gates per
  chunk (owner workflow decision 2026-11-27; testing happens ONCE after the full Phase 3+4
  build, in the combined gate).
- **Compile commands** (quickstart §1 — all three must pass before the next story starts):
  `run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin
  :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin
  :feature-browser:compileDebugKotlin :feature-extractor:compileDebugKotlin
  :app:compileDebugKotlin` · then the same set with `compileDebugUnitTestKotlin` ·
  then `assembleDebug`. Read `~/AGENTS.md` for the `run-build.sh` quoting trap first.
  Refresh the truststore before every build (`sandbox/refresh-truststore.sh`). Save logs
  under `specs/010-phase-4-5/logs/` (never `/tmp`). Copy any regenerated schema JSON into
  the real tree immediately (sandbox rsync `--delete` wipes it).
- **Check off tasks in `tasks.md` only after compile green** (only my T037–T075).
- **Do NOT edit** spec/plan/research/contracts/proof/`PHASES.md`/`MEMORY.md`. No GitHub/CI.

## 6. Risks / open points (for Phase B, not blockers for this plan)

- **R1 — Intercept hook shape (4A).** If 4A's `SystemWebViewEngine` does not delegate
  `shouldInterceptRequest` to injected classifiers, my sniffer/blocker have no hook. The
  plan's seam requirement (§2) must be confirmed at GO; if the hook differs, adapt the
  delegation call — never the classifiers.
- **R2 — IPC settings channel (4A).** If T018's IPC surface has no settings channel, T047 /
  T061 / T073 need a minimal additive channel (4A-owned file — coordinate, never fork a
  second channel). The browser must never open DataStore directly (D-4B-3).
- **R3 — ETag unobservable (D-4B-5).** Engine handles null as "not observed"; recorded, no
  action.
- **R4 — Filter-list licence (T043).** May force the own-list fallback — T043 runs first in
  the 4.5 chunk; T045 does not start without the licence record.
- **R5 — Shared files.** `Tabs.kt` (T059/T060 — after 4A's T020), `MediaScenarios.kt` (T038 —
  after 4A's T035), `AndroidManifest.xml` (T074 — last, additive only). Re-read each file at
  the time of the edit; never assume its current contents.
- **R6 — Phase 3 contract (OQ-1).** Panel/grabber routing uses the assumed seam
  (`BrowserBridge` / `enqueue`); if Phase 3 defines the add-flow differently, the wiring is
  a recorded follow-up — the engine behaviour is still proven.
- **R7 — T014 architecture-test wording.** D-4B-9's strict split assumes the test forbids
  `android.webkit.*` outside the engine file. If it forbids only the `WebView` class,
  framework param types may live in `WebPlatform.kt` — confirm by reading the test at GO.
- **R8 — `CompositeLinkRefresher` DI location.** The app DI module file (`AppModule`) was
  not located in Phase A prep; verify by grep at Phase B start before T054.

## 7. What Phase A did NOT do

No production code, no test code, no spec/plan/research/contracts/tasks edits, no manifest
or gradle edits, no builds, no test runs, no GitHub/CI. The only file written is this plan
(`specs/010-phase-4-5/logs/lane-4b-plan.md`). The tree is exactly as Phase A found it, plus
this file. Lane 4B now waits for the GO signal.

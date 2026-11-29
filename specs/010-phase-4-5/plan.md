# Implementation Plan: Phases 4–5 Combined — Browser Module + Extractor Module

**Branch**: `010-phase-4-5` | **Date**: 2026-11-27 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/010-phase-4-5/spec.md`

## Summary

This plan builds the browser and the extractor in one combined pass — 18 micro-phases (4.1–4.11, 5.1–5.7), one spec, implement in per-user-story chunks with compile checks only, and a single verification gate + proof after the full phase (owner workflow decision 2026-11-27; 24-hour deadline, full team in parallel — spec fast, nothing missed). The work is two new modules on top of the Phase 1–2 engine, not a rewrite: (1) the **browser** — `BrowserEngine` interface behind system WebView, separate `:browser` process with lazy start, multi-profile incognito, cookie-aware `DownloadListener` handoff, best-effort media sniffer, user-assisted expired-link refresh, built-in ad/tracker blocker (licence-checked first), Chrome-class navigation (tabs/groups/omnibox/suspension), web-platform completeness (uploads, permissions, fullscreen/PiP, intents, cert errors), browser data (bookmarks/history/reading list/Autofill), page tools (reader/save/lite), link/page grabber, and a feature-flagged release gate; (2) the **extractor** — one `Extractor` interface + fake, a pure-Kotlin HLS/DASH parser (variants, byterange, key rotation, AES-128, DASH fMP4, live playlists, DRM exclusion), playlist downloads as `transferKind=PLAYLIST` with a new `playlist_segments` table and segment-level resume, `MediaExtractor` → `MediaMuxer` remux with an honest original-container fallback, extractor-side `LinkRefresher` re-resolution, a site-extractor framework behind the G-26 site gate, and a rehearsed maintenance drill. One Room migration (v3 → v4) carries the main-DB changes; `browser.db` is a new separate database in the `:browser` process.

## Technical Context

**Language/Version**: Kotlin (JVM 17 toolchain, Temurin 17.0.21.1), Jetpack Compose / Room / Coroutines/Flow / OkHttp / Hilt

**Primary Dependencies**: `:feature-browser` (WebView shell, tabs, sniffer, grabber, blocker), `:feature-extractor` (interface, parsers, playlist mode, remux, site extractors), `:core-engine` (enqueue extension, `LinkRefresher` implementors, playlist transport integration, remux step), `:core-data` (Room v3 → v4: `playlist_segments`, `site_rules`; new DataStore keys; `browser.db` entities), `:core-runtime` (ModuleDescriptors, DeviceProfile knobs already present), `:harness` (media-page + manifest + short-expiry-playlist scenarios), `:app` (browser process declarations, permissions, `BrowserBridge` wiring, feature flag). New shipped dependencies (all verified at implement time from Maven Central / official docs — no version claimed here): `androidx.webkit:webkit` (multi-profile API; Apache-2.0, verify), `androidx.media3` only if the preview path needs it (framework `MediaExtractor`/`MediaMuxer` need no dependency — verify before adding), `org.jsoup:jsoup` only if a site extractor needs HTML parsing (MIT, verify), a Readability-type reader library only if its licence verifies (Apache-2.0 expected, verify — own extraction is the fallback). Zero other new dependencies. No ffmpeg, no yt-dlp, no NewPipe, no GeckoView.

**Storage**: Room main DB v3 → v4, one migration `Migration(3, 4)`: `CREATE TABLE playlist_segments …` + `CREATE TABLE site_rules …` + `ALTER TABLE downloads ADD COLUMN liveRecording INTEGER NOT NULL DEFAULT 0` (the one `downloads` column change — the 4.2 request-type extension needs no row change, the columns already exist; data-model §1.1/§1.4). New separate database `browser.db` (version 1) in `:feature-browser`, used only by the `:browser` process: tabs, bookmarks, history, reading_list, permissions_per_site, site_settings, search_engines. Schema JSONs committed under `core-data/schemas/` (main) and the browser module's schemas dir. `.part` files unchanged; playlist segment temp files live beside the `.part` (one temp file per segment, named by index, cleaned on cancel/complete). Filter lists + reader data are files, not tables.

**Testing**: Tests are written first per user story (tests MUST FAIL before implementation where they cover new behaviour) and compile-checked only (`compileDebugUnitTestKotlin` / `compileDebugKotlin`) during the build — **no unit/harness suite is executed per micro-phase** (owner workflow decision). The suites run once, in the combined Phases 4–5 verification pass: `:feature-browser`, `:feature-extractor`, `:core-engine`, `:core-data` debug unit tests + harness-backed tests (`BrowserHarnessTest`, `SnifferHarnessTest`, `PlaylistHarnessTest`, `ExtractorContractTest`) + `assembleDebug`. WebView behaviour is NOT in that gate — it is proven on-device in the web-compat checklist + 4.11 release gate (Phase 8.2 on-device release gate). `EngineTestKit` seams reused; browser logic uses fake `BrowserEngine`/`WebViewFeature` gates; the parser uses recorded manifest fixtures. Delta testing only — the combined gate runs the suites named in `quickstart.md`, not unchanged suites.

**Target Platform**: Android only, minSdk 29, targetSdk 36. Browser code is WebView + Compose; extractor/parser code is pure Kotlin (no Android imports in the parser).

**Project Type**: Android native app (multi-module Gradle: `:app`, `:core-runtime`, `:core-data`, `:core-network`, `:core-engine`, `:feature-downloads`, `:feature-browser`, `:feature-extractor`, `:feature-torrent`, `:automation`, `:harness`, `:macrobenchmark`).

**Performance Goals**: Sniffer/blocker matching adds no measurable page-load cost (suffix/MIME + compiled matcher, no body reads, no per-request allocation); tab suspension keeps live WebViews at the tier cap; playlist segment reads go through the pooled-buffer hot path; parser inputs bounded (manifest size + segment-count caps); browser process memory in the 2.13 budgets; grabber list virtualized.

**Constraints**: Android-only; library-first UI (browser screens use the design tokens + library components — Hallmark + UI/UX Pro Max gates, per the owner's skills rule); engine never knows UI (constitution V); Room is the single source of truth (VI) — `browser.db` is a second database only because two processes cannot share one Room DB (architecture §3), never a second truth for downloads; no silent background WebView refresh, ever; no YouTube/NewPipe/yt-dlp/DRM circumvention, ever; no downloaded executable code for site extractors, ever; credentials as `CredentialRef` only; never push to GitHub, never run CI (owner rule: all phases 0–9 complete locally first).

**Scale/Scope**: 18 micro-phases, 22 user stories (4.1 ×2, 4.2 ×2, 4.3 ×1, 4.4 ×1, 4.5 ×1, 4.6 ×2, 4.7 ×2, 4.8 ×1, 4.9 ×1, 4.10 ×1, 4.11 ×1, 5.1 ×1, 5.2 ×1, 5.3 ×1, 5.4 ×1, 5.5 ×1, 5.6 ×1, 5.7 ×1), 131 functional requirements (FR-401–FR-483, FR-501–FR-548), 22 success criteria (SC-4.1–SC-4.15, SC-5.1–SC-5.7). Files touched: ~40 new browser/extractor files, ~10 changed engine/data/app files, 4 new harness scenarios, 2 licence-check records. No module boundary moved except the new `BrowserEngine`/`Extractor` interfaces and the new `browser.db`.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

| Principle | Check | Result |
|---|---|---|
| I. Android-only, native Kotlin | Kotlin + Compose/Material 3, minSdk 29 / targetSdk 36; system WebView (Chromium) behind an interface; no iOS/desktop/web surface | PASS |
| II. Clean-room, 100% our own code | Parser, sniffer, grabber, blocker matching, site extractors are our own Kotlin; filter-list + reader licences verified before shipping (FR-429/FR-466) with own-code fallbacks; no Mister code/text copied; no YouTube/NewPipe/yt-dlp touched; no GeckoView | PASS |
| III. Research first, never guess | `research.md`: every external fact sourced from code read 2026-11-27 (module shells, `LinkRefresher`, `EnqueueRequest`, Room v3, catalog gaps, harness count); new dependency versions/licences are "verify at implement time", never claimed; adopted defaults named as adopted | PASS |
| IV. Preview design is the law | Browser screens use the design tokens (warm cream, orange primary, Geist); no reskin; library components first; Hallmark + UI/UX Pro Max gates on the browser UI | PASS |
| V. Modular architecture | `BrowserEngine` + `Extractor` interfaces; browser/extractor never touch engine/data internals; engine never knows UI; extractor never downloads or writes the DB; browser talks to the engine only via `BrowserBridge` + IPC; `browser.db` is process-scoped, not a second download truth | PASS |
| VI. Engine truth | Room single source of truth (v4 migration, `playlist_segments`, `site_rules`); playlist state in Room, never a sidecar; statuses show only what the engine reports; sniffer limits stated, never hidden; live-playlist honesty (record-until-stop or reject) | PASS |
| VII. Low-end first | Tier knobs from day one (live tabs 2/4/8, HLS segments 3/6/8 — already in `DeviceProfile`); tab suspension; virtualized grabber; bounded parser inputs; no per-request allocation in sniffer/blocker | PASS |
| VIII. Self-heal from day one | Browser/extractor register `ModuleDescriptor`s (safeModeEligible=false) under the 2.12 Supervisor; renderer-gone loop-guard (3/tab); browser-process kill restores tabs; remux failure keeps the original container; refresh failures fail safe | PASS |
| IX. Privacy and Play compliance | Cookies as `CredentialRef` only; incognito is real multi-profile or disabled; no downloaded executable code for extractors; site gate (ToS/copyright/DRM/Play wording) before every site; DRM excluded; permissions are runtime-granted per site; no ads in the download path; diagnostics redacted | PASS |
| X. Verify before delivery | `quickstart.md` names the combined-gate suites per SC; no per-micro-phase gate (owner workflow decision) — the gate runs once, after the full phase, with test names attributing failures to their micro-phase; WebView behaviour is honestly on-device (Phase 8.2), never claimed from JVM tests; on-device rows stay explicitly open | PASS |

**Re-check after Phase 1 design**: no gate failed. Three boundary judgments are recorded as explicit spec decisions, not unresolved: (1) plan.md governs over automation-design.md's stale build-order line (research Decision 4-0); (2) the sniffer is best-effort with stated limits — the extractor is the reliable path (Decision 4-3); (3) WebView behaviour is proven on-device, never claimed from JVM tests (Decision 4-8). The single v3 → v4 migration carrying both phases' main-DB changes is a deliberate consequence of the combined spec (one migration, not two); the schema JSONs are regenerated once and committed.

## Project Structure

### Documentation (this feature)

```text
specs/010-phase-4-5/
├── plan.md              # This file
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/           # Phase 1 output
│   └── phase-4-5.md
├── checklists/
│   ├── requirements.md
│   └── phase-4-5.md
└── tasks.md             # Phase 2 output
```

### Source Code (repository root)

```text
feature-browser/src/main/java/com/dreamsofts/neodm/browser/
├── BrowserEngine.kt          # NEW (4.1): the interface (openTab, loadUrl, cookiesFor, …)
├── SystemWebViewEngine.kt    # NEW (4.1): WebView implementation behind the interface
├── BrowserProcess.kt         # NEW (4.1): :browser process + bound-service IPC (AIDL)
├── Tabs.kt                   # NEW (4.1/4.6): tab model, groups, suspension, restore
├── Incognito.kt              # NEW (4.1): multi-profile sessions
├── DownloadCapture.kt        # NEW (4.2): DownloadListener → BrowserBridge handoff
├── BlobDownload.kt           # NEW (4.2): blob:/data: classification + JS bridge
├── MediaSniffer.kt           # NEW (4.3): shouldInterceptRequest observer + panel data
├── LinkRefreshFlow.kt        # NEW (4.4): LinkRefresher implementor (browser side)
├── AdBlocker.kt              # NEW (4.5): filter-list matcher + updater
├── Omnibox.kt                # NEW (4.6): suggestions, search-engine choice
├── WebPlatform.kt            # NEW (4.7): file chooser, permissions, PiP, intents, certs
├── BrowserData.kt            # NEW (4.8): bookmarks/history/reading-list (browser.db)
├── PageTools.kt              # NEW (4.9): find, reader, save, share, lite mode
├── Grabber.kt                # NEW (4.10): long-press menu + page grabber
├── BrowserDb.kt              # NEW (4.8): browser.db (Room, :browser process only)
└── BrowserFeatureFlag.kt     # NEW (4.11): browser_enabled gate

feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/
├── Extractor.kt              # NEW (5.1): the interface + ExtractResult
├── FakeExtractor.kt          # NEW (5.1): fake implementation
├── HlsParser.kt              # NEW (5.2): m3u8 parsing (variants, byterange, keys)
├── DashParser.kt             # NEW (5.2): MPD parsing (Template/Timeline/CMAF)
├── PlaylistDownloader.kt     # NEW (5.3): playlist mode wiring (segments → engine)
├── Remuxer.kt                # NEW (5.4): MediaExtractor → MediaMuxer + fallback
├── ExtractorLinkRefresh.kt   # NEW (5.5): LinkRefresher implementor (extractor side)
└── sites/                    # NEW (5.6): SiteExtractor framework + first sites

core-engine/src/main/java/com/dreamsofts/neodm/engine/
├── DownloadEngine.kt         # CHANGED (4.2): EnqueueRequest gains referrer/cookieRef/userAgent/sourceType
├── PlaylistTransport.kt      # NEW (5.3): playlist segment source behind Transport
└── RemuxStep.kt              # NEW (5.4): remux step between segments-done and publishStep

core-data/src/main/java/com/dreamsofts/neodm/data/
├── PlaylistSegmentEntity.kt  # NEW (5.3): playlist_segments table
├── SiteRuleEntity.kt         # NEW (4.10): site_rules table
├── Migrations.kt             # CHANGED (5.3/4.10): Migration(3, 4)
└── EngineSettings.kt         # CHANGED (4.5/4.6/4.7): browser settings keys

app/src/main/java/com/dreamsofts/neodm/
├── BrowserBridge.kt          # NEW (4.2): engine-side addWithCookies + refresh wiring
├── CompositeLinkRefresher.kt # NEW (4.4, FR-483): the single bound LinkRefresher, routes by sourceType
└── AndroidManifest.xml       # CHANGED (4.1/4.7): :browser process + CAMERA/RECORD_AUDIO/ACCESS_FINE_LOCATION

harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/
├── MediaScenarios.kt         # NEW (4.3/4.5): direct-MP4, HLS page, MSE/blob page
├── ManifestScenarios.kt      # NEW (5.2/5.3): HLS + DASH manifests (variants, live, AES, fMP4)
└── SignedPlaylistScenarios.kt# NEW (5.5): short-expiry playlist
```

## Dependencies & Execution Order

**Binding order (micro-phases run in this order; later work consumes earlier work):**

1. **Setup + Foundational (T001–T014)** — baseline green, harness inventory, `BrowserEngine` + `Extractor` interfaces + fakes, `EnqueueRequest` extension, Room v3 → v4 migration skeleton (`playlist_segments`, `site_rules`), `browser.db` skeleton, licence checks started. Nothing else starts until the interfaces exist — every other micro-phase builds against them.
2. **4.1 WebView shell (T015–T026)** — the engine implementation, `:browser` process + IPC, tabs, incognito. All other 4.x work rides on the shell.
3. **4.2 Handoff (T027–T036)** — capture, cookies, blob/POST classification, `BrowserBridge`. Needs 4.1 (a tab to capture from) + Phase 3's add-flow contract (dependency OQ-1 — if Phase 3's contract is unavailable, the handoff is built against the `EnqueueRequest` + `DownloadEngine.enqueue` seam and the UI wiring is a recorded follow-up, not a blocker).
4. **4.3 Sniffer (T037–T042)** + **4.5 Blocker (T043–T048)** — both ride `shouldInterceptRequest`; they may run in parallel (different files) once 4.1 lands. 4.5's licence check (T043) must complete before any list ships.
5. **4.4 Refresh (T049–T055)** — needs 4.2 (listener events) + the 2.4 `LinkRefresher` contract (exists). The composite router (FR-483) lands in T054; 5.5 registers its implementor into it in T133.
6. **4.6 Nav UX (T056–T065)** + **4.7 Web platform (T066–T075)** + **4.8 Browser data (T076–T083)** + **4.9 Page tools (T084–T089)** — the Chrome-class surface; may run in parallel lanes (different files) once 4.1 lands; 4.9's reader licence check (T084) must complete before the reader ships.
7. **4.10 Grabber (T090–T096)** — needs 4.2 (add-flow) + 4.8 (`site_rules` table exists from Foundational).
8. **5.1 Extractor interface (T097–T101)** — may run in parallel with 4.1 (different module); the fake unblocks the app media flow.
9. **5.2 Parser (T102–T111)** — pure Kotlin, needs only 5.1's types; harness manifest fixtures land here.
10. **5.3 Playlist mode (T112–T122)** — needs 5.2 (parser) + the engine's `Transport` + `playlist_segments` (Foundational); the remux step (5.4) plugs in after segments complete.
11. **5.4 Remux (T123–T129)** — needs 5.3's segment completion; the fallback decision is gate evidence (FR-532).
12. **5.5 Re-resolution (T130–T134)** — needs 5.3 (playlist downloads to expire) + the 2.4 contract.
13. **5.6 Site extractors (T135–T141)** — needs 5.1 (framework); the site gate (T135) runs before each site.
14. **5.7 Drill (T142–T144)** — the checklist + rehearsal; runs last (it rehearses the whole extractor).
15. **4.11 Release gate (T145–T148)** — runs last for the browser (it gates the flag on everything above); the gate itself is a task, not a build step.
16. **Combined-gate readiness (T149–T152)** — quickstart check, test inventory, on-device rows record, Phase 6/7 handoffs record. Then ONE verification gate + proof (separate agent, not this spec's tasks).

**Parallel lanes (owner order 2026-11-27 — full team in parallel):** lanes 4, 6, 8, 9 may run concurrently (different files, no shared-file conflicts except `EngineSettings.kt` — one lane appends keys, others wait — and `Migrations.kt` — sequential by design). The spec's task list marks `[P]` where parallel is safe.

## Dependencies (outside this spec)

- **Phase 3 (OQ-1, BLOCKING for UI wiring only):** app shell, navigation, add-dialog, Settings screens. No `specs/009-*` exists yet. The browser needs a `browser` navigation destination + a browser→add-flow entry point; the extractor needs a format/quality picker host. If Phase 3's contracts are unavailable when 4.2/4.10/5.3 land, those micro-phases build against the engine seams (`EnqueueRequest`, `DownloadEngine.enqueue`, `BrowserBridge`) and record the UI wiring as a follow-up in the gate log — the engine behaviour is still proven. The browser destination must not invent its own navigation stack.
- **Phase 3.6 credential store:** the production Keystore+Tink store plugs into `CredentialStore` (2.9/2.10); browser cookies ride the same interface. Until 3.6 lands, the in-memory test provider is the only resolver — production cookie handoff stores references only, never values.
- **Phase 3.8 batch add:** the grabber (4.10) feeds batch add; if 3.8's batch API differs, the grabber adapts — the selection/filter logic does not change.
- **Phase 6.2 smart filename:** reads the extractor's title/metadata (handoff H-2, recorded in tasks T152).
- **Phase 7 MCP browser tools:** drive the `BrowserEngine` interface (handoff H-1, recorded in tasks T152); no browser tool list is defined here.
- **Phase 8.2 on-device release gate:** owns the device pass for all WebView behaviour (SC-4.1, SC-4.2, SC-4.8–SC-4.14) and the default-player playback checks (SC-5.3, SC-5.4).
- **2.0 spike / 2.13 calibration:** still-open device rows from spec 008; this spec adds browser rows to the same record, it does not close them.

## Open questions

- **OQ-1 — Phase 3 navigation/add-flow contract:** no `specs/009-*` exists. The browser destination + add-flow entry point are assumed to be `browser` + `DownloadEngine.enqueue` via `BrowserBridge`. If Phase 3 defines them differently, 4.2/4.10/5.3 adapt. (Owner-delegated: build against the engine seam; record the UI wiring as a follow-up.)
- **OQ-2 — First sites for 5.6:** chosen by usage demand at implement time; no site is named in this spec. (Owner-delegated: framework first, sites by demand, each behind its own site gate.)
- **OQ-3 — Filter-list + reader library versions/licences:** verified at implement time from Maven Central / official docs; not claimed in this spec. Fallbacks (own list / own extraction) apply on conflict.
- **OQ-4 — androidx.webkit multi-profile availability:** the feature gate (`isFeatureSupported`) handles unsupported WebViews at runtime; no minimum WebView version is mandated in this spec (the gate disables incognito where unsupported).
- **OQ-5 — automation-design.md build-order line:** stale vs plan.md Rev 3 (research Decision 4-0). One-line correction at the next docs pass; this spec does not edit it.

# Phase 5 Implementation Plan — Extractor (stories 5.1–5.7, T097–T144)

**Lane**: Phase 5 PREP (read-only) | **Date**: 2026-11-28 ~07:40 PKT
**Spec**: `specs/010-phase-4-5/` (spec.md, plan.md, research.md, data-model.md,
contracts/phase-4-5.md, quickstart.md, tasks.md)
**Scope of this plan**: T097–T144 (stories 5.1–5.7). T145–T148 are story 4.11
(browser release gate) and T149–T152 are combined-gate readiness — they are
NOT Phase 5 work and are not planned here; they belong to the browser lane /
the combined Phases 4–5 gate.

**Status at plan time**: the Phase 3+4 verification gate is still RED
(`specs/009-phase-3-ui/logs/gate-fixround-units.log`: BUILD FAILED, 56 FAILED
lines; `gate-fixround-harness.log` still running; no `proof.md` yet, checked
2026-11-28 ~07:35 PKT). **Phase 5 implementation starts only when that gate
closes.** This plan is prep so the implement lane can start immediately at GO.

**Workflow rules (binding, owner decisions 2026-11-27)**: full-phase build
first, then ONE test pass — tests written first per story, compile checks
only during the build (`compileDebugKotlin` / `compileDebugUnitTestKotlin` /
`assembleDebug` per quickstart §1); no suite execution per micro-phase; the
suites run once in the combined Phases 4–5 verification gate. No GitHub push,
no CI (local-first rule: all phases 0–9 complete locally first). Logs under
`specs/010-phase-4-5/logs/`, never `/tmp`. Builds via
`sandbox/run-build.sh` — read the quoting trap in `~/AGENTS.md` first; every
JVM needs `-Djava.net.preferIPv4Stack=true`; refresh the truststore before
every build (`sandbox/refresh-truststore.sh`).

---

## 1. Chunk order (T097–T144)

Chunks run in this order; the dependency column is binding. Two chunks may
overlap only where the table says so — otherwise sequential, because the
shared files (`AppModule.kt`, `EngineImpl.kt`, `DownloadEngine.kt`) serialize.

| Chunk | Stories / tasks | What lands | Depends on |
|---|---|---|---|
| 0 — Seams | 5.1: T097–T101 | `ExtractorArchitectureTest`, `MediaFlowTest` (fake), extractor `ModuleDescriptor` (T099), fake seam wiring (T100), compile check `logs/compile-5-1.md` | Foundational T006–T014 (exist in code, mostly unticked — gate confirms); `NeoDMApplication.kt`; `AppModule.kt` |
| 1 — Parsers | 5.2: T102–T111 | Recorded manifest fixtures, `HlsParserTest` / `DashParserTest` / `ParserLimitsTest`, `HlsParser.kt`, `DashParser.kt`, DRM + typed errors, input bounds, `ManifestScenarios.kt` (harness), compile check `logs/compile-5-2.md` | Chunk 0's `Extractor.kt` types (already exist — see §2); nothing else. **May overlap Chunk 0** once Chunk 0 has confirmed the types (it has — they exist). |
| 2 — Playlist engine | 5.3: T112–T122 | `PlaylistStateTest`, `PlaylistHarnessTest`, `PlaylistTransport.kt`, `PlaylistDownloader.kt`, parallelism, `QualityPicker.kt` + media-flow host, limiter/ladder wiring, ~3× preflight, segment retry, `publishStep` wiring, compile check `logs/compile-5-3.md` | Chunk 1 (parser) + `Transport` + `playlist_segments` (exist) + **G-1 and G-2 decided at GO** (see §3 — 5.3 cannot start until they are). |
| 3 — Remux | 5.4: T123–T129 | `RemuxTest`, `RemuxStep.kt` (core-engine — see G-4), video+audio join, honest fallback, "remuxing…" state + temp accounting, `logs/remux-decision.md` (FR-532 record only), compile check `logs/compile-5-4.md` | Chunk 2 segment completion. **Must NOT pre-build a custom TS→MP4 remuxer** — FR-532 is decided by gate evidence only. |
| 4 — Re-resolution | 5.5: T130–T134 | `ExtractorLinkRefreshTest`, `SignedPlaylistScenarios.kt` (harness), `ExtractorLinkRefresh.kt`, validator check + segment resume/restart, T133 registration in the composite, compile check `logs/compile-5-5.md` | Chunk 2 (playlist downloads to expire) + composite (exists) + **T054 state checked at GO** (see §4). |
| 5 — Site extractors | 5.6: T135–T141 | Site gate record per site (`logs/site-gate-<site>.md`), `SiteExtractorTest`, `sites/SiteExtractors.kt`, first 2–3 site extractors, jsoup verification (T139 — see §5), no-site-strings-in-engine arch test, compile check `logs/compile-5-6.md` | Chunk 0 (framework types). **May overlap Chunks 1–4** after Chunk 0. Site gates (T135) run BEFORE each site's code. |
| 6 — Drill | 5.7: T142–T144 | `MaintenanceDrillTest`, `logs/extractor-maintenance-checklist.md`, rehearsal, separate extractor version tracking | Everything above (it rehearses the whole extractor). Runs last. |

**Per-story rule (tasks.md, binding)**: within each story, the "Tests" subsection
is written first (tests must FAIL before implementation by inspection), then
the "Implementation" subsection. Task IDs are labels, not order. A task is
checked off in `tasks.md` only after its compile check is green.

**No Room migration in Phase 5.** Schema v4 already carries everything Phase 5
needs (`playlist_segments`, `site_rules`, `downloads.liveRecording` — see §2).
If the implement lane finds a missing column, that is a **spec defect to report**,
not a silent v4→v5 migration: a mid-phase migration would invalidate the
Phase 3+4 gate's schema proof. Same for `browser.db` (v1, 1.json exists).

---

## 2. Grounding: what already exists vs what the spec assumes

Verified by reading the tree 2026-11-28 ~07:35 PKT. Line numbers are a snapshot;
the gate is still editing shared files — **re-grep every path at GO**.

### 2.1 Exists, matches the spec (build on it, do not rebuild)

| Item | Location | Evidence |
|---|---|---|
| `Extractor` interface + `ExtractResult` | `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/Extractor.kt` | `supports(url)` + `extract(url, ExtractContext)`; `Success(title, streams, manifests, metadata, subtitles)`, `NotSupported`, `Error`; `StreamKind` PROGRESSIVE/VIDEO_ONLY/AUDIO_ONLY; `ManifestKind` HLS/DASH; `ExtractMetadata(durationMs, thumbnailUrl, description)`. Matches contracts §9.1 exactly. |
| `FakeExtractor` | `feature-extractor/.../extractor/FakeExtractor.kt` | One progressive stream + one HLS manifest for `KNOWN_URL = "https://example.com/test-video"`; `NotSupported` otherwise. Matches US-5.1 / FR-502. |
| `ExtractorContractTest` | `feature-extractor/src/test/.../ExtractorContractTest.kt` | Pins the fake; pins "throwing = contract violation". Matches T014. |
| `LinkRefresher` contract + engine slot | `core-engine/.../engine/LinkRefresher.kt` (contract); `core-engine/.../engine/di/EngineModule.kt:72` (`@BindsOptionalOf optionalLinkRefresher()`); `EngineImpl.kt:182` (nullable `LinkRefresher?`) | One slot, exactly one binding — the composite is it. |
| `CompositeLinkRefresher` | `app/src/main/java/com/dreamsofts/neodm/CompositeLinkRefresher.kt` | Routes by `sourceType` (BROWSER → browser, EXTRACTOR → extractor, else browser-if-referrer-else-null); both implementor slots nullable by design. |
| Composite bound in DI | `app/src/main/java/com/dreamsofts/neodm/AppModule.kt:163` | `provideLinkRefresher()` returns `CompositeLinkRefresher(browser = null, extractor = null)` — **both slots null today** (see §4). |
| `BrowserLinkRefresher` (browser implementor) | `feature-browser/.../browser/LinkRefreshFlow.kt:62` | Suspends on the next listener event via merge + `first()`; at-most-once-per-expiry. Exists but **not wired into the composite** (slot null) — T054 open. |
| `EnqueueRequest` browser fields | `core-engine/.../engine/DownloadEngine.kt:132-135` | `referrer`, `cookieRef: CredentialRef?`, `userAgent`, `sourceType = DIRECT`. T010 done in code (task unticked). |
| `Transport` interface | `core-engine/.../engine/Transport.kt:28` | `openRange`, `openStream`, `supportsRange`. **Note: it lives in `:core-engine`, not `:core-runtime`** (see G-2). |
| `playlist_segments` table + DAO | `core-data/.../data/PlaylistSegmentEntity.kt` (entity + `PlaylistSegmentDao` at :53: `insertAll`, `getSegments`, `countDone`, `update`, `deleteForDownload`); migration `MIGRATION_3_4` in `Migrations.kt:86-118`; schema `core-data/schemas/.../4.json` (v4, identity hash `46789456e38eee0fb72e18b2510528a9`, 11 tables incl. `playlist_segments` + `site_rules`) | Columns match data-model §1.2 exactly (downloadId, segmentIndex, url, byteRange, keyRef, initSegmentRef, tempFile, state, durationMs). |
| `site_rules` table + DAO + repository | `SiteRuleEntity.kt` (entity + `SiteRuleDao` at :47); `feature-downloads/.../downloads/SiteRuleRepository.kt` (`ruleFor`, `all`, `upsert`, `delete`, `captureDecision`, `shouldAutoCapture`) — built by Phase 3 for the 4.10 grabber rules | See G-5 for the one extra column. |
| `downloads.liveRecording` | `DownloadEntity.kt:85` (`val liveRecording: Boolean = false`); migration `ALTER TABLE ... ADD COLUMN liveRecording INTEGER NOT NULL DEFAULT 0` | Matches data-model §1.4. |
| `TransferKind.PLAYLIST`, `SourceType.EXTRACTOR` | `DownloadStatus.kt:30` (PLAYLIST); `DownloadStatus.kt:56-59` (SourceType incl. EXTRACTOR) | Exist. `DownloadEntity.transferKind` defaults to `RANGE` (`DownloadEntity.kt:47`); `transport` defaults to HTTP (:48). |
| Tier knobs | `core-runtime/.../runtime/DeviceProfile.kt:72-79` | `browserTabs` LOW 2 / MID 4 / HIGH 8 ("Phase 4 consumer"); `hlsParallelSegments` LOW 3 / MID 6 / HIGH 8 ("Phase 5 consumer"). KDocs already corrected (T007 done in code). |
| Browser DataStore keys | `core-data/.../data/EngineSettings.kt:597-603` | All seven §1.5 keys exist (`browser_enabled`, `ad_blocker_enabled`, `search_engine`, `search_suggest_enabled`, `https_only_mode`, `data_saver_enabled`, `default_ua_profile`). T013 done in code. |
| `BrowserDb` v1 schema | `feature-browser/schemas/com.dreamsofts.neodm.browser.BrowserDb/1.json` | Generated and committed (lane 4A's "not generated yet" note is stale). |
| Harness media pages | `harness/.../scenarios/MediaScenarios.kt` (`HLS_PLAYLIST_PATH = "/media-pages/stream.m3u8"`) | Serves a REAL minimal HLS playlist (`#EXTM3U`, 2 segments, `ENDLIST`) + placeholder TS segment bodies (188 bytes, sync byte). Registered via `extraScenarios` in `Main.kt:133-137`; `ScenarioRegistry.kt:36 EXPECTED_COUNT` stays 28 (counts `FIRST_LIST` only). |
| Sniffer → extractor route (UI) | `feature-browser/.../browser/MediaPanel.kt:64,104-110,149,176` | `onOpenExtractor` callback; playlist entries show "Playlist — opens in extractor". **Callback exists; its host is unwired** (see G-3). |
| Phase 3 surfaces Phase 5 needs | `automation/.../DownloadCommands.kt` (`probe(url, proxyOverride?, ftpCredentialRef?)`, `add(request): Long`); `feature-downloads/.../BatchProber.kt` + `ui/BatchAddScreen.kt` (3.8, ticked); `core-data/.../KeystoreTinkCredentialStore.kt` (3.6, exists); `SpacePreflight` (`core-engine/.../engine/SpacePreflight.kt:31-39`: `check`, `reserve`, `availableBytes`) | All exist in code. `DownloadCommands.add` takes `EnqueueRequest` only (see G-1). |
| `EngineTestKit` seams | `core-engine/src/test/.../EngineTestKit.kt:122,139` | `credentialStore`, `siteRuleProvider` seams (added by Phase 3 lane C) — reusable for T112/T113. |
| `:app` → `:feature-extractor` dependency | `app/build.gradle.kts:72` | The app media flow can call `Extractor` directly. No `Extractor` DI binding exists yet anywhere (T100 open). |
| `feature-extractor` module deps | `feature-extractor/build.gradle.kts` | `:core-engine`, `:core-network`, `:core-runtime`, coroutines. **No Hilt plugin, no jsoup** (see §5). |

### 2.2 Does NOT exist yet (Phase 5 builds it — no surprises)

`HlsParser.kt`, `DashParser.kt`, `PlaylistTransport.kt`, `PlaylistDownloader.kt`,
`RemuxStep.kt`, `QualityPicker.kt`, `ExtractorLinkRefresh.kt`,
`sites/SiteExtractors.kt` + site extractors, `ExtractorArchitectureTest.kt`,
`MediaFlowTest.kt`, `HlsParserTest.kt`, `DashParserTest.kt`,
`ParserLimitsTest.kt`, `PlaylistStateTest.kt`, `PlaylistHarnessTest.kt`,
`RemuxTest.kt`, `ExtractorLinkRefreshTest.kt`, `SiteExtractorTest.kt`,
`MaintenanceDrillTest.kt`, `feature-extractor/src/test/resources/manifests/`,
`harness/.../scenarios/ManifestScenarios.kt`,
`harness/.../scenarios/SignedPlaylistScenarios.kt`,
`logs/site-gate-<site>.md`, `logs/extractor-maintenance-checklist.md`,
`logs/remux-decision.md`, extractor version tracking (T144).
**No `QualityPicker` string exists anywhere in the tree** (grep, 2026-11-28).

### 2.3 Tasks.md checkbox state at plan time (for the implement lane's baseline)

009 (Phase 3): 82/112 ticked. 010 (Phase 4–5): 37/152 ticked — all Phase 5
tasks T097–T144 unticked; several Phase 4 foundational tasks are also
unticked **although the code exists** (T006–T014: `BrowserEngine`,
`Extractor`, `FakeExtractor`, `EnqueueRequest` extension, v3→v4 migration,
`browser.db`, browser keys, contract/architecture tests — all verified present
above). The gate, not the implement lane, is what ticks those: the gate's
green run is the confirmation. **Do not tick Phase 4 tasks from this lane.**
Do not tick Phase 5 tasks until their own compile checks are green.

---

## 3. Gaps and stale premises (honest — spec vs tree)

### G-1 — No PLAYLIST enqueue path (BIGGEST gap; blocks Chunk 2)
`EnqueueRequest` has **no `transferKind` field and no segment list**
(`DownloadEngine.kt`, full field list verified: url, fileNameOverride?,
expectedHash?, requestedConnections?, ftpCredentialRef?, proxyHost/Port/
CredentialRef, wifiOnly, allowMetered, referrer, cookieRef, userAgent,
sourceType, queueId, categoryId, destination, startNow). `EngineImpl.enqueue`
derives the kind itself — `EngineImpl.kt:4939`: `transferKind = if
(plan.isNotEmpty()) TransferKind.RANGE else TransferKind.STREAM` — so today
there is **no way to create a PLAYLIST row**, and `DownloadCommands.add`
(`DownloadCommands.kt:111`) just forwards the request to `engine.enqueue`.
The spec never says how playlist rows get written. **Owner-delegated default
(recorded here, confirm at GO): extend `EnqueueRequest` with
`transferKind: TransferKind = TransferKind.RANGE` + `segments:
List<PlaylistSegmentInput>? = null` (parsed segment list, URLs already
resolved); `enqueue` honours `transferKind = PLAYLIST` by writing the row
with that kind, inserting the segment rows via `PlaylistSegmentDao`, and
skipping the byte-range planner. One enqueue path, no second API. The
alternative (media flow writes rows after `add()` returns the id) forks the
enqueue transaction and is rejected: a crash between row insert and segment
insert would strand a PLAYLIST row with no segments.

### G-2 — Parser → engine type boundary (blocks Chunk 2 design)
`Transport.kt` lives in **`:core-engine`** (`core-engine/.../engine/
Transport.kt:28`), while the parsers live in **`:feature-extractor`** —
and `:feature-extractor` already depends on `:core-engine`, so
`:core-engine` cannot depend back on it. No parsed-manifest type may cross
from the extractor into the engine. **Resolution (recorded here): the engine
reads `playlist_segments` rows only — no parser types cross the boundary.**
The app media flow converts `ExtractResult` → `EnqueueRequest.segments`
(G-1) at enqueue time; `PlaylistDownloader` (core-engine) reads rows via
`PlaylistSegmentDao`. The alternative (parsed-manifest data classes in
`:core-runtime`) is rejected as a bigger, unneeded shared type.

### G-3 — No media-flow host / QualityPicker host (blocks Chunk 2 UI)
`AddDownloadSheet.kt` has **no extractor/quality hooks** (grep: no
`QualityPicker` / `Extractor` / `extract` references); `MediaPanel`'s
`onOpenExtractor` callback has no host; T100's "app media flow" (sniffer →
extractor → picker → engine) has **no screen that owns it**. The spec
assumes a picker host exists — it does not. **Owner-delegated default:
`MediaPanel.onOpenExtractor` → a new media-flow entry in `:app`
(`MainActivity` NavHost — re-verify routes at GO, Phase 3 rebuilt it) →
`Extractor.extract` → `QualityPicker` (`feature-extractor` UI, design
tokens, library components first) → `DownloadCommands.add` with the G-1
request.** The picker shows exactly the formats the extractor returned
(FR-522); the pick + the extractor title (as `fileNameOverride`) are stored
on the row before the download starts. Do not invent a second add-flow.

### G-4 — File-location conflict: plan.md vs tasks.md (remux + playlist downloader)
`plan.md` "Project Structure" puts `PlaylistDownloader.kt` and `Remuxer.kt`
under `feature-extractor/`; `tasks.md` T115/T124 put `PlaylistDownloader.kt`
and `RemuxStep.kt` under `core-engine/`. **tasks.md wins** (it is the
implement instruction and the engine integration needs engine internals:
throttle helper, worker model, `publishStep`). Record a plan.md correction
at the next docs pass; do not create `feature-extractor/.../Remuxer.kt`.

### G-5 — `SiteRuleEntity.credentialRef`: extra column, data-model stale
`SiteRuleEntity.kt:36` and the migration DDL (`Migrations.kt`, `site_rules`
`CREATE TABLE`) both carry a `credentialRef TEXT` column that **data-model
§1.3 does not list**. Entity and migration agree, so there is no runtime
bug — the data-model is stale. Its purpose (per-site credential ref for
authed captures?) is undocumented. **No code action; correct data-model §1.3
at the next docs pass. Do not use the column for extractor auth without a
decision** (see G-6).

### G-6 — `ExtractContext` has no credential (authed extraction)
`ExtractContext` (`Extractor.kt`) carries only `userAgent` + `referrer`.
A login-protected video page / signed manifest cannot pass a cookie
reference to the extractor, so authed extraction cannot work as specced.
**Owner-delegated default: add `credentialRef: CredentialRef? = null` to
`ExtractContext`** (opaque reference, never a value — the FR-410 pattern).
The extractor resolves it only through `CredentialStore`, exactly like the
browser handoff. If the implement lane finds the store unavailable in the
extractor's context, authed extraction is documented as a limitation for
the gate instead of being silently faked.

### G-7 — The extractor must fetch manifest/HTML text (interpretation of "never downloads")
Decision 5-1 says the extractor "never downloads". But 5.2's parsers need
manifest TEXT and 5.6's site extractors need page HTML — something must
fetch them. **Owner-delegated interpretation (recorded here): fetching
manifest/HTML text is extraction input, not downloading; media segment bytes
always go through the engine.** The implement lane wires a fetch seam:
constructor-injected fetcher (fake in tests; production via `:core-network`
OkHttp with the page UA/referrer, honouring proxy settings). The extractor
must never fetch a media segment, never write a file, never hold download
state. If this interpretation is wrong, 5.2 cannot run on a live URL at all
— flag it at GO if anyone disagrees.

### G-8 — Live-recording preflight with unknown total
`SpacePreflight.check(partDir, totalBytes?)` returns `UnknownLength` when
the total is null — and a live playlist has no total. T119's ~3× rule
therefore has no number for live recordings. **Owner-delegated default:
preflight live recordings against `max(512 MiB, 3 × estimated total when
known)`; during a recording, re-check free space periodically and pause
with `OUT_OF_SPACE` at a low-water mark (reuse the 2.12 disk-full margin
shape: `max(64 MiB, 10%)`).** Confirm the 512 MiB floor at GO; it is a
default, not a measured budget.

### G-9 — AES-128 key fetch + init segments (fiddliest details — fixtures must cover them)
`PlaylistSegmentEntity.keyRef` is an opaque ref: keys are fetched per
segment (small GET via the G-7 fetch seam) and held **in memory only**,
never persisted as values. `initSegmentRef` (`EXT-X-MAP` / DASH init) must
be consumed by the remux step — the init segment is a separate file the
muxer needs before the media segments. T102's fixture list already names
key rotation + byterange + CMAF; the implement lane must also add an
init-segment fixture case (MAP + DASH init) or the remux tests will pass on
paper and fail on real streams.

### G-10 — STALE premise in spec/plan: "Phase 3 has no spec"
`spec.md:11`, `research.md` ("no `specs/009-*`"), plan OQ-1 all say Phase 3
has no spec. **Stale: `specs/009-phase-3-ui/` exists** (112 tasks, 82 ticked
at plan time) and its contracts Phase 5 needs are in code
(`DownloadCommands`, batch add, Keystore+Tink store, Settings, nav). The
Phase 5 lane builds against the real Phase 3 contracts, not the assumed
ones — re-verify each at GO (§4).

### G-11 — T110/T131 harness registration pattern
New harness scenarios go via `extraScenarios` in `Main.kt:133` (the
`MediaScenarios` pattern) — **never touch `FIRST_LIST`, never bump
`EXPECTED_COUNT`** (still 28). `ManifestScenarios.kt` and
`SignedPlaylistScenarios.kt` are new files; the signed-playlist expiry
(T131) reuses the 2.4 `signed-url` mechanism (`SignedUrl.kt` exists).

### G-12 — Segment durability follows the 2.3 rule
`playlist_segments` state transitions are Room commits; the segment temp
file must be fsync-complete before its row flips to DONE (bytes → force →
commit, same order as 2.3). A DONE row with an unflushed temp file would
replay as a hole on crash recovery. The implement lane states this in
`PlaylistDownloader`'s KDoc; the gate's byte-count proof (SC-5.3) is what
catches a violation.

---

## 4. Dependencies on the Phase 3+4 gate (what must be green; what to re-verify at GO)

**Gate state at plan time: RED.** `gate-fixround-units.log` BUILD FAILED
(56 FAILED lines); `gate-fixround-harness.log` still running; no `proof.md`.
Phase 5 starts only when the gate closes. The gate is actively editing shared
files — **every line number in §2 is a snapshot; re-grep at GO.**

**Must be green before each chunk:**
- **All chunks**: the gate's full compile set (quickstart §1) green, and the
  `4.json` identity hash re-verified (`46789456e38eee0fb72e18b2510528a9` at
  plan time). If the gate regenerates `4.json`, copy it into the real tree
  immediately (rsync `--delete` rule) and re-verify the hash before starting.
- **Chunk 0**: `AppModule.kt` (the Dns/`@BindsOptionalOf` fix — the pattern
  T133 mirrors for the extractor slot) and `NeoDMApplication.kt` green.
- **Chunk 2**: `EngineImpl.kt` green **including the gate's fixes** — the
  first gate pass failed `SegmentPlannerTest` (3, pickVictim — the 2.2 steal
  logic), `SpeedLimiterHarnessTest` (2), `NetworkPolicyHarnessTest` (5),
  `RetryHarnessTest` (8). Playlist parallelism must be built against the
  gate-fixed worker model, not the pre-gate one. Do not copy `pickVictim`
  blindly: playlist segments are independent units (no stealing needed —
  each segment is its own unit of work); the cap is `hlsParallelSegments`.
- **Chunk 2 UI (G-3)**: `MainActivity.kt` NavHost + `AddDownloadSheet.kt`
  green after the gate (Phase 3 lane C's `commands-migration.md` audit is
  the authority for which write paths exist).
- **Chunk 4**: **T054 state checked first.** `AppModule.provideLinkRefresher`
  currently passes `browser = null, extractor = null`. If the gate (or a
  Phase 4 close-out) fills the browser slot, T133 must ADD the extractor
  slot without dropping it. If the browser slot is still null, T133 fills
  only the extractor slot and records the browser slot as still-open (T054).
  Never re-add an explicit `Optional<Dns>`-style provider — the Dns
  duplicate-bindings round-trip is the warning.
- **Chunk 5**: `SiteRuleRepository` / `SiteRuleDao` green after the gate
  (Phase 3.14 `PowerFeaturesTest` failed 4 in the first pass — the settings
  surface the site rules live behind).

**Re-verify at GO (gate may have changed them):** `EngineImpl.kt`
(runWorker / segment lifecycle / `throttledSource` — private helper at
:3577, call sites :3625 and :5118 — T118 needs segment reads through it;
if it is still private, the lane exposes an internal seam rather than
duplicating the throttle), `EngineModule.kt`, `DownloadEngine.kt`
(`EnqueueRequest`), `AppModule.kt`, `SpacePreflight.kt` (the first pass
failed `StorageManagerTest`), `MediaScenarios.kt`, `MainActivity.kt`,
`DownloadCommands.kt`. Also re-check `tasks.md` tick counts (009: 82/112,
010: 37/152 at plan time) — the gate ticks Phase 4 foundational tasks when
its run confirms them.

---

## 5. Versions / licences to pin at implement time

Verified from official sources 2026-11-28; **nothing below is claimed
without a source.** The implement lane re-verifies at pin time and records
the check in `logs/dependency-check.md` (T139's record lives there too).

| Dependency | Pin | Licence | Source / note |
|---|---|---|---|
| `org.jsoup:jsoup` | **1.24.1** | **MIT** | Maven Central official page (`central.sonatype.com/artifact/org.jsoup/jsoup`, crawled 2026-11-28 02:36 UTC): latest snippet + POM both `1.24.1`; POM `<licenses>` = "The MIT License", `https://jsoup.org/license`. Multi-release jar (Java 8 base + Java 11 overlay, animal-sniffer `android21` check in its build) — compatible with minSdk 29. **Only if a site extractor needs HTML parsing (T139).** Add as `jsoup = "1.24.1"` in `gradle/libs.versions.toml`. Fallback if the licence ever fails: own parsing — never an unchecked dependency. |
| `androidx.webkit:webkit` | **1.18.0** (already in catalog) | Apache-2.0 | Verified by Phase 4 lane 4A from the resolved POM (`logs/dependency-check.md`). No new webkit needed for Phase 5. |
| `androidx.media3` | **1.11.1** (already in catalog) | Apache-2.0 | In the catalog for Phase 3.11 preview. **Phase 5 does NOT need media3**: remux is framework `MediaExtractor`/`MediaMuxer`; playback is the system player (`ACTION_VIEW`). Do not add. |
| Framework `android.media.MediaExtractor` / `MediaMuxer` | — (no dependency) | — | API 16+ / 18+; minSdk 29. No version to pin. |
| MPD XML parsing | — (no dependency) | — | `android.util.Xml` (`XmlPullParser`, framework) — no new dependency. |
| **Nothing else new.** | | | Zero other new dependencies (plan.md). No ffmpeg, no yt-dlp, no NewPipe, no native remux library, no readability library (Phase 5 does not build reader mode). |

**Catalog gaps at plan time:** `jsoup` is the only missing entry, and only
conditionally (T139). `webkit` 1.18.0 and `media3` 1.11.1 are present.

---

## 6. Shared files and coordination

| File | Phase 5 touches | Who else touches it (coordination) |
|---|---|---|
| `app/.../AppModule.kt` (`provideLinkRefresher`, possibly an `Extractor` provider) | Chunk 0 (T100 seam) + Chunk 4 (T133 extractor slot) | **T054 (Phase 4.4, browser slot)** — check state at GO first; never drop the browser wiring. The Dns fix lives here too — do not touch the `@BindsOptionalOf` pattern. |
| `core-engine/.../DownloadEngine.kt` (`EnqueueRequest`) | Chunk 2 (G-1: `transferKind` + `segments`) | Phase 3 add-flow (`AddDownloadViewModel`, `BatchProber`, `BrowserBridge`, grabber) — all call sites must keep compiling; new fields default so existing calls are untouched. |
| `core-engine/.../EngineImpl.kt` | Chunk 2 (playlist dispatch, throttle, `publishStep` wiring) + Chunk 3 (remux step placement) | **The Phase 3+4 gate is fixing this file now** (SegmentPlanner, SpeedLimiter, NetworkPolicy, retry). Re-read at GO; build on the gate-fixed version. |
| `core-engine/.../di/EngineModule.kt` | Chunk 4 (nothing expected — the slot is already the composite) | Gate (Dns fix). Read-only unless the composite binding itself needs a change. |
| `app/.../NeoDMApplication.kt` | Chunk 0 (T099 extractor descriptor) | T023 (browser descriptor already registered there). Append-only. |
| `app/.../MainActivity.kt` (NavHost) | Chunk 2 (G-3 media-flow host) | Phase 3 nav (T005 rebuilt it). Re-verify routes at GO; append-only. |
| `feature-browser/.../MediaPanel.kt`, `MediaSniffer.kt` | Chunk 2 (picker invocation via `onOpenExtractor`) | Lane 4B (4.3). Append-only; do not change sniffer classification. |
| `feature-downloads/.../SiteRuleRepository.kt` | Chunk 5 (reads `site_rules` via `SiteRuleDao`) | Phase 3 (grabber rules) + 4.10. Read-only use; the site-extractor registry itself is in-memory/code, not the table. |
| `harness/.../Main.kt` (`extraScenarios`) | Chunk 1 (T110) + Chunk 4 (T131) | Lane 4A/4B pattern. Append registrations only; never touch `FIRST_LIST` / `EXPECTED_COUNT`. |
| `harness/.../scenarios/MediaScenarios.kt` | Read-only reference (serve pattern) | T095 (4.10 gallery page) may append. T110/T131 create new files, not edits here. |
| `core-data/.../PlaylistSegmentEntity.kt`, `SiteRuleEntity.kt`, `NeoDMDatabase.kt`, `Migrations.kt`, `4.json` | Read-only use (DAOs exist) | **Nobody changes these in Phase 5** — no migration. If the gate regenerates `4.json`, re-verify the hash (§4). |
| `gradle/libs.versions.toml` | Chunk 5 (jsoup pin, only if needed) | All lanes pin here. One lane appends; others wait (same rule as `EngineSettings.kt` in spec 010). |

**Downstream (Phase 5 must not break):**
- **Phase 6.2 smart filename (spec 011, FR-623 / D6-3):** reads the
  extractor's title/metadata. The source is `ExtractResult.Success.title` +
  `ExtractMetadata` — available at extract time. The enqueue path carries
  the title as `EnqueueRequest.fileNameOverride` (G-3). Open point for the
  6.2 handoff: `DownloadEntity` has **no title column** — the title survives
  only as the file name or in-memory. If 6.2 needs the raw title later, that
  is a 6.2 design question, not a Phase 5 change.
- **Phase 7 MCP (spec 011, D7-4, FR-751/752):** exactly four browser tools
  (`browser_open`, `browser_navigate`, `browser_extract_links`,
  `browser_extract_media`) drive `BrowserEngine`; extract results feed
  `browser_extract_media` indirectly via sniffer observations. Phase 5 does
  no MCP work; the `Extractor` interface must stay stable — it is the seam
  Phase 7 will call through.
- **Phase 8.2 on-device gate:** owns SC-5.3/SC-5.4 default-player playback
  and all WebView behaviour. Phase 5 records these rows as open, never
  claims them from JVM tests (contracts §12.4).

---

## 7. Risks and open questions

### Risks
- **R-1 — G-1/G-2 undecided at GO blocks Chunk 2.** Mitigation: defaults
  are recorded in §3 (extend `EnqueueRequest`; engine reads rows only).
  If the parent disagrees at GO, Chunk 2 waits — Chunks 1 and 5 can still
  proceed (they need only Chunk 0's types).
- **R-2 — Gate still red; 24 h deadline (~19:57 PKT 2026-11-28) leaves ~12 h
  at plan time.** Mitigation: this prep is complete; chunks are ordered so
  the pure-Kotlin work (Chunk 1 parsers, Chunk 5 framework) is independent
  of the engine. The start rule stands (gate closes first) unless the
  parent re-sequences.
- **R-3 — Site choice (OQ-2) has no demand signal.** There is no analytics
  input. Mitigation: T135 gates each site; candidates must be lawful,
  non-DRM, public-content hosts; the owner can name sites at GO (see below).
- **R-4 — `MediaMuxer` narrowness (FR-532).** Decided by gate evidence
  only. Phase 5 must not pre-build a custom remuxer, and must not fail a
  download when remux fails (original container + reason).
- **R-5 — AES-128 key fetch + init segments.** The two fiddliest 5.2/5.4
  details (G-9). Fixtures must cover them or the gate will catch it late.
- **R-6 — Signed-playlist expiry (T131) needs the harness to expire URLs
  mid-download.** Reuse the 2.4 `signed-url` mechanism; if it cannot expire
  a playlist mid-flight, that is a harness gap to report, not a reason to
  fake the test.
- **R-7 — Gate fixes to the worker model.** The gate is changing
  `SegmentPlanner`/`SpeedLimiter`/retry paths that 5.3 plugs into. The
  implement lane re-reads `EngineImpl.runWorker` at GO; a stale assumption
  here is the most likely Chunk 2 compile break.
- **R-8 — Fixture provenance.** T102 fixtures must be real-world samples
  but must not copy manifests from commercial services. Use the harness's
  own generated manifests + hand-written fixtures modelled on public spec
  examples (RFC 8216). No copyrighted playlist content in the repo.

### Open questions
- **OQ-1 — Which 2–3 sites first for 5.6? (plan OQ-2 — genuinely needs the
  owner OR his delegation at GO.)** No site is named in the spec, by design.
  Default if he does not name them: framework first; candidates are lawful,
  non-DRM, public-content video hosts, each behind its own committed
  `site-gate-<site>.md`. No YouTube, no DRM, no site whose ToS forbids it.
  **Work is not blocked on this** — Chunk 5's framework + drill do not need
  named sites; only T138 does.
- **OQ-2 — G-1 mechanism + G-8 floor.** Defaults recorded in §3
  (`EnqueueRequest` extension; 512 MiB live-recording floor). Confirm at GO;
  both are reversible before Chunk 2 lands.
- **OQ-3 — G-7 interpretation (manifest/HTML fetch is extraction input).**
  Recorded as owner-delegated; flag at GO if anyone disagrees, because
  without it 5.2 cannot run on a live URL.
- **Not Phase 5's questions (unchanged, do not block):** relay ownership /
  hostname for Phase 7.4 (spec 011 FR-738); Play account type (personal vs
  organization, needed before the Alpha closed-test clock); the real
  privacy-policy URL replacing `https://dreamsofts.example/privacy` in
  `OnboardingHost.kt` (lane C note).

---

## 8. What "done" looks like (for the implement lane + the combined gate)

- All T097–T144 tasks ticked in `tasks.md` after their compile checks are
  green (per-story tests-first, compile-only). `logs/compile-5-1.md` …
  `logs/compile-5-6.md` exist (no `compile-5-7.md` — the drill has no
  compile gate of its own; its evidence is the checklist + rehearsal).
- `logs/site-gate-<site>.md` exists per shipped site; `logs/remux-decision.md`
  records FR-532 (evidence-based, no pre-built remuxer);
  `logs/extractor-maintenance-checklist.md` + a rehearsed drill.
- `logs/dependency-check.md` updated with the jsoup pin (or the own-parsing
  fallback decision).
- The combined Phases 4–5 gate (separate agent, after the full phase) runs
  the §2 suites once: `:feature-extractor:testDebugUnitTest`,
  `:core-engine:testDebugUnitTest` (playlist legs),
  `PlaylistHarnessTest`, `ExtractorLinkRefreshTest`, `SiteExtractorTest`,
  `MaintenanceDrillTest`, harness `ManifestScenarios` / `SignedPlaylistScenarios`
  legs, + `assembleDebug` — and writes the one proof. SC-5.1–SC-5.7 are
  proven there; SC-5.3/SC-5.4 playback stays an open on-device row for
  Phase 8.2.

# Feature Specification: Phases 4–5 Combined — Browser Module + Extractor Module

**Feature Branch**: `010-phase-4-5`

**Created**: 2026-11-27

**Status**: Draft

**Input**: User description: "Phases 4–5 combined spec — browser module (Chrome-class in-app browser) + extractor module (HLS/DASH, site-wise extractors)"

**Sources**: `docs/plan.md` §4.1–§4.11 + §5.1–§5.7 (Rev 3, final 2026-11-25), `docs/architecture.md` §1.5, §1.6, §3, §7, §8, §13, §14, `docs/features.md` (§3 Browser, §4 Extraction & video, "Advanced In-App Browser"), `docs/review.md` G-16, G-17, G-18, G-26, G-31, `docs/automation-design.md` (link intelligence, HLS/DASH grabber), `.specify/memory/constitution.md`. Builds on Phase 1 (spec 003), Phase 2.1–2.4 (specs 004–007), Phase 2.5–2.13 (spec 008, still in its combined verification gate), and Phase 3 (app shell/downloads UI — **no spec exists yet: there is no `specs/009-*` dir**; see Dependencies).

**Workflow (owner decisions 2026-11-27):** full-phase build first, then one test pass — no testing after micro-phases (compile checks only during the build; one verification gate + one proof report after the full phase, per the 2026-11-27 workflow change recorded in `docs/plan.md` and `PHASES.md`). **24-hour deadline + fast workflow (owner, 2026-11-27 ~19:57 PKT):** full team in parallel lanes; NO repeated/useless testing — one final verification run only; workflow fast, but NOTHING missed, no gaps — every failure recorded + proof report. Test names attribute failures to their micro-phase (e.g. `BrowserHarnessTest` = 4.2, `PlaylistHarnessTest` = 5.3). There is **no per-micro-phase proof.md, no per-micro-phase suite run, and no per-micro-phase gate** in this spec. The success criteria below are proven in that combined pass, not earlier. **Quality over speed (owner, 2026-11-27):** carefully, best quality, time allowed — the 24 h deadline governs pace, never correctness.

## Scope boundary — what this combined spec is and is not

This spec adds the two modules that turn the engine into a complete downloader: a **Chrome-class in-app browser** that is daily-usable on its own (tabs, omnibox, uploads, logins, fullscreen video, permissions, bookmarks, history, reader mode, grabber) and is deeply joined to downloads (cookie-aware capture, media sniffer, user-assisted expired-link refresh), and an **extractor** that is 100% our own Kotlin (HLS/DASH parsing, playlist downloads through our own engine, MediaMuxer remux, site-wise extractors behind one interface, with a site gate and a maintenance drill).

It does **not** build:

- **Phase 3 (app shell, downloads UI, queues, scheduler, Settings).** Phase 4/5 UI surfaces plug into Phase 3's navigation, add-dialog, and Settings screens. Phase 3 has no spec yet (no `specs/009-*`); if Phase 3's add-flow/nav contract differs from what this spec assumes, 4.2/4.10/5.3 adapt at implement time — the dependency is recorded in plan.md §Dependencies and as open question OQ-1. No Phase 3 screen is built here.
- **YouTube downloading, NewPipe Extractor, yt-dlp, or any DRM circumvention.** Decided against by the owner (2026-11-22) and by policy. No YouTube extraction — not by library, not by our own code. DRM (Widevine/PlayReady/FairPlay) and DRM-based SAMPLE-AES are unsupported with a clear error, never circumvented. The sniffer's blob/MSE blindness is stated, not hidden.
- **A password manager, browser extensions, GeckoView, Google sync, Chrome translate/Lens.** The browser is system WebView (Chromium); extensions and sync do not exist on Android WebView. Passwords/autofill go through the Android Autofill framework. GeckoView is a v3 option only.
- **Silent background WebView refresh.** Prohibited in 2.4 and prohibited here — it does not work on captcha/click sites, by design. Link refresh is user-assisted only (4.4, 5.5).
- **Torrent (Phase 9), MCP/remote (Phase 7), NIA adaptive policy (Phase 6).** Each is named only where this spec must not collide with it: the `BrowserEngine` interface is the seam Phase 7's browser tools drive (handoff H-1); the extractor result carries the title/metadata Phase 6.2's smart filename reads (handoff H-2); playlist downloads ride the 2.5 speed limiter and the 2.8 ladder like any download (no second limiter, no second ladder).
- **A second refresh path, a second credential store, a second host-history table, or a second supervisor.** One of each, in the place the earlier specs named: `LinkRefresher` (2.4) is implemented twice (browser 4.4, extractor 5.5) but defined once, and routed by one composite (FR-483); credentials ride as `CredentialRef` (2.9/2.10) with the Keystore+Tink store a Phase 3.6 deliverable; `host_history` (2.6) is read-only here.
- **The 2.0 spike device measurements or the 2.13 reference-device calibration.** Still open on-device rows from spec 008; the browser web-compat checklist and the playlist on-device rows join them (quickstart.md §3).

**Terminology (canonical, used identically in spec, plan, tasks, research, data-model, and contracts):** the browser engine is always the **`BrowserEngine`** interface (never "WebView wrapper" in a normative sentence — the implementation behind it is `SystemWebViewEngine`); a **tab** is one browsing context `{id, url, title, favicon, snapshot, scroll/form state, profile, group, pinned}`; a **live tab** is a tab holding a live WebView (capped by `DeviceProfile.browserTabs`); a **suspended tab** holds snapshot + state only; **incognito** is always the androidx.webkit multi-profile `Profile` (never a cookie-clearing imitation); a **capture** is a `DownloadListener` event handed to the engine with cookies + referrer + UA; the **sniffer** is the `shouldInterceptRequest` observer (best-effort, never a guarantee); a **stream** is one downloadable media rendition from an `Extractor` result; a **playlist download** is always `transferKind=PLAYLIST` with segment-level persistence in `playlist_segments`; **remux** is always `MediaExtractor` → `MediaMuxer` (never "ffmpeg", never "convert"); a **site extractor** is one small `Extractor` implementation for one site, behind the site gate (5.6).

## Clarifications

### Resolved from project context (not re-asked)

- **Phase 4 is the browser, Phase 5 is the extractor — plan.md governs.** `docs/automation-design.md` ("Build order") says "Phase 4–5: scheduler/queue + auto-organization + link intelligence". That line conflicts with plan.md Rev 3 (Phase 3 = queues/scheduler, Phase 4 = browser, Phase 5 = extractor) and is stale — it predates the Rev 3 numbering. This spec follows plan.md. The discrepancy is recorded as research Decision 4-0 and as open question OQ-5 (automation-design.md needs a one-line correction at the next docs pass; this spec does not edit it).
- **Two swapped phase labels in code comments are doc bugs, not design.** `BrowserFeature.kt` says the browser "arrives in Phase 5" and `ExtractorFeature.kt` says extraction "arrives in Phase 4" — both wrong, and `DeviceProfile.kt` repeats the swap (`browserTabs` KDoc says "Phase 5 consumer", `hlsParallelSegments` says "Phase 4 consumer"). Implement corrects all four comments (task T007); the spec is the authority.
- **The browser lives in a separate process, lazily.** `:browser` process, `WebView.setDataDirectorySuffix`, bound-service IPC (AIDL). The browser process opens only when the user opens the browser. Cookies cross to the engine as strings over IPC; the engine never touches WebView's data dir. Browser-process death never kills a download (proven in the gate, SC-4.11).
- **Incognito is multi-profile or it does not exist.** `CookieManager` is process-global, so "a separate cookie store" cannot be faked. Incognito uses androidx.webkit's multi-profile API (`WebViewFeature.MULTI_PROFILE`; one `Profile` per incognito session, deleted on close). If the device's WebView does not support it (`isFeatureSupported` false), the incognito option is disabled with a clear reason — never a silent "pseudo-incognito".
- **The sniffer is best-effort with stated limits.** `shouldInterceptRequest` never sees POST requests, never sees post-redirect targets, never sees response bodies, and `blob:`/MSE players are completely invisible. The sniffer is a convenience badge + list; the reliable path is the extractor (Phase 5). Sites that run only on blob/MSE (YouTube is the largest example) are not supported — and YouTube downloading does not exist by owner decision anyway.
- **Cookies/referrer are the browser's job; the engine never fetches them.** `DownloadListener` gives URL, user-agent, content-disposition, MIME, length — never cookies. The browser reads cookies from the correct profile's `CookieManager` and sends them with the handoff; the referrer is tracked by the browser. `EnqueueRequest` has no referrer/cookie/userAgent/sourceType fields today (verified in code) — 4.2 adds them (research Decision 4-2).
- **Playlist mode is a different transfer, not a bigger segment table.** Byte-range `segments` cannot hold playlist segments (different identity: URL + index + key + init segment, not byte offsets). `playlist_segments` is a new table (data-model §1.2). Progress for unknown total size is segments done/total, never a faked byte total.
- **Remux has a fallback, never a silent failure.** `MediaMuxer` alone cannot read TS — the pipeline is `MediaExtractor` (reads MPEG-TS, not seekable) → `MediaMuxer` (MP4: AAC, H.264, HEVC; MP3/Opus-in-TS do NOT go into MP4). On failure (codec/timestamp/B-frame) the file is saved in its original container (`.ts`) with a clear reason — never an empty file, never a silent drop. Remux is one more full pass (temp space + time) and the preflight accounts for it (~3× total: .part + remux temp + publish copy).
- **Filter-list and reader-mode licences are checked at implement time, not assumed.** 4.5's filter lists (EasyList-style lists may be GPL/CC-BY-SA dual-licensed) and 4.9's reader-mode extraction (Readability-type) each need a licence verification before the code lands; if the licence conflicts with the "100% our own code / no GPL" posture, the spec's fallback applies (own list / permissive list / own extraction). No version or licence is claimed in this spec.
- **Site extractors ship with the app, never as downloaded code.** Extractors are Kotlin in the APK. Downloading executable code (dex/JS) from a server to add a site is against Play policy; only data (config/filter lists) may update remotely.
- **WebView tests are on-device; JVM tests prove the logic around them.** WebView cannot run on the JVM. The browser's pure logic (tab state machine, sniffer classification, grabber selection, blocker matching, cookie handoff assembly) is JVM unit-tested; WebView behaviour (rendering, uploads, permissions, PiP, process death) is proven on-device in the web-compat checklist + release gate (4.11), which runs in the Phase 8.2 on-device release gate, not in the combined JVM/harness gate. The spec never claims a JVM test proves a WebView behaviour.

### Adopted defaults (spec decisions, owner-changeable at plan review without redesign)

- **4.1 live-tab cap** = `DeviceProfile.browserTabs` (LOW 2, MID 4, HIGH 8) — already in the tier table (2.13); no new numbers.
- **4.1 tab restore** = tabs persist (Room in `browser.db`) across process death and browser-process kill; a suspended tab restores on tap; a live tab that died restores its URL + scroll/form state, never a stale rendered page.
- **4.2 blob:/data: downloads** = JavaScript bridge extracts bytes where the page cooperates; where it cannot, the UI says "not supported" with the reason — never a fake download row.
- **4.2 POST-form downloads** = detected and the user is told the engine will GET the URL and may get 403/wrong bytes — the user confirms before the engine tries.
- **4.3 sniffer panel** = "Media on this page" lists observed resources with type/size where known; each entry states its source (direct / playlist / unknown) and its limit ("may need the extractor").
- **4.4 refresh match** = file name + size + ETag must match the stored row; ETag/size match → resume at the same offset; mismatch → restart from zero with the user told why; no match within the refresh session → the download stays FAILED with the reason.
- **4.5 blocker default** = ON for ads/trackers in the browser; the blocker never blocks a download capture or a `DownloadListener` event (regression test, SC-4.5).
- **4.6 tab suspension** = a background tab's WebView is destroyed after the live-tab cap is exceeded (least-recently-used first, pinned tabs last); snapshot + state are saved first; suspension never loses form input or scroll position.
- **4.7 permission default** = per-site prompt, remembered per site; camera/mic/location/notifications each ask once per site; "always allow" is never the default for camera/mic/location.
- **4.7 external-app links** = `intent://`/custom-scheme/app-links open only after user confirmation, every time (no silent hand-off to another app).
- **4.8 history** = indexed, paged queries; 50k rows must keep omnibox suggestions within budget (SC-4.8); range-clear and search are included.
- **4.9 reader mode** = Readability-type extraction on article pages; 20 article sites in the gate; non-article pages show "reader mode not available" instead of a broken extraction.
- **4.10 grabber** = page links/images/media with type/size filter, select-all, regex filter → batch add through the normal add-flow (3.8); nothing is silently queued.
- **5.2 live playlists** = no `ENDLIST` → record-until-stop (user stops) or reject with a clear reason; the choice is per-download, made before the download starts, never mid-download.
- **5.2 AES-128** = supported where the key comes from the manifest (explicit IV or media-sequence-derived IV); key rotation supported; DRM-keyed SAMPLE-AES is a clear error.
- **5.3 playlist parallelism** = `DeviceProfile.hlsParallelSegments` (LOW 3, MID 6, HIGH 8) — already in the tier table (2.13); segment-level resume; segments download in parallel through the engine's worker model, never a second downloader.
- **5.4 remux preflight** = free space must cover `.part` + remux temp + publish copy (~3× the file); short space pauses with `OUT_OF_SPACE` before the download starts, never mid-remux.
- **5.6 first sites** = chosen by usage demand at implement time (the framework is the deliverable; the first 2–3 sites are picked then, each behind its own site gate). No site is named in this spec, so no site is promised.
- **5.7 extractor versions** = tracked separately from the app version; a site fix ships as an extractor-only fix, demonstrated once in the drill.

## User Scenarios & Testing *(mandatory)*

The "user" of this combined spec is the person browsing and downloading on a real phone: logging into a site and downloading a file that only works with their session, grabbing media from a page, resuming an expired link, watching a video fullscreen, and downloading an HLS stream that arrives as one playable file. Nothing in this spec adds a Phase 3 screen; the browser is a new bottom-nav destination wired into Phase 3's navigation (dependency OQ-1), and the extractor's only user-visible surfaces are the format/quality picker and the site-gate notices.

### 4.1 — WebView shell (interface behind, separate process)

#### User Story 4.1 — Multi-tab browsing that survives the browser dying (Priority: P1)

The user opens several tabs, switches between them, closes one, and the browser process is killed. Reopening the browser restores the tabs — URLs, scroll positions, and form input intact. The downloads running in the main process never notice.

**Independent Test**: On-device: open N tabs (N above the tier's live-tab cap), suspend the excess, kill the `:browser` process, reopen — all tabs restore; a download running in the main process completes with a matching hash throughout. JVM: tab state-machine unit tests (open/close/reorder/group/pin/suspend/restore transitions) + architecture test (no feature code touches a WebView class directly).

**Acceptance Scenarios**:

1. **Given** the browser open with tabs, **When** the user opens a new tab, switches, closes, reorders, pins, groups, and reopens a recently-closed tab, **Then** every action works and the tab list matches what the user did.
2. **Given** more tabs than the tier's live-tab cap, **When** the cap is exceeded, **Then** the least-recently-used unpinned tab suspends (WebView destroyed, snapshot + state saved) and restores on tap with scroll/form state intact.
3. **Given** the `:browser` process killed, **When** the browser reopens, **Then** all tabs restore from persisted state and no download in the main process was interrupted.
4. **Given** any feature code in `:feature-browser`, **When** the architecture test runs, **Then** no file outside the engine implementation references a `WebView` class directly — all access goes through `BrowserEngine`.

#### User Story 4.2 — Incognito that is actually incognito (Priority: P1)

The user logs into a site in a normal tab, then opens an incognito tab. The incognito tab shows no trace of that login. Closing the incognito session deletes its data. On a device whose WebView does not support multi-profile, the incognito option is disabled with a clear reason — never a fake incognito.

**Independent Test**: On-device: log in in a normal tab → open incognito → the site shows logged-out; close the incognito session → its cookies/history are gone. JVM: profile-lifecycle unit tests with a fake `WebViewFeature` gate (supported → profile created/deleted; unsupported → option disabled).

**Acceptance Scenarios**:

1. **Given** a login in a normal tab, **When** an incognito tab opens the same site, **Then** no cookie from the normal profile is visible.
2. **Given** an incognito session closed, **When** the browser checks its data, **Then** that profile's cookies, history, and cache are deleted.
3. **Given** a WebView without multi-profile support, **When** the user looks for incognito, **Then** the option is disabled with a clear reason, and no "incognito" tab can be opened.

### 4.2 — DownloadListener → engine handoff

#### User Story 4.3 — A login-protected file downloads with the session (Priority: P1)

The user is logged into a site in the browser and taps a download link. The file downloads through the engine — with the browser's cookies, referrer, and user-agent — and completes. The same link without cookies fails with 403, proving the cookies did the work.

**Independent Test**: On-device (harness page behind a cookie check): tap download in the browser → engine completes with matching hash; repeat with cookies stripped → 403. JVM: handoff-assembly unit tests (cookies + referrer + UA + MIME + disposition → `EnqueueRequest`).

**Acceptance Scenarios**:

1. **Given** a logged-in browser session and a protected file link, **When** the download starts, **Then** the engine receives the URL, cookies (as a reference, never a value in the row), referrer, user-agent, MIME, and length, and the download completes with a matching hash.
2. **Given** the same link without cookies, **When** the engine tries it, **Then** it fails 403 — demonstrating the handoff, not the link, carried the session.
3. **Given** a download captured in the browser, **When** it is added, **Then** it passes through the normal add-flow (Phase 3) with `sourceType=BROWSER` — never a silent background download.

#### User Story 4.4 — blob:, data:, and POST downloads fail honestly (Priority: P2)

The user taps a download that is a `blob:` URL, a `data:` URL, or a POST-form download. Where bytes can be extracted (JS bridge, page cooperates) the download works; where they cannot, the UI says plainly that it is not supported and why — never a download row that can never complete.

**Independent Test**: On-device/harness: `blob:` page with cooperating JS → bytes extracted and downloaded; `blob:` page without → clear "not supported"; POST-form link → user warned before the engine GETs it. JVM: URL-classification unit tests.

**Acceptance Scenarios**:

1. **Given** a `blob:`/`data:` download the page can expose, **When** the user taps it, **Then** the bytes are extracted and the engine downloads them.
2. **Given** a `blob:`/`data:` download the page cannot expose, **When** the user taps it, **Then** the UI states it is not supported and why; no download row is created.
3. **Given** a POST-form download, **When** the user taps it, **Then** the user is warned the engine will GET the URL and may get 403/wrong bytes, and confirms before anything starts.

### 4.3 — Media sniffer (best-effort, limits stated)

#### User Story 4.5 — "Media on this page" shows what the page actually offers (Priority: P1)

The user opens a page with media and opens the media panel. Direct MP4/MP3 files and HLS playlist URLs appear with type and size where known. On a blob/MSE page the panel says plainly that nothing observable is here and suggests the extractor route — it never pretends to see what it cannot.

**Independent Test**: Harness test pages: direct-MP4 site → listed; HLS page → playlist URL listed; MSE/blob page → panel shows the honest "nothing observable" state + extractor suggestion. JVM: sniffer-classification unit tests (extension/MIME → media type; POST/redirect/blob excluded by construction).

**Acceptance Scenarios**:

1. **Given** a page with direct media files, **When** the panel opens, **Then** each file is listed with type and size where the response gave them.
2. **Given** a page with an HLS playlist, **When** the panel opens, **Then** the playlist URL is listed and tapping it goes to the extractor (Phase 5) route.
3. **Given** a blob/MSE-only page, **When** the panel opens, **Then** it states nothing observable was found and why, and suggests the extractor route — never an empty list pretending to be complete.

### 4.4 — Expired-link refresh (browser flow)

#### User Story 4.6 — An expired link resumes from the same offset (Priority: P1)

A download fails because its signed link expired. The user gets a notification, taps it, the referrer page opens in the browser, and the next matching download event hands the engine a fresh URL. The name, size, and ETag match, so the download resumes from the same offset — no bytes re-downloaded.

**Independent Test**: Harness short-expiry signed link: expire mid-download → notification → tap → referrer page → fresh URL matched by name+size+ETag → resume at the same durable offset (re-requested bytes = 0). JVM: match-rule unit tests (match/mismatch/restart branches).

**Acceptance Scenarios**:

1. **Given** an expired download (403/expired), **When** the user taps the notification, **Then** the stored referrer page opens in the browser.
2. **Given** the next `DownloadListener` event, **When** its file name + size + ETag match the stored row, **Then** the engine resumes from the same offset and re-downloads zero bytes.
3. **Given** a fresh URL whose validators do not match, **When** the match is checked, **Then** the download restarts from zero and the user is told why.
4. **Given** no matching event in the refresh session, **When** the session ends, **Then** the download stays FAILED with the reason — nothing is silently retried, and no background WebView ever refreshes on its own.

### 4.5 — Ad/tracker blocking (built-in filter lists)

#### User Story 4.7 — Ads blocked, downloads never blocked (Priority: P2)

The user browses with the blocker on. Ads and trackers are blocked on test pages. A download capture is never blocked by the blocker — the blocker cannot break the browser's reason for existing.

**Independent Test**: Harness test pages: ad resources blocked (request log shows the block); `DownloadListener` capture fires on the same pages (regression test). JVM: filter-matching unit tests + a licence-check record (see FR-429).

**Acceptance Scenarios**:

1. **Given** the blocker on, **When** test pages load, **Then** listed ad/tracker requests are blocked and the pages remain usable.
2. **Given** a download link on a page with blocked ads, **When** the user taps it, **Then** the capture fires and the download starts — the blocker never intercepts a capture.
3. **Given** the filter list, **When** the licence is checked, **Then** the check is recorded (licence, attribution, share-alike terms) and, on conflict, the own/permissive-list fallback is used — never an unchecked GPL/CC-BY-SA list.

### 4.6 — Chrome-class navigation UX

#### User Story 4.8 — Thirty tabs on a low-end phone stay in budget (Priority: P1)

The user opens 30 tabs on a LOW-tier device. Live tabs stay at the tier cap (2), the rest are suspended, memory stays in budget, tab switching is smooth, and killing the browser process still restores everything.

**Independent Test**: On-device (LOW tier): 30 tabs → live tabs = 2, memory in the 2.13 budget; tab-switch jank in budget; process kill → all tabs restore. JVM: tab-cap + suspension-order unit tests (LRU, pinned last).

**Acceptance Scenarios**:

1. **Given** 30 tabs on a LOW-tier device, **When** the user browses, **Then** live WebViews never exceed 2 and memory stays within the perf budget.
2. **Given** a suspended tab tapped, **When** it restores, **Then** its URL, scroll, and form state return.
3. **Given** a browser-process kill, **When** the browser reopens, **Then** all 30 tabs restore.

#### User Story 4.9 — Omnibox that finds things (Priority: P1)

The user types in the omnibox. Suggestions come from history and bookmarks (fast, paged); search-engine suggest is opt-in and the engine is choosable; paste-and-go works; back/forward long-press shows history; pull-to-refresh reloads.

**Independent Test**: On-device: 50k history rows → omnibox suggestions within budget; search-engine switch + opt-in suggest; paste-and-go. JVM: suggestion-ranking unit tests.

**Acceptance Scenarios**:

1. **Given** history and bookmarks, **When** the user types, **Then** suggestions appear from history/bookmarks, ranked, within the latency budget.
2. **Given** search-engine suggest off (default), **When** the user types, **Then** no keystroke leaves the device for suggestions; turning it on is an explicit opt-in with a choosable engine.
3. **Given** a URL on the clipboard, **When** the user pastes-and-goes, **Then** the page loads at once.
4. **Given** back/forward long-press, **When** the menu opens, **Then** the tab's history shows and a chosen entry loads.

### 4.7 — Web-platform completeness

#### User Story 4.10 — The browser handles real sites: uploads, logins, video (Priority: P1)

The user uploads a file (chooser: camera/gallery/files), logs in with Google/Microsoft OAuth, watches a video fullscreen and in picture-in-picture, allows a site's camera once, and follows a payment redirect — all inside the browser, without hitting a dead end.

**Independent Test**: On-device web-compat checklist (top ~50 sites + video sites + OAuth logins + file upload + payment-redirect flows + PDF): pass/fail table committed; every regression re-runs it. JVM: permission-state-machine + intent-confirmation unit tests.

**Acceptance Scenarios**:

1. **Given** a file-upload field, **When** the user taps it, **Then** the chooser offers camera/gallery/files and the upload completes.
2. **Given** a site asking camera/mic/location/notifications, **When** the prompt shows, **Then** the user chooses per site, the choice is remembered, and camera/mic/location never default to "always allow".
3. **Given** a video, **When** the user goes fullscreen then picture-in-picture, **Then** both work and returning restores the page.
4. **Given** `window.open`/`target=_blank`, popups, JS dialogs, HTTP auth, and `beforeunload`, **When** they fire, **Then** each is handled (new tab / blocker / dialog / auth prompt / unload guard) without breaking the page.
5. **Given** an OAuth login or payment redirect, **When** it runs, **Then** it completes inside the browser.

#### User Story 4.11 — Links out and security errors are safe (Priority: P2)

An `intent://` link, a cert error, and an HTTP page each behave safely: external apps open only after confirmation, the cert error shows an interstitial (never a silent bypass), and HTTPS-only mode falls back with the user told.

**Independent Test**: On-device: `intent://` link → confirmation sheet → only then the external app; bad-cert page → interstitial; HTTP page under HTTPS-only → fallback notice. JVM: scheme-classification + Safe Browsing flag unit tests.

**Acceptance Scenarios**:

1. **Given** an `intent://`/custom-scheme/app link, **When** tapped, **Then** a confirmation appears and the external app opens only after the user confirms.
2. **Given** a certificate error, **When** the page loads, **Then** an interstitial shows and the page does not load silently past it.
3. **Given** HTTPS-only mode and an HTTP-only site, **When** it loads, **Then** the fallback happens with the user told why.
4. **Given** Safe Browsing, third-party-cookie control, DNT/GPC, and per-site JS toggle, **When** configured, **Then** each is honoured per site.

### 4.8 — Browser data

#### User Story 4.12 — Bookmarks, history, and autofill just work (Priority: P2)

The user saves bookmarks in folders, imports/exports them as HTML, searches 50k history rows quickly, uses speed-dial, saves a page to the reading list for offline, and lets Android Autofill fill a password — with no password manager of our own.

**Independent Test**: On-device: bookmark import/export round-trip; 50k-row history search within budget; reading-list page opens offline (MHTML); autofill fills a password with an installed password manager. JVM: history-query + bookmark-tree unit tests.

**Acceptance Scenarios**:

1. **Given** bookmarks in folders, **When** exported as HTML and re-imported, **Then** the tree round-trips exactly.
2. **Given** 50k history rows, **When** the user searches, **Then** results arrive within budget (indexed, paged).
3. **Given** a reading-list page saved, **When** the device is offline, **Then** the saved page opens.
4. **Given** a login form and an installed password manager, **When** the user taps the field, **Then** Android Autofill offers the credential; the app stores no password itself.

### 4.9 — Page tools

#### User Story 4.13 — Reader mode, save, and lite mode (Priority: P2)

The user opens a long article in reader mode, saves a page for offline, shares a page, checks a page's security info, switches UA, and turns on lite mode to save data — each doing what it says.

**Independent Test**: On-device: reader mode on 20 article sites; saved page (MHTML/PDF) opens offline; lite mode measurably reduces data. JVM: reader-availability classification unit tests.

**Acceptance Scenarios**:

1. **Given** an article page, **When** reader mode opens, **Then** the article text extracts cleanly (20-site gate); a non-article page says reader mode is unavailable instead of a broken extraction.
2. **Given** a saved page (MHTML/PDF), **When** opened offline, **Then** it renders.
3. **Given** lite mode on, **When** pages load, **Then** images are blocked and measured data use drops.
4. **Given** find-in-page, share, page info, view-source, UA switcher, and text size, **When** used, **Then** each works as labelled.

### 4.10 — Link/page grabber + long-press menu

#### User Story 4.14 — Grab a whole gallery in a few taps (Priority: P1)

The user long-presses a link/image/video and picks "Download with NeoDM", or opens the page grabber on a 500-image gallery, filters by type/size/regex, selects all, and queues the batch through the normal add-flow. The list stays smooth on a low-end phone.

**Independent Test**: On-device: 500-image gallery → grab → select → queue; list virtualized, scroll smooth. JVM: grabber-selection + filter unit tests (type/size/regex/select-all).

**Acceptance Scenarios**:

1. **Given** a long-press on a link/image/video, **When** the menu opens, **Then** "Download with NeoDM", "Open in new tab", and "Copy link" all work.
2. **Given** a 500-image gallery page, **When** the grabber opens, **Then** all links/images/media list with type/size, filterable by type/size/regex, with select-all.
3. **Given** a selection made, **When** the user confirms, **Then** the batch goes through the normal add-flow (3.8) — nothing is silently queued.
4. **Given** a per-site auto-capture rule, **When** a matching download appears, **Then** the rule (ASK/AUTO/NEVER) is honoured for that site.

### 4.11 — Browser release gate

#### User Story 4.15 — The browser ships only when the gate passes (Priority: P1)

The browser stays behind a feature flag until its release gate passes: web-compat suite, perf (tab-switch, scroll, memory), and chaos (renderer-gone ×N, browser-process kill). Until then it is not default-on in v1.0.

**Independent Test**: Gate run: web-compat table + perf budgets + chaos scenarios all pass → flag flips to default-on; any failure → flag stays off with the failing item named.

**Acceptance Scenarios**:

1. **Given** the release gate not passed, **When** the app runs, **Then** the browser is off by default behind its flag.
2. **Given** the gate run, **When** any of web-compat, perf, or chaos fails, **Then** the flag stays off and the failure is named in the gate log.
3. **Given** the gate passed, **When** the flag flips, **Then** the browser is default-on and the gate report is committed.

### 5.1 — Extractor interface + fake implementation

#### User Story 5.1 — One interface every extractor hides behind (Priority: P1)

A page URL goes in; a structured result comes out (title, stream list with video-only/audio-only separated where native, manifest URLs, metadata). The app's media flow runs end-to-end against a fake extractor before any real parser exists, and contract tests pin the interface.

**Independent Test**: JVM: contract tests pass against the fake; the app media flow (sniffer → extractor → picker → engine) runs end-to-end with the fake. Architecture test: no feature code calls a parser directly — all extraction goes through `Extractor`.

**Acceptance Scenarios**:

1. **Given** a URL and page data, **When** `Extractor.extract` runs, **Then** the result carries title, streams (progressive / video-only / audio-only separated), manifest URLs, and metadata — or a typed "not supported" result, never a crash.
2. **Given** the fake extractor, **When** the app media flow runs, **Then** it completes end-to-end (sniffer → extractor → picker → engine enqueue).
3. **Given** any extraction call site, **When** the architecture test runs, **Then** no call bypasses the `Extractor` interface.

### 5.2 — HLS/DASH parsing engine

#### User Story 5.2 — Real-world manifests parse correctly (Priority: P1)

Master playlists resolve to variants (quality/bandwidth/codecs); segment lists, `EXT-X-MAP`, `EXT-X-BYTERANGE`, key rotation, and AES-128 work; DASH SegmentTemplate/SegmentTimeline/CMAF-fMP4 work; relative and redirecting URLs resolve. A bad manifest gives a clear error, never a crash. DRM gives a clear "not supported" error, never a circumvention attempt.

**Independent Test**: JVM: recorded real-world manifest samples (multi-variant, live-style, encrypted, DASH fMP4, byterange, key rotation) parse to the expected variant/segment lists; malformed manifests → typed errors; DRM manifests → the DRM error.

**Acceptance Scenarios**:

1. **Given** a multi-variant HLS master playlist, **When** parsed, **Then** variants list with quality/bandwidth/codecs and each variant's segments resolve.
2. **Given** an AES-128 playlist with key rotation, **When** parsed, **Then** keys (explicit IV or media-sequence-derived IV) attach to the right segments.
3. **Given** a DASH MPD (SegmentTemplate/SegmentTimeline/CMAF-fMP4), **When** parsed, **Then** segments resolve with durations and init segments.
4. **Given** a live playlist (no `ENDLIST`), **When** parsed, **Then** the download offers record-until-stop or rejects with a clear reason — decided before the download starts.
5. **Given** a DRM manifest (Widevine/PlayReady/FairPlay) or DRM-based SAMPLE-AES, **When** parsed, **Then** a clear "DRM not supported" error appears — no key fetch, no circumvention.
6. **Given** a malformed manifest, **When** parsed, **Then** a typed error appears; the app never crashes.

### 5.3 — Playlist download mode (engine integration)

#### User Story 5.3 — An HLS stream downloads as one playable file (Priority: P1)

The user picks a variant/quality, the engine downloads the segments in parallel (segment-level resume, `playlist_segments` persistence), and the result plays in the phone's default player. Pause/resume mid-download works at segment granularity.

**Independent Test**: Harness HLS stream (multi-variant + one AES case): download → remux → default player plays it; pause mid-download → resume re-fetches only unfinished segments (byte count proves it). JVM: playlist state-machine unit tests.

**Acceptance Scenarios**:

1. **Given** a manifest URL and a chosen variant, **When** the download runs, **Then** segments download in parallel (tier cap: LOW 3 / MID 6 / HIGH 8) through the engine — no second downloader.
2. **Given** a paused playlist download, **When** it resumes, **Then** only unfinished segments are re-fetched; finished segments are never re-downloaded.
3. **Given** an unknown total size, **When** progress shows, **Then** it shows segments done/total (and ETA from that), never a faked byte total.
4. **Given** the finished download, **When** opened, **Then** it plays in the default player with audio/video in sync.
5. **Given** a format/quality choice, **When** the user picks, **Then** the picker shows exactly the formats the extractor returned — nothing invented.

### 5.4 — Muxing / remux

#### User Story 5.4 — Segments become one MP4, or stay honest (Priority: P1)

Downloaded segments are remuxed to MP4 (`MediaExtractor` → `MediaMuxer`: AAC, H.264, HEVC). Video+audio separate streams join the same way. When remux cannot work (codec, timestamps, B-frames), the file is saved in its original container with a clear reason — never an empty file.

**Independent Test**: Harness: HLS/DASH downloads → remuxed file plays in the default player with A/V sync checked; a deliberately unmuxable case → original container + reason. JVM: remux-planner unit tests (track selection, fallback decision).

**Acceptance Scenarios**:

1. **Given** TS segments, **When** remux runs, **Then** the MP4 output plays with audio/video in sync.
2. **Given** separate video+audio DASH streams, **When** remux runs, **Then** both join into one MP4.
3. **Given** a codec the MP4 container cannot hold (e.g. MP3/Opus-in-TS), **When** remux runs, **Then** the file is saved in its original container with a clear reason.
4. **Given** a remux failure (timestamps/B-frames), **When** it fails, **Then** the original container is kept with the reason — never an empty or corrupt file.
5. **Given** a playlist download starting, **When** the preflight runs, **Then** ~3× the file size (part + remux temp + publish copy) is required, or the download pauses with `OUT_OF_SPACE` before starting.

### 5.5 — URL expiry + re-resolution

#### User Story 5.5 — An expired playlist link resumes, not restarts (Priority: P2)

A playlist download's signed segment URLs expire mid-download. The extractor re-resolves them through the same `LinkRefresher` contract the browser uses; validators match, so the download resumes — the whole download is never re-fetched.

**Independent Test**: Harness short-expiry playlist: expire mid-download → re-resolution → resume; byte count proves no full re-download. JVM: re-resolution match-rule unit tests.

**Acceptance Scenarios**:

1. **Given** expired segment URLs mid-download, **When** the extractor re-resolves, **Then** fresh URLs arrive through the `LinkRefresher` contract — no new mechanism is built.
2. **Given** validators matching, **When** the fresh URLs are checked, **Then** the download resumes from the segment it stopped at.
3. **Given** validators mismatching, **When** checked, **Then** the affected segments restart and the user is told why.

### 5.6 — Site-wise extractors (framework + first sites)

#### User Story 5.6 — A new site is one small extractor, behind a gate (Priority: P2)

A site the generic parser cannot handle gets its own small extractor behind the same `Extractor` interface, with its own contract tests. Before any site ships, the site gate runs: ToS/copyright review, no DRM, Play listing wording compatibility. When a site breaks, only that one extractor is fixed.

**Independent Test**: JVM: framework + first 2–3 extractors pass their contract tests; a simulated site change breaks only its extractor's tests. The site-gate record exists per site (review note + decision).

**Acceptance Scenarios**:

1. **Given** a new site, **When** its extractor is added, **Then** it is one small implementation behind `Extractor` with its own contract tests — the core engine is untouched.
2. **Given** a site before shipping, **When** the site gate runs, **Then** ToS/copyright is reviewed, DRM is excluded, and Play listing wording is checked — the gate record is committed per site.
3. **Given** a site that changes its structure, **When** it breaks, **Then** only that extractor's tests fail and only that extractor is fixed.

### 5.7 — Extractor maintenance drill

#### User Story 5.7 — A site break is fixed by rehearsal, not by panic (Priority: P2)

A site breaks. The team follows the maintenance checklist from report to fixed release: issue → extractor-only fix → contract tests → spot-check → release. The drill is rehearsed once (real or simulated) and the checklist is committed.

**Independent Test**: A simulated site break is run through the checklist start-to-finish; the fix touches only the one extractor; extractor versions are tracked separately from the app version.

**Acceptance Scenarios**:

1. **Given** a site-break report, **When** the drill runs, **Then** the fix lands in the one extractor only, contract tests pass, and a spot-check runs before release.
2. **Given** the drill, **When** it completes, **Then** the maintenance checklist document is committed and extractor versions are tracked separately from the app version.

## Functional Requirements

### Phase 4 — Browser

**4.1 WebView shell (FR-401–FR-408)**

- **FR-401**: `BrowserEngine` interface exists in `:feature-browser` (`openTab`, `loadUrl`, `setDownloadListener`, `cookiesFor(url)`, `sniffedMedia`, `suspendTab`, `closeTab`, `restoreTab`, `goBack`, `goForward`, `reload`, `findInPage`, `setDesktopMode`) — all browser behaviour goes through it; no feature code outside the engine implementation references a `WebView` class (architecture test enforces).
- **FR-402**: The browser runs in a separate Android process `:browser` (`android:process=":browser"`, `WebView.setDataDirectorySuffix(":browser")`), started lazily only when the user opens the browser; bound-service IPC (AIDL) carries browser→engine commands and engine→browser events.
- **FR-403**: Tab model `{id, url, title, favicon, snapshot, scroll/form state, profile, group, pinned}` persists in `browser.db` (Room, `:browser` process only); tabs restore after process death and browser-process kill.
- **FR-404**: Live WebViews are capped by `DeviceProfile.browserTabs` (LOW 2 / MID 4 / HIGH 8); excess tabs suspend LRU-first, pinned last; suspension saves snapshot + state first and restores on tap.
- **FR-405**: Incognito uses androidx.webkit multi-profile (`WebViewFeature.MULTI_PROFILE`): one `Profile` per incognito session, deleted on session close (cookies, history, cache).
- **FR-406**: When multi-profile is unsupported (`isFeatureSupported` false), the incognito option is disabled with a clear user-visible reason; no incognito tab can open and no pseudo-incognito exists.
- **FR-407**: `BrowserEngine` is registered as a `:core-runtime` `ModuleDescriptor` (`id="feature-browser"`, `safeModeEligible=false`, depends on `core-engine` for the bridge) and reports health to `HealthBus`; the Supervisor restarts it per the 2.12 policy.
- **FR-408**: The four swapped phase labels are corrected: `BrowserFeature.kt` ("arrives in Phase 4"), `ExtractorFeature.kt` ("arrives in Phase 5"), `DeviceProfile.browserTabs` KDoc ("Phase 4 consumer"), `DeviceProfile.hlsParallelSegments` KDoc ("Phase 5 consumer").

**4.2 DownloadListener handoff (FR-409–FR-415)**

- **FR-409**: `DownloadListener.onDownloadStart` hands URL, user-agent, content-disposition, MIME, and length to the handoff layer.
- **FR-410**: Cookies come from the correct profile's `CookieManager`, sent as an opaque `CredentialRef` (never a plain cookie string in Room, logs, or IPC extras beyond the reference); the referrer is tracked by the browser and sent with the handoff.
- **FR-411**: `EnqueueRequest` gains optional `referrer: String?`, `cookieRef: CredentialRef?`, `userAgent: String?`, `sourceType: SourceType` (default `DIRECT`); the row's existing `referrer`/`cookieRef`/`userAgent`/`sourceType` columns carry them (no migration for the columns — only the request type changes).
- **FR-412**: Every browser capture passes through the normal add-flow (Phase 3) with `sourceType=BROWSER`; nothing starts silently.
- **FR-413**: `blob:`/`data:` URLs are classified: extractable (JS bridge, page cooperates) → bytes extracted and enqueued; not extractable → clear "not supported" UI with the reason and no download row.
- **FR-414**: POST-form downloads are detected and the user is warned (engine will GET; may 403 / wrong bytes) and confirms before the engine tries.
- **FR-415**: The handoff layer is the `BrowserBridge` (engine side): `addWithCookies(request)` + the `LinkRefresher` implementor for 4.4; it never blocks the engine on IPC (timeouts + async).

**4.3 Media sniffer (FR-416–FR-421)**

- **FR-416**: `shouldInterceptRequest` observes page resources and classifies media (`.mp4/.mp3/.m3u8/.mpd`/MIME) into the "Media on this page" panel with type and size where the response gave them.
- **FR-417**: The sniffer never claims POST requests, post-redirect targets, response bodies, or `blob:`/MSE content — these are excluded by construction and the exclusion is stated in the panel.
- **FR-418**: A playlist URL in the panel routes to the extractor (Phase 5); a direct file routes to the normal add-flow.
- **FR-419**: On a blob/MSE-only page the panel states "nothing observable" with the reason and suggests the extractor route.
- **FR-420**: Sniffer observations are per-tab, cleared with the tab, and never persisted beyond the session.
- **FR-421**: The sniffer adds no per-request allocation on the hot path (classification is a suffix/MIME match, not a body read); page load is not measurably slowed (gate measures it).

**4.4 Expired-link refresh (FR-422–FR-428)**

- **FR-422**: The browser implements `LinkRefresher` (2.4 contract, defined once in `:core-engine`): on 403/expired, the engine calls it at most once per expiry; a failed refresh is never retried by looping.
- **FR-423**: The implementor posts a "link expired — tap to refresh" notification (tap → stored referrer page opens in the browser); the notification uses the existing `LinkExpiredNotifier` channel.
- **FR-424**: The next `DownloadListener` event in the refresh session is matched against the stored row by file name + size + ETag; a match hands the engine a `RefreshedLink`.
- **FR-425**: Validators match → the engine resumes at the same offset (re-requested bytes = 0); mismatch → restart from zero with the user told why.
- **FR-426**: No matching event → the download stays FAILED with the reason; the session ends; no silent background WebView refresh ever runs.
- **FR-427**: The refresh suspension is cancellable (no swallowing of `CancellationException`); a user cancel ends the wait.
- **FR-428**: The refresh flow is proven by a harness short-expiry signed link (resume at the same durable offset, byte-count proof).
- **FR-483**: One engine slot, two implementors — a `CompositeLinkRefresher` (in `:app`) is the single `LinkRefresher` bound to the engine's optional slot (`EngineModule.optionalLinkRefresher` — `@BindsOptionalOf` allows exactly one binding). It routes by the row's `sourceType`: `BROWSER` → the browser implementor, `EXTRACTOR` → the extractor implementor, anything else → the browser implementor when the row has a referrer, otherwise no refresh is possible (returns null). Both implementors register with the composite; neither binds to the engine directly.

**4.5 Ad/tracker blocking (FR-429–FR-434)**

- **FR-429**: Before any filter list ships, its licence is verified and recorded (`logs/filter-list-license-check.md`: licence, attribution, share-alike terms); on conflict with the no-GPL posture the fallback is an own list or a permissive-licensed list — never an unchecked list.
- **FR-430**: Blocker matching runs on `shouldInterceptRequest` against the shipped list; matching ad/tracker requests are blocked, pages stay usable.
- **FR-431**: The blocker never blocks a download capture or a `DownloadListener` event (regression test in the gate).
- **FR-432**: List updates are data downloads only (never executable code); an update failure leaves the old list in place.
- **FR-433**: The blocker is ON by default in the browser; per-site off is a site setting (4.8's `site_settings`), not a global kill-switch that also kills capture.
- **FR-434**: Blocker matching is O(1)-ish per request (compiled matcher, not a per-request list scan) so page load is not measurably slowed.

**4.6 Chrome-class navigation UX (FR-435–FR-444)**

- **FR-435**: Omnibox: unified URL+search, suggestions from history/bookmarks (indexed, paged), search-engine suggest opt-in (off by default), search-engine choice, paste-and-go.
- **FR-436**: Tab switcher grid, tab groups, pinned tabs, reorder, duplicate, close-others, recently-closed list.
- **FR-437**: Tab restore after process death/crash (FR-403) including recently-closed restore.
- **FR-438**: Tab suspension per FR-404 (LRU, pinned last, snapshot+state saved).
- **FR-439**: Back/forward long-press shows the tab's history; choosing an entry loads it.
- **FR-440**: Pull-to-refresh reloads the current tab.
- **FR-441**: Swipe gestures (back/forward) where the platform supports them, without conflicting with page scroll.
- **FR-442**: Per-site zoom and text size, remembered per site.
- **FR-443**: Desktop mode per tab (UA switch + viewport), remembered per site.
- **FR-444**: 30 tabs on a LOW-tier device stay within the 2.13 memory budget (live tabs = 2) and tab-switch jank stays in budget.

**4.7 Web-platform completeness (FR-445–FR-456)**

- **FR-445**: `onShowFileChooser` offers camera/gallery/files; the upload completes.
- **FR-446**: Permission manager (camera/mic/location/notifications): per-site prompt, remembered per site; camera/mic/location never default to "always allow".
- **FR-447**: `window.open`/`target=_blank`/multi-window open as a new tab; popup blocker blocks unsolicited popups and reports them.
- **FR-448**: JS dialogs, HTTP-auth dialog, and `beforeunload` are handled natively.
- **FR-449**: Fullscreen video (`onShowCustomView`) and Picture-in-Picture work; returning restores the page.
- **FR-450**: Cert-error interstitial shows and never silently bypasses.
- **FR-451**: `intent://`/custom-scheme/app-links open only after user confirmation, every time.
- **FR-452**: Print and save-as-PDF work from the page menu.
- **FR-453**: Safe Browsing (WebView flag), HTTPS-only mode with user-told fallback, third-party-cookie control, DNT/GPC, per-site JS toggle — each honoured per site.
- **FR-454**: Web-compat checklist (top ~50 sites + video sites + Google/Microsoft OAuth logins + file upload + payment-redirect flows + PDF) is a committed pass/fail table, re-run on every regression.
- **FR-455**: Sites that do not work on WebView go into a committed "known issues" list — never silently broken.
- **FR-456**: The manifest gains the runtime permissions the platform requires for 4.7 (CAMERA, RECORD_AUDIO, ACCESS_FINE_LOCATION — runtime-granted, never install-time assumed); denied permission degrades that one feature with a clear reason.

**4.8 Browser data (FR-457–FR-464)**

- **FR-457**: Bookmarks: folders, add/edit/delete, HTML import/export with exact round-trip.
- **FR-458**: History: indexed, paged queries, range-clear, search; 50k rows keep omnibox suggestions within budget.
- **FR-459**: Speed-dial / new-tab page.
- **FR-460**: Reading list: offline MHTML saves that open offline.
- **FR-461**: Downloads-from-this-site panel (per-site download history).
- **FR-462**: Passwords/forms via the Android Autofill framework only — the app stores no password and ships no password manager.
- **FR-463**: Form-state restore (a tab's form input survives suspension and process death).
- **FR-464**: `browser.db` (Room, `:browser` process only) holds tabs, bookmarks, history, reading_list, permissions_per_site, site_settings, search_engines; the engine never opens it — cookies/URLs cross by IPC only.

**4.9 Page tools (FR-465–FR-471)**

- **FR-465**: Find-in-page with match count and navigation.
- **FR-466**: Reader mode (Readability-type extraction): licence verified and recorded before shipping (same rule as FR-429; own extraction is the fallback); 20 article sites in the gate; non-article pages report "not available" instead of a broken extraction.
- **FR-467**: Save page (MHTML/PDF) that opens offline.
- **FR-468**: Share, page info (security/cert), view-source.
- **FR-469**: UA switcher and text size (per-site, remembered).
- **FR-470**: Data-saver/lite mode (images blocked) with measured data reduction.
- **FR-471**: Page tools never block the download capture path (same regression rule as FR-431).

**4.10 Link/page grabber + long-press menu (FR-472–FR-478)**

- **FR-472**: Long-press on link/image/video shows "Download with NeoDM", "Open in new tab", "Copy link".
- **FR-473**: Page grabber lists the page's links/images/media with type/size, filterable by type/size/regex, with select-all.
- **FR-474**: A grabber selection goes through the normal add-flow (3.8 batch add); nothing is silently queued.
- **FR-475**: The grabber list is virtualized — a 500-image gallery scrolls smoothly on a LOW-tier device.
- **FR-476**: Download badge + in-browser progress panel show live engine progress for browser-captured downloads.
- **FR-477**: Per-site auto-capture rules (`site_rules`: ASK/AUTO/NEVER + folder + UA + max connections + extra headers ref) are honoured per site.
- **FR-478**: Per-site rules are editable in the browser's site settings and stored in `site_rules` (main Room DB, v4 — see data-model §1.3); the browser reads them over IPC, never by opening the main DB.

**4.11 Browser release gate (FR-479–FR-482)**

- **FR-479**: The browser ships behind a feature flag (`browser_enabled`, default OFF) until the release gate passes.
- **FR-480**: The release gate runs the web-compat suite (FR-454), perf (tab-switch, scroll, memory — 2.13 budgets), and chaos (renderer-gone ×N, browser-process kill) as one gate.
- **FR-481**: Any gate failure keeps the flag OFF and names the failing item in the gate log; the flag flips only on a full pass.
- **FR-482**: The gate report is committed under `specs/010-phase-4-5/logs/` and the flag flip is a deliberate, recorded decision.

### Phase 5 — Extractor

**5.1 Extractor interface (FR-501–FR-505)**

- **FR-501**: `Extractor` interface exists in `:feature-extractor` (`supports(url): Boolean`, `extract(url, context): ExtractResult`) — title, streams (progressive / video-only / audio-only separated where native), manifest URLs, metadata, subtitles where natively offered; or a typed "not supported" result.
- **FR-502**: A fake `Extractor` implementation exists so the app media flow builds and tests without any real parser.
- **FR-503**: Contract tests pin the interface and pass against the fake; the app media flow (sniffer → extractor → picker → engine) runs end-to-end with the fake.
- **FR-504**: No feature code calls a parser directly — all extraction goes through `Extractor` (architecture test enforces).
- **FR-505**: The extractor is registered as a `:core-runtime` `ModuleDescriptor` (`id="feature-extractor"`, `safeModeEligible=false`); it never downloads (it returns URLs/metadata only) and never writes the database.

**5.2 HLS/DASH parsing (FR-506–FR-516)**

- **FR-506**: HLS master playlists resolve to variants (quality/bandwidth/codecs); variant playlists resolve to segment lists.
- **FR-507**: `EXT-X-MAP` (init segment), `EXT-X-BYTERANGE`, and key rotation are supported.
- **FR-508**: AES-128 is supported where the key comes from the manifest (explicit IV or media-sequence-derived IV).
- **FR-509**: DASH MPD parsing supports SegmentTemplate, SegmentTimeline, and CMAF/fMP4 (init segments + media segments).
- **FR-510**: Relative and redirecting manifest/segment URLs resolve against the manifest URL.
- **FR-511**: Live playlists (no `ENDLIST`) offer record-until-stop or reject with a clear reason — decided before the download starts, never mid-download.
- **FR-512**: DRM (Widevine/PlayReady/FairPlay) and DRM-based SAMPLE-AES produce a clear "DRM not supported" error — no key fetch, no circumvention attempt.
- **FR-513**: Malformed manifests produce a typed error; the app never crashes on a bad manifest.
- **FR-514**: The parser is pure Kotlin with no Android imports (JVM unit-testable on recorded real-world manifest samples).
- **FR-515**: Parser inputs are bounded (manifest size cap, segment-count cap) so a hostile manifest cannot OOM a low-end device.
- **FR-516**: The parser is used by both the extractor and the sniffer's playlist links — one parser, two callers.

**5.3 Playlist download mode (FR-517–FR-526)**

- **FR-517**: Playlist downloads use `transferKind=PLAYLIST` and the `Transport` interface; the planner/workers/retry/checkpoint/recovery code paths are shared with HTTP — no second downloader.
- **FR-518**: `playlist_segments` (data-model §1.2) persists per-segment state (index, URL, byte-range, key ref, init-segment ref, temp file, state, duration); resume is segment-level.
- **FR-519**: Segments download in parallel, capped by `DeviceProfile.hlsParallelSegments` (LOW 3 / MID 6 / HIGH 8).
- **FR-520**: Pause/resume re-fetches only unfinished segments; finished segments are never re-downloaded (byte-count proof in the gate).
- **FR-521**: Unknown total size shows progress as segments done/total with ETA from that — never a faked byte total.
- **FR-522**: Format/quality selection UI shows exactly the formats the extractor returned; the user's pick is stored on the row before the download starts.
- **FR-523**: The playlist download rides the 2.5 speed limiter (per-download + global buckets) and the 2.8 execution ladder like any download.
- **FR-524**: The playlist download's preflight accounts for ~3× the file size (part + remux temp + publish copy); short space pauses with `OUT_OF_SPACE` before starting.
- **FR-525**: Segment failures retry per the 2.4 taxonomy (retryable vs fatal; `Retry-After` honoured); a segment that fails fatally fails the download with the reason.
- **FR-526**: The finished playlist download publishes through the existing single-pass verify+publish (2.7) after remux (5.4) — one publish path, not two.

**5.4 Muxing / remux (FR-527–FR-533)**

- **FR-527**: Remux is `MediaExtractor` → `MediaMuxer` (MP4: AAC, H.264, HEVC); `MediaMuxer` alone is never asked to read TS.
- **FR-528**: Video+audio separate streams (DASH) join into one MP4.
- **FR-529**: A codec the MP4 container cannot hold (MP3/Opus-in-TS) saves the file in its original container with a clear reason.
- **FR-530**: A remux failure (codec/timestamp/B-frame) keeps the original container with the reason — never an empty or corrupt file.
- **FR-531**: Remux is one more full pass (temp space + time); the preflight (FR-524) accounts for it and the UI shows a "remuxing…" state.
- **FR-532**: If `MediaMuxer`'s limits prove too narrow in the gate, a small own TS→MP4 remuxer becomes a separate micro-phase — decided by gate evidence, never silently built here.
- **FR-533**: No ffmpeg, no yt-dlp, no native remux library is added (size + licence); the pipeline is framework APIs only.

**5.5 URL expiry + re-resolution (FR-534–FR-538)**

- **FR-534**: The extractor implements `LinkRefresher` (2.4 contract, defined once) for its own URLs — no new refresh mechanism is built.
- **FR-535**: Validators (ETag/size) matching → resume from the stopped segment; mismatch → restart the affected segments with the user told why.
- **FR-536**: Re-resolution is cancellable and called at most once per expiry (same contract rules as 4.4).
- **FR-537**: The extractor never silently refreshes in the background; a refresh happens only as part of an active download's retry/refresh path.
- **FR-538**: The re-resolution is proven by a harness short-expiry playlist (byte-count proof: no full re-download).

**5.6 Site-wise extractors (FR-539–FR-545)**

- **FR-539**: A site-extractor framework exists: one small `Extractor` implementation per site, each with its own contract tests, registered by URL pattern.
- **FR-540**: The first 2–3 sites are chosen by usage demand at implement time; no site is named or promised in this spec.
- **FR-541**: **Site gate (G-26)**: before a site ships — ToS/copyright review (is it for the user's own/authorised content?), DRM excluded, Play listing wording checked; the gate record is committed per site.
- **FR-542**: A site's structure change breaks only that site's extractor (its tests fail; the core engine is untouched).
- **FR-543**: Adding a site is one small extractor + tests; the core engine and the `Extractor` interface do not change.
- **FR-544**: Site extractors ship with the app; no downloaded executable code (dex/JS) ever adds a site (Play policy).
- **FR-545**: A site extractor never special-cases the engine — no per-site branch inside `:core-engine`.

**5.7 Extractor maintenance drill (FR-546–FR-548)**

- **FR-546**: A maintenance checklist document exists (report → extractor-only fix → contract tests → spot-check → release) and is committed under `specs/010-phase-4-5/logs/`.
- **FR-547**: The drill is rehearsed once (real or simulated site break) start-to-finish; the fix touches only the one extractor.
- **FR-548**: Extractor versions are tracked separately from the app version.

## Success Criteria (gate-proven, not claimed)

| ID | Criterion | Proves |
|---|---|---|
| SC-4.1 | Tabs restore after `:browser` process kill; downloads in main process uninterrupted; architecture test: no WebView reference outside the engine implementation | US-4.1 |
| SC-4.2 | Normal-tab login invisible in incognito; incognito data deleted on close; unsupported WebView disables incognito with a reason | US-4.2 |
| SC-4.3 | Harness cookie-gated page: browser capture completes with hash match; same link without cookies 403s | US-4.3 |
| SC-4.4 | `blob:`/`data:`/POST classification: extractable works, non-extractable states "not supported", POST warns before GET | US-4.4 |
| SC-4.5 | Harness media pages: direct MP4 listed, HLS playlist listed + routed to extractor, blob/MSE page shows honest empty state | US-4.5 |
| SC-4.6 | Harness short-expiry link: refresh resumes at the same offset, 0 bytes re-downloaded; mismatch restarts with reason | US-4.6 |
| SC-4.7 | Test pages: ads blocked; capture never blocked (regression); filter-list licence check recorded | US-4.7 |
| SC-4.8 | 30 tabs LOW tier: live tabs = 2, memory in budget, tab-switch jank in budget, kill → all restore | US-4.8 |
| SC-4.9 | 50k history rows: omnibox suggestions in budget; suggest opt-in; paste-and-go | US-4.9 |
| SC-4.10 | Web-compat checklist (top ~50 + OAuth + upload + payment + PDF): pass/fail table committed; uploads, per-site permissions, fullscreen + PiP all pass | US-4.10 |
| SC-4.11 | `intent://` confirms before opening; cert interstitial blocks; HTTPS-only fallback tells the user | US-4.11 |
| SC-4.12 | Bookmark HTML round-trip exact; 50k-row search in budget; reading-list page opens offline; Autofill fills a password | US-4.12 |
| SC-4.13 | Reader mode on 20 article sites; saved page opens offline; lite mode measurably reduces data | US-4.13 |
| SC-4.14 | 500-image gallery: grab → select → queue; list virtualized and smooth on LOW tier | US-4.14 |
| SC-4.15 | Release gate (web-compat + perf + chaos) passes → flag flips, report committed; any failure → flag stays off, failure named | US-4.15 |
| SC-5.1 | Contract tests pass on the fake; media flow end-to-end with fake; architecture test: no parser bypass | US-5.1 |
| SC-5.2 | Recorded manifests (multi-variant, live-style, encrypted, DASH fMP4, byterange, key rotation) parse correctly; malformed → typed error; DRM → DRM error | US-5.2 |
| SC-5.3 | Harness HLS stream (multi-variant + AES): downloads, remuxes, plays in default player; pause/resume re-fetches only unfinished segments | US-5.3 |
| SC-5.4 | Remuxed file plays with A/V sync; unmuxable case → original container + reason; preflight ~3× enforced | US-5.4 |
| SC-5.5 | Harness short-expiry playlist: re-resolution resumes, byte count proves no full re-download | US-5.5 |
| SC-5.6 | Framework + first sites pass contract tests; simulated site change breaks only its extractor; site-gate record per site | US-5.6 |
| SC-5.7 | Simulated site break runs the drill start-to-finish; fix touches one extractor only; versions tracked separately | US-5.7 |

**On-device rows (stay OPEN without a phone — never claimed):** all WebView behaviour (SC-4.1, SC-4.2, SC-4.8, SC-4.9, SC-4.10, SC-4.11, SC-4.12, SC-4.13, SC-4.14), the 50-site web-compat table, the LOW-tier 30-tab memory measurement, the 50k-history latency measurement, lite-mode data measurement, and the default-player playback checks (SC-5.3, SC-5.4). The JVM/harness gate proves the logic and the playlist engine; the device pass (Phase 8.2) proves the browser. The owner tests on his device after the full plan (owner rule).

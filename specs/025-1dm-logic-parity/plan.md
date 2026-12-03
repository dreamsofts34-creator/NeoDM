# Spec 025 — phased implementation plan (1DM logic parity)

Date: 2026-12-02. Planning lane (step 2 of the owner's order).
Sources: `spec.md` (goal + rules), `1dm-parity.md` (550 rows — 489 FEATURE_MAP
items + 49 UX-audit additions in §29 + 5 audit-added rows: §26 D1 + §14 D2/D3 + §14 revocability + §4 Gap 16 (filed under §9 by mistake in the audit doc) + 5 post-re-audit rows: §4 SW-trigger + §4 multi-select + §12 R3 + §13 R1/R2 + 2 re-audit-omission rows: §21 script-mode getters + §16 long-press-seek, 2026-12-03), `~/workspace/research_notes/1dm/FEATURE_MAP.md`.

## Honest size

This is a **multi-batch program — days, not hours**. Beta.6 (the stability
core, batches A–H) is realistically **3–6 days of lane work** plus
build/CI/phone-verdict cycles; the full program (A–M) is **1–2 weeks**.
These are estimates from past lane pace, not commitments. Do not compress
them by cutting verification — the owner's code-first-time rule applies:
fix ALL errors in one batch, no revert-and-reapply, no push-and-watch-fail.

## Staging

- **Beta.6 = batches A–H** (stability core, 390 parity rows): WebView
  settings, request pipeline, ad-blocker + popups, document-start scripts,
  SW bridge, sniffer + Grabber, download hand-off + refresh, resume/boot/
  scheduler + engine model, tabs/crash/SSL/permissions.
- **Beta.7 = batches I–L** (126 parity rows): overlay player, per-site
  full model + settings inventory, passwords, userscripts, translator/
  reader/misc, custom DNS, services/tiles/backup/start-page wiring.
- **Batch M (torrent, 8 rows) = PLAN ONLY** — do not build until the
  owner says go (deferred until after Alpha, 2026-11-30).

## Batch map

| Batch | FEATURE_MAP | Parity rows | Depends on | Beta |
|---|---|---|---|---|
| A — Foundation: WebView settings + minimal per-site model | §1, §21-min | 39 | — | 6 |
| B — Request pipeline (18 steps) | §2 | 23 | A | 6 |
| C — Ad-block engine + popup native layer | §7, §8-native | 68 | A (integrates with B) | 6 |
| D — Document-start scripts + JsBridge | §3, §8-JS | 31 | A | 6 |
| E — Service-worker bridge | §4 | 37 | B, D | 6 |
| F — Sniffer + Grabber | §5, §6 | 46 | B, D, E | 6 |
| G1 — Download hand-off + refresh | §9, §10 | 56 | C, E, F | 6 |
| G2 — Resume/boot/scheduler + engine model | §11, §26 | 34 | — (parallel with B–G1) | 6 |
| H — Tabs / crash / SSL / permissions | §12–§15 | 56 | A (parallel with B–G) | 6 |
| I — Overlay video player | §16 | 22 | F, G2 (FFmpeg route) | 7 |
| J — Per-site full model + settings inventory | §21-full, §22 | 31 | A | 7 |
| K1 — Password manager + autofill | §17 | 11 | B, A | 7 |
| K2 — Userscripts | §18 | 10 | D, B | 7 |
| K3 — Translator + reader + misc | §19 | 18 | F, C, A | 7 |
| K4 — Custom DNS (VPN opt-in only) | §20 | 7 | B, A | 7 |
| L — Services / tiles / backup / start page | §24, §25 | 27 | G2, I, K4 | 7 |
| M — Torrent | §23 | 8 | G1, G2 | plan only |
| §0 lineage (recorded in spec.md) | §0 | 9 | — (done) | — |
| §27 constraints (enforced in every batch) | §27 | 9 | — | — |
| §28 still-unconfirmed (handling below) | §28 | 8 | — | — |
| **Total** | **§0–§29** | **550** | | |

> Note (doc-reconciliation lane, 2026-12-03 — drift RESOLVED, see `proof-gap-doc-reconcile.md`): this table used to sum to 541 against a 542 total. The drift was four stale batch counts, not one: E −3 (§4 is 37, not 34: Gap 16 + SW-trigger + multi-select), G1 +1 (§9 is 40, not 41 — Gap 16 was never a §9 row), H −4 (§12 15 + §13 13 + §14 11, not 14/11/10: R3 + R1/R2 + D2/D3 + revocability), G2 −1 (§26 is 18, not 17: D1). With those four fixed the table summed to 548; the two re-audit-omission rows (I +1 §16 long-press-seek, J +1 §21 script-mode getters) bring it to 550, which reconciles exactly with the checklist total (550).

UX-audit additions (49 rows, §29 in `1dm-parity.md`, from `ux-audit.md`) are
included in the counts above: C +2 (UX-32/33), D +1 (UX-34), F +7
(UX-24/25/26/28/29/30/31), G1 +10 (UX-10/13/14/17/18/19/20/21/22/27),
G2 +3 (UX-15/16/23), H +5 (UX-02/03/06/11/12), J +5 (UX-01/09/41/43/48),
K1 +2 (UX-35/36), K2 +1 (UX-37), K3 +5 (UX-04/05/38/39/40), L +8
(UX-07/08/42/44/45/46/47/49). Beta.6 352 → 390 (+28 UX + 3 audit rows [§26 D1, §14 D2/D3] + 2 re-audit-count rows [§4 Gap 16, §14 revocability] + 5 post-re-audit rows [§4 SW-trigger, §4 multi-select, §12 R3, §13 R1/R2]); Beta.7 103 → 126 (+21 UX + 2 re-audit-omission rows [§21 script-mode getters, §16 long-press-seek]); total 489 → 550.

Two lanes can run in parallel: Lane 1 = A → B → C → D → E → F → G1;
Lane 2 = G2 + H (both depend only on A / nothing hard, and touch
different modules). I–L follow after Beta.6 is green; K1–K4 are
independent of each other once A/B/D exist.

## Batch A — Foundation: WebView settings + minimal per-site model

- **Covers:** §1 (38 rows) + §21 minimal model (1 row) = 39 rows.
- **Depends on:** nothing. This is the foundation every later batch builds on.
- **Delivers:**
  - `WebViewSettingsApplier` (`:fulguris-core`): `applyBaseSettings`
    (initializeSettings table) + `applyPreferences` (the 20-step
    initializePreferences order), run on every tab creation AND every
    reload/navigation that changes per-site settings (back/forward included).
  - The behaviour changes (flag them in the Beta.6 handover): mixed
    content NEVER_ALLOW for ALL tabs; media gesture `true`; incognito
    cache/DOM settings; per-site images/text-zoom/JS wiring.
  - New prefs + header handling: DNT, Save-Data, `X-Requested-With`
    policy, Sec-CH-UA hints, text encoding, color mode, save-form-data.
  - Per-site UA switching on navigation + back/forward re-apply
    (desktop detection incl. `isDesktopUserAgentString` / `isWow64UserAgent`).
  - Crash-recovery entry point `reinitWebViewOnCrash`.
  - Minimal per-site model (§21 row 1): the 18 fields P0 needs, Room
    entity + repository + subdomain lookup stub (full model in Batch J).
  - Debug-logs settings snapshot in the export header.
  - The §1 n/a rows (API < 17 smooth transition, API < 19 database path
    / plugin state) need no code — minSdk 29 — but the applier must not
    contain dead branches for them.
- **Verification:** one test per `applyBaseSettings` table entry + one
  per `applyPreferences` step (20); UA-switching tests (navigation,
  back/forward); crash-recovery test; minimal-model round-trip test.
  Scoped runs only (`:fulguris-core`, `:feature-browser`).
- **Exit criteria:** all §1 rows ticked in `1dm-parity.md`; the applier
  produces 1DM's configuration for the same per-site settings.

## Batch B — Request pipeline (18 steps)

- **Covers:** §2 (23 rows).
- **Depends on:** A (per-site `getBlockWebsite()` + minimal model for
  step 6; the pipeline lives in the WebView client A touches).
- **Delivers:**
  - `RequestPipeline` (`:fulguris-core`): the 18 steps in exact order,
    each a named, testable function; the single place where a request
    is decided — no ad-hoc blocking elsewhere.
  - Referer store + GET header cache (`:feature-browser`) for the
    download hand-off (§9).
  - `shouldOverrideUrlLoading` → password-manager main-frame hook
    (the manager itself is Batch K1; the hook point is built here).
  - `onLoadResource` / `onPageStarted` / `onPageFinished` lifecycle
    callbacks + `onScaleChanged` text-autosizing width fix.
  - The ordering rule (hard): SW probe step 1; engine call before
    resource recording. (The SW probe itself is Batch E — B builds the
    call site + a stub that returns null until E lands.)
- **B4 surrogate factory — CLOSED 2026-12-03 (F-B4-SURROGATE; gap audit G-13):** `SurrogateResponses` maps the 30 decoded filenames to the catalog surrogates, wired as the pipeline's `staticUrlResponse` (`WebPageClient.kt:340`); the §2 step-3 row is done. No Beta.7 placement was needed — G-13 is closed, not merely placed. The dex list's trailing '…' means more filenames may exist for a future dex pass.
- **Verification:** one test per step (18) + the full-pipeline order
  test (a request that is simultaneously SW-probe + ad-blocked +
  main-frame must return the probe response, not the block page) +
  referer/header-cache tests. Scoped runs only.
- **Exit criteria:** all §2 rows ticked; the pipeline order test green.

## Batch C — Ad-block engine + popup native layer

- **Covers:** §7 (57 rows) + §8 native rows 2–10 (9 rows) = 66 rows.
- **Depends on:** A (per-site `isBlockAd` + minimal model). Integrates
  with B (the pipeline calls `getNetworkResponse`); C can build the
  engine standalone and wire it in once B lands.
- **Delivers:**
  - `AdBlock` facade + Delegate + three engines (base / manual / temp)
    (`:feature-browser`); the filter compiler (OUR OWN binary format,
    file locking, generation counters — a request always uses the last
    completed generation); the list store (exact columns, seeded with
    the same 20 public lists); the request decision API with 1DM's
    exact signature shape; loadurl/skip as a first-class rule type;
    cosmetic filters (async resolve, cache by URL+version, own injector);
    `notifyAndReturnBlockingResponse` + the §7.5 blocked-notice contract
    (block page with rule name + allow once/whitelist; subdocument
    counter + shield icon; rule name/ID shown, never bare "blocked").
  - AdGuard scriptlet catalog from PUBLIC AdGuard resources (not APK
    copies) + `click2load.html` + `noop.*` stubs + placeholder images
    + `CatalogResource` model. **Licence verification first** (open
    question 4) and **filter-list licence verification first** (open
    question 1).
  - The §7 migration mapping is recorded in the parity list; on first
    install it is a no-op (fresh seed uses current URLs); keep the
    mapping for future list-URL changes.
  - Popup native layer: `onCreateWindow` 4-step order (autofill hook
    first — the manager is K1, the call site is built here), one-shot
    `DISABLE_NEW_WINDOW` flag, `onCloseWindow`, per-site
    `popupHandling` + global default BLOCK, blocked-popup notice.
  - Settings → Ad-blocker screens (OUR Compose, the 8 activities'
    function). The existing ~45-host list is replaced by the engine.
- **Verification:** filter-engine unit tests (one per rule type: domain,
  URL pattern, regex, exception, redirect, loadurl-skip, cosmetic);
  list-seed test (20 lists, exact URLs — verify each URL resolves;
  if one 404s, use the FEATURE_MAP text as given and note it);
  generation-counter test (request during recompile uses the old
  generation); page-state LRU bounds test; popup tests (refused →
  false + notice; allowed → tab next to parent; one-shot flag
  consumed). Scoped runs only.
- **Exit criteria:** all §7 + §8-native rows ticked; §28.1 resolved or
  the core-set default applied (see §28 handling).

## Batch D — Document-start scripts + JsBridge

- **Covers:** §3 (29 rows) + §8 JS layer (1 row) = 30 rows.
- **Depends on:** A (per-site mode providers: `getAjaxOverrideMode`,
  `getPopupOverrideMode`, `getTextSelectionMode`, `getViewportMode`,
  `isWebSocketOverrideEnabled`, `isResourceTypeHintsEnabled`,
  `checkDDOSPage`).
- **Delivers:**
  - `DocumentStartScripts` (`:fulguris-core`): the 7 scripts as OUR OWN
    JavaScript (write from the FEATURE_MAP logic, not copied), combined
    by the same 7-bit mask with the same 128-entry cache; installed via
    AndroidX `DOCUMENT_START_SCRIPT` on every tab's WebView.
  - `JsBridge` (`@JavascriptInterface`) with the §3 method set
    (start-page bridge methods NOT included — §25 decision).
  - The blob registry `window.__idm_blobs` equivalent (5 entries /
    50 MB, LRU, same API).
  - The §3.4 POPUP_OVERRIDE script (the §8 JS layer).
  - Long-press capture script (nonce-guarded).
  - Feature-check + Debug-logs flag when the device WebView lacks
    `DOCUMENT_START_SCRIPT` (scripts NOT installed; features degrade to
    intercept-only).
  - **Relay activation — CLOSED 2026-12-03 (relay-activation + host-line lanes; re-audit R-2/R-3):** per-site `SiteSettings.ajaxOverrideMode` (default 1, capture-only) persisted in `BrowserPrefsStore`, read by `DomainSettings.getAjaxOverrideMode`, with the production host override in `FulgurisBrowserHost.NeoDomainSettings` (:931-932) — the relay is no longer inert in production. No per-site UI sets the field yet; **Batch J owns that UI** (Beta.7). NOT K4's VPN relay — no VPN/DNS touched.
  - Constants that must match exactly: 2 MB fetch-body cap (2,097,152);
    32-URL hint batches; 4096 tracked elements; 307,200-byte DDOS
    navigation heuristic; blob caps 5 / 50 MB; the forbidden-header list.
- **Verification:** each script gets a Robolectric/WebView test that
  loads a test page and asserts the JS behaviour (XHR wrapped, fetch
  reported, popup tokenised, viewport meta injected, WebSocket blocked
  with the exact DOMException); mask-combination cache unit test (all
  128 combinations produce a script containing exactly the enabled
  bits). Scoped runs only.
- **Exit criteria:** all §3 + §8-JS rows ticked.

## Batch E — Service-worker bridge

- **Covers:** §4 (37 rows).
- **Depends on:** B (the pipeline's step 1 call site) + D (the
  document-start install mechanism the bridge reuses).
- **Delivers:**
  - `ServiceWorkerDownloadBridge` (`:fulguris-core`) with the exact
    constants (32768 / 512 / 43692 / 8000 / 4), the probe
    header/context-path scheme (per-install random UUIDs), the exact
    `interceptProbe` (418 probe response), the exact
    `prepare`/`command`/`receive`/`writeTo` state machine, and the
    `DirectContext` hidden-WebView path.
  - The page-side JS, written from the FEATURE_MAP logic.
  - Wiring: installed per tab WebView in `FulgurisBrowserHost`; a
    `Prepared` download becomes a `DownloadInfo` whose source is the
    bridge stream (§9).
  - Failure behaviour (must match): any validation failure → close +
    fall back (never a partial file, never a silent success); `writeTo`
    timeout/length mismatch surfaced on the row as the error reason.
  - Debug-logs flag: SW bridge installed on the current tab.
- **Verification:** unit tests for the state machine (probe
  header/context path, 418, ready-validation matrix, chunk sequence,
  timeout, length mismatch, main-thread refusal) + an integration test
  with a local test SW page if the harness supports it. Scoped runs only.
- **Exit criteria:** all §4 rows ticked.

## Batch F — Sniffer + Grabber

- **Covers:** §5 (25 rows) + §6 (14 rows) + UX-24/25/26/28/29/30/31 (7 rows) = 46 rows.
- **Depends on:** B (intercept records feed the sniffer), D (AJAX/fetch
  capture via §3.1), E (SW-served media).
- **Delivers:**
  - Rewrite of `MediaSniffer` (`:feature-browser`) to the three-input
    model: intercept records + AJAX/fetch capture (`MediaCapture` with
    the exact `handleM3u8Url` decision tree) + Connect/Extract probers.
  - Per-tab `ResourceList` (Room-backed for the Grabber, in-memory for
    the sheet); the exact rules (playlist test, `.ts`/`.m4s` fragments
    NEVER listed, small-JSON scan, non-GET gate, DDOS exclusion,
    translate-API host exclusion, Content-Range length fallback).
  - `GrabberRepository` + Grabber screen (OUR Compose) + PageResourceList
    (plain "all resources" list); snapshot restore after download confirm.
  - The media sheet ("Media on this page") re-wired to all three inputs.
- **Verification:** `handleM3u8Url` decision-table tests (one per branch:
  playlist MIME, .m3u8 URL, #EXTM3U body, .ts skip, .m4s skip, JSON scan,
  non-GET gate, DDOS exclusion, translate exclusion, length-from-
  Content-Range fallback); Grabber filter/sort/search/multi-select tests.
  Scoped runs only.
- **Exit criteria:** all §5 + §6 rows ticked; HLS/DASH playlists,
  XHR-fetched media, and SW-served media all appear in the sheet.

## Batch G1 — Download hand-off + refresh

- **Covers:** §9 (40 rows) + §10 (6 rows) = 46 rows.
- **Depends on:** C (ad-block `getDownloadResponse`), E (SW `Prepared`),
  F (captured links feed the hand-off).
- **Delivers:**
  - `DownloadListener` (`:feature-browser`) with the exact 1DM entry
    points (full form, overlay-player form, magnet form) and the exact
    order: normalise URL → blob? (evaluate metadata first) → resolve
    `DownloadInfo` (SW `Prepared`? pre-vetted? else ad-block
    `getDownloadResponse` on a background thread) → blocked? (SnackBar
    3000 ms with action, close `Prepared`) → build `DownloadInfo`
    (builder chain; magnet parse with trackers) → skip-editor decision
    → dialog or direct start.
  - The editor as OUR Compose sheet (`:feature-downloads`, extended):
    filename + folder history dropdown + FolderPicker (type 140,
    requestCode 123) + folder toggle (two saved folders, recompute
    filename) + hidden toggle + expandable advanced section + check-URL
    button + paste/open + share/copy full link info + torrent dismiss
    cleanup + blob retain while open + `postDelayed(..., 10 ms)`.
  - Standalone editor (`Downloader` activity equivalent) +
    `DownloaderForSkipEditor` (separate activity for the skip-editor path).
  - System-downloader checkbox (default OFF).
  - The no-silent-gate rule (hard, P0): Start → (warn dialog if mobile
    data + pref on) → editor (or direct start if skip) → `DownloadInfo`
    → engine enqueue → row visible in Downloads with a state; every
    step logs to `NeoLog`. The warn-before-data dialog stays (spec 023
    B-01 fix) — the ONLY gate, and it must always appear when a capture
    is pending.
  - Error surfacing: any exception → toast + row with
    `DownloadSummary.errorReason`.
  - Expired-link refresh (§10): `refererAnyForRefresh` stored on the
    download; expired-link detection (403/404/410 on resume, stale
    signed URL); "Refresh link" row action (re-capture → editor
    pre-filled with OLD folder/filename + NEW URL; confirm replaces
    the URL on the same row, same ID); "link expired" row state;
    launch-intent path (one tab per item at position 0).
- **Verification:** hand-off decision-table tests (blob, data-URI, SW,
  magnet, blocked, pre-vetted, skip-editor per-site/global,
  direct-start) + editor field tests (folder toggle recompute, hidden
  toggle, check-URL, share/copy payload) + refresh-flow tests.
  Scoped runs only.
- **Exit criteria:** all §9 + §10 rows ticked; the Beta.4 video flow
  (media sheet → Start → row → actual download) works end-to-end on
  the owner's phone — this is the owner's core complaint ("Download to
  hota hi ni kuch b"), so the phone verdict is the exit gate for G1.

## Batch G2 — Resume / boot / scheduler + engine model

- **Covers:** §11 (13 rows) + §26 (18 rows) = 31 rows.
- **Depends on:** nothing hard in A–H (touches `:core-engine` /
  `:core-data` only). Can run in parallel with B–G1 by a second lane.
  Coordinates with Batch I on the FFmpeg route (open question 3).
- **Delivers:**
  - Boot resume: `BOOT_COMPLETED` receiver + "smart download" pref
    (default ON); reconcile-on-start (re-queue interrupted downloads,
    same row ID + byte count) with 1DM's ordering (init → foreground →
    receivers → load/resume).
  - Service command protocol (internal enum, same semantics as 1DM's
    14 intent actions) so the UI, the service, and the MCP tools all
    drive downloads through one protocol.
  - Scheduler (exact fields; `SCHEDULE_EXACT_ALARM` via `AlarmManager`);
    media/battery receivers; clipboard capture (pref, default OFF);
    retry model (`retries`/`maxRetries`/`retriedInSession`).
  - Engine model gaps (§26): A/V split (two legs, one row, FFmpeg mux
    on completion); per-part percents (`TreeMap<part, percent>`) for
    the 8-segment progress bar; persisted `Resume` object +
    `useDBResume`; per-download speed limits; Wi-Fi-only per download;
    `hidden`; `systemDownload` + `systemDownloadId`; `fileMissing`;
    `isStream`; the identity/network/progress/state/segmented field
    groups mapped onto `DownloadEntity`/`DownloadSummary`; per-download
    `Scheduler` object. (Torrent fields + `mTorrent` stay plan-only, §23.)
  - The aspsine engine library is NOT ported — NeoDM's `:core-engine`
    stays (§27 decision, recorded in the parity list).
- **Verification:** reconcile-on-start tests (killed-mid-download →
  re-queued with the same row ID and byte count); scheduler tests
  (start/stop boundaries, Wi-Fi-only gating, retry count);
  command-protocol tests (one per action); one test per added §26 field
  (persist → resume → correct behaviour). Scoped runs only
  (`:core-engine`, `:core-data`, `:feature-downloads`).
- **Exit criteria:** all §11 + §26 rows ticked.

## Batch H — Tabs / crash / SSL / permissions

- **Covers:** §12 (15 rows) + §13 (13) + §14 (11) + §15 (12) = 51 rows.
- **Depends on:** A (per-site settings for SSL ignore, permissions,
  tab restore keys). Can run in parallel with B–G by a second lane —
  it touches the tab model + clients, not the pipeline/sniffer/hand-off.
- **Delivers:**
  - Tabs: new-tab placement at `indexOfCurrentTab() + 1` (some flows at
    exactly `indexOfCurrentTab()`); explicit-index insert; tab-id
    allocation + failure dialog (non-cancelable; dismiss closes the
    browser when zero tabs remain); restore (`restoreState`,
    `restoreLostTabs` pref default ON, `restoreIncognitoSavedTabs`,
    `blotab`/`blotabig` keys, `StringPair` URL lists, single-tab reuse,
    incognito table deleted after restore, synchronized `removeTab`);
    closed-tab restore (full URL + scroll/title, "Reopen closed tab"
    menu + undo SnackBar).
  - Crash: gone-view-is-not-current branch; save URL+title+scroll+
    `isLazyLoad()` before destroying the renderer; `didCrash()` branch
    (killed+blank → silent remove; crashed → card); per-tab retry
    tracking (threshold 3 → no Reload, only Close); on retry, delete
    the tab's saved URLs (crash-loop protection); dialog actions
    (reload/retry, close tab, close browser); one-card guard. OUR
    `CrashedTabCard` stays (spec 023 B-04).
  - SSL: cancel-first order; per-tab `SslState` in site-info / omnibox
    lock; error-details dialog (`" - "`-joined) with three outcomes
    (proceed / stay / always ignore for this site) + remembered
    decision; per-site `ignoreSSLErrors` + `getHttpsEverywhere`.
    Stranded-tab rule (spec 023 B-02) stays.
  - Permissions: three-state per-site model (0/1/2) for location,
    camera, microphone with the exact 1DM flow (deny silently +
    blocked message code 7; OS request then callback; non-cancelable,
    non-auto-dismiss dialog); transient per-host map; JS alert/confirm
    as dialogs; file chooser + camera capture; WebRTC leak protection;
    per-site `getAllowOpenExternalApp` + `getAskOpenTab`.
  - **Spec 022 deferred P-2 + P-3 are built here** (permission
    store-key normalisation + migration; pending-request queue) — they
    are required for the 1DM permission flow to be correct. Flag this
    explicitly to the owner in the Beta.6 handover (they were deferred
    rows; building them is a deliberate scope decision, not a silent one).
- **Verification:** placement tests; restore tests (last-tab-id keys,
  single-tab reuse, incognito table deleted after restore);
  failure-dialog test; closed-tab restore test; crash tests
  (gone-not-current, killed+blank, crashed, retry tracking, retry
  deletes saved URLs, one-card guard); SSL tests (cancel-first, proceed,
  stay, per-site ignore persists, stranded-tab close-back);
  permission tests (one per permission × per state + queue test +
  WebRTC guard test). Scoped runs only.
- **Exit criteria:** all §12–§15 rows ticked.

## Batch I — Overlay video player

- **Covers:** §16 (22 rows).
- **Depends on:** F (captured streams feed the player) + G2 (the FFmpeg
  muxing path is shared with §26 — the FFmpeg route is decided in G2;
  I reuses it, never ships a second copy). **FFmpeg acquisition
  RESOLVED 2026-12-03 (Research Team, research_notes/ffmpeg-lgpl-batch-i/REPORT.md):
  prebuilt `dev.ffmpegkit-maintained:ffmpeg-kit-min:8.1.9` (FFmpeg
  n8.1.3, LGPL-3.0, Maven Central) for arm64-v8a + x86_64. Owner
  decision 18:17 PKT (delegated — "konsa hai wo krlo"): BUILD the
  armeabi-v7a slice from the same fork's `android.sh` — 32-bit support
  KEPT, not dropped. Batch I verifies the Gradle resolution + AAR
  SHA-256 + licence files before committing. Fallback stays: player
  without muxing; A/V download-only; `conversionNeeded=true`.**
- **Delivers:**
  - A new `:feature-player` module (recommended — the player is a
    distinct surface; see open question 6) with an in-browser overlay
    player (Media3/ExoPlayer, OUR Compose UI on top of the browser —
    never a separate activity).
  - Feature set in 1DM's order: aspect-ratio control; subtitles
    (SRT/VTT/ASS, bitmap-cue positioning, bottom padding); equalizer +
    loudness gain; pinch scale; visual boost; loop; toolbar rows
    (single-line/column/scrollable, draggable, orientation-aware);
    long-press seek + long-press labels; persisted JS values; HUD
    theming + popup text colors; control visibility; PiP
    (`maintainPipAspectRatio`, `matchVideoRefreshRate`); background
    playback via a `mediaPlayback` foreground service driven by a
    `MediaSession` token (intent extra `media_session_token`);
    completion listener; per-site player options — all 12 getters
    named (gap audit G-9: `getOverlayVideoPlayer()`,
    `getOverlayLongPressSeek()`, `getOverlayToolbarPosition()`,
    `getMaintainPipAspectRatio()`, `getMatchVideoRefreshRate()`,
    `getMediaPlaybackOnMinimize()`, `getMediaPlaybackOnScreenLock()`,
    `getPlayVideoLandscapeMode()`,
    `getDisableAutomaticSubtitleCaptureInBrowser()`,
    `getDisableDarkModeInPreviewDialog()`, `getDrmHandling()`,
    `getPreviewOpenAllowed()`) + `bringOverlayToFrontForControls`
    (control visibility) — plus play-in-landscape,
    media-playback-on-minimize / on-screen-lock, DRM, preview-open-
    allowed, disable-automatic-subtitle-capture.
  - The page-side script (OUR OWN JS: WebRTC leak guard + PDF
    `<object>` guard + accept-language caching).
  - Entry points (OUR UI): media sheet "Play"; the B-03 fallback
    ("Play in NeoDM player" when a page video fails to play); the
    overlay-player toggle in the browser menu. The player hands its
    stream to the download listener exactly as 1DM does
    (`onDownloadStartOverlayVideoPlayer` equivalent).
- **Verification:** player state-machine tests (play/pause/seek/loop/
  PiP/background); subtitle tests (one per format); per-site
  player-setting tests; the fallback test (page player fails → overlay
  offered). Scoped runs only.
- **Exit criteria:** all §16 rows ticked; WebRTC leak guard injection
  — ALREADY BUILT (F-SCRIPTS: `WEBRTC_GUARD_SCRIPT`,
  `DocumentStartScripts.kt:1256`, added to every combined script at
  `:1337`) — Batch I owns only the player page-side script; the guard
  inside it is verified against the existing injection, not re-built;
  FFmpeg acquisition resolved or the no-muxing fallback recorded.

## Batch J — Per-site full model + settings inventory

- **Covers:** §21 full model (15 of 16 rows — rows 2–16; row 1 was
  Batch A) + §22 (11 rows) + UX-01/09/41/43/48 (re-scoped, see below)
  = 26 rows + 5 UX rows.
- **Depends on:** A (extends the minimal model). The consumers (§1, §2,
  §5, §7, §8, §9, §14, §15, §16) exist by then.
- **Delivers:**
  - The full `WebsiteSettings` model: all 77 named getters in their
    groups (blocking 11, capture/sniffer 10, navigation/popups 19,
    player 9, permissions 3, download/editor 10, text/selection 4,
    other/identity 11) + the bit-packed feature store (two `Long`
    columns with named bit accessors) + subdomain inheritance
    (host walk-up lookup).
  - Every consumer reads the per-site record, never global-only (each
    consumer falls back to the global pref when the per-site value is
    unset).
  - UI (OUR Compose): site-info panel (per-site toggles) + Settings →
    Website settings list (all sites with overrides, searchable,
    resettable) + per-site detail screen. Migration of existing NeoDM
    per-site data into the new table.
  - Per-site UI for the §3.1 relay mode field (`SiteSettings.ajaxOverrideMode`): the stored field + production host override landed in Beta.6 (relay activation closed); Batch J owns the UI that sets it. Also owns the `isUseForSubDomain()` gate (the §21 subdomain-inheritance row is partial until the gate lands) and the six §21 script-mode getters (re-audit R-8).
  - UX rows (gap audit G-1, 2026-12-03 — the cores already ship in
    Beta.6, build ONLY the missing sub-parts): UX-01 bookmarks
    (export/import, delete-all, the four settings — drawer + folders +
    add/edit/delete + store already ship) + OQ-5 bookmarklet security
    review (gate: no bookmarklet execution ships without it); UX-09
    search engine picker (search-by-image entry only — picker/dialog +
    suggestions toggle already ship; gap audit G-9, 2026-12-03 —
    `SettingsScreen.kt:211` `ToggleRow("Search suggestions", ...)`);
    UX-41 theme actions
    (download/import/export/share/submit — only "ColorSelection +
    CustomThemePreviewActivity (verify parity)" was named before);
    UX-43 settings search; UX-48 save tokens (OQ-2: exact use
    unconfirmed — owner decision needed on whether it belongs in J
    or K1's token store).
  - Open question (checklist §1 step 13, re-audit A14): 1DM's global
    JS pref wins over the per-site setting on reload — unimplementable
    without a global JS pref, which NeoDM does not have (per-site
    `javaScriptEnabled` only). Batch J must decide: add a global JS
    pref (`cb_javascript`, default true) so the reload nuance can be
    implemented, or record per-site-only behaviour as an accepted
    divergence — record the decision before building, do not pick one
    silently.
    model migrates from a single Boolean (`skipDownloadEditor`) to
    the tri-state int + 4 variants
    (`getSkipDownloadEditorOnBrowserDownload`,
    `...ImageOption`, `...RowClick`, `...DownloadOptionClick`;
    −1 unset → global), preserving the `false`→unset mapping; the
    legacy `popupsAllowed` Boolean is folded into tri-state
    `popupHandling` or documented as a permanent exception.
  - Settings inventory: 1DM's 9 fragments mapped onto OUR Settings;
    UA picker (Default/Desktop/Mobile/Custom); ad-block management
    sub-screens; website settings link; per-pref default-value +
    persistence tests. Plus `DomainPartLimitActivity` (per-domain part
    limits), `WebsiteDownloadLimit` (per-site download limits),
    `NotificationOptOutActivity`, `Archive`, `ColorSelection` +
    `CustomThemePreviewActivity` (verify parity with OUR theme system).
    The global-prefs cross-check (every §22 pref owned by its section;
    none stored-but-unwired).
- **Verification:** one test per consumer (per-site value wins over
  global; unset falls back); subdomain-inheritance tests; bit-store
  round-trip tests; migration test; per-pref default + persistence
  tests. Scoped runs only.
- **Exit criteria:** all §21-full + §22 rows ticked, plus UX-01/09/41/
  43/48 (scoped sub-parts) and the tri-state migration.

## Batch K1 — Password manager + autofill

- **Covers:** §17 (9 rows) + UX-35/UX-36 (see below).
- **Depends on:** B (the `shouldOverrideUrlLoading` hook point) + A
  (per-site password prefs). The `onCreateWindow` first-call site is
  built in Batch C.
- **Delivers:**
  - `PasswordAutofillManager` with the exact two hooks (main-frame
    navigation request creation with server-redirect detection; the
    external-browsing-context call at the top of `onCreateWindow`).
  - The page-side script (OUR OWN JS: detect login forms, offer
    save/update, fill on navigation).
  - Encrypted credential storage (Android Keystore + encrypted
    Room/DataStore — never plaintext; 1DM's exact storage was not
    decoded, so use the platform-best-practice store).
  - Save/update prompt (per-site `passwordSaveUpdatePromptEnabled`) +
    master per-site `passwordManagerEnabled` toggle. System autofill
    wiring (`setSystemAutofillEnabled`) is NOT a K1 deliverable — it
    duplicates §1 step 2, already done (re-audit G-12; checklist §17
    row 7 is n/a). K1 builds only the password-manager pref explicitly,
    distinct from §1 step 2's own `autofillEnabled` pref (re-audit A7
    split: `autofillEnabled` is separate from step 12's
    `savePasswordsEnabled`).
  - Saved Passwords screen (list, search, delete, reveal-with-auth) +
    password manager settings screen — OUR Compose.
  - UX rows (gap audit G-2, 2026-12-03): UX-35 password-manager lock
    (PIN + biometric unlock, lock on pause, lock-now, change-PIN —
    Keystore-backed, never plaintext) + UX-36 password generator +
    HTTPS-only flag per credential.
- **Verification:** navigation-hook tests (main-frame vs subframe vs
  server-redirect); save/update prompt tests; per-site toggle tests;
  storage encryption test. Scoped runs only.
- **Exit criteria:** all §17 rows + UX-35/UX-36 ticked.

## Batch K2 — Userscripts

- **Covers:** §18 (9 rows) + UX-37 (see below).
- **Depends on:** D (document-start injection via the §3 generation
  counter) + B (§2 step 10 document generation).
- **Delivers:**
  - A new `:feature-userscripts` module (recommended — see open
    question 6) with the `UserScript` model (exact field set incl.
    host-policy sets + `hostPolicyRevision`) + supporting classes +
    the script runner (document-start injection + iframe agent + polyfills).
  - `UserScriptAPI` native bridge (download, storage, notifications,
    clipboard — permission-gated per host) + `getUserScriptAPI()`
    accessor on the tab view.
  - Permission UI (per-script host allow/block/deny + grant prompts) +
    execution log (per-run entries with errors).
  - `action_userscript_download` → §9 hand-off with
    `allowDownloadWithoutConfirmation` honoured.
  - UX-37 (gap audit G-3, 2026-12-03): userscript bulk actions
    (enable/disable/delete all) + update check (endpoint/licence
    note).
  - The security rule (hard): scripts run with the page's origin +
    granted permissions ONLY; a denied host is denied even if `@match`
    includes it.
- **Verification:** match/exclude logic tests; host-policy tests
  (allow/block/deny precedence); runner tests (document-start +
  iframe); permission-gate tests; download-from-script tests.
  Scoped runs only.
- **Exit criteria:** all §18 rows + UX-37 ticked.

## Batch K3 — Translator + reader + misc

- **Covers:** §19 (13 rows) + UX-04/05/38/39/40 (see below).
- **Depends on:** F (translate-API host exclusion in the sniffer) +
  C (hide-element writes to the manual ad-block engine) + A (per-site
  flags).
- **Delivers:**
  - Translator: OUR OWN page-translator JS + translation bar
    (offer when the page language differs, source/target pickers) +
    bottom-sheet language picker; per-site `getPageTranslation()`;
    accept-language caching.
  - Reader mode (Compose screen; reuse the existing readability
    approach — do not invent a new extractor).
  - Long-press capture (nonce-guarded script + image/link long-press
    menus → download/open/copy/share, wired to §9) + per-site
    `getForceEnableContextMenu()` / `getForceEnableText()`.
  - Hide-element picker: ALREADY BUILT in Beta.6 (gap audit L-6,
    2026-12-03) — K3 builds only UX-39 bulk review (approve/reject
    many hide-element rules at once), not the picker.
  - UX rows (gap audit G-4, 2026-12-03): UX-04 save page + saved
    pages (save for offline; list with view-in-browser / view-live /
    reading mode / share / delete / select-all); UX-05 print page
    (system print flow); UX-38 reader text-to-speech (read article
    aloud from reader mode); UX-39 hide-element bulk review (see
    above).
  - Text viewer (`view-source:` / text files); URL-to-app mapping
    (per-URL table + per-site flag; `<queries>` block already added in
    spec 022 L-3 — keep); find-in-page — ALREADY DONE in Beta.6
    (re-audit G-8) — K3 only verifies the existing implementation
    (`NeoState.rerunFindIfOpen()`, `NeoState.kt:1722`, called on tab
    switch and on page finish, `FulgurisBrowserHost.kt:1198`/`:1253`)
    and ticks the row, no new code; search view — verify-and-tick
    only: `OmniboxBar` + search suggestions already ship (spec 023
    B-05), K3 builds no second search view; menu strips (customizable
    menu strip); `DataUsageInfo` (data-usage tracking).
  - Nothing from 1DM's start page (recorded in the parity list).
- **Verification:** translator bar tests (language detection, offer,
  dismiss); reader extraction tests; long-press menu tests;
  hide-element rule tests; URL-mapping tests. Scoped runs only.
- **Exit criteria:** all §19 rows + UX-04/05/38/39/40 ticked.

## Batch K4 — Custom DNS (VPN opt-in only)

- **Covers:** §20 (7 rows).
- **Depends on:** B (§2 step 18 relay decision) + A (per-site flags).
- **Delivers:**
  - Custom DNS first (browser-only, no VPN permission): DoT/DoH server
    selection + `CustomDNSInfo` model (`:feature-browser`).
  - Per-site `removeIdentifyingHeader` flag only — the
    `httpsEverywhere` half already ships (per-site field +
    pipeline consult, `WebPageClient.kt:357-359`; checklist §20 row 4
    is partial, re-audit G-5); K4 builds only per-site
    `removeIdentifyingHeader`.
  - Relay decision in §2 step 18 (route through relay when DNS/VPN on, else pass-through). Composition (gap audit G-14, 2026-12-03): step 18 already has a real producer — F-RELAY wires `relay = { request -> webResourceRelay.serve(request) }` into it (`WebPageClient.kt:367`), the §3.1 AJAX transport, with an explicit code comment that it is NOT K4's VPN relay. K4 adds its DNS/VPN gating so it composes with that serve path (gate first, then serve) — it must not replace or clobber the transport; the VPN/DNS relay decision and the AJAX relay transport stay separate layers.
  - The full `VpnService` subclass (DNS resolution per-Network,
    network comparison, packet/DNS helpers) as a `:feature-vpn` module
    — **only if the user opts in** (system VPN permission + a clear
    in-app explanation). It is NOT on by default and NOT required for
    the browser to work. The VpnService static helpers are smali-only
    — implement from observable behaviour, do not guess.
  - Settings → Privacy → DNS & VPN screen (OUR Compose).
- **Verification:** DNS resolution tests (per-Network, fallback);
  relay-decision tests; VPN toggle tests (consent flow mocked).
  Scoped runs only.
- **Exit criteria:** all §20 rows ticked; the VPN part only ships if
  the user opts in.

## Batch L — Services / tiles / backup / start page

- **Covers:** §24 (12 rows) + §25 (7 rows) + UX-07/08/42/44/45/46/47/
  49 (see below) = 19 rows + 8 UX rows.
- **Depends on:** G2 (download FGS), I (media playback FGS), K4
  (VPN service type).
- **Delivers:**
  - Foreground service types in the manifest (`specialUse` download,
    `dataSync` media-scan/backup, `mediaPlayback` player) + matching
    permissions; manifest flags (`largeHeap` — verify on Poco M3,
    tradeoff not free — `hardwareAccelerated`, full `configChanges`
    set, `networkSecurityConfig`, `allowBackup`,
    `preserveLegacyExternalStorage`, `requestLegacyExternalStorage`,
    no `usesCleartextTraffic`); manifest permissions inventory
    (declare only what is used; QUERY_ALL_PACKAGES /
    PACKAGE_USAGE_STATS need justification).
  - Manifest target values (gap audit G-10, 2026-12-03): `allowBackup`
    — state the target (keep `false` with encrypted export, or flip
    to `true`) before the change; `specialUse` download FGS requires
    the `FOREGROUND_SERVICE_SPECIAL_USE` permission + Play use-case
    declaration. (`allowBackup="false"` + `networkSecurityConfig` already exist — §24 flags row 9 now partial, gap audit G-7; the two legacy-storage flags are Android 10/11-scoped and ignored at targetSdk 36, so record them n/a with the reason rather than declaring them.)
  - UX rows (gap audit G-5, 2026-12-03 — none were in the plan
    before): UX-07 add to Home screen (shortcut dialog: favicon +
    editable title); UX-08 exit flows (exit UI only — downloads keep
    running; exit UI AND stop download service — decision note:
    exit-with-service-stop must not kill a running download silently,
    confirm dialog); UX-42 alternate app icons (chooser); UX-44
    help/FAQs/tutorial/community/About; UX-45 background-download
    troubleshooter; UX-46 feedback/copyright; UX-47 clear app data &
    cache (in-app); UX-49 Dropbox link (OQ-1: token's consumer
    untraced — owner decision needed on whether UX-49 belongs in
    Batch L/backup or G1/download-source; do not build until decided).
  - Media scanner service; temp-files deletion (orphaned `.part`/temp
    on start); 3 more quick-settings tiles (Wi-Fi-only toggle, scheduler toggle, open NeoDM — 1 tile, `DownloadTileService`, already ships; §24 row now partial, gap audit G-6) + tile-settings screen
    (`TileInfo` model; tile services in process `:IDMTileService`); adopt-or-diverge (gap audit G-16, 2026-12-03): 1DM's tiles run in process `:IDMTileService` with `foregroundServiceType="specialUse"` while the shipped tile is a plain `TileService` with no dedicated process/FGS type — Batch L states whether the 4-tile build adopts the 1DM process/type shape for all four tiles (including retrofitting the existing one) or records a divergence with the reason;
    backup/restore (encrypted backup file, settings + download list);
    logcat attachment in the Debug-logs export (toggle, OFF by
    default, sanitised); check-for-updates job (manual, Settings →
    About, never silent auto-update).
  - `IDMFirebaseMessagingService` is NOT built (no Firebase, §27).
  - Start-page wiring only: reverse-image search in the omnibox menu.
    Voice search result delivery already ships in Beta.6 (gap audit
    L-1) — struck from Batch L. Nothing else from 1DM's start page
    (news feed, tile icons, VPAID wrapper, start-page bridge methods,
    start-page input handling, start-page assets — all recorded as
    not-built in the parity list).
- **Verification:** service-type declaration tests; tile tests;
  backup/restore round-trip test; manifest-flag audit (compare the
  full `configChanges` set against 1DM's list exactly).
  Scoped runs only.
- **Exit criteria:** all §24 + §25 rows + UX-07/08/42/44/45/46/47/49
  ticked.

## Batch M — Torrent (PLAN ONLY)

- **Covers:** §23 (8 rows).
- **Depends on:** G1 (magnet hand-off path) + G2 (torrent as a download
  source). **Do not build until the owner says go** (deferred until
  after Alpha, 2026-11-30).
- **Plan (for when the owner says go):**
  1. `Torrent` + `TorrentFile` models (hash, sequential, per-file
     selection/priority) in a new `:feature-torrent` module.
  2. Magnet parsing with tracker extraction.
  3. The torrent engine as a `DownloadInfo` source (`setTorrent`,
     same builder chain as §9.2).
  4. `TorrentDetails` (details/files/peers tabs, per-file selection,
     priority, peer list) — OUR Compose.
  5. Torrent settings (OUR Settings → Torrent).
  6. The service actions (`torrent_apply_change` /
     `torrent_apply_rejected` / `remove_non_running_torrents`).
  7. The editor's torrent-file cleanup rule (§9.3).
  8. Engine choice: libtorrent4j (MIT/BSD) vs jlibtorrent (Apache-2.0)
     — decide when the owner says go (open question, see below).
- **Verification (when built):** magnet parse tests; per-file
  selection/priority tests; service-action tests. Scoped runs only.
- **Exit criteria:** all §23 rows ticked — only after the owner says go.

## §28 still-unconfirmed items — how each is handled

| # | Item | Handling | Batch |
|---|---|---|---|
| 1 | Filter-list default on/off per list (seed `enabled` column not fully decoded) | Small decompile follow-up: trace the insert binds to read the per-list `enabled` values. Until then, default-enable the core set (1DM filters, EasyList, uBlock filters, AdGuard Base, EasyPrivacy, OISD Abp Full, FFAdblock) and leave the rest OFF (open question 2). | C |
| 2 | `i.x73` setup call + exact `i.m70` static URL check — identified by call site, not fully decoded | Best-effort: implement the observable behaviour (a WebView setup call with the URL + flags; a static/internal-URL check that returns early). Do not chase the helper. The pipeline order is confirmed; the helper's internals are not load-bearing. **CLOSED 2026-12-03 (F-B4-SURROGATE; gap audit G-13):** the `i.m70` check decoded as the ad-block surrogate/redirect factory and is now WIRED (`SurrogateResponses` + `WebPageClient.kt:340`); the §2 step-3 row is done. The dex list's trailing '…' (more filenames may exist) is a future dex pass, not an unplaced batch. | A (§1 step 1), B (§2 step 3) |
| 3 | Firebase (`idmf-20146.firebaseio.com`) — what is fetched at runtime | No action. NeoDM does not need it (§27). List updates come from the public list URLs (§7), not from a vendor backend. | — |
| 4 | jadx gaps (59 errors; `i.j12`/`i.et6` smali-only; `LightningView.initWebView` not decompiled to Java) | Re-read smali when the implementation lane hits a gap; do not guess. The filter engine is implemented from observable behaviour (Batch C); `initWebView` is covered by the §1 applier + the §2 pipeline order, both confirmed. | C, A |
| 5 | classes10/classes3 jadx runs finished | Informational — no action. | — |
| 6 | No runtime behaviour observed (APK never installed/run) | Device verification (owner's phone) is the only runtime proof for server-dependent flows (list updates, the "Fix Cloudflare issue" flow, SW-served downloads). Every batch's exit criteria include the phone verdict where the flow is server-dependent. | All |
| 7 | Spec 022 deferred rows (D2, D4, D5, L1, L3, O1, P-2, P-3) | P-2/P-3 built in Batch H (flag to owner in the Beta.6 handover — they were deferred rows). D2/D4/D5/L1/L3/O1 stay deferred (they change visible behaviour and need the owner's eyes before building — standing rule). | H (P-2/P-3 only) |
| 8 | Spec 024 port lane state (ON HOLD; 31 drawables written; Kotlin port NOT started) | Superseded by this spec (logic behind OUR UI). The 31 drawables may still be useful as assets for OUR browser menu/toolbar; the port decisions are not. The implementation lane decides per drawable: reuse or remove if unused. | — |

## Open questions (for the parent, with recommendations)

1. **Filter-list licences (Batch C).** EasyList is CC BY-SA 3.0, uBlock
   filters are GPLv3, AdGuard lists need verification. Shipping a list
   means complying with its licence (attribution / share-alike /
   GPL terms). **Recommendation:** verify each list's licence before
   Batch C ships; start with OISD + the 1DM-filters-equivalent + AdGuard
   Base after verification. REPORT §5 already noted NeoDM deliberately
   did NOT ship EasyList for GPLv3+/CC BY-SA reasons — that decision
   needs revisiting explicitly, not silently.
   **VERIFIED by Batch C (2026-12-02) — the recommendation above was
   WRONG about OISD: OISD is GPL-3.0, not embeddable.** Shipped by
   default (licence-verified): Online Malicious URL Blocklist (CC0-1.0 +
   MIT), Fanboy's Annoyance (CC BY 3.0), Easylist Cookie (CC BY 3.0),
   FFAdblock (MIT), NeoDM's own list. Seeded DISABLED (never
   bundled/downloaded/compiled unless the user subscribes, licence
   shown in UI first): EasyList/EasyPrivacy/Adblock Warning Removal
   (dual GPL-3.0+/CC BY-SA 3.0+), all six uBlock lists (GPL-3.0),
   AdGuard Base/Mobile/Annoyances (GPL-3.0), AakList (CC BY-SA 4.0),
   Peter Lowe's (no licence statement), 1DM filters (unknown + URL
   unresolvable), OISD (GPL-3.0). AdGuard scriptlets are GPL-3.0 only
   (repo LICENSE: 0 "Apache", 17 GPL) — NOT shipped; Batch C wrote 15
   of our own scriptlets instead. See proof-batch-c.md.
2. **Filter-list enabled defaults (§28.1).** **Recommendation:** run the
   small decompile follow-up (trace the insert binds) before Batch C
   ships; until then default-enable the core set (1DM filters,
   EasyList, uBlock filters, AdGuard Base, EasyPrivacy, OISD Abp Full,
   FFAdblock), rest OFF.
   **Superseded by Batch C (2026-12-02):** the lists named above are
   GPL/CC BY-SA and cannot ship by default (see OQ-1 correction).
   Batch C's verified default set is: Online Malicious URL Blocklist,
   Fanboy's Annoyance, Easylist Cookie, FFAdblock, NeoDM's own list.
   The decompile follow-up on 1DM's per-list defaults is still open
   (§28.1) — it would only change which compatible lists are ON by
   default, not re-add the GPL ones.
3. **FFmpeg (§16/§26).** Not in the tree. Must be the **LGPL build**
   (ffmpeg-kit-min or equivalent), NOT GPL. Acquisition route is
   RESOLVED 2026-12-03 (Research Team, research_notes/ffmpeg-lgpl-batch-i/REPORT.md):
   prebuilt `dev.ffmpegkit-maintained:ffmpeg-kit-min:8.1.9` (FFmpeg
   n8.1.3, LGPL-3.0, Maven Central) for arm64-v8a + x86_64, fetched by
   the VPS/CI build (the sandbox proxy cannot fetch new Maven
   artifacts — spec 024 proof). Owner decision 18:17 PKT (delegated):
   BUILD the armeabi-v7a slice from the same fork's `android.sh` —
   32-bit support KEPT. Batch I verifies Gradle resolution + AAR
   SHA-256 + licence files before committing; if the route fails,
   Batch I ships the player without the muxing path and the A/V split
   ships as download-only until FFmpeg lands — say so in the handover,
   do not fake it.
   **Status 2026-12-03: RESOLVED (gap audit G-8 closed by the
   Research Team report + owner decision above).**
4. **AdGuard scriptlet resources (§7).** Use the public AdGuard
   resources, not APK copies; verify their licence before shipping.
   **Recommendation:** same licence check as (1), in Batch C.
5. **P-2/P-3 (§15/Batch H).** Spec 022 deferred rows, required for the
   1DM permission flow. **Recommendation:** build them in Batch H and
   tell the owner explicitly in the Beta.6 handover.
6. **New modules.** **Recommendation:** `:feature-player` (new) and
   `:feature-userscripts` (new); passwords (§17) in `:feature-browser`;
   VPN/DNS (§20) DNS-only in `:feature-browser`, VpnService as
   `:feature-vpn` only if the owner opts in.
7. **i.x73 + i.m70 static check (§28.2).** **Recommendation:**
   best-effort, implement observable behaviour, don't chase the helper.
8. **jadx gaps (§28.4).** **Recommendation:** implementation lane
   re-reads smali when it hits a gap, do not guess.
9. **§21 minimal-vs-full.** **Recommendation:** build the minimal
   per-site model in Batch A (the 18 fields P0 needs), extend to the
   full 77 getters + bit store in Batch J.
10. **Behaviour changes to flag in the Beta.6 handover** (not open
    questions, but the owner must see them): mixed content NEVER_ALLOW
    + media-gesture true (§1), tab placement current+1 (§12), popup
    default BLOCK (§8) — all deliberate 1DM parity, but visible.
11. **UX-audit OQ-1 — Dropbox token's consumer untraced (UX-49).**
    The token exists but which feature consumes it (backup destination
    vs cloud download source) was never traced. **Owner decision
    needed:** run the small decompile follow-up first; until then
    UX-49 is NOT built (Batch L lists it as gated).
12. **UX-audit OQ-2 — Save tokens' exact use unconfirmed (UX-48).**
    Most likely site login tokens, but unconfirmed.
    **Owner decision needed:** run the small decompile follow-up
    first; until then UX-48 is listed in Batch J with the open
    question — it may belong in K1's token store instead.
13. **UX-audit OQ-5 — Bookmarklets need a security review (UX-01).**
    A bookmarklet runs script in the page's context.
    **Gate (not a decision):** no bookmarklet execution ships without
    the review; Batch J's UX-01 scope carries this gate.

## Coverage audit — every FEATURE_MAP section → batch → rows

| FEATURE_MAP section | Batch | Parity rows | Status |
|---|---|---|---|
| §0 Lineage verdict | spec.md (recorded) | 9 | done |
| §1 WebView engine settings | A | 38 | build |
| §2 Request pipeline | B | 23 | build |
| §3 Document-start scripts | D | 29 | build |
| §4 Service-worker downloads | E | 37 | build |
| §5 Media detection | F | 25 | build |
| §6 Grabber + PageResourceList | F | 14 | build |
| §7 Ad-blocker | C | 57 | build |
| §8 Popup blocking | C (native 9) + D (JS 1) | 10 | build |
| §9 Download hand-off | G1 | 40 | build |
| §10 Expired-link refresh | G1 | 6 | build |
| §11 Resume / boot / scheduler | G2 | 13 | build |
| §12 Tabs | H | 15 | build |
| §13 Renderer crash | H | 13 | build |
| §14 SSL errors | H | 11 | build |
| §15 Permissions | H | 12 | build |
| §16 Overlay video player | I | 22 | build |
| §17 Password manager | K1 | 9 | build |
| §18 Userscripts | K2 | 9 | build |
| §19 Translator + reader + misc | K3 | 13 | build |
| §20 VPN / custom DNS | K4 | 7 | build |
| §21 Per-site settings model | A (1) + J (15) | 16 | build |
| §22 Settings inventory | J | 11 | build |
| §23 Torrent | M | 8 | plan only |
| §24 Services / tiles / backup | L | 12 | build |
| §25 Start page / NTP | L | 7 | build |
| §26 Download engine model | G2 + gap-fix 2026-12-03 | 18 | build |
| §27 What NOT to build | all batches (constraints) | 9 | enforced |
| §28 Still-unconfirmed | handling table above | 8 | tracked |
| §29 UX-audit additions (UX-01–UX-49) | C/D/F/G1/G2/H/J/K1/K2/K3/L | 49 | build |
| **Total** | | **550** | |

## Rules for implementation lanes (standing rules, non-negotiable)

- **PLANNING ONLY is over — but this plan is the contract.** Each batch
  is built by one lane from its section above + the matching parity
  rows. If a parity row turns out to be wrong, the lane says so in its
  report with the FEATURE_MAP evidence — it does not silently drop it.
- **Scoped tests only — no full `:app` suite** (OOM rule). Small batches
  (≤5 classes). Every wiring change gets a regression test. JUnit XMLs
  parsed with a real parser (ElementTree), never regex; verify XML
  freshness by mtime. **Delta testing only:** test only what changed/new.
- **Code must be written correctly the first time.** Fix ALL errors in
  one batch — no revert-and-reapply, no push-and-watch-fail cycles.
- **No SSH/VPS/push by lanes** (parent handles push + build). No
  `pkill -f` with a pattern in your own command line.
- **No DataBinding, no RxJava, no RecyclerView** in new code
  (build-environment constraint — spec.md): coroutines/Flow + Compose +
  LinearLayout/ScrollView only. Any NEW Maven artifact (FFmpeg,
  libtorrent4j, AdGuard resources as a library) cannot be fetched on
  this VM — it must be fetched via the VPS/CI build or vendored, and
  its licence verified first.
- **Device proof is the owner's phone verdict** — nothing is VERIFIED
  until he confirms it on his phone. Beta.6 = batches A–H; Beta.7 =
  batches I–L; torrent (M) after Alpha, on the owner's go-ahead.
- **Behaviour changes to flag in handovers** (open question 10): mixed
  content NEVER_ALLOW + media-gesture true, tab placement current+1,
  popup default BLOCK, P-2/P-3 built in Batch H.
- **Do not hand anything to the user** — the parent does that.

# FINAL re-audit — Spec 025 (1DM logic parity), capture & downloads (§4–§11)

Date: 2026-12-03 ~08:33–09:00 PKT. Final re-audit lane, read-only (no edits,
no builds, no tests, no push, no CI, no SSH/VPS). Clean-room: 1DM research
notes read for analysis only; no 1DM code/strings/assets copied anywhere in
this report beyond short identifiers needed as evidence.

## §0. Verdict up front

**NOT zero gaps — one still-open item remains (F-1, P1), plus one latent
follow-up (F-2, P2).** Of the 202 checklist rows in §4–§11, **198 are
verified done, 1 is partial, 3 are correctly not-built / plan-only**
(owner-deferred torrent ×2, §27 aspsine decision ×1).

All seven of the first audit's open items in this span (R-1–R-7) are
**CLOSED in code** — each verified below with production file:line
evidence, not proof-file claims. The SW drain end-to-end now works on
four of the five paths the task names (single link, Grabber multi-select,
media sheet, long-press). The one path that does not drain is the
**refresh path (F-1)**: `resolveRefreshCapture` never prepares and closes
any pending Prepared, so a worker-served refreshed link still fetches over
plain HTTP. The §9 skip-decision rule is verified to agree between
`decideSkipEditor` and the host call site (blob / data-URI / SW always the
dialog path, even with the global skip pref on).

## §1. Method and scope

- Span: FEATURE_MAP §4–§11
  (`~/workspace/research_notes/1dm/FEATURE_MAP.md`, lines 175–364) vs
  checklist §4–§11 (`specs/025-1dm-logic-parity/1dm-parity.md`) vs the
  tree (`~/workspace/project-neo`).
- Row count (direct data-row count from `1dm-parity.md`, this lane):
  §4 37, §5 25, §6 14, §7 57, §8 10, §9 40, §10 6, §11 13 — **202 rows**.
  The first audit counted 200 (§4 35); the +2 is the two new §4 rows added
  since (SW-trigger row, SW multi-select row), not a recount dispute.
  The checklist header still says "§4: 34 / Total: 550" — stale header
  text, a doc nit, not a row-count finding (see §6).
- Every row annotated 2026-12-03 (this round's fix batches) was re-verified
  in production code, with file:line in §2/§4 below. The 2026-12-02 rows
  rest on the first audit's row-by-row verification
  (`proof-gap-audit.md`) plus this lane's spot-checks (§5); where a row's
  text and the code disagree, the code wins.
- Tree-state caveat: `git rev-parse HEAD` fails in this tree ("not a git
  repository"), so head `5dcac84d` could not be confirmed from git; the
  audit worked from the tree as found, which contains all landed fix
  batches (their proof files and 2026-12-03 annotations are present).
- Out-of-span note: R-2 (relay activation) sits in §3, not §4–§11; it is
  adjudicated in §2 anyway because the task requires it.

## §2. First audit's 7 open items — each closed in code, or still open

### R-1 (P0) — SW drain trigger — CLOSED

The deadlock is broken at all three production prepare sites, all calling
the same trigger `prepareSwForDownload` (`FulgurisBrowserHost.kt:2080`,
suspend; takes a pending Prepared for the URL first at `:2085`, else
prepares when `isWorkerServableUrl` — installed + controlling +
same-origin, `:2055-2064` — bounded by `PREPARE_TIMEOUT_MS` + 500 ms,
fail-fast when the in-flight prepare closes):

- Single link / listener hand-off: `resolveDownload` calls it at
  `FulgurisBrowserHost.kt:2485` (refresh session checked first, `:2471`).
- Editor-open path (media sheet, Grabber per-item, long-press):
  `openLinkDownloadEditor` at `:2384` (tab captured before the prepare,
  `:2380-2382`, so a mid-await tab switch cannot misattribute the
  session); `NeoState.openDownloadEditorForLink` delegates to the bridge
  at `NeoState.kt:3065`; `openDownloadEditor(media)` delegates at
  `:3049`; long-press via `FulgurisBrowserPage.kt:207-208`;
  Grabber per-item via `GrabberScreen.kt:761`.
- Grabber multi-select direct start: `startGrabberDownloads` prepares
  per-link sequentially at `FulgurisBrowserHost.kt:2224` and enqueues the
  drain copy (`swPrepared` + `SERVICE_WORKER` source) on success, plain
  request otherwise; `GrabberScreen.kt:350,376` are the two dialog call
  sites. Drain-leak guards verified in `NeoState.kt` (drop/displace
  sites close a dropped request's `swPrepared`, mirroring the Gap-2
  cookie wipe).
- Capture-time marking: host supplies the `swServable` predicate at
  `FulgurisBrowserHost.kt:279` (`tabId == currentTabId &&
  isWorkerServableUrl(url)`); the flag is never the gate — the live
  predicate is (`prepareSwForDownload:2088` returns null immediately
  when not servable, no prepare attempted).
- Engine side re-confirmed: `runServiceWorker` drains into the `.part`
  with progress polling and HTTP fallback (`EngineImpl.kt:6203+`);
  `pendingSwPrepared` take-for-URL at `FulgurisBrowserHost.kt:2016`.
- SW debug-logs flag live: `NeoLog.kt:89,96` (`sw-bridge=`), set at
  `FulgurisBrowserHost.kt:3760`.

### R-2 (P1) — Relay activation — CLOSED (activation level)

The production host override exists: `FulgurisBrowserHost.kt:931-932`
(`override fun getAjaxOverrideMode(domain: String): Int =
siteSettings(domain).ajaxOverrideMode` in `NeoDomainSettings`), so
production no longer returns the interface default `1`
(`DomainSettings.kt:113`). A stored per-site mode 4 now reaches
`JsBridge.kt:193-194` → the document-start script, which creates the
relay object when bit 4 is set. Residual, not a reopen: **no per-site UI
sets the field yet (Batch J, Beta.7)** — it is settable only via the store
API until then. That is scheduled Beta.7 work, not a dead gate anymore.

### R-3 (P2) — Gap 13 popup notice — CLOSED

- No auto-dismiss: the only `delay()` calls in `NeoDmApp.kt` are 1500 /
  1800 / 5000 ms for the toast and the "Tab closed — Undo" timers
  (`NeoDmApp.kt:99,106,114`); the blocked-popup `LaunchedEffect`
  (delay 8000 + dismiss) is gone, with a comment at `:122` recording
  that the notice leaves only on Show / Always allow / Dismiss.
- FIFO transport: `pendingBlockedPopups =
  PendingPromptQueue<PendingBlockedPopup>()` at
  `FulgurisBrowserHost.kt:518`; enqueue at `:1833`, head surfaced via
  `showNextBlockedPopupNotice()` (`:1893`, also called after Show /
  Always allow / Dismiss at `:1884, :2320, :2328`).
- Notice carries the URL + queued count: `BlockedPopupSnackbar` at
  `NeoDmApp.kt:438,492-530` (Dismiss button at `:530`; count line
  "N more pop-ups blocked"); state `blockedPopupQueuedCount` at
  `NeoState.kt:2413-2420`.

### R-4 (P1) — Per-download scheduling in the v2 UI — CLOSED

- v2 row menu gains a 13th action "Schedule"
  (`DownloadsScreen.kt:535`, `onSchedule` at `:186`); the existing
  `ScheduleDialog` is hosted on `state.scheduleDialog` at `:193-200`
  (`onSave = state.saveSchedule`, `onRemove = state.removeSchedule`).
- Save path: `NeoViewModel.openScheduleDialog/saveSchedule/removeSchedule`
  (`NeoViewModel.kt:315-351`) persist via `downloadCommands` then
  `rearmSchedulesBestEffort()` (`:356-359`); the re-arm seam is wired at
  the one factory construction site,
  `MainActivity.kt:689` (`rearmSchedules = { scheduleDriver.rearmAlarms() }`).
- Driver + both re-arms verified live: `ScheduleDriver` driven on service
  start (`DownloadService.kt:207,227`), 60 s tick (`:213-214`), network
  change (`:137-145`); boot re-arm via `AppModule.kt:277` →
  `BootHandler.rearmSchedules` (`BootReceiver.kt:50,74-76`); queue-schedule
  re-arm on save at `MainActivity.kt:1364`; the old
  `DownloadsListViewModel` seam (`DownloadsListViewModel.kt:70,262,271,285-288`)
  remains as the reference implementation (screen still unhosted, by design).
- Scheduler fields exact: `DownloadScheduleEntity` carries all 14 1DM
  fields (first audit verified; not re-litigated).

### R-5 (P2) — Session-cookie credential aliases accumulate — CLOSED

Both delete paths remove the alias, best-effort (never fails the delete),
per-row only (one `browser-cookie-<uuid>` minted per enqueue; FTP/proxy
refs untouched, user-owned):

- `DefaultDownloadCommands.remove`:
  `automation/.../DownloadCommands.kt:309`
  (`credentialStore?.remove(CredentialRef(alias))`).
- `DownloadServiceCommandDispatcher.delete`:
  `core-engine/.../DownloadServiceCommand.kt:219` (row read first, alias
  removed after the repository delete).

### R-6 (P2) — `notifyBatch` has no direct test — CLOSED

`LinkExpiredNotifierTest` now has 5 direct `notifyBatch` tests
(`LinkExpiredNotifierTest.kt:276-331`): batch of 3 posts ONE notification
(id = first id, all ids in the tap intent); single posts the single
notification; non-`REFRESHING_LINK` rows filtered; unknown/empty posts
nothing; second call dedups. (Test counts taken from
`proof-gap-downloads-leftovers.md` — 10/0 total in that class — not
re-run here; this lane verified the tests exist in code.)

### R-7 (P2) — Drain-failure cause lost from `errorReason` — CLOSED

Both `runServiceWorker` fallback branches record the cause:
`EngineImpl.kt:6269` (InterruptedIOException branch) and `:6281`
(generic-Exception branch) call
`restartDownload(repository.get(id) ?: row, reason = "SW_DRAIN_FAILED")`.
`restartDownload` (`EngineImpl.kt:6688+`) sets
`errorReason = reason` on the row copy. The gate-pass at `:2808` clears
`errorReason` only when it is in `networkWaitReasons`
(`:1531-1540`: WIFI_ONLY, METERED_NOT_ALLOWED, CAPTIVE_PORTAL, ROAMING,
CHARGING_REQUIRED, BATTERY_LOW, THERMAL_LIMIT, VPN_REQUIRED) —
`SW_DRAIN_FAILED` is not in that set, so the reason survives the
fallback; it is cleared at publish on success (`:2533`) and overwritten
by the HTTP reason on HTTP failure. The §4 "Failure behaviour" row now
correctly reads done (see §4 table).

## §3. The §9 skip-decision rule — host and decision agree (verified)

`DownloadHandoff.decideSkipEditor`
(`feature-browser/.../DownloadHandoff.kt:96-114`):

```kotlin
if (isBlob || isDataUri || isServiceWorker) return SkipDecision.ShowEditor
val skip = perSiteSkip ?: globalSkipEditor
return if (skip) SkipDecision.DirectStart else SkipDecision.ShowEditor
```

The host passes `isServiceWorker = prepared != null` at
`FulgurisBrowserHost.kt:2561-2568` (with `perSiteSkip` from
`perSiteSkipEditor(referer)` and `globalSkipEditor =
state.skipDownloadEditorGlobal`). So blob / data-URI / SW downloads
always open the editor even when the global skip pref is on, and the
per-site/global pref applies only to non-special downloads — exactly the
§9 rows (checklist lines 338–340). The
`proof-gap-editor-skip-sw.md` conclusion is correct: the old test
("direct start carries the sw drain when the editor is skipped") encoded
the wrong expectation; the corrected test
(`sw download opens the editor even when the editor is skipped globally`)
matches the specified rule, and no production change is needed or wanted.
Any future lane that makes skip-editor win over SW-always-editor would be
a spec change (owner decision + §9 row rewrite + `decideSkipEditor` +
`DownloadHandoffTest` + the `:app` test), not a bug fix.

## §4. Still-open items (the headline list)

### F-1 — P1 — SW drain end-to-end missing on the REFRESH path (class (a): row claims done for HTTP links; worker-served refresh links never drain)

**1DM evidence:** FEATURE_MAP §4 — "a `Prepared` download becomes a
`DownloadInfo` whose source is the bridge stream (§9)"; §9.1 — the SW
`Prepared` is the download source when one exists; §10 — a re-captured
link resumes the same row. The task names refresh explicitly as a path
the SW end-to-end must cover.

**Tree evidence (all verified in code):**

1. `resolveRefreshCapture` (`FulgurisBrowserHost.kt:2593-2685`) never
   calls `prepareSwForDownload`. It takes any pending Prepared only to
   close it: the entry passes
   `takePendingSwPreparedFor(request.url)` (`:2471`), and every exit
   closes it (`prepared?.close()` on the check-exception, blocked, and
   consumed paths). The manual branch builds the editor info via
   `DownloadRefresh.buildRefreshInfo` — which carries no `swPrepared`
   (grep: zero `swPrepared`/`ServiceWorker` references in
   `DownloadRefresh.kt`).
2. The refresh attachment itself never carries SW state:
   `BrowserRefreshCoordinator.attachmentFor`
   (`app/.../neo/BrowserRefreshCoordinator.kt:100-113`) sets
   `isServiceWorker = false, preparedId = null`.
3. The AUTO path is HTTP-only downstream: `onCapture` emits to the
   engine's flow (`BrowserRefreshCoordinator.kt:180-185`); the engine
   validates name+size only and resumes over HTTP
   (`LinkRefreshFlow.kt` — "No extra HEAD fetch", then the engine
   resumes at the same offset). A worker-served fresh URL therefore
   fails the HTTP resume.
4. Every download start on a refresh tab is funnelled here — the
   session check in `resolveDownload` (`:2470-2474`) runs before the
   prepare, so the user cannot route around it via the media sheet or
   long-press on the referer tab either.

**Consequence:** refreshing an expired link whose fresh URL is served
only by the page's service worker fails (HTTP fetch of worker-only
content), on both the auto and manual refresh paths. Narrow sub-case —
expired-link refreshes are normally direct signed URLs over HTTP — hence
P1, not P0. **Fix shape:** in `resolveRefreshCapture`, prepare through
`prepareSwForDownload` for the fresh URL when the tab's worker can serve
it (same predicate as `resolveDownload`), and carry the resulting drain
into the manual editor info / the auto capture (or the engine's refresh
validation) instead of closing it; the blocked-check path must still
close the Prepared.

This makes the §10 "Refresh link" row **PARTIAL** (see §7 table): its
stated behaviour (referer tab → re-capture → pre-filled editor → same-row
resume) is verified for HTTP links; the worker-served case is the open
remainder.

### F-2 — P2 (latent, not live) — Overlay-player download entry never prepares

`onOverlayVideoPlayerDownload` (`FulgurisBrowserHost.kt:2831-2872`)
builds its own `DownloadInfo` and opens the editor directly — no
`prepareSwForDownload`, no `setServiceWorker`/`setSwPrepared`, no
`resolveDownload`. A worker-served overlay video would therefore fetch
over HTTP. **Not live today:** the function has zero production callers
(the overlay player itself is §16, Beta.7, not hosted). Recorded so the
§16 lane does not repeat the R-1 pattern: when the player lands, the
overlay entry must prepare like the other editor paths (or route through
`resolveDownload`). The §9 overlay-form row stays verified-done — its
stated fields (referer from the tab, disposition `""`, length −1, overlay
flag, additional headers) are all present at `:2836-2850`.

## §5. Spot-checks on 2026-12-02 rows (this lane, in code)

- §4 bridge: gate requires all four feature flags
  (`ServiceWorkerDownloadBridge.kt:288`); 418 probe (`:400-404`);
  `MAX_OPEN_DOWNLOADS` enforced (`:466`); chunk caps (`:669, :925`);
  `PREPARE_TIMEOUT_MS` timeout (`:833`); constants
  (`CHUNK_BYTES = 32768`, `:996`). Page-side JS is embedded Kotlin
  (`ServiceWorkerDownloadJs.kt`, `withNames` at `:321` in the bridge),
  not an asset file — the checklist row's "loads asset
  `service_worker_download.js`" wording is stale, the behaviour is
  identical (our own script from the logic, installed via
  `DOCUMENT_START_SCRIPT`); doc nit only, P2.
- §5 sniffer: `.ts`/`.m4s` fragment guard first in `classifyKind`
  (`MediaSniffer.kt:368-379`); MIME-aware listing; headers carried on
  both paths (first audit §2).
- §6 Grabber: resolution/language derived from filenames on add/refresh
  (`GrabberRepository.kt:170-171, 231-232`) with filename fallback in
  search (`:658-664`); `PageResourceListScreen.kt` has no download path
  (plain list, as specified) — per-item download lives in the Grabber
  screen only.
- §7 ad-blocker: seed rows exact, 20 lists + NeoDM's own
  (`FilterDb.kt:150-171`); OISD seeded DISABLED with licence shown
  (`row("oisd-full", false, …, "GPL-3.0 (copyleft — not shipped)")`);
  EasyList/uBlock/AdGuard likewise disabled; only licence-compatible
  lists enabled by default. Migration row: `FilterListMigration` is an
  empty map by design (`FilterDb.kt`, "NeoDM has no legacy UUID store")
  with a test pinning it empty — a deliberate no-op, correctly
  verified-done (there is no legacy store to migrate; a 1DM user's UUIDs
  never exist in this app).
- §8 popup: native 4-step order verified in
  `WebPageChromeClient.kt:330-356` — (a) `externalBrowsingContextHook`
  first, (b) `takePopupInfo()`, (c) one-shot `DISABLE_NEW_WINDOW`
  consumed, (d) `host.onCreateWindow(...)`.
- §9 hand-off: blob metadata evaluated first with unsafe-extension
  refuse (`FulgurisBrowserHost.kt:2550-2557`); resource-list restore
  after confirm (`:2544`); blocked-download 3000 ms SnackBar gated by
  the `m9176(2)` pref (`NeoState.kt:888`, `:2463`); no-silent-gate warn
  dialog live (`NeoDmApp.kt:347-351`, `NeoState.kt:2827`).
- §10 refresh: `refererAnyForRefresh` fallback chain
  (`DownloadHandoff.kt:266-271`, `DownloadRefresh.kt:80-87`); batch
  launch-intent hook (`MainActivity` + `BrowserRefreshCoordinator:161`
  per first audit).
- §11 scheduler/resume: `BOOT_COMPLETED` receiver in the manifest
  (`AndroidManifest.xml:134-140`); smart-resume gate
  (`BootReceiver.kt:63`, `AppModule.kt:257-273`); retry model
  (`retriedInSession` reset `EngineImpl.kt:1363`, `maxRetries` cap
  `:3350`).

## §6. Class (c) — FEATURE_MAP §4–§11 logic with NO checklist row

**None found** (same conclusion as the first audit, re-checked). Every
behaviour traced in §4–§11 has a row, including the easily-missed ones:
§4 `DirectContext` DownloadListener-close and the Debug-logs SW flag;
§5 `logXHR` / `isAjaxConnectionAllowed` (rows in §3, Batch D);
§6 `finishGrabIfIdle` / `cancelAllRequests`; §7 page-state bounds
(4/tab, 64 tabs), the scriptlet catalog, `hosts.txt`;
§8 `onCloseWindow`; §9 two `showAddDialog` call sites and the 10 ms
`postDelayed`; §10 `refererAnyForRefresh` fallback chain; §11
thread-pool / static-state row, `SystemDownloadCompleteReceiver`, and
the clipboard listener. F-1 and F-2 are path-coverage misses inside
existing rows, not unrowed logic.

**Count note (doc, for the coordinator):** the checklist header
("§4: 34 / Total: 550") is stale against the direct count (§4 has 37
data rows; the doc-reconciliation lane's 550 total already postdates
some of these). No row is missing and no row is double-counted in this
span — the header text just needs a recount pass. This lane writes only
its own proof file.

## §7. Per-row verdict table (§4–§11, 202 rows)

Row text shortened to ~105 chars; full text is in `1dm-parity.md`.
"verified done" on a 2026-12-02 row means: first audit verified it
row-by-row and this re-audit's spot-checks (§5) found nothing
contradicting it. Rows with specific 2026-12-03 evidence name the
file:line in §2/§3/§5.

| § | Row (short) | Verdict | Evidence / note |
|---|---|---|---|
| §4 | Gate: `install(WebView)` requires ALL FOUR WebView feature flags — `SERVICE_WORKER_BASIC_USAGE`, `SERV… | verified done |  |
| §4 | Install: loads asset `service_worker_download.js`; sets a `ServiceWorkerClient` on `ServiceWorkerContr… | verified done |  |
| §4 | Probe header + context path scheme: `PROBE_HEADER = "X-IDM-SW-" + random UUID` (per install, no dashes… | verified done |  |
| §4 | `interceptProbe(request)` (step 1 of §2): URL contains CONTEXT_PATH → serve synthetic page from `CONTE… | verified done |  |
| §4 | `interceptProbe(request)`: any header == PROBE_HEADER → `blockedProbe()`; else null | verified done |  |
| §4 | `blockedProbe()` = status 418, reason "Browser download probe", empty body, `Cache-Control: no-store` | verified done |  |
| §4 | Constants (exact): `CHUNK_BYTES = 32768`, `MAX_CHUNK_HEADER = 512`, `MAX_ENCODED_CHUNK = 43692`, `PREP… | verified done |  |
| §4 | `prepare(url, mime, disposition, length, callback)`: origin check (`originOf`: http/https, no userInfo… | verified done |  |
| §4 | `Prepared` model: id UUID, 1-slot `ArrayBlockingQueue`, `closed`/`started`/`waiting` atomics, `awaitin… | verified done |  |
| §4 | `prepare` command payload: send `prepare` via `evaluateJavascript` to the command object — `{operation… | verified done |  |
| §4 | `command(prepared, op, seq)`: `evaluateJavascript("window[<commandName>]({operation, id, document, seq… | verified done |  |
| §4 | `receive(...)`: origin + document checks; document non-empty and ≤ 128 chars | verified done |  |
| §4 | `receive` kinds `hello`/`scope`/`gone`: `hello` sets document/origin/`controlled`, changed → `cancelDo… | verified done |  |
| §4 | `receive` kind `ready`: validate — URL matches, status == 200, NOT redirected, MIME matches by prefix … | verified done |  |
| §4 | `receive` kinds `context`/`fallback`/`error`: → close (context also: callback pending + no context own… | verified done |  |
| §4 | `receive` kind `chunk`: sequence == `awaitingSequence`, `waiting` CAS true→false, data ≤ 43692 chars, … | verified done |  |
| §4 | Binary messages: `WEB_MESSAGE_ARRAY_BUFFER` present → chunks as ArrayBuffer — 4-byte BE header length … | verified done |  |
| §4 | `Prepared.writeTo(OutputStream, BooleanSupplier, IntConsumer)`: refuses the main thread (logs "Stream … | verified done |  |
| §4 | `Prepared.writeTo` loop: set `awaitingSequence`, `waiting=true`, post `pull`, poll queue 250 ms up to … | verified done |  |
| §4 | `Prepared.writeTo` end: verify total == `responseLength` (if ≥ 0) and == `expectedLength` (if > 0), el… | verified done |  |
| §4 | `Prepared.writeTo` decode/write: Base64-decode (flag 2) — invalid → `IOException("Invalid browser down… | verified done |  |
| §4 | `DirectContext` (SW not yet controlling the document): hidden WebView (JS on, same UA as main, cacheMo… | verified done |  |
| §4 | `DirectContext` WebViewClient: `onPageFinished` → bootstrap URL finished + document changed → evaluate… | verified done |  |
| §4 | `DirectContext.loadDocument(originRoot)`: bootstrap URL = origin + CONTEXT_PATH + id; `CONTEXT_PAGES` … | verified done |  |
| §4 | `DirectContext.onScope(scope)`: closed/preparing/document mismatch → return; empty scope, URL not star… | verified done |  |
| §4 | `destroy()`: `cancelDocument()`, remove document-start script, remove WebMessageListener | verified done |  |
| §4 | Page-side JS `service_worker_download.js` (ours, from the logic): top window only, requires `fetch` + … | verified done |  |
| §4 | Page-side JS `prepare`: ≥ 4 active or id tracked → `fallback`; URL origin must equal `location.origin`… | verified done |  |
| §4 | Page-side JS `scope`: find `meta[name="idm-worker-context"]`, content must == `e.id`, else `scope:""`;… | verified done |  |
| §4 | Page-side JS `pull`: entry/reader/busy/sequence checks; `busy=true`; loop: read; done → `chunk {sequen… | verified done |  |
| §4 | Page-side JS command object: non-writable/non-configurable, dispatches `prepare`/`scope`/`pull`/`relea… | verified done |  |
| §4 | Failure behaviour (must match): any validation failure → close the prepared download and fall back (ne… | verified done |  |
| §4 | `Prepared` download → `DownloadInfo` source for the engine (editor shows it like any other download, S… | verified done |  |
| §4 | SW drain trigger (R-1 fix): the first download of a worker-served URL prepares through the bridge — `r… | verified done |  |
| §4 | SW drain trigger, multi-select residual (R-1 follow-up): the Grabber multi-select direct start (`start… | verified done |  |
| §4 | Pending SW Prepared: take-for-URL — a Prepared for a different URL is left pending for its own capture… | verified done |  |
| §4 | Debug-logs flag: SW bridge installed on current tab | verified done |  |
| §5 | Intercept records (§2 step 14): every non-localhost response becomes a resource record via `addResourc… | verified done |  |
| §5 | Per-tab `ResourceList` (Room-backed for Grabber, in-memory for sheet) | verified done |  |
| §5 | `handleM3u8Url` gate (a): `responseURL` non-empty AND per-site media capture enabled AND NOT a DDOS-ch… | verified done |  |
| §5 | `handleM3u8Url` non-GET (b): if "temp disable capture for non-GET" is on and method non-empty → only G… | verified done |  |
| §5 | `handleM3u8Url` small-JSON (c): MIME `text/html` / `text/plain` / `application/json` AND body is "smal… | verified done |  |
| §5 | `handleM3u8Url` URL resolution (d): resolve URL absolute, lowercase, strip query for extension checks | verified done |  |
| §5 | `handleM3u8Url` JSON scan (e): `captureUrlsFromSmallJsonResponse(resolvedUrl, topDocUrl, body, headers… | verified done |  |
| §5 | `handleM3u8Url` playlist decision (f): body null OR flag OR body ≤ 10 chars OR URL ends `.m3u8`/`.mpd`… | verified done |  |
| §5 | `handleM3u8Url` downloadable path (g): method empty or GET AND downloadable-URL check AND NOT skip fla… | verified done |  |
| §5 | Content-length parsed from the header with fallback to the last segment of `Content-Range` | verified done |  |
| §5 | Errors never crash the capture (try/catch per call, `printStackTrace`) | verified done |  |
| §5 | `Connect` task (service executor): probes the URL (HEAD/GET with the captured headers) and adds it to … | verified done |  |
| §5 | `Extract` task (service executor): parses a non-playlist body for links | verified done |  |
| §5 | `grabDownloadLink(urls, ints, ...)` / `grabDownloadLinkSM(...)` | verified done |  |
| §5 | `getGenericVideoLink(url, ..., AtomicInteger)` | verified done |  |
| §5 | `getHttpUrlsFromSmallJsonResponse(json)` → Set; `getExtensions(url)` → regex | verified done |  |
| §5 | `isUrlCaptured(url)` | verified done |  |
| §5 | `closeBlobStream(id)` | verified done |  |
| §5 | `getAdditionalHeadersMapFromJavascriptJsonHeaders(json)` | verified done |  |
| §5 | `executeOnService(ICancelable[, boolean, boolean])` | verified done |  |
| §5 | `handleBannerClick(bannerJson)` | verified done |  |
| §5 | Per-site sniffer: `getCaptureResources()`, `getCacheIFrameUrlsEnabled()` | verified done |  |
| §5 | Per-site sniffer: `getAdditionalContentTypesInSniffer()`, `getAdditionalFileExtensionsInSniffer()`, `g… | verified done |  |
| §5 | Per-site sniffer: `getAdditionalResourceSniffing()`, `getAdditionalResourceContentTypes()`, `getAdditi… | verified done |  |
| §5 | Media sheet fed by all three inputs (HLS/DASH/XHR/SW media appear) | verified done |  |
| §6 | Per-tab resource list (`List` + `resourceListLast` snapshot; `addResource` if it has an `fr5` rule con… | verified done |  |
| §6 | `GrabberRepository` over the per-tab `ResourceList` with `GrabberFilterInfo` (min/max duration, min/ma… | verified done |  |
| §6 | `GrabberTask` + per-priority executor services (`getExecutorService(int)` synchronized) + `finishGrabI… | verified done |  |
| §6 | `getProviderLinkType` + `getUrlLevelBasedOnLevel` + `isValidContentType(int, String)` | verified done |  |
| §6 | Sort menu mapping (`getSortIdFromMenuId` / `getSortMenuIdFromId`) | verified done |  |
| §6 | Filename search with regex + resolution/language tokens | verified done |  |
| §6 | Multi-select + select-all | verified done |  |
| §6 | Adapter methods (`add`/`addAll`/`getExistingIndex`/`getRealValues`/`getSelectedItems`/`hasLinksForExpo… | verified done |  |
| §6 | "Refresh links" button (re-runs the capture for the current page) | verified done |  |
| §6 | Export selected (copy links) | verified done |  |
| §6 | Per-item Download (→ §9) | verified done |  |
| §6 | Grabber screen (OUR Compose): list, multi-select, select-all, sort menu, filename search, size/duratio… | verified done |  |
| §6 | PageResourceList ("all resources" plain list) | verified done |  |
| §6 | Snapshot restore after download confirm (`restoreResourceListFromLastAfterDownloadConfirm`) so the ent… | verified done |  |
| §7 | `AdBlock` facade (tag `1DMAdBlock`, `BLOCKED_DOMAINS_LIST_FILE_NAME = "hosts.txt"`) → `Delegate` singl… | verified done |  |
| §7 | Page-state cache: max 4 states per tab, 64 tabs, LRU `LinkedHashMap` (access-order), `pageStateVersion… | verified done |  |
| §7 | Generation counters: `baseEngineLoadGeneration` / `completedBaseEngineLoadGeneration`, `manualEngineLo… | verified done |  |
| §7 | `badFilters` set + `manualFiltersExecutor` (single thread) | verified done |  |
| §7 | Filter compiler: parse the text lists into OUR OWN binary format (same idea — a compiled binary with f… | verified done |  |
| §7 | Engine internals note: `i.j12`/`i.et6` (filter-engine internals) read as smali only — implement from o… | verified done |  |
| §7 | Request decision API: `getNetworkResponse` (4 overloads) with 1DM's exact signature shape — `getNetwor… | verified done |  |
| §7 | `getAjaxResponse` | verified done |  |
| §7 | `getDownloadResponse` | verified done |  |
| §7 | `getLoadUrlResponse` | verified done |  |
| §7 | `getCosmeticsFilters` | verified done |  |
| §7 | `isBlockAd` | verified done |  |
| §7 | `getUrlSkipTarget` | verified done |  |
| §7 | `addWhiteList` / `removeWhiteList` | verified done |  |
| §7 | `addBadFilterToManualEngine` | verified done |  |
| §7 | `addDomainToManualEngineHosts` / `removeDomainFromManualEngineHosts` | verified done |  |
| §7 | `addFilterToTempEngine` | verified done |  |
| §7 | `clearPageState` | verified done |  |
| §7 | `getCompletedCosmeticEngineLoadVersion` | verified done |  |
| §7 | Seed list 1: 1DM filters — `https://www.apps2sd.info/idm/filters.txt` | verified done |  |
| §7 | Seed list 2: EasyList — `https://easylist.to/easylist/easylist.txt` | verified done |  |
| §7 | Seed list 3: uBlock filters — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/f… | verified done |  |
| §7 | Seed list 4: AdGuard Base filter — `https://filters.adtidy.org/extension/ublock/filters/2_without_easy… | verified done |  |
| §7 | Seed list 5: EasyPrivacy — `https://easylist.to/easylist/easyprivacy.txt` | verified done |  |
| §7 | Seed list 6: Peter Lowe's list — `https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showi… | verified done |  |
| §7 | Seed list 7: AakList — `https://raw.githubusercontent.com/reek/anti-adblock-killer/master/anti-adblock… | verified done |  |
| §7 | Seed list 8: Adblock Warning Removal List — `https://easylist-downloads.adblockplus.org/antiadblockfil… | verified done |  |
| §7 | Seed list 9: uBlock Unbreak — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/u… | verified done |  |
| §7 | Seed list 10: AdGuard Mobile Ads — `https://filters.adtidy.org/extension/ublock/filters/11.txt` | verified done |  |
| §7 | Seed list 11: uBlock Badware — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/… | verified done |  |
| §7 | Seed list 12: uBlock Privacy — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/… | verified done |  |
| §7 | Seed list 13: uBlock Resource abuse — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/f… | verified done |  |
| §7 | Seed list 14: Online Malicious URL Blocklist — `https://malware-filter.gitlab.io/malware-filter/urlhau… | verified done |  |
| §7 | Seed list 15: AdGuard Annoyances — `https://filters.adtidy.org/extension/ublock/filters/14.txt` | verified done |  |
| §7 | Seed list 16: Fanboy's Annoyance List — `https://secure.fanboy.co.nz/fanboy-annoyance.txt` | verified done |  |
| §7 | Seed list 17: uBlock Annoyances — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filte… | verified done |  |
| §7 | Seed list 18: Easylist Cookie List — `https://secure.fanboy.co.nz/fanboy-cookiemonster.txt` | verified done |  |
| §7 | Seed list 19: OISD Abp Full — `https://abp.oisd.nl` | verified done |  |
| §7 | Seed list 20: FFAdblock — `https://raw.githubusercontent.com/bogachenko/fuckfuckadblock/master/fuckfuc… | verified done |  |
| §7 | List store: Room/SQLite table with exactly 1DM's columns (`uuid`, `enabled`, `name`, `source_type`, `s… | verified done |  |
| §7 | Migration (`i.hv6`): updates source URLs for legacy UUIDs — UUID21 → AdGuard Windows 13.txt, UUID23 → … | verified done |  |
| §7 | Loadurl / URL-skip rule as a first-class rule type (main-frame only): `getLoadUrlResponse(...)` / `get… | verified done |  |
| §7 | Cosmetic filters: versioned cache, async resolution per page, cached by (URL, engine version), applied… | verified done |  |
| §7 | Cosmetic methods: `resolveCosmeticFiltersInfoAsync(url, callback)`, `applyCosmeticFilters(webView, url… | verified done |  |
| §7 | AdGuard scriptlet catalog (PUBLIC resources, not APK copies — same public AdGuard filter resources 1DM… | verified done |  |
| §7 | `click2load.html` (click-to-load placeholder) | verified done |  |
| §7 | `noop.*` stubs (`noop.js`, `noop.txt`, `noop.css`, `noop.html`, `noop-0.1s.mp3`, `noop-0.5s.mp3`, `noo… | verified done |  |
| §7 | Catalog model `WebResource$CatalogResource` (fields `kind`, `name`, `dialect`, `functionName`, `script… | verified done |  |
| §7 | Blocking responses: blocked + own response → return it; main-frame → block-page HTML (`getAdBlockMainR… | verified done |  |
| §7 | `notifyAndReturnBlockingResponse(webView, rule, response)` — response = `i.m70("noopframe")` for subdo… | verified done |  |
| §7 | Blocked main-frame → block page with the rule name and an "allow once / whitelist site" action | verified done |  |
| §7 | Blocked subdocument → no per-item toast (too noisy) but a counter in the site-info panel ("N blocked o… | verified done |  |
| §7 | Rule name/ID must be shown — never a bare "blocked" | verified done |  |
| §7 | Manual engine = user-edited hosts/rules; temp engine = session-only rules; `hosts.txt` = blocked-domai… | verified done |  |
| §7 | Per-site state via `isBlockAd(pageUrl)` on every request | verified done |  |
| §7 | Settings → Ad-blocker screens (OUR Compose, same function as 1DM's 8 activities: `AdblockerSourceManag… | verified done |  |
| §7 | Existing hostname list (`neodm-blocklist.txt`, ~45 hosts) | verified done |  |
| §8 | JS layer (§3.4): `POPUP_OVERRIDE` document-start script wraps `window.open` AND `frame`/`iframe` conte… | verified done |  |
| §8 | Native `onCreateWindow` step (a): `PasswordAutofillManager.onExternalBrowsingContextRequested(webView)… | verified done |  |
| §8 | Native `onCreateWindow` step (b): `takePopupInfo()` from the `EWebView` (the token recorded by the scr… | verified done |  |
| §8 | Native `onCreateWindow` step (c): if `getJavascriptBooleanData(LightningView.DISABLE_NEW_WINDOW)` is t… | verified done |  |
| §8 | Native `onCreateWindow` step (d): else `continuePopupWindow(webView, z2, message, popupInfo)` → `UICon… | verified done |  |
| §8 | One-shot `DISABLE_NEW_WINDOW` flag (set it when the user/site policy says no popups, clear it after th… | verified done |  |
| §8 | `onCloseWindow` → `mUIController.onCloseWindow(mLightningView)` (close the popup tab) | verified done |  |
| §8 | Per-site `popupHandling` (allow / block / ask) + global default BLOCK | verified done |  |
| §8 | Per-site `getOpenNewWindow()` + global pref | verified done |  |
| §8 | Blocked-popup notice (banner/chip in `BrowserScreen`: "Popup blocked — [allow once] [always allow for … | verified done |  |
| §9 | Entry — full form `(url, userAgent, contentDisposition, mimeType, referer, contentLength, ...)` — the … | verified done |  |
| §9 | Entry — overlay-player form `onDownloadStartOverlayVideoPlayer(url, userAgent, mime, filename)`: full … | verified done |  |
| §9 | Entry — magnet form `onMagnetDownloadStart(url, ...)`: magnet URIs → full form, overlay `false`, userA… | verified done |  |
| §9 | Blob URLs: normalized URL starts `blob:` → `evaluateBlobMetadata(url, callback)` first (evaluates JS a… | verified done |  |
| §9 | All entry paths try/catch → toast the error message | verified done |  |
| §9 | Ad-block download check: `onDownloadStartResolved` gets `downloadInfo` from `mLightningView.getDownloa… | verified done |  |
| §9 | Pre-vetted path: a `DownloadInfo` already exists on the view → create an `i.m70` resource with a downl… | verified done |  |
| §9 | Ad-block check AsyncTask (`IDMDownloadListener$3`): background → `mAdBlock.getDownloadResponse(true, t… | verified done |  |
| §9 | Blocked + pref `m9176(2)` → SnackBar (string 2131955524 formatted with 2131951674, action 2131952507, … | verified done |  |
| §9 | Blocked → close the SW `Prepared` download | verified done |  |
| §9 | Exception in the check task → close `Prepared` + toast | verified done |  |
| §9 | Null or NOT blocked → run the runnable (proceed) | verified done |  |
| §9 | `DownloadInfo` builder chain: `setUri`, `setReferer`, `setContentType`, `setType`, `setUserAgent`, `se… | verified done |  |
| §9 | Magnet parse: `add_torrent_params.parse_magnet_uri(url, error_code)`; success (`error.value() == 0`) →… | correctly not-built (plan-only) | Torrent deferred by owner (2026-11-30); magnet parse is Batch M plan-only, not a gap. |
| §9 | Two `showAddDialog` call sites: with SW `Prepared` (SW path) and without (normal path) | verified done |  |
| §9 | Blob/data-URI saving: `saveBlobOrDataUri(DownloadInfo, boolean, String, Prepared)`, `saveDataUri(Downl… | verified done |  |
| §9 | Blob metadata helpers: `buildBlobMetadataScript(url)`, `parseBlobMetadataResult(json)` → `BlobDownload… | verified done |  |
| §9 | System DownloadManager option: `applySystemDownloadManagerSelection(DownloadInfo, boolean)` + `configu… | verified done |  |
| §9 | `sendBroadCast(DownloadInfo)` — broadcasts the new download (download list / service picks it up) | verified done |  |
| §9 | Skip decision: `needsSpecialHandling` = URI starts `blob:` OR `data:` OR a SW `Prepared` exists → alwa… | verified done |  |
| §9 | Skip decision: otherwise per-site `WebsiteSettingsInfo` for `downloadInfo.getRefererAnyForRefresh()` →… | verified done |  |
| §9 | Skip path: if skip → `IDMDownloadListener$13` (AsyncTask on the loading-overlay subject) — direct star… | verified done |  |
| §9 | Editor: filename field + folder field with history dropdown (folder history, popup with theme drawable) | verified done |  |
| §9 | Editor: `FolderPicker` activity (type 140, requestCode 123) | verified done |  |
| §9 | Editor: folder toggle switching the folder between `prefs.m9133()` and `prefs.m9121(true)` and recompu… | verified done |  |
| §9 | Editor: "hidden" toggle (`downloadInfo.setHidden(z)`, disables the filename field + hides icons when h… | verified done |  |
| §9 | Editor: expandable section (LinearLayout visibility toggle) | verified done |  |
| §9 | Editor: "check URL" button (`i.oj7.m7061(activity, text, false)` → success/failure toasts) | verified done |  |
| §9 | Editor: paste/open action (`i.oj7.m6924`) | verified done |  |
| §9 | Editor: share/copy action (`i.oj7.m6927(activity, uri, type, contentType, refererAny, cookies, userAge… | verified done |  |
| §9 | Editor: on dismiss for torrents — if a flag is set and the torrent file exists and is not in the DB → … | correctly not-built (plan-only) | Torrent deferred by owner; same as above. |
| §9 | Editor: on cancel → `idm.internet.download.manager.a.ۦۘ¨(...)` | verified done |  |
| §9 | Editor: the start action → `idm.internet.download.manager.a.ۦۘ¢(...)` | verified done |  |
| §9 | Editor: if the dialog is for a blob → evaluate JS `window.__idm_blobs.retain(uri, token)` (retain the … | verified done |  |
| §9 | Editor: dialog shown via `view.postDelayed(..., 10 ms)` | verified done |  |
| §9 | Standalone editor: `Downloader` activity (`showAddDialog(DownloadInfo, List, String, boolean)`, `onCre… | verified done |  |
| §9 | Standalone editor: `DownloaderForSkipEditor` — the separate activity for the skip-editor path | verified done |  |
| §9 | No-silent-gate rule (hard, P0): Start → (warn dialog if mobile data + pref on) → editor (or direct sta… | verified done |  |
| §9 | Error surfacing: any exception in the hand-off → toast the message AND write the row with `DownloadSum… | verified done |  |
| §9 | Warn-before-data dialog (spec 023 B-01 fix) — KEPT (deliberate divergence from 1DM; 1DM has no such gate) | verified done |  |
| §10 | `refererAnyForRefresh` stored on the download (referer → `refererOriginal` → `referer` fallback) | verified done |  |
| §10 | Expired-link detection: HTTP 403/404/410 on resume, or a stale signed URL | verified done |  |
| §10 | "Refresh link" row action: open referer in a new tab with `DownloadInfo` attached; re-capture → editor… | PARTIAL — F-1 | HTTP refresh verified; worker-served refresh links never drain (see F-1). |
| §10 | "Link expired" row state (distinct from generic failure) | verified done |  |
| §10 | Launch-intent path: an intent carrying a `DownloadInfo` list (parcelable extra) opens one tab per item… | verified done |  |
| §10 | `LinkRefreshFlow` end-to-end wiring verified | verified done |  |
| §11 | `BOOT_COMPLETED` receiver + "smart download" pref (`idm_pref_smart_download`, default ON — resume inte… | verified done |  |
| §11 | Reconcile-on-start (re-queue interrupted downloads with same row ID + byte count) | verified done |  |
| §11 | Service `onCreate` ordering: init app → foreground setup → register receivers → load/resume routine (c… | verified done |  |
| §11 | Service lifecycle: `onStartCommand`, `onTaskRemoved`, `onTrimMemory`, `onDestroy`, `onBind` | verified done |  |
| §11 | Service command protocol (internal enum, same semantics as 1DM's intent actions): `action_auto_downloa… | verified done |  |
| §11 | `SystemDownloadCompleteReceiver` (`android.intent.action.DOWNLOAD_COMPLETE`) | verified done |  |
| §11 | Media/battery receivers: `MEDIA_MOUNTED` / `MEDIA_REMOVED` / `MEDIA_EJECT` (pause/resume downloads on … | verified done |  |
| §11 | Clipboard capture (listener `onPrimaryClipChanged` + pref, default OFF) | verified done |  |
| §11 | Cached thread pool executor + static state: `ConcurrentHashMap` of active downloads, main-thread `Hand… | verified done |  |
| §11 | Scheduler fields (exact): `alarmClock`, `downLimit`, `enabled`, `notificationDisabled`, `retryCount`, … | verified done |  |
| §11 | Scheduler behaviour: starts/stops at the set times, optionally only on Wi-Fi, with its own speed limit… | verified done |  |
| §11 | Retry model: `retries` / `maxRetries` / `retriedInSession` (retry in-session vs across sessions) + `Re… | verified done |  |
| §11 | aspsine engine library (`DownloadInfo`, `DownloadManager`, `Scheduler`, `ThreadInfo`, `db`, `core/Data… | correctly not-built | §27 decision: aspsine library NOT ported; NeoDM :core-engine stays. |

## §8. Headline counts

| § | Rows | Verified done | Partial | Correctly not-built / plan-only |
|---|---|---|---|---|
| §4 Service-worker downloads | 37 | 37 | 0 | 0 |
| §5 Media detection | 25 | 25 | 0 | 0 |
| §6 Grabber + PageResourceList | 14 | 14 | 0 | 0 |
| §7 Ad-blocker | 57 | 57 | 0 | 0 |
| §8 Popup blocking | 10 | 10 | 0 | 0 |
| §9 Download hand-off | 40 | 38 | 0 | 2 (magnet parse, torrent-dismiss — torrent plan-only) |
| §10 Expired-link refresh | 6 | 5 | 1 (§10 "Refresh link" row — F-1) | 0 |
| §11 Resume / scheduler | 13 | 12 | 0 | 1 (aspsine library — §27 decision) |
| **Total §4–§11** | **202** | **198** | **1** | **3** |

## §9. Headline verdict

**NOT zero gaps in this span.** One still-open item:

- **F-1 (P1)** — SW drain end-to-end missing on the refresh path:
  `resolveRefreshCapture` never prepares and closes any pending Prepared
  (`FulgurisBrowserHost.kt:2471, 2593-2685`); the refresh attachment sets
  `isServiceWorker = false` (`BrowserRefreshCoordinator.kt:100-113`);
  the AUTO engine validation and the manual editor both resume over HTTP.
  A worker-served refreshed link fails for worker-only content.

Plus one latent follow-up, not live today:

- **F-2 (P2)** — `onOverlayVideoPlayerDownload`
  (`FulgurisBrowserHost.kt:2831-2872`) never prepares; zero production
  callers today (§16 not hosted). Fix when the overlay player lands.

Everything else in the span is verified done in code, including all seven
of the first audit's open items (R-1–R-7) and the §9 skip-decision rule
(§3). No class-(c) miss was found.

## §10. What is NOT in this report

- No code was edited, no build/test run, no push, no CI, no SSH/VPS use
  (read-only).
- §§0–3, 12–29 are other lanes' spans; the §3 relay row is adjudicated
  only as R-2 in §2 because the task requires it.
- Test counts in this report are taken from the fix lanes' proofs
  (`proof-gap-*.md`), not re-run here; this lane verified the tests
  exist in code and the production call sites they cover.
- Beta.7 rows (I–L) and torrent (Batch M) were not audited as build
  rows, per the task; the only Beta.7-adjacent items touched are the
  R-2 residual (no per-site UI for the relay mode — Batch J) and F-2
  (overlay player not hosted).

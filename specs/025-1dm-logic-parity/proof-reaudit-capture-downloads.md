# FINAL re-audit — Spec 025 (1DM logic parity), capture & downloads (§4–§11)

Date: 2026-12-03 ~07:08–07:45 PKT. Read-only re-audit subagent (no edits,
no builds/tests, no push, no SSH/VPS). Clean-room: 1DM research notes read
for analysis only; no 1DM code/strings/assets copied anywhere in this report
beyond short identifiers needed as evidence.

## §0. Verdict up front

**NOT zero gaps.** Of the 200 checklist rows in §4–§11, **195 are verified
done, 3 are still open, 2 are not-started torrent plan-only** (owner-deferred,
not gaps). The remaining gaps are numbered R-1–R-7 in §4 below. The worst is
**R-1 (P0): the service-worker drain is still unreachable in production** —
the F-HANDOFF plumbing is fully built and verified, but no production path
can ever trigger the first `prepare`, so SW-served downloads still fall back
to plain HTTP, the exact failure mode of the original P0-1. R-2 (P1) is the
relay: transport built and wired, but bit 4 is unsettable in production, so
the §3 relay row should be partial, not done. R-4 (P1) is per-download
scheduling: engine-complete but with no entry point in the shipped UI.

## §1. Method and scope

- Span: FEATURE_MAP §4–§11 (`~/workspace/research_notes/1dm/FEATURE_MAP.md`)
  vs checklist §4–§11 (`specs/025-1dm-logic-parity/1dm-parity.md`, 200 rows:
  §4 35, §5 25, §6 14, §7 57, §8 10, §9 40, §10 6, §11 13) vs the tree
  (`~/workspace/project-neo`).
- Every row annotated `2026-12-03` (this round's fix batches) was re-verified
  in code, with file:line in the §3 table. The 2026-12-02 rows rest on the
  first audit's row-by-row verification (`proof-gap-audit.md`, 2026-12-03
  ~04:19–04:50 PKT, same tree state modulo the fix lanes), plus the
  re-audit spot-checks in §2 below. Where a row's text and the code disagree,
  the code wins and the row is marked still-open.
- Tree-state caveat: `git rev-parse HEAD` fails in this tree ("not a git
  repository"), so head `5dcac84d` could not be confirmed from git; the audit
  worked from the tree as found, which contains all landed fix batches (their
  proof files and 2026-12-03 annotations are present).
- Out-of-span note: the §3 relay checklist row (line 124) sits in §3, not
  §4–§11, so it is not in the §3 verdict table; it is adjudicated as R-2 in
  §4/§5 instead, as the task requires.

## §2. What this re-audit personally re-verified in code (file:line)

**Gap 1 (SW drain) — plumbing VERIFIED, trigger DEAD (see R-1):**
`PreparedSwDrain.kt` (adapter, `drain()` → `Prepared.writeTo`);
`FulgurisBrowserHost.kt:1918-1929` `onServiceWorkerDownloadReady` stores
`pendingSwPrepared`; `:1937-1963` `peek`/`take`/`takePendingSwPreparedFor`;
`:2226` take in `resolveDownload`; `:2449` `.setSwPrepared(PreparedSwDrain(it))`
into the `DownloadInfo` builder; `:432` editor holds the drain;
`NeoState.kt:3163, 3176` confirm carries `swPrepared` + records
`lastConfirmedSwPreparedId`; `:3297, 3339` direct start carries it;
`DownloadEngine.kt:301` `EnqueueRequest.swPrepared`;
`EngineImpl.kt:2072-2091` enqueue stores the drain in `swDrains` (no probe,
`sourceType = SERVICE_WORKER`); `:2885` worker dispatch to
`runServiceWorker`; `:6203` `runServiceWorker` drains into the `.part` with
progress polling, HTTP fallback on failure, `totalBytes` cleared on fallback;
`:2512` drain closed on row removal. Producer for
`CapturedLink.servedByServiceWorker`: `MediaSniffer.kt:575-584`
`markServedByServiceWorker` (only callers: the two onReady callbacks —
see R-1). Debug-logs flag live: `NeoLog.kt:89,96` +
`FulgurisBrowserHost.kt:3504` (`sw-bridge=`). §4 constants/probe spot-check:
`ServiceWorkerDownloadBridge.kt:294-295` (per-install UUID header/path),
`:400-404` (418 probe), `:466` (`MAX_OPEN_DOWNLOADS`), `:663-669`
(chunk caps), `:833-865` (timeout + encoded-chunk cap). `DirectContext`
download-listener close: `DirectContext.kt:149`.

**Gap 2 (cookies/headers) — VERIFIED:** listener builds the request with the
session cookie (`FulgurisDownloadListener.kt:171-195`,
`cookiesForTab` at `FulgurisBrowserHost.kt:1162-1165` reads
`CookieManager.getCookie` / incognito profile manager);
`NeoState.kt:3150-3157, 3345-3352` confirm + direct start pass
`sessionCookie` (CharArray) + `additionalHeaders` (sensitive stripped);
`EngineImpl.kt:1939-1954` moves the cookie into the credential store under a
random `browser-cookie-<uuid>` alias, stores only the alias on the row
(`:2029`, playlist `:2241`), wipes the array; headers stored as
`additionalHeadersJson`; `HeaderProfiles.kt:77-79` resolves the alias at
request time.

**Gap 4 (cosmetics) — VERIFIED LIVE end-to-end (see adjudication C):**
host `FulgurisBrowserHost.kt:305-325` constructs `FilterEngineAdBlock` with
`applyCosmetics = { pageUrl, evaluate ->
adBlock.cosmetics.applyCosmeticFilters(pageUrl, evaluate) }` and
`skipTargetWithPage` (Gap 12, `:323`); `:387` passes it into the tab;
`WebPageTab.kt:701` constructs `WebPageClient` with it;
`WebPageClient.kt:569-573` `onPageFinished` fully-loaded path, `isBlockAd`
gate, `view.evaluateJavascript(js, null)`; `FilterEngineAdBlock.kt:135-136`
delegation; `CosmeticFilters.kt:78-97` builds the `neodm-cosmetics`
`<style>` injector and evaluates it.

**Gap 5/6/7 — VERIFIED:** `MediaSniffer.kt:351` fragment guard FIRST in
`classifyKind` (`.ts`/`.m4s` → null before any extension/MIME/hint check);
`:368-379` MIME branch (`video/`/`audio/`/playlist MIME, extension-less
URLs listed); `JsBridge.kt:351-356, 410` `parseRequestHeadersJson`,
`:386-399` MIME-aware step-7 gate; `MediaSniffer.kt:422, 450`
`headers = requestHeaders` on both playlist and media paths.

**Gap 8/9/14/15/16/17/18 — VERIFIED:** Gap 8 `FulgurisBrowserHost.kt:2294`
`fetchBlobMetadata` (3 s budget, `:993`), `:2295` unsafe-extension refuse,
`DownloadHandoff.kt:238` `isSafeBlobExtension`. Gap 9 `:2286, 2387, 2502-2525`
guarded `restoreResourceListAfterDownloadConfirm`. Gap 14
`NeoState.kt:2428` gate, `EngineSettings.kt:918-920` default ON,
`SettingsScreen.kt:138` toggle. Gap 15 `MainActivity.kt:332`
`pendingRefreshDownloadIds`, `:633` `parseBatch`, `:970-996` batch branch +
single-id fallback + clears; `BrowserRefreshCoordinator.kt:161`
`openRefreshTabsForBatch`; `LinkExpiredNotifier.kt:175` `parseBatch`.
Gap 16 `:1955-1963` take-for-URL. Gap 17 listener UA + Content-Disposition
travel (`FulgurisDownloadListener.kt:171-195` → `buildDownloadInfo`
`:2430, :2440` → `NeoState.kt:3297, 3331-3339` confirm/direct start;
refresh `FulgurisBrowserHost.kt:2374-2381` `CapturedDownload` carries both →
`DownloadRefresh.kt:33-76` `buildRefreshInfo` sets both). Gap 18
`NeoState.kt:3202-3226` share/copy via `formatLinkInfo` (filename + URL +
audio leg + referrer, never cookies/auth).

**Gap 10 (Grabber tokens) — VERIFIED:** `GrabberRepository.kt:170-171,
231-232` derive on add/refresh, `:658-664` search fallback to filename,
`:673-701` `deriveResolutionFromFilename` / `deriveLanguageFromFilename`.

**Gap 3 / UX-15 (scheduler driver + both re-arms) — VERIFIED (with R-4
caveat on reachability):** `ScheduleDriver.kt:67-131`
(`onServiceStart`/`onTick`/`onNetworkChanged`/`evaluate`/`rearmAlarms`,
60 s tick); `DownloadService.kt:134` network callback, `:196` service start,
`:203` 60 s tick loop, `:216` `onStartCommand` re-trigger;
`DownloadsListViewModel.kt:70, 259-288` per-download rearm seam
(`saveSchedule`/`removeSchedule` → `rearmSchedulesBestEffort`);
`MainActivity.kt:273` injected `scheduleDriver`, `:1351-1354` queue
`SchedulerScreen.onSave` → `runCatching { scheduleDriver.rearmAlarms() }`.
Scheduler fields exact: `DownloadScheduleEntity.kt:16-37` (all 14 1DM fields
incl. `alarmClock`). Receivers: `DownloadService.kt:138-158, 296-298`
(MEDIA_* + battery-saver). Clipboard: `MainActivity.kt:295-300, 525-528`
(`clipboardCapture` pref, default OFF).

## §3. Per-row verdict table (§4–§11, 200 rows)

Row text is shortened to ~110 chars; full text is in `1dm-parity.md`.
"verified-done" on a 2026-12-02 row means: first audit verified it
row-by-row and this re-audit's spot-checks (§2) found nothing contradicting
it. Rows with specific 2026-12-03 evidence name the file:line directly.

| § | Row (short) | Verdict | Evidence |
|---|---|---|---|
| §4 | Gate: `install(WebView)` requires ALL FOUR WebView feature flags — `SERVICE_WORKER_BASIC_USAGE`, `SERVICE_W… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Install: loads asset `service_worker_download.js`; sets a `ServiceWorkerClient` on `ServiceWorkerController… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Probe header + context path scheme: `PROBE_HEADER = "X-IDM-SW-" + random UUID` (per install, no dashes); `C… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `interceptProbe(request)` (step 1 of §2): URL contains CONTEXT_PATH → serve synthetic page from `CONTEXT_PA… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `interceptProbe(request)`: any header == PROBE_HEADER → `blockedProbe()`; else null | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `blockedProbe()` = status 418, reason "Browser download probe", empty body, `Cache-Control: no-store` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Constants (exact): `CHUNK_BYTES = 32768`, `MAX_CHUNK_HEADER = 512`, `MAX_ENCODED_CHUNK = 43692`, `PREPARE_T… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `prepare(url, mime, disposition, length, callback)`: origin check (`originOf`: http/https, no userInfo, por… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `Prepared` model: id UUID, 1-slot `ArrayBlockingQueue`, `closed`/`started`/`waiting` atomics, `awaitingSequ… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `prepare` command payload: send `prepare` via `evaluateJavascript` to the command object — `{operation:"pre… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `command(prepared, op, seq)`: `evaluateJavascript("window[<commandName>]({operation, id, document, sequence… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `receive(...)`: origin + document checks; document non-empty and ≤ 128 chars | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `receive` kinds `hello`/`scope`/`gone`: `hello` sets document/origin/`controlled`, changed → `cancelDocumen… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `receive` kind `ready`: validate — URL matches, status == 200, NOT redirected, MIME matches by prefix befor… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `receive` kinds `context`/`fallback`/`error`: → close (context also: callback pending + no context owner → … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `receive` kind `chunk`: sequence == `awaitingSequence`, `waiting` CAS true→false, data ≤ 43692 chars, end-f… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Binary messages: `WEB_MESSAGE_ARRAY_BUFFER` present → chunks as ArrayBuffer — 4-byte BE header length (1–51… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `Prepared.writeTo(OutputStream, BooleanSupplier, IntConsumer)`: refuses the main thread (logs "Stream I/O o… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `Prepared.writeTo` loop: set `awaitingSequence`, `waiting=true`, post `pull`, poll queue 250 ms up to 10 s;… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `Prepared.writeTo` end: verify total == `responseLength` (if ≥ 0) and == `expectedLength` (if > 0), else `I… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `Prepared.writeTo` decode/write: Base64-decode (flag 2) — invalid → `IOException("Invalid browser download … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `DirectContext` (SW not yet controlling the document): hidden WebView (JS on, same UA as main, cacheMode 2 … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `DirectContext` WebViewClient: `onPageFinished` → bootstrap URL finished + document changed → evaluate `sco… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `DirectContext.loadDocument(originRoot)`: bootstrap URL = origin + CONTEXT_PATH + id; `CONTEXT_PAGES` store… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `DirectContext.onScope(scope)`: closed/preparing/document mismatch → return; empty scope, URL not starting … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | `destroy()`: `cancelDocument()`, remove document-start script, remove WebMessageListener | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Page-side JS `service_worker_download.js` (ours, from the logic): top window only, requires `fetch` + `Read… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Page-side JS `prepare`: ≥ 4 active or id tracked → `fallback`; URL origin must equal `location.origin` AND … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Page-side JS `scope`: find `meta[name="idm-worker-context"]`, content must == `e.id`, else `scope:""`; send… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Page-side JS `pull`: entry/reader/busy/sequence checks; `busy=true`; loop: read; done → `chunk {sequence++,… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Page-side JS command object: non-writable/non-configurable, dispatches `prepare`/`scope`/`pull`/`release`, … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §4 | Failure behaviour (must match): any validation failure → close the prepared download and fall back (never a… | STILL OPEN (partial) | Row itself still partial; SW drain IOException is swallowed into the HTTP fallback, never named in errorReason — see R-7 |
| §4 | `Prepared` download → `DownloadInfo` source for the engine (editor shows it like any other download, SW fla… | STILL OPEN — R-1 | Plumbing verified (PreparedSwDrain.kt; EngineImpl.kt:2072-2091, 2885, 6203) but the trigger is dead: no production prepare for a first download — see R-1 |
| §4 | Pending SW Prepared: take-for-URL — a Prepared for a different URL is left pending for its own capture (pee… | verified-done | 2026-12-03 row re-verified in code: FulgurisBrowserHost.kt:1955-1963 takePendingSwPreparedFor; :2226 take in resolveDownload |
| §4 | Debug-logs flag: SW bridge installed on current tab | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | Intercept records (§2 step 14): every non-localhost response becomes a resource record via `addResource`, s… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | Per-tab `ResourceList` (Room-backed for Grabber, in-memory for sheet) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `handleM3u8Url` gate (a): `responseURL` non-empty AND per-site media capture enabled AND NOT a DDOS-check q… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `handleM3u8Url` non-GET (b): if "temp disable capture for non-GET" is on and method non-empty → only GET pr… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `handleM3u8Url` small-JSON (c): MIME `text/html` / `text/plain` / `application/json` AND body is "small JSO… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `handleM3u8Url` URL resolution (d): resolve URL absolute, lowercase, strip query for extension checks | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `handleM3u8Url` JSON scan (e): `captureUrlsFromSmallJsonResponse(resolvedUrl, topDocUrl, body, headers, isA… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `handleM3u8Url` playlist decision (f): body null OR flag OR body ≤ 10 chars OR URL ends `.m3u8`/`.mpd` OR p… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `handleM3u8Url` downloadable path (g): method empty or GET AND downloadable-URL check AND NOT skip flags — … | verified-done | 2026-12-03 row re-verified in code: MediaSniffer.kt:351 fragment guard FIRST; JsBridge.kt:386-399 MIME-aware step-7 gate |
| §5 | Content-length parsed from the header with fallback to the last segment of `Content-Range` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | Errors never crash the capture (try/catch per call, `printStackTrace`) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `Connect` task (service executor): probes the URL (HEAD/GET with the captured headers) and adds it to the c… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `Extract` task (service executor): parses a non-playlist body for links | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `grabDownloadLink(urls, ints, ...)` / `grabDownloadLinkSM(...)` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `getGenericVideoLink(url, ..., AtomicInteger)` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `getHttpUrlsFromSmallJsonResponse(json)` → Set; `getExtensions(url)` → regex | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `isUrlCaptured(url)` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `closeBlobStream(id)` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `getAdditionalHeadersMapFromJavascriptJsonHeaders(json)` | verified-done | 2026-12-03 row re-verified in code: JsBridge.kt:351-356, :410 parseRequestHeadersJson; MediaSniffer.kt:422, 450 headers set on both paths |
| §5 | `executeOnService(ICancelable[, boolean, boolean])` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | `handleBannerClick(bannerJson)` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | Per-site sniffer: `getCaptureResources()`, `getCacheIFrameUrlsEnabled()` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | Per-site sniffer: `getAdditionalContentTypesInSniffer()`, `getAdditionalFileExtensionsInSniffer()`, `getAdd… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | Per-site sniffer: `getAdditionalResourceSniffing()`, `getAdditionalResourceContentTypes()`, `getAdditionalR… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §5 | Media sheet fed by all three inputs (HLS/DASH/XHR/SW media appear) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | Per-tab resource list (`List` + `resourceListLast` snapshot; `addResource` if it has an `fr5` rule context … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | `GrabberRepository` over the per-tab `ResourceList` with `GrabberFilterInfo` (min/max duration, min/max siz… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | `GrabberTask` + per-priority executor services (`getExecutorService(int)` synchronized) + `finishGrabIfIdle… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | `getProviderLinkType` + `getUrlLevelBasedOnLevel` + `isValidContentType(int, String)` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | Sort menu mapping (`getSortIdFromMenuId` / `getSortMenuIdFromId`) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | Filename search with regex + resolution/language tokens | verified-done | 2026-12-03 row re-verified in code: GrabberRepository.kt:170-171, 231-232 derive fns; :658-664 search fallback; :673-701 deriveResolution/deriveLanguageFromFilename |
| §6 | Multi-select + select-all | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | Adapter methods (`add`/`addAll`/`getExistingIndex`/`getRealValues`/`getSelectedItems`/`hasLinksForExport`/`… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | "Refresh links" button (re-runs the capture for the current page) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | Export selected (copy links) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | Per-item Download (→ §9) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | Grabber screen (OUR Compose): list, multi-select, select-all, sort menu, filename search, size/duration fil… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | PageResourceList ("all resources" plain list) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §6 | Snapshot restore after download confirm (`restoreResourceListFromLastAfterDownloadConfirm`) so the entry is… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `AdBlock` facade (tag `1DMAdBlock`, `BLOCKED_DOMAINS_LIST_FILE_NAME = "hosts.txt"`) → `Delegate` singleton … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Page-state cache: max 4 states per tab, 64 tabs, LRU `LinkedHashMap` (access-order), `pageStateVersion` atomic | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Generation counters: `baseEngineLoadGeneration` / `completedBaseEngineLoadGeneration`, `manualEngineLoadGen… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `badFilters` set + `manualFiltersExecutor` (single thread) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Filter compiler: parse the text lists into OUR OWN binary format (same idea — a compiled binary with file l… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Engine internals note: `i.j12`/`i.et6` (filter-engine internals) read as smali only — implement from observ… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Request decision API: `getNetworkResponse` (4 overloads) with 1DM's exact signature shape — `getNetworkResp… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `getAjaxResponse` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `getDownloadResponse` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `getLoadUrlResponse` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `getCosmeticsFilters` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `isBlockAd` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `getUrlSkipTarget` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `addWhiteList` / `removeWhiteList` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `addBadFilterToManualEngine` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `addDomainToManualEngineHosts` / `removeDomainFromManualEngineHosts` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `addFilterToTempEngine` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `clearPageState` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `getCompletedCosmeticEngineLoadVersion` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 1: 1DM filters — `https://www.apps2sd.info/idm/filters.txt` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 2: EasyList — `https://easylist.to/easylist/easylist.txt` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 3: uBlock filters — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filter… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 4: AdGuard Base filter — `https://filters.adtidy.org/extension/ublock/filters/2_without_easylist.… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 5: EasyPrivacy — `https://easylist.to/easylist/easyprivacy.txt` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 6: Peter Lowe's list — `https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 7: AakList — `https://raw.githubusercontent.com/reek/anti-adblock-killer/master/anti-adblock-kill… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 8: Adblock Warning Removal List — `https://easylist-downloads.adblockplus.org/antiadblockfilters.… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 9: uBlock Unbreak — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/unbrea… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 10: AdGuard Mobile Ads — `https://filters.adtidy.org/extension/ublock/filters/11.txt` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 11: uBlock Badware — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/badwa… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 12: uBlock Privacy — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/priva… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 13: uBlock Resource abuse — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filter… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 14: Online Malicious URL Blocklist — `https://malware-filter.gitlab.io/malware-filter/urlhaus-fil… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 15: AdGuard Annoyances — `https://filters.adtidy.org/extension/ublock/filters/14.txt` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 16: Fanboy's Annoyance List — `https://secure.fanboy.co.nz/fanboy-annoyance.txt` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 17: uBlock Annoyances — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/an… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 18: Easylist Cookie List — `https://secure.fanboy.co.nz/fanboy-cookiemonster.txt` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 19: OISD Abp Full — `https://abp.oisd.nl` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Seed list 20: FFAdblock — `https://raw.githubusercontent.com/bogachenko/fuckfuckadblock/master/fuckfuckadbl… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | List store: Room/SQLite table with exactly 1DM's columns (`uuid`, `enabled`, `name`, `source_type`, `source… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Migration (`i.hv6`): updates source URLs for legacy UUIDs — UUID21 → AdGuard Windows 13.txt, UUID23 → AdGua… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Loadurl / URL-skip rule as a first-class rule type (main-frame only): `getLoadUrlResponse(...)` / `getUrlSk… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Cosmetic filters: versioned cache, async resolution per page, cached by (URL, engine version), applied via … | verified-done | 2026-12-03 row re-verified in code: WebPageClient.kt:569-573 onPageFinished + isBlockAd gate; host FulgurisBrowserHost.kt:325 applyCosmetics; FilterEngineAdBlock.kt:136; CosmeticFilters.kt:94-97 |
| §7 | Cosmetic methods: `resolveCosmeticFiltersInfoAsync(url, callback)`, `applyCosmeticFilters(webView, url)`, `… | verified-done | 2026-12-03 row re-verified in code: Same chain as above; applyCosmeticFilters has a production caller (WebPageClient.kt:570) |
| §7 | AdGuard scriptlet catalog (PUBLIC resources, not APK copies — same public AdGuard filter resources 1DM bund… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `click2load.html` (click-to-load placeholder) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `noop.*` stubs (`noop.js`, `noop.txt`, `noop.css`, `noop.html`, `noop-0.1s.mp3`, `noop-0.5s.mp3`, `noop-1s.… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Catalog model `WebResource$CatalogResource` (fields `kind`, `name`, `dialect`, `functionName`, `scriptlet`,… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Blocking responses: blocked + own response → return it; main-frame → block-page HTML (`getAdBlockMainRespon… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | `notifyAndReturnBlockingResponse(webView, rule, response)` — response = `i.m70("noopframe")` for subdocumen… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Blocked main-frame → block page with the rule name and an "allow once / whitelist site" action | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Blocked subdocument → no per-item toast (too noisy) but a counter in the site-info panel ("N blocked on thi… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Rule name/ID must be shown — never a bare "blocked" | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Manual engine = user-edited hosts/rules; temp engine = session-only rules; `hosts.txt` = blocked-domains li… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Per-site state via `isBlockAd(pageUrl)` on every request | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Settings → Ad-blocker screens (OUR Compose, same function as 1DM's 8 activities: `AdblockerSourceManagement… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §7 | Existing hostname list (`neodm-blocklist.txt`, ~45 hosts) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | JS layer (§3.4): `POPUP_OVERRIDE` document-start script wraps `window.open` AND `frame`/`iframe` contentWin… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | Native `onCreateWindow` step (a): `PasswordAutofillManager.onExternalBrowsingContextRequested(webView)` FIRST | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | Native `onCreateWindow` step (b): `takePopupInfo()` from the `EWebView` (the token recorded by the script) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | Native `onCreateWindow` step (c): if `getJavascriptBooleanData(LightningView.DISABLE_NEW_WINDOW)` is true →… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | Native `onCreateWindow` step (d): else `continuePopupWindow(webView, z2, message, popupInfo)` → `UIControll… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | One-shot `DISABLE_NEW_WINDOW` flag (set it when the user/site policy says no popups, clear it after the dec… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | `onCloseWindow` → `mUIController.onCloseWindow(mLightningView)` (close the popup tab) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | Per-site `popupHandling` (allow / block / ask) + global default BLOCK | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | Per-site `getOpenNewWindow()` + global pref | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §8 | Blocked-popup notice (banner/chip in `BrowserScreen`: "Popup blocked — [allow once] [always allow for this … | STILL OPEN — R-3 | NeoDmApp.kt:118-124 still delay(8000)+dismiss; single-slot pendingBlockedPopup FulgurisBrowserHost.kt:501 — §8 row text is false |
| §9 | Entry — full form `(url, userAgent, contentDisposition, mimeType, referer, contentLength, ...)` — the `Down… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Entry — overlay-player form `onDownloadStartOverlayVideoPlayer(url, userAgent, mime, filename)`: full form … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Entry — magnet form `onMagnetDownloadStart(url, ...)`: magnet URIs → full form, overlay `false`, userAgent … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Blob URLs: normalized URL starts `blob:` → `evaluateBlobMetadata(url, callback)` first (evaluates JS agains… | verified-done | 2026-12-03 row re-verified in code: FulgurisBrowserHost.kt:2294 fetchBlobMetadata (3 s budget, :993), :2295 unsafe-extension refuse; DownloadHandoff.kt:238 |
| §9 | All entry paths try/catch → toast the error message | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Ad-block download check: `onDownloadStartResolved` gets `downloadInfo` from `mLightningView.getDownloadInfo… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Pre-vetted path: a `DownloadInfo` already exists on the view → create an `i.m70` resource with a download-f… | verified-done | 2026-12-03 row re-verified in code: FulgurisBrowserHost.kt:2286, 2502-2525 restoreResourceListAfterDownloadConfirm (guarded) |
| §9 | Ad-block check AsyncTask (`IDMDownloadListener$3`): background → `mAdBlock.getDownloadResponse(true, tabId,… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Blocked + pref `m9176(2)` → SnackBar (string 2131955524 formatted with 2131951674, action 2131952507, 3000 … | verified-done | 2026-12-03 row re-verified in code: NeoState.kt:2428 gate; EngineSettings.kt:918-920 default ON; SettingsScreen.kt:138 toggle |
| §9 | Blocked → close the SW `Prepared` download | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Exception in the check task → close `Prepared` + toast | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Null or NOT blocked → run the runnable (proceed) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | `DownloadInfo` builder chain: `setUri`, `setReferer`, `setContentType`, `setType`, `setUserAgent`, `setLeng… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Magnet parse: `add_torrent_params.parse_magnet_uri(url, error_code)`; success (`error.value() == 0`) → `get… | NOT STARTED (torrent plan-only) | Owner-deferred torrent; not a gap |
| §9 | Two `showAddDialog` call sites: with SW `Prepared` (SW path) and without (normal path) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Blob/data-URI saving: `saveBlobOrDataUri(DownloadInfo, boolean, String, Prepared)`, `saveDataUri(DownloadIn… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Blob metadata helpers: `buildBlobMetadataScript(url)`, `parseBlobMetadataResult(json)` → `BlobDownloadMetad… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | System DownloadManager option: `applySystemDownloadManagerSelection(DownloadInfo, boolean)` + `configureSys… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | `sendBroadCast(DownloadInfo)` — broadcasts the new download (download list / service picks it up) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Skip decision: `needsSpecialHandling` = URI starts `blob:` OR `data:` OR a SW `Prepared` exists → always th… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Skip decision: otherwise per-site `WebsiteSettingsInfo` for `downloadInfo.getRefererAnyForRefresh()` → `get… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Skip path: if skip → `IDMDownloadListener$13` (AsyncTask on the loading-overlay subject) — direct start, no… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: filename field + folder field with history dropdown (folder history, popup with theme drawable) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: `FolderPicker` activity (type 140, requestCode 123) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: folder toggle switching the folder between `prefs.m9133()` and `prefs.m9121(true)` and recomputing … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: "hidden" toggle (`downloadInfo.setHidden(z)`, disables the filename field + hides icons when hidden) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: expandable section (LinearLayout visibility toggle) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: "check URL" button (`i.oj7.m7061(activity, text, false)` → success/failure toasts) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: paste/open action (`i.oj7.m6924`) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: share/copy action (`i.oj7.m6927(activity, uri, type, contentType, refererAny, cookies, userAgent, a… | verified-done | 2026-12-03 row re-verified in code: NeoState.kt:3202-3226 shareEditorLink/copyEditorLink via DownloadHandoff.formatLinkInfo (no cookies/auth) |
| §9 | Editor: on dismiss for torrents — if a flag is set and the torrent file exists and is not in the DB → delet… | NOT STARTED (torrent plan-only) | Owner-deferred torrent; not a gap |
| §9 | Editor: on cancel → `idm.internet.download.manager.a.ۦۘ¨(...)` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: the start action → `idm.internet.download.manager.a.ۦۘ¢(...)` | verified-done | 2026-12-03 row re-verified in code: NeoState.kt:3131-3176 confirm + :3339 direct start: captured UA + Content-Disposition + session cookie + headers + SW drain |
| §9 | Editor: if the dialog is for a blob → evaluate JS `window.__idm_blobs.retain(uri, token)` (retain the blob … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Editor: dialog shown via `view.postDelayed(..., 10 ms)` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Standalone editor: `Downloader` activity (`showAddDialog(DownloadInfo, List, String, boolean)`, `onCreate`/… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Standalone editor: `DownloaderForSkipEditor` — the separate activity for the skip-editor path | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | No-silent-gate rule (hard, P0): Start → (warn dialog if mobile data + pref on) → editor (or direct start if… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Error surfacing: any exception in the hand-off → toast the message AND write the row with `DownloadSummary.… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §9 | Warn-before-data dialog (spec 023 B-01 fix) — KEPT (deliberate divergence from 1DM; 1DM has no such gate) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §10 | `refererAnyForRefresh` stored on the download (referer → `refererOriginal` → `referer` fallback) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §10 | Expired-link detection: HTTP 403/404/410 on resume, or a stale signed URL | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §10 | "Refresh link" row action: open referer in a new tab with `DownloadInfo` attached; re-capture → editor pre-… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §10 | "Link expired" row state (distinct from generic failure) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §10 | Launch-intent path: an intent carrying a `DownloadInfo` list (parcelable extra) opens one tab per item at p… | verified-done | 2026-12-03 row re-verified in code: MainActivity.kt:332, 633, 970-996 hook; BrowserRefreshCoordinator.kt:161 openRefreshTabsForBatch; LinkExpiredNotifier.kt:175 parseBatch |
| §10 | `LinkRefreshFlow` end-to-end wiring verified | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | `BOOT_COMPLETED` receiver + "smart download" pref (`idm_pref_smart_download`, default ON — resume interrupt… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Reconcile-on-start (re-queue interrupted downloads with same row ID + byte count) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Service `onCreate` ordering: init app → foreground setup → register receivers → load/resume routine (create… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Service lifecycle: `onStartCommand`, `onTaskRemoved`, `onTrimMemory`, `onDestroy`, `onBind` | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Service command protocol (internal enum, same semantics as 1DM's intent actions): `action_auto_download`, `… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | `SystemDownloadCompleteReceiver` (`android.intent.action.DOWNLOAD_COMPLETE`) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Media/battery receivers: `MEDIA_MOUNTED` / `MEDIA_REMOVED` / `MEDIA_EJECT` (pause/resume downloads on the r… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Clipboard capture (listener `onPrimaryClipChanged` + pref, default OFF) | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Cached thread pool executor + static state: `ConcurrentHashMap` of active downloads, main-thread `Handler`,… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Scheduler fields (exact): `alarmClock`, `downLimit`, `enabled`, `notificationDisabled`, `retryCount`, `ring… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Scheduler behaviour: starts/stops at the set times, optionally only on Wi-Fi, with its own speed limit and … | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | Retry model: `retries` / `maxRetries` / `retriedInSession` (retry in-session vs across sessions) + `Resume`… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |
| §11 | aspsine engine library (`DownloadInfo`, `DownloadManager`, `Scheduler`, `ThreadInfo`, `db`, `core/DataUsage… | verified-done | First audit row-by-row verification (proof-gap-audit.md); re-audit spot-checks in §2 |

## §4. Remaining gaps (numbered)

### R-1 — P0 — SW drain trigger is dead: no production path can prepare a first SW download (class (a): claimed done, dead in production)

**1DM evidence:** FEATURE_MAP §4 — `prepare(url, …)` creates the `Prepared`
and the page-side `prepare` fetches through the worker; §9.1 — the SW
`Prepared` is the download source when one exists. The whole point of Gap 1's
fix was that worker-only bytes must drain, not fetch over HTTP.

**The deadlock (all verified in code):**

1. The ONLY production caller of `bridge.prepare` via the sniffer is
   `FulgurisBrowserHost.prepareServiceWorkerDownload`
   (`FulgurisBrowserHost.kt:1970-1974`) → `MediaSniffer.prepareServiceWorkerDownload`
   (`MediaSniffer.kt:586-615`) → `bridge.prepare` (`:603`). Its only
   production caller is `GrabberScreen.downloadGrabberFile`
   (`GrabberScreen.kt:752-753`), gated on `link.servedByServiceWorker`.
2. The ONLY production writers of `servedByServiceWorker = true` are
   `MediaSniffer.markServedByServiceWorker` (`MediaSniffer.kt:575-584`),
   called only from `FulgurisBrowserHost.onServiceWorkerDownloadReady`
   (`:1925`) and from the `prepareServiceWorkerDownload` onReady wrapper
   (`MediaSniffer.kt:609`) — both fire only AFTER a prepare succeeds.
3. `resolveDownload` (`FulgurisBrowserHost.kt:2217-2226`) only TAKES a pending
   Prepared (`takePendingSwPreparedFor`); it never prepares. The media-sheet
   path (`NeoState.openDownloadEditorForLink`, `NeoState.kt:3012`) never
   prepares either — the editor target is built with `swPrepared = null`.
4. `DirectContext` is reachable only through `bridge.prepare`
   (`ServiceWorkerDownloadBridge.kt:458-501`), so it cannot seed the first
   prepare either.

So the flag is false for every fresh link and can only become true after a
prepare that requires it to already be true. `pendingSwPrepared` is therefore
always null in production, and the fully-built drain chain (§2) never runs:
SW-served downloads still fetch the URL over plain HTTP — the original P0-1
failure mode (404 / wrong bytes for worker-only content), moved from the
plumbing to the trigger. The §4 row "`Prepared` download → `DownloadInfo`
source" must go back to open; the F-HANDOFF proof's "Gap 1 done" claim is
true of the plumbing only.

**Fix shape:** prepare on first download attempt — e.g. in `resolveDownload`
(or the media-sheet editor open), when a bridge is installed and the URL is
same-origin with the tab, kick off `prepareServiceWorkerDownload` and let the
existing pending-Prepared + take-for-URL design race the editor (a failed /
timed-out prepare falls back to the normal path, exactly as the bridge
contract specifies); or mark links SW-served from an independent signal
(e.g. intercept records whose response came through the worker). The
prepare is async with an 8 s timeout, so the hand-off must not block the
editor on it.

### R-2 — P1 — Relay activation: transport built, bit 4 unsettable in production (class (a))

**1DM evidence:** FEATURE_MAP §3.1 — `getAjaxOverrideMode(topDocUrl)`: bit 1 =
capture/log, bit 4 = relay; the relay object (`window.__idmWebResourceRelay`)
serves relay-eligible requests.

**Verified built + wired:** native `WebResourceRelay`
(`fulguris-core/.../documentstart/WebResourceRelay.kt` — fetch, redirects,
cookies, FIFO jobs, caps); `JsBridge.relayShouldRelay` / `relayRegister` /
`relayAbort` (`JsBridge.kt:518-600`); JS `window.__ndmWebResourceRelay`
with detach/restore/send/abort/fetch
(`DocumentStartScripts.kt:434-446` + relay helpers); per-tab relay
(`WebPageClient.kt:257`) bound in `bindDocumentStartBridge`; pipeline step 18
(`RequestPipeline.kt:123-132`; `WebPageClient.kt:317-355`,
`relay = { request -> webResourceRelay.serve(request) }`).

**Dead gate:** the JS creates the relay object only
`if ((mode & 4) !== 0)` (`DocumentStartScripts.kt:444-448`), and `mode` comes
from `bridge.getAjaxOverrideMode(...)` → `JsBridge.kt:193-194` →
`DomainSettings.getAjaxOverrideMode`, which returns constant `1`
(`DomainSettings.kt:89`); `1 & 4 == 0`, so the object never exists in
production. There is no setter, no per-site field, no UI, and the
`DomainSettings` KDoc documents only values 0/1/2 — no relay value exists in
the mode model at all. Checklist §3 row 124 ("the relay path runs when bit 4
is set") is true as a conditional and false as a shipped capability; it
should be **partial**, not done. Needs a per-site relay bit (Batch J per-site
model) or a global toggle before the relay can ever run.

### R-3 — P2 — Gap 13 never fixed: blocked-popup notice still auto-dismisses after 8 s, single-slot transport (class (a))

**1DM evidence:** FEATURE_MAP §8 + §7.5 — the blocked-popup notice must carry
the popup's URL and "must not auto-dismiss before the user can read it".

**Code:** `NeoDmApp.kt:118-124` —
`LaunchedEffect(state.blockedPopupKey) { if (state.blockedPopupDomain != null)
{ delay(8000); state.dismissBlockedPopup() } }` — the comment itself says
"dropping it drops the held pop-up". `pendingBlockedPopup` is a single slot
(`FulgurisBrowserHost.kt:501`; set at `:1805`, consumed at `:1833-1834` and
`:2122-2136`): a second blocked popup overwrites the first's held `Message`.
The §8 checklist row claims "must not auto-dismiss … done — 2026-12-02" —
false in code. Gap 13 was in the first audit's P2 list but was assigned to no
fix batch (F-HANDOFF covered Gap 14/15 only). **Fix shape:** make the notice
persistent until the user dismisses or acts, and queue held popups (FIFO)
instead of one slot.

### R-4 — P1 — Per-download scheduling unreachable in the shipped UI (class (a))

**1DM evidence:** FEATURE_MAP §11 blueprint — "Settings → Scheduler (global)
+ per-download schedule in the editor"; scheduler fields are per-download
(`DownloadScheduleEntity.downloadId`).

**Code:** the v2 `DownloadsScreen` row menu (`DownloadsScreen.kt:171-189`,
UX-14) has 12 actions (ForceStart, Recheck, CopyFile, Move, Rename, Export,
Properties, Redownload, RedownloadOptions, RefreshLink, MoveUp/Down) — none
schedules; the file has zero `schedul` references. `DownloadsListScreen` is
superseded/unhosted (`MainActivity.kt:1098` comment) and
`DownloadsListViewModel` has no production instantiation — only the factory
definition and `DownloadsListTest.kt:397` construct it — so its
`saveSchedule`/`removeSchedule` rearm seam
(`DownloadsListViewModel.kt:70, 259-288`) is unreachable too. The only live
path is queue scheduling: hosted `SchedulerScreen` (`MainActivity.kt:1322`)
with the rearm on save (`:1354`). The engine side is complete
(`DownloadScheduleEntity.downloadId`;
`DownloadScheduleRunner.kt:71-73` handles global + per-download windows;
`ScheduleDriver` evaluates both).

**Verdict: GAP — Beta.7 work, not an intentional replacement.** No evidence
the owner chose queue-only scheduling; the §11 rows claim engine behaviour
(which is true) while the UI entry the blueprint requires is missing.
**Fix shape:** a v2 row-menu "Schedule" entry opening a per-download
schedule editor wired to the (hosted) `saveSchedule` path with the rearm seam
live.

### R-5 — P2 — Session-cookie credential aliases accumulate; never removed (class (b): leak/hygiene)

**Code:** `EngineImpl.kt:1939-1954` mints a fresh `browser-cookie-<uuid>`
alias in the credential store on every browser download that carries a
session cookie (playlist path too, `:2241`); only the alias lands on the row.
`CredentialStore.remove` exists (`core-runtime/.../CredentialRef.kt`) but has
**zero production callers** (only `CredentialStoreTest`). Row deletion
(`DownloadCommands.remove`, `automation/.../DownloadCommands.kt:282-293`)
pauses, cancels, deletes the Room row and optionally the file — never
removes the alias. No other delete/replace path does either. Consequence:
unbounded Keystore growth and session cookies outliving their downloads.
**Fix shape:** `credentialStore.remove(CredentialRef(row.cookieRef))` on row
delete (and when a refresh replaces the cookie).

### R-6 — P2 — `notifyBatch` has no direct test (test gap)

**Code:** `LinkExpiredNotifier.notifyBatch`
(`service/LinkExpiredNotifier.kt:92-118`) — REFRESHING_LINK filter, dedup key
`(id to updatedAt)`, single-vs-batch title, notification id = first id,
`canPostNotifications` gate. `LinkExpiredNotifierTest` (5 tests) covers only
`parseBatch` / intent shape; nothing posts a notification or exercises
`notifyBatch`. The `MainActivity` hook branch (`:970-996`) is likewise
untested at Activity level (honest caveat already in
`proof-gap-handoff-hook.md`). A bug here silently drops the batch
notification — the user never learns links expired.
**Fix shape:** a Robolectric test posting via a shadow `NotificationManager`
(or a seam for the post step). Related note (not a behaviour gap): the
proof-gap-handoff.md follow-up "no host-harness blob test" — blob coverage
exists at unit level (`DownloadHandoffTest`, `FulgurisBrowserHandoffTest`); a
WebView host-harness test remains unbuilt, acceptable to defer.

### R-7 — P2 — §4 "Failure behaviour" row still partial: drain-failure cause is lost (diagnostic)

**Code:** `EngineImpl.runServiceWorker` (`EngineImpl.kt:6203+`) — any drain
failure (timeout, truncation, invalid chunk, page closed) resets the part and
falls back to HTTP; the drain `IOException`'s message is never recorded on
the row. If the HTTP fallback then fails, `errorReason` names the HTTP
failure, not the SW failure. FEATURE_MAP §4 says a `writeTo` timeout/length
mismatch is an `IOException` "surfaced on the download row as the error
reason"; the fallback itself IS the specified behaviour ("close the prepared
download and fall back"), so this is not a silent-success bug — the residual
is diagnostic, and the checklist row honestly remains `partial — 2026-12-02`.
**Disposition:** close the row by documenting the fallback semantics, or log
the drain failure reason to `NeoLog` at warn level so a bug report carries it.

## §5. Adjudications (as tasked)

### A. F-HANDOFF's documented follow-ups

1. **SW drain bypasses the per-download rate limiter — CONFIRMED, verdict:
   ACCEPTABLE (documented divergence, P2, no fix required).**
   `EngineImpl.kt` (~2885, worker dispatch comment): "the drain bypasses the
   per-download rate limiter (the worker pulls chunks; the limiter only
   throttles HTTP reads)". The limiter throttles HTTP reads; a worker-paced
   stream has no HTTP read to throttle. FEATURE_MAP never states 1DM's speed
   limit applies to the SW stream, so no parity violation is established.
   Recorded as a divergence; a drain-level cap could be added later if the
   owner wants per-download caps to cover SW downloads.
2. **Per-download cookie aliases accumulate until row delete — CONFIRMED,
   verdict: GAP (R-5, P2).** `CredentialStore.remove` has zero production
   callers; row delete never removes the alias.
3. **Grabber first-tap prepare trigger still flag-gated — CONFIRMED, and
   worse than flagged: verdict: GAP, upgraded to R-1 (P0).** The "flag" is
   `servedByServiceWorker`, which no production path can set before the first
   prepare — a deadlock, not just a gate. See R-1 for the full chain.
4. **`notifyBatch` has no direct test — CONFIRMED, verdict: GAP (R-6, P2).**

### B. The relay activation question

**Verdict: transport done, activation is a remaining gap (R-2, P1).**
The transport is built AND reachable in code (native relay, JS object,
JsBridge methods, pipeline step 18 — §2/§4), but it cannot run in production
because `DomainSettings.getAjaxOverrideMode` returns constant `1` and the JS
gates the relay object on `(mode & 4)`. The checklist §3 row 124 should be
flipped back to **partial** until a per-site relay bit (or global toggle)
exists. This is not a "done with a caveat" — the feature is inert for every
user until the activation surface lands.

### C. Gap 4's `applyCosmetics` host line — is cosmetic injection actually live end-to-end?

**Verdict: YES, live end-to-end — traced page load → injection:**
`FilterEngineAdBlock` construction (`FulgurisBrowserHost.kt:305-325`,
`applyCosmetics` lambda at `:325`) → passed into the tab (`:387`) →
`WebPageTab.kt:701` constructs `WebPageClient` with that `networkAdBlock` →
`WebPageClient.onPageFinished` fully-loaded path (`:559-573`), gated on
`networkAdBlock.isBlockAd(url)`, calls
`networkAdBlock.applyCosmeticFilters(url) { js -> view.evaluateJavascript(js,
null) }` → `FilterEngineAdBlock.kt:135-136` delegates to the lambda →
`CosmeticFilters.applyCosmeticFilters` (`CosmeticFilters.kt:94-97`) builds
the hiding CSS via `cosmeticJs` and evaluates the `neodm-cosmetics`
`<style>` injector. One caveat, not a gap: injection runs once per
fully-loaded page; SPA navigations without a full `onPageFinished` re-resolve
the cache on navigation (step 15) but re-inject only on the next full load —
the same injection point 1DM uses.

### D. The v2 per-download-scheduler reachability question

**Verdict: GAP — Beta.7 work (R-4, P1), not an intentional replacement.**
Per-download scheduling is NOT reachable in the shipped UI: the v2
`DownloadsScreen` has no scheduler row action (12 row-menu actions, none
schedules; zero `schedul` refs), and `DownloadsListScreen` (the only screen
with the per-download save path) is superseded/unhosted with its ViewModel
never constructed in production. Queue scheduling via the hosted
`SchedulerScreen` (`MainActivity.kt:1322`, rearm at `:1354`) is the only live
path. The engine supports per-download schedules fully, and the §11 blueprint
requires "per-download schedule in the editor" — nothing in the record shows
the owner chose queue-only. Needs a v2 "Schedule" row-menu entry wired to a
hosted per-download save path.

### E. Class (c) — FEATURE_MAP §4–§11 logic with NO checklist row

**None found.** Every behaviour traced in §4–§11 has a row, including the
easily-missed ones: §4 Debug-logs SW flag (`NeoLog.kt:89,96`,
`FulgurisBrowserHost.kt:3504`) and `DirectContext` DownloadListener-close
(`DirectContext.kt:149`); §5 `logXHR` / `isAjaxConnectionAllowed` (rows live
in §3, Batch D); §6 `finishGrabIfIdle` / `cancelAllRequests` (GrabberTask
row); §7 page-state bounds (4/tab, 64 tabs) and the scriptlet catalog row;
§8 `onCloseWindow`; §9 two `showAddDialog` call sites and the 10 ms
`postDelayed`; §10 `refererAnyForRefresh` fallback chain; §11 thread-pool /
static-state row, `SystemDownloadCompleteReceiver`, and clipboard listener.
The gaps in this span are all class (a) — rows whose text claims done while
the code disagrees — plus one class (b) hygiene leak (R-5).

### F. Coverage-count drift — located (doc note, for the coordinator)

Actual data rows counted from `1dm-parity.md`: **543** (my span §4–§11 =
200 exactly). The coverage table's column sums to **541** while its Total
cell says **542**. Deltas, actual vs table: §3 28 vs 29 (−1); §4 35 vs 34
(+1 — the F-HANDOFF Gap 16 row was added but never counted); §14 11 vs 10
(+1 — F-TABS-CRASH added 2 rows, table counted 1 of them); §27 10 vs 9 (+1).
§28 actual 8 matches the table. The table needs those four cells + the Total
(543) corrected; this re-audit writes only its own proof file, so the fix is
left to the coordinator.

## §6. What is NOT in this report

- No code was edited, no build/test run, no push, no SSH/VPS use (read-only).
- §§0–3, 12–29 are other lanes' spans; the B4 engine plug-in (§3.1 surrogate/
  redirect factory, still open per the first audit) is outside §4–§11.
- Test counts in this report are taken from the fix lanes' proofs
  (`proof-gap-*.md`), not re-run here.


# Proof — Spec 025 download hand-off gaps (F-HANDOFF)

Date: 2026-12-03. Lane: F-HANDOFF. Tree: `~/workspace/project-neo`,
main head `5dcac84d` (1.0.0-beta.6 build 8, CI GREEN at lane start).
No push to GitHub, no CI run, no SSH/VPS in this lane.

## Re-verification first (what the crash lane had already fixed)

The crash lane HAD landed before this lane started (fail-open
intercept guard in `RequestPipeline`/`WebPageClient`, `SafeMode`
crash flag + drop-crashed-tab restore, crash-card Retry saving
state). Re-verified against the landed tree: **none of the nine
hand-off gaps below was fixed by it** — every gap was still open
exactly as the audit described it (gap table rows 1, 3, 9, 31 +
§4/§9 detail in `proof-gap-audit.md`). Nothing was rebuilt that
already existed; the only crash-lane-adjacent change is the
`onServiceWorkerDownloadReady` mark (Gap 1), which is hand-off
code, not crash code.

Two of the audit's "done" claims were premature and are corrected
by this lane (the rows now say so): row 107 (step-17 headers were
cached but never reused at enqueue), row 320 (blob metadata helpers
existed but were never evaluated), row 323 (the restore existed but
was never called).

## Gap 1 (P0) — the SW download path end-to-end dead

Root cause: `Prepared.writeTo` had zero production callers;
`servedByServiceWorker` was never set true anywhere (no producer
existed); `resolveDownload` stored only flags (`preparedId`,
`isServiceWorker`); `EnqueueRequest` had no Prepared field, so
neither `confirmDownloadEditor` nor `directStartDownload` could
pass the stream — the engine fetched the URL over plain HTTP.
`MediaSniffer.prepareServiceWorkerDownload` was only reachable from
the Grabber, gated on the never-true flag — a chicken-and-egg.

Fix — the drain is plumbed, not just the id:
- New `SwPreparedDrain` interface (`core-engine/.../DownloadEngine.kt`):
  `id`, `expectedLength`, `drain(out, isCancelled, onProgress): Long`,
  `close()` — single-use, single-start; the engine takes ownership
  at enqueue, drains once, closes it.
- `EnqueueRequest.swPrepared: SwPreparedDrain?` (equality includes
  the drain reference — never re-enqueue the same request object).
- `EngineImpl`: `swDrains` map; the SW enqueue branch runs after the
  PROBING emit and before `probeWithRetry` — no probe at all,
  `totalBytes = drain.expectedLength`, `finalUrl = url`,
  `sourceType = SERVICE_WORKER`; `startNow=false` rests PAUSED with
  the drain held, else QUEUED + `promoteQueue`. `runWorker` takes the
  drain (`swDrains.remove(id)`) before segment dispatch;
  `runServiceWorker` drains on `ioDispatcher` via `async`, polls the
  `.part` length every 200 ms and emits `Progress` through `emit`,
  checkpoints `downloadedBytes`, then `publishStep`. Pause/cancel →
  `CancellationException` rethrown for the `runWorker` finalize path;
  an `InterruptedIOException` with flags set converts the same way;
  any other drain failure → `restartDownload` + clear
  `totalBytes=null` (the publisher fails a publish whose bytes do not
  match a known total — a stale SW expected length must not survive
  the fallback) and falls through to normal HTTP dispatch.
  `cancel()` removes + closes a never-started drain.
- `MediaSniffer.markServedByServiceWorker(tabId, url)` upgrades the
  stored link (origin `SERVICE_WORKER`, flag true);
  `prepareServiceWorkerDownload` gained a `tabId` param (kept BEFORE
  `onReady` so the callback stays the trailing lambda at every call
  site) and marks on `onReady`; the host's
  `onServiceWorkerDownloadReady` also marks. The `Prepared` itself
  rides `BrowserDownloadInfo.swPrepared` (new `DownloadInfoBuilder.setSwPrepared`)
  → `DownloadEditorTarget.swPrepared` → the confirm / direct start.
- New `:app` adapter `PreparedSwDrain` (`PreparedSwDrain.kt`):
  wraps `ServiceWorkerDownloadBridge.Prepared.writeTo` (expected
  length = the bridge's `ready` length when ≥0, else the prepare
  length). The adapter is a thin pass-through — stream, timeout,
  single-start guard all stay the bridge's.
- Editor lifecycle: the host's `openEditor` holds the drain in
  `editorSwPrepared`; `onDownloadEditorClosed` closes it ONLY on a
  dismiss — a confirm records `lastConfirmedSwPreparedId` in
  `NeoState` BEFORE closing the editor, so the close must not kill a
  drain the engine now owns. `confirmDownloadEditor` was reordered
  for this (build the request → record the id → close → start);
  the blob branch keeps close-first (unchanged behaviour).
- The progress `emit` / `DROP_OLDEST` / `tryEmit` choke point was
  NOT touched (read `proof-gap-engine-progress.md` first; the drain
  emits through the existing `emit`).

Tests: `SwHandoffEngineTest` (new, 5 tests) — the drain completes
from an unreachable URL (`http://127.0.0.1:1/...`, nothing listens
on port 1: a COMPLETED row proves the bytes came from the worker,
never from HTTP; published bytes are byte-identical to the drain's),
drain failure → HTTP fallback completes via the harness,
`MediaSnifferTest` mark tests (2 new), `NeoStateDownloadEditorTest`
confirm/direct-start carry the drain (2 of the 4 new tests),
`FulgurisBrowserHandoffTest` take-for-url (see Gap 16).

Known limitation: the SW drain bypasses the per-download rate
limiter (documented in code). The Grabber first-tap prepare trigger
still gates on the flag — a listener-flow prepare trigger is a
follow-up, not one of the nine gaps.

## Gap 2 (P1) — session cookies + page headers dropped at enqueue

Root cause: `EnqueueRequest` had no headers/cookie-value field and
`cookieRef` was never set from the browser path (the old code even
documented the gap as honest: "a login-protected capture enqueues
without a session and the engine 403s"). Auth downloads 403'd into
the `LINK_EXPIRED` loop. `BrowserDownloadInfo` already carried
`cookies`, `additionalHeaders`, `userAgent`, `contentDisposition` —
`confirmDownloadEditor` / `directStartDownload` dropped them all.

Fix:
- NO raw cookie String field on `EnqueueRequest` (a data class's
  `toString()` would print it into logs). New field
  `sessionCookie: CharArray?`; the engine moves it into the
  `CredentialStore` at enqueue under a random alias
  (`"browser-cookie-" + UUID`), stores only the alias on the row
  (`cookieRef`), and wipes the array immediately after (the store
  copies the value). A caller-supplied `cookieRef` wins. No store
  wired or a store failure → the cookie is dropped, never faked.
- New field `additionalHeaders: Map<String,String>` → the row's
  `additionalHeadersJson` via `HeaderProfiles.encodeAdditionalHeaders`
  / `decodeAdditionalHeaders` (an own minimal JSON codec — no
  `org.json` on JVM tests). `HeaderProfiles.headersFor` merges the
  page headers FIRST, then the canonical Referer / User-Agent /
  Cookie / Authorization overwrite them; `Cookie` / `Cookie2` /
  `Authorization` / `Proxy-Authorization` are dropped from the stored
  map on both the write side (engine filter +
  `DownloadHandoff.stripSensitiveHeaders`) and the read side
  (`SENSITIVE_HEADER_NAMES`) — defence in depth.
- The playlist enqueue mirrors the same cookie-alias + headers
  params. `startCapture` wipes the cookie array on the two drop
  paths (roaming / daily cap) where the request never enqueues.
- `DownloadCapture.assembleCapture` passes the CD through (Gap 17);
  its grep-backed tests still forbid a cookie value in the request
  / row / log — they pass unchanged.

Tests: `SwHandoffEngineTest` cookie test — the row's `cookieRef`
is an alias (never the value), the alias resolves to the session
cookie in the store, `headersFor` yields `Cookie=<value>` + the
page header, `additionalHeadersJson` round-trips without the
credential headers, the caller's array is wiped at enqueue, the
request's `toString()` contains no cookie value, and the download
still completes. `NeoStateDownloadEditorTest` confirm/direct-start
carry the cookie + headers (stripped).

Known limitation: per-download cookie aliases accumulate — cleanup
on row delete is a follow-up, not one of the nine gaps.

## Gap 8 (P1) — blob metadata evaluation never runs

Root cause: `DownloadHandoff`'s blob-metadata functions
(`buildBlobMetadataScript`, `parseBlobMetadataResult`,
`resolveBlob*`, `isSafeBlobExtension`) had zero production callers
(tests only). A blob download showed the listener's guessed
filename / MIME / size, never the page registry's real `File`.

Fix: the host evaluates the registry FIRST, in `resolveDownload`
after the ad-block check passes (a blocked download never pays the
read):
- New pure `DownloadHandoff.unwrapJsStringResult` — decodes the
  WebView `evaluateJavascript` callback JSON string literal
  (`"{\"fileName\":...}"` → raw JSON; `"null"` / `"undefined"` /
  null → null; unquoted passes through).
- Host `fetchBlobMetadata(tab, url)` (private): the injectable
  `blobMetadataReader` seam var wins (tests set a fake reader);
  otherwise the registry script is evaluated on the tab's WebView
  with a 3 s budget (`BLOB_METADATA_TIMEOUT_MS`). Any failure — no
  WebView, no registry, a timeout, a bad result — reads as "no
  metadata" (the hand-off proceeds with the listener's values).
- `buildDownloadInfo` applies `resolveBlobFileName` /
  `resolveBlobMimeType` / `resolveBlobContentLength` (registry wins
  over the listener's guess). An unsafe extension
  (`isSafeBlobExtension` false — an installer, a script, a package)
  → toast + abort the hand-off, and the Prepared (if any) is closed
  so the stream never leaks.
- `openEditor` already retained the blob while open; unchanged.

Tests: `DownloadHandoffTest` — `unwrapJsStringResult` decoding +
round-trip through `parseBlobMetadataResult` (2 new tests; the
registry-apply path is covered by the existing `resolveBlob*`
tests). A host-harness test for the fetch itself
was NOT added: driving `resolveDownload` through the host needs
the real ad-block check to cooperate under Robolectric, and the
pure-function coverage (unwrap → parse → resolve) covers the new
logic; the seam exists for a future host test.

## Gap 9 (P1) — snapshot restore never called

Root cause: `TabResourceList.restoreFromLastAfterDownloadConfirm`
had only test callers. The download tap's main-frame navigation
cleared the list with a snapshot (`RequestPipeline` clears with a
snapshot on new main-frame navigation) and nothing ever brought
the page's resources back.

Fix — guarded, not unconditional: new
`TabResourceList.restoreAfterDownloadConfirmIfCleared(record)`
(`@Synchronized`, reentrant into the existing restore): restores
only when the snapshot is non-empty AND the current list is empty
or exactly the single download record — the state a download tap's
navigation leaves. When the page's resources are still live
(overlay / SW / refresh capture, no navigation), the list is left
alone; an unconditional restore would wipe the live list with the
previous page's snapshot. The host calls it via
`restoreResourceListAfterDownloadConfirm` after the Allowed
decision in `resolveDownload` and in `resolveRefreshCapture`, with
the record found in `resources` + `lastResources` or synthesized
(`InterceptedResource`, GET, `ResourceTypeHint.fromUrl`, not
main-frame / subdocument, not blocked).

Tests: `TabResourceListTest` (4 new) — cleared case restores,
live-list case leaves alone, no-snapshot case is a no-op,
single-download-record case restores without doubling.

## Gap 14 (P2) — blocked-download snackbar lacks pref gate

Root cause: checklist row 325 said the 3000 ms snackbar was done
in G1, but no preference gate existed; 1DM gates on pref `m9176(2)`.

Fix (in code, per the zero-gap rule — not a divergence):
`EngineSettings.showBlockedDownloadNotice` (flow + setter,
DataStore key `show_blocked_download_notice`, default true) +
`NeoState.showBlockedDownloadNotice` (default true) + the gate in
`showBlockedDownload` (off = the block is silent, no snackbar at
all) + `NeoSettingsSync` load + write-back (mirroring
`skipDownloadEditorGlobal`) + a `ToggleRow("Blocked download
notice", …)` in the Settings DOWNLOADS section (minimal
professional English, no description line, per the settings copy
rule) + the fake `EngineSettings` in `EngineTestFakes` (same
default).

Tests: `NeoStateDownloadEditorTest` — the notice shows by default,
stays silent with the pref off.

## Gap 15 (P2) — launch-intent refresh is single-item

Root cause: checklist row 366 said the single-item form was done
in G1; `MainActivity.handleExpiredLinkIntent` reads a single
`EXTRA_DOWNLOAD_ID` / `EXTRA_REFERRER_URL`, and
`LinkExpiredNotifier` posts one intent per expired download.
FEATURE_MAP §10: the launch intent can carry a `DownloadInfo`
list (parcelable extra); one tab per item at position 0 with the
DownloadInfo attached.

Fix (in owned files; `MainActivity.kt` is F-TABS-CRASH's — NOT
edited here):
- `BrowserRefreshCoordinator.openRefreshTabsForBatch(downloads)` —
  one referer tab per item at position 0, each with its own manual
  session (the hand-off opens the editor pre-filled when the capture
  arrives). A tab that could not open contributes null in its slot,
  so positions stay aligned with the input.
- `LinkExpiredNotifier`: `EXTRA_DOWNLOAD_IDS` (a `LongArray` extra)
  + companion `batchIntent(context, downloads)` (the ids array plus
  the first item's referrer/id as the legacy single extras, so the
  single reader still works) + companion `parseBatch(intent)` (the
  array when present, else the legacy single id, else empty).
  `start()` now coalesces: expiries arriving in one engine
  emission post as ONE batch notification (one tap opens a referer
  tab per expired download); a lone expiry posts the same single
  notification as before (same title, same tap extras + the ids
  array). The dedup set `(downloadId, updatedAt)` is shared, so a
  batch and its singles can never double-post. `notifyBatch` is the
  batch poster (public suspend, for a future "refresh all" caller).
- NOTE — cross-lane edit observed while working: F-TABS-CRASH
  edited `parseBatch` in this same file (replaced
  `ids.isNullOrEmpty()` with an explicit null + empty check, with a
  "cross-lane unblock" comment). Their change is behaviour-neutral
  and is left as-is; this lane did not touch it.

Tests: `BrowserRefreshCoordinatorTest` (3 new) — one tab per
download with its own manual session, positions stay aligned when
a tab cannot open, empty batch opens nothing.
`LinkExpiredNotifierTest` (new, 5 tests, Robolectric) —
batch intent carries every id + the first item as the legacy
single, `parseBatch` falls back to the single id, empty with
neither extra, single-item batch is the old single shape,
empty batch carries an empty array. `notifyBatch` itself has no
direct test (it needs a `DownloadRepository` fake; none exists in
`:app` tests) — its pieces (intent build/parse, dedup) are covered
and it is a thin composition of the already-tested single-post
shape.

### The MainActivity hook (for F-TABS-CRASH to apply — DO NOT edit MainActivity here)

Add a batch state var next to `pendingRefreshDownloadId` (~line 326):

```kotlin
/** Spec 025 §4/§9 (gap fix 2026-12-03, Gap 15): the batch — the
 *  expired-download ids a batch launch intent carries (see
 *  `LinkExpiredNotifier.parseBatch`). Null = no batch pending (a
 *  single-item tap uses `pendingRefreshDownloadId` instead). */
private var pendingRefreshDownloadIds by mutableStateOf<List<Long>?>(null)
```

In `handleExpiredLinkIntent`, after the existing single-id lines:

```kotlin
pendingRefreshDownloadIds = LinkExpiredNotifier.parseBatch(intent).takeIf { it.isNotEmpty() }
```

In the `LaunchedEffect(pendingBrowserUrl)` (~line 957), before the
existing `if (refreshId != null)` branch:

```kotlin
val refreshIds = pendingRefreshDownloadIds
if (refreshIds != null) {
    uiScope.launch {
        val rows = refreshIds.mapNotNull { id ->
            runCatching { downloadCommands.get(id) }.getOrNull()
        }
        if (rows.isNotEmpty()) {
            refreshCoordinator.openRefreshTabsForBatch(rows)
        } else {
            neoState.openUrl(url)
        }
    }
} else if (refreshId != null) {
    // ... existing single branch, unchanged ...
}
```

And clear it alongside the existing clears at the end of the effect:

```kotlin
pendingRefreshDownloadIds = null
```

## Gap 16 (P1) — `takePendingSwPrepared()` discards a Prepared for a different URL

Root cause: the unconditional clear contradicted its own KDoc —
`resolveDownload` did `takePendingSwPrepared()?.takeIf { it.url ==
request.url }`, so a Prepared for a different URL was taken and
dropped: a leaked page-side stream whose download could never
drain.

Fix: `peekPendingSwPrepared()` (peek without taking) and
`takePendingSwPreparedFor(url)` (takes only on a URL match, else
leaves it); `resolveDownload` uses take-for-URL. The old
`takePendingSwPrepared()` is kept for compatibility / test callers.

Tests: `FulgurisBrowserHandoffTest` (1 new, Robolectric, real
host) — peek sees it, a take for another URL leaves it pending,
a take for its URL takes it exactly once. No checklist row covered
this — a new row was added (see below).

## Gap 17 (P1) — editor drops UA + Content-Disposition

Root cause: `confirmDownloadEditor` used the global
`browserUserAgent` (the CURRENT tab's UA — it may have changed
since the capture); `DownloadEditorTarget` had NO `userAgent`
field; `buildDownloadInfo` never called `.setContentDisposition(...)`;
`BrowserDownloadRequest` had no `contentDisposition` field;
`FulgurisDownloadListener.doDownloadStart` received the CD from
WebView and used it only to guess the filename, then dropped it;
`resolveRefreshCapture` built `CapturedDownload` with
`contentDisposition = null`.

Fix:
- `DownloadEditorTarget.userAgent` (new) — the confirm uses
  `target.userAgent ?: browserUserAgent`; `directStartDownload`
  already used `info.userAgent` (now also blank-guarded the same
  way). `openDownloadEditorForInfo` passes it through.
- `contentDisposition: String?` on `EnqueueRequest` and on
  `BrowserDownloadRequest` (last field, default null,
  positional-safe); the listener passes the WebView CD through; the
  host's `buildDownloadInfo` sets it; `resolveRefreshCapture`
  passes `request.contentDisposition` into `CapturedDownload`
  instead of null; `DownloadCapture.assembleCapture` passes it
  through.
- Engine `applyProbeAndPlan(..., contentDisposition: String? = null)`
  filename precedence: override → probe filename (when not
  `"download"`) → CD filename via `core-network
  ContentDisposition.parseFileName` → probe fallback. The probe
  filename wins when derived (it followed redirects; the listener's
  header is pre-redirect).

Tests: `SwHandoffEngineTest` CD tests (2) — the CD names the file
when the probe found no name (via a probe override forcing
`fileName = "download"`), and the probe filename wins when
derived. `DownloadCaptureTest` — the CD travels in the assembled
request (1 new assertion on the existing full-capture test).
`NeoStateDownloadEditorTest` — the confirm / direct start carry
the captured UA + CD.

## Gap 18 (P2) — Share/Copy shares the bare URL

Root cause: `DownloadEditorDialog` Share called
`browserBridge?.shareUrl(videoUrl, name)`, Copy called
`browserBridge?.copyLink(videoUrl)` — the bare URL, despite the
dialog comment saying "share / copy the full link info".
Checklist row 346 cites 1DM share/copy with `uri, type,
contentType, refererAny, cookies, userAgent, additionalHeadersMap`.

Fix: new pure `DownloadHandoff.formatLinkInfo(fileName, url,
audioUrl, referer)` — lines: filename, URL, `Audio: …` when
present and different, `From: <referer>` when present and
different. Cookies / auth headers are deliberately EXCLUDED
(session secrets — sharing them would hand the recipient the
user's login). `NeoState.shareEditorLink()` / `copyEditorLink()`
format from `downloadEditorTarget` and call the bridge;
the dialog's Share/Copy chips call those instead. The generic
`BrowserHostBridge.shareUrl` / `copyLink` stay bare-URL (the
History screen uses them).

Tests: `DownloadHandoffTest` — `formatLinkInfo` full + dedupe
cases (2 new). `NeoStateDownloadEditorTest` — share/copy send the
4-line link info, never the cookie value.

## Verification runs (scoped, shared daemon, fresh log per run)

Shared daemon flags on every run:
`-Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`. Counts are
JUnit XML parsed with ElementTree (never regex), XML freshness
verified by mtime (all ≤ 7 s old at counting). No test was
weakened, deleted, or skipped.

| Run | Command | Result |
|---|---|---|
| 1 | `:core-engine:testDebugUnitTest --tests SwHandoffEngineTest` | 5 tests, 0 failures, 0 errors, 0 skipped (fresh XML) |
| 2 | `:feature-browser:testDebugUnitTest --tests DownloadHandoffTest, DownloadCaptureTest, MediaSnifferTest` | DownloadHandoffTest 21/0, DownloadCaptureTest 9/0, MediaSnifferTest 37/0 |
| 3 | `:fulguris-core:testDebugUnitTest --tests TabResourceListTest` | 10/0 |
| 4 | `:app:testDebugUnitTest --tests NeoStateDownloadEditorTest, BrowserRefreshCoordinatorTest, LinkExpiredNotifierTest, FulgurisBrowserHandoffTest` | NeoStateDownloadEditorTest 29/0, BrowserRefreshCoordinatorTest 11/0, LinkExpiredNotifierTest 5/0, FulgurisBrowserHandoffTest 33/0 |

New tests in this lane: 29 (5 engine + 5 hand-off + 2 sniffer +
4 resource-list + 4 editor-state + 3 coordinator + 5 notifier +
1 host-harness) + 1 new assertion (CD passthrough in
`DownloadCaptureTest`). The `:app` run also compiles the whole
app (213 tasks) — all production edits compile.

Failures caught and fixed during verification (no test touched):
- `SwHandoffEngineTest` first compile: `row.cookieRef` is the
  alias `String` itself on `DownloadEntity`, not a `CredentialRef`
  — the test now resolves via `CredentialRef(alias)`. (One
  compile-error retry loop burned 5 attempts before the log was
  read; later runs retry only on journal-lock lines.)
- `MediaSnifferTest` compile: adding `tabId` after `onReady`
  broke the trailing-lambda call sites — `tabId` was moved BEFORE
  `onReady` (callback stays the trailing lambda) and the host call
  was rewritten to trailing-lambda form.
- `:fulguris-core` first attempt failed on the Gradle journal
  lock (sibling lane) — retried once, green.

## Files changed

Production:
- `core-engine/.../DownloadEngine.kt` — `SwPreparedDrain`,
  `EnqueueRequest.swPrepared` / `sessionCookie` /
  `additionalHeaders` / `contentDisposition`.
- `core-engine/.../HeaderProfiles.kt` — page-header merge,
  sensitive-header drop, `encode/decodeAdditionalHeaders`.
- `core-engine/.../EngineImpl.kt` — SW enqueue branch, `swDrains`,
  `runServiceWorker`, session-cookie store+wipe,
  `additionalHeadersJson` filter, playlist mirror, `applyProbeAndPlan`
  CD precedence, `cancel()` drain cleanup. (Progress `emit` /
  `DROP_OLDEST` / `tryEmit` untouched.)
- `feature-browser/.../DownloadHandoff.kt` — `BrowserDownloadInfo.swPrepared`
  + builder, `unwrapJsStringResult`, `stripSensitiveHeaders`,
  `formatLinkInfo`.
- `feature-browser/.../MediaSniffer.kt` — `markServedByServiceWorker`,
  `prepareServiceWorkerDownload(..., tabId, onReady)`.
- `feature-browser/.../DownloadCapture.kt` — CD passthrough.
- `fulguris-core/.../TabResourceList.kt` — `restoreAfterDownloadConfirmIfCleared`.
- `fulguris-core/.../BrowserDownloadRequest.kt` — `contentDisposition`.
- `fulguris-core/.../FulgurisDownloadListener.kt` — CD passthrough.
- `core-data/.../EngineSettings.kt` — `showBlockedDownloadNotice`
  flow + setter + key.
- `app/.../neo/PreparedSwDrain.kt` (new) — the bridge `Prepared`
  as the engine's drain.
- `app/.../neo/FulgurisBrowserHost.kt` — peek / take-for-URL,
  `onServiceWorkerDownloadReady` mark, `prepareServiceWorkerDownload`
  tabId, blob-metadata fetch (seam + 3 s budget + unsafe-extension
  abort), `buildDownloadInfo` (metadata + CD + drain), restore call
  after Allowed + in refresh capture, refresh CD passthrough,
  editor Prepared lifecycle (`editorSwPrepared`).
- `app/.../model/NeoState.kt` — `DownloadEditorTarget.userAgent` +
  `swPrepared`, `lastConfirmedSwPreparedId`, confirm reordering +
  session carry (UA/cookie/headers/CD/drain), direct-start carry,
  `showBlockedDownloadNotice` gate, `shareEditorLink` /
  `copyEditorLink`, cookie wipe on the roaming/cap drop paths.
- `app/.../neo/NeoSettingsSync.kt` — the notice pref, both directions.
- `app/.../screens/SettingsScreen.kt` — DOWNLOADS ToggleRow.
- `app/.../screens/DownloadEditorDialog.kt` — Share/Copy chips call
  `shareEditorLink` / `copyEditorLink`.
- `app/.../neo/BrowserRefreshCoordinator.kt` — `openRefreshTabsForBatch`.
- `app/.../service/LinkExpiredNotifier.kt` — batch intent
  (`EXTRA_DOWNLOAD_IDS`, companion `batchIntent`, `parseBatch`),
  `notifyBatch`, coalesced batch posting in `start()`.

Tests:
- `core-engine/.../SwHandoffEngineTest.kt` (new, 5 tests).
- `feature-browser/.../DownloadHandoffTest.kt` (+5), `DownloadCaptureTest.kt`
  (+1 assertion), `MediaSnifferTest.kt` (+2).
- `fulguris-core/.../TabResourceListTest.kt` (+4).
- `app/.../NeoStateDownloadEditorTest.kt` (+4),
  `BrowserRefreshCoordinatorTest.kt` (+3),
  `LinkExpiredNotifierTest.kt` (new, 5),
  `FulgurisBrowserHandoffTest.kt` (+1).
- `core-engine/.../EngineTestFakes.kt` — the fake `EngineSettings`
  gains `showBlockedDownloadNotice` (same default as production).

## Checklist rows ticked (in `1dm-parity.md`)

- Row 184 (Gap 1) → done — 2026-12-03.
- Row 107 (Gap 2) → done — 2026-12-03 (corrects the premature
  2026-12-02 "done": step-17 headers were cached but never reused
  at enqueue).
- Row 320 (Gap 8) → done — 2026-12-03 (corrects the premature G1
  claim: the helpers existed but were never evaluated).
- Row 323 (Gap 9) → done — 2026-12-03 (corrects the premature G1
  claim: the restore existed but was never called).
- Row 325 (Gap 14) → done — 2026-12-03.
- Row 366 (Gap 15) → done — 2026-12-03 (batch intent + batch
  opener built; the `MainActivity` reader hook above is for
  F-TABS-CRASH to apply — the row is ticked for the built side).
- Row 346 (Gap 18) → done — 2026-12-03.
- Row 349 (Gap 17) → done — 2026-12-03.
- NEW row (Gap 16, §9, next to row 184) — the take-for-URL peek,
  no prior row covered it. §9 count 40 → 41, total 541 → 542.

## What is NOT done here (follow-ups, not gaps)

- `notifyBatch` has no direct test (no `DownloadRepository` fake
  in `:app` tests); its pieces are covered.
- No host-harness test for the blob-metadata fetch (needs the real
  ad-block check under Robolectric); the pure path is covered and
  the `blobMetadataReader` seam exists for it.
- SW drain bypasses the per-download rate limiter; per-download
  cookie aliases accumulate until row delete; the Grabber first-tap
  prepare trigger is still flag-gated. All documented in code.

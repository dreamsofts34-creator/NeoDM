# SW drain trigger deadlock (re-audit P0 R-1) — fix + proof

Date: 2026-12-03. Fix lane for NeoDM Spec 025, re-audit finding R-1
(`proof-reaudit-capture-downloads.md` §4). Clean-room: 1DM's logic
reimplemented in NeoDM's own code; no 1DM code/strings/assets copied.
No push, no CI, no SSH/VPS. Tree: `~/workspace/project-neo`.

## §1. Root cause (verified in code before fixing)

The F-HANDOFF drain plumbing works and is proven — but no production
path could ever trigger the first `prepare`, so SW-served downloads
still fetched over plain HTTP (the original P0-1 failure mode, moved
from plumbing to trigger). The deadlock, each leg re-verified:

1. The ONLY production caller of `prepareServiceWorkerDownload` was
   `GrabberScreen.downloadGrabberFile` (`GrabberScreen.kt:752-753`),
   gated on `link.servedByServiceWorker`.
2. The ONLY producers of `servedByServiceWorker = true` were
   `MediaSniffer.markServedByServiceWorker` (`MediaSniffer.kt:575-584`),
   called only from `FulgurisBrowserHost.onServiceWorkerDownloadReady`
   (`:1925`) and from the `prepareServiceWorkerDownload` onReady wrapper
   (`MediaSniffer.kt:609`) — both fire only AFTER a prepare succeeds.
3. `resolveDownload` (`FulgurisBrowserHost.kt:2217-2226`, pre-fix) only
   TOOK a pending Prepared (`takePendingSwPreparedFor`); it never
   prepared. The media-sheet/editor path (`NeoState.openDownloadEditorForLink`)
   never prepared either — the editor target was built with
   `swPrepared = null`.
4. `DirectContext` is reachable only through `bridge.prepare`, so it
   could not seed the first prepare either.

Flag false → no prepare → no onReady → flag stays false → worker-only
downloads fetch over plain HTTP forever. A second, independent hole
found while fixing: even the flag-gated Grabber prepare could never
reach the engine — the Grabber opened the editor via
`openDownloadEditorForLink`, which built the target with
`swPrepared = null`, and `pendingSwPrepared`'s only consumer was
`resolveDownload`. The Prepared would have sat pending and leaked.

## §2. The right trigger (from the bridge's own design)

The bridge knows when a worker CAN serve a URL — the page-side
`prepare` (`ServiceWorkerDownloadJs.doPrepare`) only succeeds when:

- the URL's origin equals the document's origin (`fetch` is
  `same-origin`, `u.origin !== location.origin` → `fallback`), AND
- the page has a controlling worker (`getRegistration()` must return
  a registration whose `active` IS `navigator.serviceWorker.controller`,
  else it posts `context`).

The bridge already reports exactly that state from `hello`:
`isInstalled` + `controlled` + `origin`. So the trigger predicate is
**installed + controlled + same-origin as the tab's document**
(`FulgurisBrowserHost.isWorkerServableUrl`). Deliberate bounds:

- A URL outside that set is NEVER attempted speculatively. A
  `context` answer would re-issue the prepare in a DirectContext
  (a hidden-WebView load per download), and an installed bridge
  with no worker at all would burn the whole 8 s deadline on every
  download. Those paths stay available to explicitly requested
  prepares (a link already flagged SW-served, a retry), never to
  the trigger.
- The await is bounded by the bridge's own 8 s prepare deadline
  (`PREPARE_TIMEOUT_MS` + 500 ms hop slack) and fails fast: the
  prepare adds exactly one in-flight entry, so when it closes
  without `ready` (fallback / error / the bridge's own timeout) the
  active count drops back to baseline and the trigger returns null
  immediately — a failed prepare never parks a download.
- The dialog keys all its fields on the editor target
  (`remember(target)` in `DownloadEditorDialog`), so a late-arriving
  Prepared CANNOT be attached to an open editor (it would reset the
  user's edits). The prepare therefore runs BEFORE the editor opens,
  never after.

## §3. Fix

### (b) Prepare-first at download start (the deadlock-breaker)

- `FulgurisBrowserHost.prepareSwForDownload(url, mimeType, sizeBytes)`
  (new, suspend): takes an already-pending Prepared for the URL
  first (a Grabber prepare, a retry); else, when the tab's worker can
  serve the URL, starts the prepare (stored capture preferred — true
  kind/MIME/size — else a minimal synthetic link) and awaits the
  ready callback bounded as in §2. Returns null on any non-servable
  / failed / timed-out outcome → the caller falls back to HTTP.
- `resolveDownload`: the refresh session is checked FIRST (a refresh
  capture re-probes through the engine and any Prepared is closed,
  so preparing for it would be pure waste); otherwise the hand-off
  now calls `prepareSwForDownload` instead of a bare take. The
  ad-block check is still skipped for a pre-vetted Prepared, and the
  drain still rides the `DownloadInfo` into the `EnqueueRequest`.
- `openLinkDownloadEditor` (new `BrowserHostBridge` method, host
  implementation): the Grabber / media-sheet / long-press path. The
  host prepares first, then opens the editor through the existing
  F-HANDOFF `openEditor(info)` (the editor holds the drain; a
  confirm hands it to the engine, a dismiss closes it). The info
  carries the same session the listener hand-off builds (tab UA,
  referer, session cookie, page request headers — Gap 2 / Gap 17),
  from the tab the prepare ran on (captured before the await, so a
  tab switch mid-prepare cannot misattribute the session).
- `NeoState.openDownloadEditorForLink(url, mimeType?, sizeBytes?)`:
  delegates to the bridge when present, else the plain local editor
  (tests / preview). `openDownloadEditor(media)` delegates with the
  capture's MIME/size. `GrabberScreen.downloadGrabberFile`: the
  flag-gated prepare is deleted (it could never fire, and a second
  prepare would double-prepare); the Grabber now opens the editor
  with the capture's MIME/size and the host prepares once.

### (a) Capture-time marking (the flag's semantics)

- `MediaSniffer` takes an `swServable: ((tabId, url) -> Boolean)?`
  predicate (host-supplied; null = no capture-time marking).
  `addCapturedLink` marks a first-seen link SW-servable when the
  predicate says so (same `SERVICE_WORKER` origin + flag shape as
  `markServedByServiceWorker`); the mark is sticky through merges
  and the predicate never throws into capture (a throwing predicate
  reads as "not servable").
- The host supplies `{ tabId, url -> tabId == currentTabId &&
  isWorkerServableUrl(url) }` — captures for other tabs read false
  (conservative; the download-start trigger still prepares when
  that tab is current).
- `CapturedLink.servedByServiceWorker` KDoc now says CAN serve, not
  HAS served. `markServedByServiceWorker` stays as the confirmation
  of a successful prepare.

### What did NOT change

- `EngineImpl.kt` (drain proven working), `MainActivity.kt`,
  `TabsManager.kt`, `SafeMode.kt` untouched.
- The crash-hardening lane's regions untouched:
  `FulgurisBrowserHost.onPageStarted` / `onPageFinished` SafeMode
  marker re-arm and `WebPageClient.kt` callback guards — not read
  for editing, not modified.
- The Grabber multi-select direct start (`state.startCapture`
  per request, no editor) does NOT prepare — it bypasses both the
  hand-off and the editor, so a worker-only URL there still fetches
  over HTTP. Follow-up, not this lane: it needs a prepare-per-link
  (concurrent, bounded) at enqueue time. Named here so it is not
  mistaken for fixed.

## §4. Files changed

| File | Change |
|---|---|
| `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt` | `isWorkerServableUrl`, `prepareSwForDownload`, `kindForSwPrepare`; `resolveDownload` (refresh-first, prepare-first); `openLinkDownloadEditor`; sniffer `swServable` wiring; `resolveDownload` KDoc |
| `feature-browser/src/main/java/com/dreamsofts/neodm/browser/MediaSniffer.kt` | `swServable` constructor param, capture-time marking in `addCapturedLink`, `isSwServable` helper, `markServedByServiceWorker` KDoc |
| `feature-browser/src/main/java/com/dreamsofts/neodm/browser/CapturedLink.kt` | `servedByServiceWorker` KDoc: CAN serve |
| `app/src/main/java/com/neodm/ui/model/NeoState.kt` | `BrowserHostBridge.openLinkDownloadEditor`; `openDownloadEditorForLink` delegates to the host (+ optional MIME/size); `openDownloadEditor(media)` delegates |
| `app/src/main/java/com/neodm/ui/screens/GrabberScreen.kt` | `downloadGrabberFile`: flag-gated prepare deleted; editor opens with the capture's MIME/size |
| `app/src/test/java/com/dreamsofts/neodm/neo/FulgurisBrowserHandoffTest.kt` | §R-1 regression tests (fake installed + controlled bridge on the real tab): first-download drain, direct start, HTTP fallback, fail-fast fallback, editor-open prepare, capture-time marking |
| `app/src/test/java/com/neodm/ui/model/NeoStateDownloadEditorTest.kt` | `FakeBridge.openLinkDownloadEditor`; delegation tests |
| `app/src/test/java/com/neodm/ui/model/NeoStateBrowserTest.kt` | `FakeBridge.openLinkDownloadEditor` (interface completeness) |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/MediaSnifferTest.kt` | Capture-time marking tests (mark / no-mark / survives upgrade / throwing predicate) |
| `specs/025-1dm-logic-parity/1dm-parity.md` | §4 rows (see §6) |
| `specs/025-1dm-logic-parity/proof-gap-sw-trigger.md` | This file |

## §5. Verification (test counts)

Runs (shared daemon rule: `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, scoped runs
only, counts parsed from JUnit XML with ElementTree, XML freshness
by mtime; fresh log per run):

| # | Run | Result |
|---|---|---|
| 0 | Baseline (pre-fix tree): `:app` FulgurisBrowserHandoffTest + NeoStateDownloadEditorTest, `:feature-browser` MediaSnifferTest, `:core-engine` SwHandoffEngineTest | BLOCKED — `:fulguris-core:compileDebugKotlin` fails on the crash-hardening lane's in-flight guard edits (see §7); no baseline counts obtainable from this tree state |
| 1 | Post-fix: `:feature-browser:testDebugUnitTest --tests MediaSnifferTest` (log `sw-trigger-run1-sniffer.log`) | PASS attempt 1: **46/0** (0 failures, 0 errors, 0 skipped; XML mtime-fresh) |
| 2 | Post-fix: `:app:testDebugUnitTest --tests FulgurisBrowserHandoffTest, NeoStateDownloadEditorTest, NeoStateBrowserTest` (logs `sw-trigger-run2-app.log`, `sw-trigger-run2b-app.log`, `sw-trigger-run2c-app.log`) | **PASS** (run2c, attempt 1): **FulgurisBrowserHandoffTest 39/0, NeoStateDownloadEditorTest 31/0, NeoStateBrowserTest 62/0** — 132 tests, 0 failures, 0 errors, 0 skipped (XMLs mtime-fresh). Two fix rounds inside the lane (see §5.1) |
| 3 | Post-fix: `:core-engine:testDebugUnitTest --tests SwHandoffEngineTest` (log `sw-trigger-run3-engine.log`; unchanged engine, regression guard) | PASS attempt 1: **6/0** (0 failures, 0 errors, 0 skipped; XML mtime-fresh) |

## §5.1 Fix rounds inside the lane (no test weakened, none deleted/skipped)

- Round 1: my test assigned `tab.serviceWorkerBridge` directly —
  the setter is private (`WebPageTab.kt:300`, `private set`). Fixed
  in the TEST only (reflection on the backing field, documented in
  the helper); no production seam added.
- Round 2: my "direct start carries the drain when the editor is
  skipped" test asserted a direct start for an SW download — but
  §9 specifies SW ALWAYS opens the editor (`decideSkipEditor`:
  blob / data-URI / SW always editor), so the test contradicted the
  specified design. The test was corrected to the specified
  behaviour ("sw download opens the editor even when the editor is
  skipped globally") — the drain-to-engine assertion is unchanged
  (confirm → engine receives the drain + `SERVICE_WORKER`); the
  direct-start-with-drain path stays covered at NeoState level by
  the pre-existing "direct start carries the captured session too"
  test (still green). No production code changed in either round.

New tests added (all in the runs above):

- `FulgurisBrowserHandoffTest` (+6, 33 → 39): first download of a
  worker-served URL prepares through the worker and the editor
  carries the drain (Prepared consumed by the engine: editor target
  `swPrepared.id` + `sourceType SERVICE_WORKER` on the enqueued
  request, flag never involved, no prior prepare); SW download opens
  the editor even when the editor is skipped globally; download
  without a worker falls back to HTTP with no prepare attempted;
  failed prepare falls back to HTTP well inside the 8 s deadline
  (fail-fast, real-time bound); editor opened for a link prepares
  first on first sight; capture on a worker-controlled tab marks
  the link SW-servable at capture time.
- `MediaSnifferTest` (+4; total 46/0 — the other +5 over the
  F-HANDOFF-proof 37/0 came from other lanes since): capture marks
  a servable link at capture time; leaves a non-servable link
  unmarked; mark survives an upgrade; throwing predicate never
  breaks capture.
- `NeoStateDownloadEditorTest` (+2, 29 → 31): link download with a
  bridge delegates the editor open to the host; media editor with a
  bridge delegates with the capture MIME/size.
- `NeoStateBrowserTest` (62/0, unchanged count — FakeBridge gained
  the new interface method only).
- `SwHandoffEngineTest` (6/0 — 5 at the F-HANDOFF proof + 1 from
  another lane since; untouched by this lane, green as a regression
  guard).

## §6. Checklist updates

`specs/025-1dm-logic-parity/1dm-parity.md` §4:

- Row "`Prepared` download → `DownloadInfo` source for the engine
  (editor shows it like any other download, SW flag set so the
  ad-block check is skipped (§9.1) and the blob path is not used)"
  (R-1): `done — 2026-12-03` with the trigger evidence (this proof;
  FulgurisBrowserHandoffTest 39/0, NeoStateDownloadEditorTest 31/0,
  MediaSnifferTest 46/0, SwHandoffEngineTest 6/0 — §5). The plumbing
  was F-HANDOFF's; the trigger is this lane's.
- NEW §4 row (trigger, following the Gap-16 precedent — §4 count
  35 → 36; the coverage table's §4 cell needs the same +1): "SW
  drain trigger (R-1 fix): the first download of a worker-served
  URL prepares through the bridge — `resolveDownload` + the
  editor-open path prepare first when the tab's bridge is installed
  + controlling + same-origin (bounded by the 8 s prepare deadline,
  fail-fast when the prepare closes); a failed / timed-out prepare
  falls back to plain HTTP; the flag is never the gate" —
  `done — 2026-12-03` with the test counts in §5.
- The §4 "Failure behaviour" row (R-7, partial — drain-failure
  cause lost from `errorReason`) is NOT this lane's and stays
  partial.

## §7. Blocker encountered (crash-hardening lane's in-flight tree state)

The pre-fix baseline run (2026-12-03 ~07:20 PKT) failed at
`:fulguris-core:compileDebugKotlin` — NOT in this lane's files:

- `WebPageChromeClient.kt:438`: `getVideoLoadingProgressView`
  returns `super.getVideoLoadingProgressView()` (`View?`) where
  `View` is declared.
- `WebPageClient.kt:499`: `onLoadResource` is a single-expression
  `= failOpenCallback(...)` whose inferred return is `Any`, not
  the overridden `Unit`.

Both are the crash-hardening lane's "Fail-open (re-audit R2)" guard
edits (mtimes 02:27–02:28 UTC, minutes before this lane's baseline;
unchanged at 02:34 UTC). Per the task's scope rules this lane did
NOT touch them (WebPageClient.kt's guard code is explicitly
off-limits; WebPageChromeClient.kt is not in this lane's scope).
The lane fixed both at 02:34:43 UTC (a non-null fallback View; an
explicit type argument on `onLoadResource`) and this lane's
verification runs (§5) then went green — no test counts were
claimed before the tree compiled.

## §8. Static review notes (no compiler available — see §7)

- `prepareSwForDownload` reads `currentTab()` once and uses that
  tab's bridge through the await; `openLinkDownloadEditor` captures
  the tab before the prepare so a mid-await tab switch cannot
  misattribute the session.
- The fail-fast check reads `bridge.activeCount()` (synchronized);
  the `receiveContext` close-then-reissue path holds the count
  elevated across the transition, except for a nanosecond window
  between `close()` and `prepareInContext` on another thread — a
  poll landing exactly there would return null spuriously (one
  HTTP fallback, the pre-existing behaviour). Negligible and benign.
- `resolveDownload`'s refresh-first reorder preserves the old
  behaviour (the same pending Prepared, if any, is passed to
  `resolveRefreshCapture` and closed there).
- `openDownloadEditorForLink` with a bridge present no longer sets
  the target synchronously — verified no production caller reads
  the target synchronously after calling it (Grabber, media sheet,
  long-press menus all just close their own UI first).

# SW drain trigger, multi-select residual (re-audit P0 R-1 follow-up) — fix + proof

Date: 2026-12-03. Fix lane for NeoDM Spec 025, residual named in
`proof-gap-sw-trigger.md` §3 ("What did NOT change"). Clean-room:
1DM's logic reimplemented in NeoDM's own code; no 1DM code/strings/
assets copied. No push, no CI, no SSH/VPS. Tree:
`~/workspace/project-neo`, main head 5dcac84d, version 1.0.0-beta.6
build 8.

## §1. Root cause (verified in code before fixing)

The F-SW-TRIGGER lane broke the prepare deadlock for single-link
paths (`FulgurisBrowserHost.prepareSwForDownload` +
`openLinkDownloadEditor`), but the Grabber multi-select direct start
still bypassed both the hand-off and the editor — the same P0 failure
mode (a worker-served download fetched over plain HTTP) on a
different path. Verified before fixing:

1. `GrabberScreen.kt:329-380` — the multi-link (UX-24) and
   multi-post (UX-25) dialogs build requests via
   `host.grabber.multiLinkRequests` / `multiPostRequests`
   (`GrabberRepository.kt:536` / `:574`) and hand them to
   `host.startGrabberDownloads(requests)` — no editor, no hand-off.
2. `FulgurisBrowserHost.startGrabberDownloads` (pre-fix, `:2167`)
   was a plain synchronous loop: `state.startCapture(request)` per
   request. No prepare anywhere on the path.
3. `multiLinkRequests` / `multiPostRequests` build `EnqueueRequest`
   with `swPrepared` unset (default null) and `sourceType BROWSER` —
   even a link the sniffer had marked SW-servable at capture time
   (`servedByServiceWorker`, `MediaSniffer` capture-time marking)
   arrived at the engine as a plain HTTP download.
4. The multi-select path DOES exist (it is not already routed through
   the editor): the dialogs call `state.closeGrabber()` +
   `host.startGrabberDownloads(requests)` directly, and
   `resolveDownload` / `openLinkDownloadEditor` are never invoked
   for it. A fix was required, not a no-op proof.

## §2. Fix

### (a) Prepare-per-link at enqueue time (`FulgurisBrowserHost`)

`startGrabberDownloads` now launches on `hostScope` and, per request
in order:

- calls `prepareSwForDownload(request.url, null, null)` — the same
  trigger the single-link path uses. The stored capture (found by
  URL inside `prepareSwForDownload`) supplies the true kind/MIME/
  size; the nulls are only the synthetic-link fallback. The
  capture-time `servedByServiceWorker` mark is that same servability
  recorded at capture; the LIVE predicate
  (`isWorkerServableUrl`: installed + controlling + same-origin) is
  the gate, so a stale mark never prepares and a link captured
  before the worker took control still prepares on first sight —
  exactly as the single-link trigger behaves. A non-servable link
  returns null immediately with no prepare command sent, so its
  behaviour is unchanged (plain HTTP, `BROWSER` source).
- on a Prepared, enqueues `request.copy(swPrepared =
  PreparedSwDrain(prepared), sourceType = SERVICE_WORKER)` — the
  drain rides the request into the engine exactly as
  `NeoState.directStartDownload` attaches it; on null, the request
  goes through unchanged.
- then `state.startCapture(...)` with the normal gates (roaming /
  cap / warn) untouched.

The prepares run SEQUENTIALLY, not concurrently: the
pending-Prepared slot (`pendingSwPrepared`) is single, so
concurrent prepares would clobber each other
(`onServiceWorkerDownloadReady` closes any previous un-consumed
Prepared). Each prepare is bounded by the existing 8 s prepare
deadline (`PREPARE_TIMEOUT_MS` + 500 ms hop slack, fail-fast when
the in-flight prepare closes); a failed / timed-out prepare falls
back to the plain HTTP request — never blocking or dropping the
download. Worst case for a batch is one deadline per servable link
that stays silent; a worker that answers (ready / fallback / error)
resolves each link in milliseconds, as the tests show.

### (b) A prepared drain is never leaked by the gates (`NeoState`)

A prepared request can be parked (warn / storage — the drain rides
in the held request and the engine takes it on confirm) or dropped.
A dropped request never enqueues, so its drain must be closed — a
`Prepared` holds a live page-side stream against the bridge's
`MAX_OPEN_DOWNLOADS` budget. Added, mirroring the existing Gap-2
session-cookie wipe on the same drop sites (all in the enqueue
path; no UI change):

- `startCapture` roaming drop and daily-cap drop:
  `request.swPrepared?.close()` next to the cookie wipe.
- `startCapture` warn / storage park: a displaced held request's
  drain is closed before the new request takes the single slot.
- `cancelWarnDownload` and the `onStoragePermissionResult` denial:
  the dropped held request's drain is closed before the slot is
  cleared.
- `close()` is idempotent (`Prepared.close` guards on an
  `AtomicBoolean`), so a double close is a no-op.

### What did NOT change

- `EngineImpl.kt` (progress emit), `MainActivity.kt`,
  `TabsManager.kt`, `SafeMode.kt` untouched.
- The editor-confirm flow for single links untouched
  (`openLinkDownloadEditor`, `resolveDownload`).
- The multi-select UI itself untouched (`GrabberScreen.kt` — the
  dialogs, buttons, and request building are exactly as before);
  the fix is in the enqueue path only.
- The sibling lanes' regions in `FulgurisBrowserHost.kt`
  (popup-notice/transport; the editor-skip decision around line
  2496) were not read for editing and not modified; the file was
  re-read before each edit in this lane.

## §3. Files changed

| File | Change |
|---|---|
| `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt` | `startGrabberDownloads`: `hostScope` launch, sequential per-link `prepareSwForDownload`, drain + `SERVICE_WORKER` source on the request copy on success, plain request otherwise |
| `app/src/main/java/com/neodm/ui/model/NeoState.kt` | `startCapture` (roaming/cap drops + warn/storage displace), `cancelWarnDownload`, `onStoragePermissionResult` denial: close a dropped/displaced request's `swPrepared` drain |
| `app/src/test/java/com/dreamsofts/neodm/neo/FulgurisBrowserHandoffTest.kt` | +5 tests (see §4) |
| `specs/025-1dm-logic-parity/1dm-parity.md` | §4: NEW row for the multi-select residual (36 → 37 rows; coverage-table §4 cell 36 → 37). The header line still says "§4: 34 / Total: 542" — that drift predates this lane (parent note 2026-12-03: re-audit total now 547 vs header 542); the doc lane owns the recount, not this lane |
| `specs/025-1dm-logic-parity/proof-gap-sw-multiselect.md` | This file |

## §4. Verification (test counts)

Runs (shared daemon rule: `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, scoped runs
only, counts parsed from JUnit XML with ElementTree, XML freshness
by mtime; fresh log per run):

| # | Run | Result |
|---|---|---|
| 1 | `:app:testDebugUnitTest --tests FulgurisBrowserHandoffTest` (log `sw-multiselect-run1-app.log`) | PASS, BUILD SUCCESSFUL, attempt 1: **FulgurisBrowserHandoffTest 44/0** (0 failures, 0 errors, 0 skipped; XML mtime-fresh, 7.2 s old at parse). The 3 required multi-select tests pass; the class was 39/0 at the SW-trigger proof — +3 mine, +2 from sibling lanes since |
| 2 | `:app:testDebugUnitTest --tests NeoStateDownloadEditorTest, NeoStateBrowserTest, StoragePermissionGateTest` (log `sw-multiselect-run2-app.log`) | PASS, BUILD SUCCESSFUL, attempt 1: **NeoStateDownloadEditorTest 31/0, NeoStateBrowserTest 63/0, StoragePermissionGateTest 13/0** (XMLs mtime-fresh, 2.0 s old). NeoStateBrowserTest was 62/0 at the SW-trigger proof — +1 from a sibling lane since |
| 3 | `:app:testDebugUnitTest --tests FulgurisBrowserHandoffTest` (logs `sw-multiselect-run3-app.log`, `sw-multiselect-run3b-app.log`, `sw-multiselect-run3c-app.log`) | BLOCKED at Gradle startup, 3 attempts — journal-1 lock held by sibling lanes' busy daemons (`Timeout waiting to lock journal cache ... Owner PID: 22025`, then 2 BUSY daemons in `--status`). No code ran; no counts claimed. Per the shared-daemon rule the lane waited and retried |
| 3d | Same as run 3 after a 4-minute wait (log `sw-multiselect-run3d-app.log`) | PASS, BUILD SUCCESSFUL, attempt 1: **FulgurisBrowserHandoffTest 46/0** (0 failures, 0 errors, 0 skipped; XML mtime-fresh, 5.0 s old at parse). All 5 new tests pass by name (see below) |

New tests added (all in `FulgurisBrowserHandoffTest`, all green in
run 3d):

- `multi-select direct start of a worker-servable url drains
  through the worker` — the servable link is captured first (so it
  carries the capture-time SW-servable mark) and batched with a
  cross-origin link: the worker answers `ready`, the engine's first
  capture carries `swPrepared.id == <preparedId>` with source
  `SERVICE_WORKER` and nothing stays pending; the cross-origin
  capture is plain HTTP (`swPrepared` null, source `BROWSER`).
- `multi-select non-servable link starts over plain http with no
  prepare attempted` — cross-origin link, installed bridge: no
  `"prepare"` command on the wire, one plain-HTTP capture.
- `multi-select prepare failure falls back to http` — the worker
  answers `fallback`: the download still enqueues over plain HTTP,
  well inside the 8 s deadline (real-time bound < 5000 ms).
- `dropping a prepared multi-select request closes its drain
  instead of leaking it` — warn-parked request, then
  `cancelWarnDownload()`: the recording drain's `close()` fires
  exactly once, nothing enqueues.
- `roaming drop of a prepared multi-select request closes its
  drain` — roaming drop: the drain is closed once, nothing enqueues.

No test was weakened, deleted, or skipped. The guard
(`FulgurisBrowserHandoffTest`, the neighbouring single-link
handoff tests) is run 1 / 3d above — 46/0 including the pre-existing
single-link trigger tests, still green.

## §5. Known bounds / residuals (not fixed here)

- Sequential prepares: a batch of N servable links whose worker
  stays silent could take up to ~N × 8.5 s before the last link
  enqueues (one deadline per link). A worker that answers resolves
  each link in milliseconds. Concurrent prepares are not possible
  without widening the single pending-Prepared slot — that is a
  bridge change, out of this lane's scope.
- Demo mode (null engine): `startCaptureNow` builds a fake row and
  would drop a prepared drain without closing it. The single-link
  direct-start path has the identical shape (pre-existing, not
  introduced here); production always has an engine. Not fixed.
- The checklist header counts ("§4: 34 / Total: 542") already
  disagreed with the coverage table (36) before this lane; the doc
  lane owns the recount (see §3).

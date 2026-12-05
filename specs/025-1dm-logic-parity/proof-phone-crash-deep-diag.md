# Phone crash deep diagnostics — proof

Owner order 2026-12-05 08:02 PKT: release build with deep debugging that
catches the tab-load crash (Bug A). This batch adds crash capture +
logging ONLY — no behaviour change, no UI change, no new permissions.

## Why this batch exists

Phone verdict #3 (Poco M3, Android 12 API 31, WebView 157): the app
crashes during tab loading, on EVERY tab incl. plain Google search.
The Debug-logs export the owner sent was the whole log (7 lines) — NO
crash line, NO tab-load lines at all.

Two gaps caused the empty export, both proven from the tree before
this batch:

1. **Renderer deaths never reached NeoLog.** `FulgurisLog`
   (`fulguris-core/.../utils/FulgurisLog.kt`) writes ONLY to logcat.
   The existing `onRenderProcessGone` logs (`WebPageClient.kt:1358`,
   `WebPageTab.kt:2008` — the 1DM `"WebViewCrash-$id"` /
   `"Killed but recovered"` lines) therefore never reached the NeoLog
   buffer, file, or Debug-logs export. The Audit B4 comment claiming
   "Both surface in Debug logs" was wrong for the NeoLog export.
2. **The export reads the memory buffer only.** `NeoLog.exportText()`
   exported the in-memory ring buffer (last 500 entries); `init()` did
   not replay the rotating file. After a process death the buffer is
   empty, so the next export contained only post-relaunch lines — the
   crash entry + last stage sat in the file but never reached the
   export.

Both gaps are closed by this batch (items 1 + 6 below).

## 1DM research (done first, per the owner's bug-fix rule)

`research_notes/1dm/FEATURE_MAP.md` §13 + `DECOMPILE.md` §8.2:
1DM's `LightningWebClient.onRenderProcessGone` — log tag
`"Killed but recovered"`, gone-view-not-current → silent destroy +
return true, current view → save URL/title/scroll then destroy,
`didCrash()` branch (killed + empty/`about:blank` → "Killed and
removed", else crash-dialog path with tag `"WebViewCrash-"`),
per-tab retry map, `isCrashDialogShowing` atomic guard. All of it was
already mirrored in our tree (`WebPageTab.kt:2008-2062`,
`FulgurisBrowserHost.kt:1423-1480`) EXCEPT the NeoLog capture. The
refreeze + destroy + host-notify path is untouched by this batch.

## New log lines (exact text / tag)

Log volume: one line per event, no per-frame spam. URL host only,
via `NeoLog.hostOf` — never query strings, never paths, never page
content.

### Item 1 — `onRenderProcessGone` → NeoLog CRASH lines
File: `app/.../neo/FulgurisBrowserHost.kt:1423-1481`
(`onRenderProcessGone`). Shared prefix per call: `urlHost =
NeoLog.hostOf(tab.url)`, marker stage `render-process-gone` when
`tab.renderProcessCrashed` is true, else `render-process-killed`.
Every branch also records the persistent last-stage marker (item 3).
Recovery logic byte-identical to before.

| Branch | Level / tag | Exact line |
|---|---|---|
| Background tab (sync only, no card) | I / `crash` | `render-process-gone tab=${tab.id} url=$urlHost didCrash=${tab.renderProcessCrashed} background=true` |
| Silently-removed tab (killed + no URL) | I / `crash` | `render-process-killed tab=${tab.id} url=$urlHost didCrash=${tab.renderProcessCrashed} removed-silently=true` |
| Second crash while card showing | I / `crash` | `render-process-gone tab=${tab.id} url=$urlHost didCrash=${tab.renderProcessCrashed} card-already-showing=true` |
| Crash card shown (current tab) | E / `crash` | `render-process-gone tab=${tab.id} url=$urlHost didCrash=${tab.renderProcessCrashed} retry=$retries canRetry=${canRetryAfterCrash(retries)}` |

What each proves: (a) a background renderer's death was seen and did
not yank the user; (b) the 1DM "Killed and removed" path fired rather
than a crash being swallowed; (c) a repeat crash was not
double-counted; (d) the crash-card branch, per-tab retry count, and
whether Reload was offered (threshold 3).

### Item 2 — Granular `createWebView` stage logging
Seam: `fulguris-core/.../FulgurisHost.kt:433` — new default method
`fun onTabCreateStage(tabId: Long, stage: String, urlHost: String) =
Unit` (same pattern as `onTabWebViewCreated`, `:418`).
Call sites: `fulguris-core/.../view/WebPageTab.kt:870-954`
(`createWebView()` only), via private helper `reportCreateStage`
(`:959-961`, every call `runCatching`-wrapped) + `currentUrlHost()`
(`:964-966`, host only or `"-"`). Host impl:
`FulgurisBrowserHost.kt:2117-2120` — one NeoLog line per stage plus a
marker record (item 3), marker failure never breaks the log line.

Stages, in order (fired on every `createWebView()` call site —
construction + thaw/reinit at `:530/:836/:1905/:1909`, so a post-crash
rebuild's stages are captured too):

| Stage | Exact NeoLog line (I / `browser`) |
|---|---|
| `start` | `tab-create tab=$tabId stage=start url=$urlHost` |
| `client-built` | `tab-create tab=$tabId stage=client-built url=$urlHost` |
| `profile-bound` | `tab-create tab=$tabId stage=profile-bound url=$urlHost` |
| `settings-applied` | `tab-create tab=$tabId stage=settings-applied url=$urlHost` |
| `doc-start-installed` | `tab-create tab=$tabId stage=doc-start-installed url=$urlHost` |
| `sw-bridge-installed` | `tab-create tab=$tabId stage=sw-bridge-installed url=$urlHost` |
| `created` | `tab-create tab=$tabId stage=created url=$urlHost` |

What it proves: if the app dies mid-creation, the last `tab-create`
line names the exact step (e.g. last line `settings-applied` + no
`doc-start-installed` = died inside the document-start install).

### Item 3 — Persistent "last stage" marker
New file: `app/.../logging/LastStageMarker.kt` — `object
LastStageMarker`, API `fun record(stage: String, tabId: Long, host:
String)`, `fun readLast(): String?`, `fun file(context: Context):
File`. Synchronously overwrites
`filesDir/logs/neodm-last-stage.txt` via `FileOutputStream` +
`fd.sync()` under a lock, `runCatching`-guarded, no coroutines, no
`apply()`. Works after `NeoLog.init(context)` with no extra init call
(derives the dir from new `internal fun NeoLog.logsDir()`); no-op
before init. Newlines stripped so the file stays one line. Pattern
reuses `SafeMode`'s marker-file approach (read-only, not edited).

Exact marker line format:
`yyyy-MM-dd HH:mm:ss.SSS stage=<stage> tab=<tabId> url=<host>`
— e.g. `2026-12-05 08:10:00.123 stage=page-started tab=3
url=www.google.com` (host only).

Recorded at: every `tab-create` stage (item 2), every
`onRenderProcessGone` branch (item 1). `NeoLog.clear()` leaves the
marker file alone (documented in KDoc): it records the last death /
stage, not the log content — a user tapping Clear must not erase the
one line naming where the app died.

### Item 4 — Memory snapshot at tab creation
File: `app/.../neo/FulgurisBrowserHost.kt:2092-2115`, in
`onTabWebViewCreated` after the existing sink wiring, fully
`runCatching`-guarded. Exact line (I / `browser`):
`tab-created tab=${tab.id} mem-avail-mb=${memInfo.availMem /
1_048_576} mem-total-mb=${memInfo.totalMem / 1_048_576}
webview=$webViewVersion`
(`ActivityManager.MemoryInfo` via `activityContext.getSystemService`;
WebView version via `WebViewCompat.getCurrentWebViewPackage(...)`,
same call `DebugLogsScreen` uses; `"unknown"` on failure.)
What it proves: the memory headroom + WebView build the tab was
created under — the conditions a tab-load crash needs.

### Item 5 — Low-memory callback logging
File: `app/.../NeoDMApplication.kt:87` —
`registerComponentCallbacks(MemoryCallbacks())` in `onCreate()`,
right after `CrashHandler.install()`, before `safeMode.onProcessStart()`
and before the Supervisor starts modules. New files:
`app/.../logging/MemoryCallbacks.kt` (named `ComponentCallbacks2`,
thin wrapper: pure mapper + NeoLog, every write `runCatching`-guarded,
`onConfigurationChanged` no-op) and
`app/.../logging/TrimMemoryLevels.kt` (pure `fun name(level: Int):
String`, unit-testable with no Application instance).

Exact lines (W / `memory` — new `LogTags.MEMORY = "memory"`,
`NeoLog.kt:53`, in `LogTags.ALL` at `:56` so the Debug screen's tag
chips offer it):
- `onTrimMemory level=$level ($name)` — e.g. `onTrimMemory level=10
  (TRIM_MEMORY_RUNNING_LOW)`
- `onLowMemory`

Level → name (verified against the platform `android.jar`, API 36):
5 `TRIM_MEMORY_RUNNING_MODERATE`, 10 `TRIM_MEMORY_RUNNING_LOW`, 15
`TRIM_MEMORY_RUNNING_CRITICAL`, 20 `TRIM_MEMORY_UI_HIDDEN`, 40
`TRIM_MEMORY_BACKGROUND`, 60 `TRIM_MEMORY_MODERATE`, 80
`TRIM_MEMORY_COMPLETE`, any other int `UNKNOWN($level)`.

What it proves: an LMK kill fires nothing in-process — the only
in-process trace is the trim warnings before it. Pre-existing
`DownloadService.onTrimMemory` (service-level, threshold-based) is a
different surface and was left alone.

### Item 6 — NeoLog file replay + export includes CRASH + last stage
File: `app/.../logging/NeoLog.kt`.
- `init(context)` (`:164`) and `initForTest(...)` (`:175`) both call
  new `private fun replayFromFiles()` (`:358`): reads the backup file
  first (older lines — rotation moves current there), then the current
  file; parses each `HH:mm:ss.SSS L/tag: message` line back into a
  `LogEntry`; keeps only the last `maxEntries` lines, oldest first;
  multi-line messages re-joined (a non-header line is a continuation
  of the previous entry, so a `CrashHandler` stack trace replays as
  one entry); time-of-day resolved against today, minus 24h if it
  lands in the future (midnight rollover). Missing file → nothing;
  corrupt file → only parseable lines survive; whole replay
  `runCatching`-guarded, never throws out of init.
- `exportText()` (`:233`) now emits, immediately after
  `formatHeader(info)` and before the entries (header format
  untouched): `Last stage: <marker line or "none recorded">`.
- `clear()` still deletes only `neodm-log.txt` /
  `neodm-log.1.txt` (marker survives — see item 3).

What it proves: after a relaunch the screen AND the export show the
previous session's lines — including the CRASH line `CrashHandler`
wrote before the process died. The export path itself
(`DebugLogsScreen.kt:81-82,140`, read-only) is unchanged: Copy/Save
both call the same `exportText()`.

## How to read the next export (diagnosis key)

- **Renderer crash:** tab-load lines, then an `E/crash:
  render-process-gone ... didCrash=true` line, with NO preceding
  `memory`-tag warnings. The process died in the renderer, not from
  system memory pressure.
- **LMK kill:** an escalating run of `W/memory` lines
  (`RUNNING_MODERATE` → `RUNNING_LOW` → `RUNNING_CRITICAL`, and/or
  `BACKGROUND` / `MODERATE` / `COMPLETE`, `onLowMemory`) — and then
  the log **just stops**: no crash line, no `onRenderProcessGone`,
  no clean shutdown.
- **Died mid tab creation:** the last `tab-create ... stage=X` line
  names the exact step; the `Last stage:` header line in the export
  names it even if the buffer replay missed it. The `tab-created ...
  mem-avail-mb=` line shows the headroom at creation.
- **Neither crash line nor memory warnings:** the kill came from
  elsewhere (native crash outside the renderer, watchdog, user
  force-stop) — that rules out both hypotheses.
- **Java/Kotlin crash:** `E/crash: CRASH thread=...` + full stack
  trace (CrashHandler, pre-existing) — now actually present in the
  export via the replay.

## Tests added (parent runs Gradle — subagents cannot)

- `fulguris-core/.../browser/TabCreateStageTest.kt` (2 tests, reuses
  `TabFailureFixture`): construction reports all seven stages in
  order with the tab id and host `"example.com"` only; a throwing
  stage sink still leaves a live `webView` (proves the `runCatching`
  guard). Support: `TabFailureHandlingTest.kt` `FakeHost` gained
  `createStages` recording + `onTabCreateStage` override.
- `app/.../neo/TabCrashLifecycleLogTest.kt` (7 tests, real host under
  Robolectric): background crash line (exact text, no card, exactly
  one `render-process-gone` line); killed + `about:blank` line +
  silent removal from the switcher; crash-card line at `ERROR`/`crash`
  tag with `retry=1 canRetry=true`; second crash logs
  `card-already-showing=true` and never reaches `retry=2`; opening a
  tab emits all seven `tab-create` stages + the `tab-created` line;
  direct `onTabCreateStage` and `onTabWebViewCreated` unit checks.
  No URL query strings or page content in any asserted line.
- `app/.../logging/LastStageMarkerTest.kt` (14 tests, temp dirs only):
  record → readLast round-trip (exact shape); record overwrites (only
  latest stage survives); readLast null when nothing recorded; record /
  readLast never throw before init; init replays a pre-written log file
  (incl. an `E/crash` entry); replay capped at maxEntries; backup
  replayed before current; multi-line crash stack re-joined into one
  entry; corrupt file tolerated; missing file leaves buffer empty;
  exportText contains the marker line + replayed crash lines (marker
  after the `---` header line, before entries); exportText says "none
  recorded" with no marker; clear leaves the marker alone; MEMORY tag
  exists and is in ALL.
- `app/.../logging/MemoryCallbacksTest.kt` (7 tests, plain JUnit):
  mapper covers all 7 constants + unknown ints → `UNKNOWN(level)`;
  onTrimMemory writes one WARN `memory` line with exact message;
  unknown level logs `UNKNOWN(level)`; onLowMemory writes one WARN
  `memory` line; onConfigurationChanged writes nothing; trim +
  low-memory lines reach the log file (survive into the next export).

Parent gate to run: `:app:testDebugUnitTest` scoped to
`com.dreamsofts.neodm.logging.*` + `com.dreamsofts.neodm.neo.TabCrashLifecycleLogTest`
and `:fulguris-core:testDebugUnitTest --tests "*TabCreateStageTest*"`,
then assembleDebug. One known watch item: `TabLoadLifecycleLogTest`
calls `initForTest(tempDir)` mid-test to "clear" lines — replay now
re-adds the file's earlier lines there; its assertions are
`any`/`none`-based and the replayed lines contain no `secret-token`
and no stage line for the current tab, so they should still pass —
confirm in the parent run. One small risk flagged by Lane C: the
`onConfigurationChanged` test constructs a `Configuration()` under
the plain-JVM android stub jar; stub constructors are empty no-ops,
so it should pass — if it doesn't, that single test is the one to
drop (the other six touch no Android APIs).

## Files changed (9 new/edited + 1 test-support edit)

- `fulguris-core/.../FulgurisHost.kt` — new default seam
  `onTabCreateStage` (`:433`).
- `fulguris-core/.../view/WebPageTab.kt` — 7 `reportCreateStage`
  calls in `createWebView()` + 2 private helpers (`:959-966`).
- `app/.../neo/FulgurisBrowserHost.kt` — 4 renderer-gone NeoLog
  branches (`:1444/:1454/:1472/:1478`), memory line (`:2104-2115`),
  seam impl (`:2117-2120`), `LastStageMarker` import (`:104`),
  `ActivityManager` import.
- `app/.../logging/NeoLog.kt` — `MEMORY` tag (`:53`, in `ALL`
  `:56`), replay at init (`:164/:175/:358`), `logsDir()` (`:186`),
  export `Last stage:` line (`:233`), clear decision KDoc.
- `app/.../logging/LastStageMarker.kt` — NEW (marker file API).
- `app/.../logging/MemoryCallbacks.kt` — NEW (trim callbacks).
- `app/.../logging/TrimMemoryLevels.kt` — NEW (pure level mapper).
- `app/.../NeoDMApplication.kt` — `registerComponentCallbacks`
  (`:87`), import (`:6`).
- Tests: `TabCreateStageTest.kt` (new), `TabCrashLifecycleLogTest.kt`
  (new), `LastStageMarkerTest.kt` (new), `MemoryCallbacksTest.kt`
  (new); `TabFailureHandlingTest.kt` `FakeHost` gained stage
  recording (support edit only).

Not touched: `WebPageClient.kt`, `SafeMode.kt`, `DebugLogsScreen.kt`,
`LogFileSaver.kt`, `CrashHandler.kt`, any `.maestro-sim` file, any
S01–S15 area. No behaviour change anywhere: no card/retry/delete
logic touched, no recovery behaviour changed.

## Steps for the owner after a crash (release build)

1. Reopen the app (the relaunch replays the previous session's log
   file into the buffer — the crash entry is now in the log).
2. Settings → Debug logs.
3. Tap **Save .txt** (writes `neodm-logs-<date>-<time>.txt` to
   Downloads) — or **Copy** and paste it.
4. Send the file. It now contains, in order: the device/WebView
   header, a `Last stage: ...` line naming the exact stage where the
   app died, then the full log including the `E/crash:
   render-process-gone ...` line (renderer crash) or the `W/memory`
   trim escalation (LMK kill) or the `E/crash: CRASH thread=...`
   stack trace (Java crash).

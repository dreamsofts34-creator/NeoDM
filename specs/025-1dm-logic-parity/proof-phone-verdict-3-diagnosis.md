# Phone verdict #3 — diagnosis (Bug A: tab-loading crash, Bug B: pause/resume stuck)

Date: 2026-12-04. Build: NeoDM 1.0.0-beta.6 (build 1000008), release APK md5 `5215156e7acb6966d05db9f4bc360ecf`, commit ac3715aa (all fixes through CI-fix-33). Device: owner Poco M3 (Xiaomi M2010J19CG), Android 12 (API 31), WebView 157.0.8103.50, arm64-v8a.

## Phone evidence (what the owner sent)

HealLog/Debug-logs export, 2026-12-04 12:14:03 — **the snippet WAS the entire export (7 lines total)**:

```
12:11:42.979 I/ui: NeoDM session started
12:11:43.351 I/network: Network: wifi=false cellular=true active=CELLULAR roaming=false
12:12:14.413 I/download: Added: download (FILE)
12:12:16.013 I/download: Started: (Movies4u.Foo).Operation.Kabul.2025.720p.WEB-DL.Multi.Audio.ESub.x264.mkv
12:12:45.889 I/ui: Remove requested id=1 askBeforeRemove=true
12:12:46.046 I/ui: Remove dialog shown id=1
12:12:47.266 I/ui: Remove cancelled id=1
```

Owner's words: "Ye crashing bug to abi b fix ni howa. Tab loading ma hi app crash hojati hai. Bs ek cheez theek hoi hai k download start howa. Lekin usko b pause dbaya to baad ma wo start howa hi ni atak gya."

Owner updates after the first report:
- **12:17 PKT — Bug A narrowed decisively:** the crash happens on **EVERY tab, including a plain Google search**. NOT site-specific (not Movies4u / heavy pages / video / ads / redirects). Generic tab-load path only.
- **12:18 PKT — the 7-line export is complete:** no fuller log exists to mine.

What is GOOD: download STARTS now (StatFs fix proven on the phone — the Movies4u mkv started 12:12:16). Remove dialog works (shown + cancelled, 12:12:45–47).

## Bug A — tab-loading crash (P0, still open)

The app opens fine (launch crash fixed). It crashes while a tab loads — on any tab. The export contains **no crash line and no tab-loading lines at all**. The exact throwing line is **UNPROVEN**; only a stack trace settles it (§A.4).

### A.1 Ranked candidates (generic path first)

#### A-1 (top code suspect) — `createWebView()` is entirely unguarded; NeoDM-only profile-header step has no 1DM equivalent
- **Files:** `fulguris-core/.../view/WebPageTab.kt:752` (`createWebView()`, called from the constructor at `:724` for every non-frozen tab); `fulguris-core/.../view/WebViewSettingsApplier.kt:118` (`applyBaseSettings`, no try/catch) and `:162` (`applyPreferences`, no try/catch — only the TEXT_AUTOSIZING step at `:249` is guarded); `WebPageTab.kt:2228` (`RealWebSettingsTarget.syncHeaders`) → `WebPageTab.kt:1093` (`setProfileHeader`); `fulguris-core/.../documentstart/DocumentStartScripts.kt:1400-1403` (`installStaticDocumentStartScripts`).
- **Mechanism:** `createWebView()` runs, in order and with no guard: `WebViewEx(context)` (constructor adds two JS interfaces, `WebViewEx.kt` `initNestedScrollDetection`); `initializeSettings()` → `applyBaseSettings` (~15 direct `WebSettings` setters, plain `settings?.x = value`, no `runCatching` except UA-metadata/darkening); `initializePreferences()` → `applyPreferences` steps 3–5/11 → `syncHeaders` → `WebViewCompat.getProfile(view)` + `profile.addCustomHeader(...)` / `clearCustomHeader(...)`. Any of these throwing (`IllegalStateException` / `UnsupportedOperationException` / `IllegalArgumentException` from the platform WebView — the code itself admits at `applyDarkMode` that a feature check "can lie") propagates out of the `WebPageTab` constructor and kills the process. The profile-header path is **NeoDM-only — 1DM never makes these calls** (it uses a request-headers map + `synchronize`, FEATURE_MAP §1 step 5), so it is unproven on this device/WebView. The document-start install is likewise unguarded: `WebViewCompat.addDocumentStartJavaScript(...)` with no try/catch.
- **Guard paradox (state it plainly):** most construction call sites *are* guarded and would show the 1DM §12 dialog, not kill the process — `TabsManager.initializeTabs` catches `Throwable` per tab (`TabsManager.kt:331+`), `FulgurisBrowserHost.openTab` (`:3236`) / `openTabInBackground` (`:3272`) / `showNoTabs` (`:1146`, `runCatching`) / import (`:4360`) all catch. So a creation throw kills the process only if it escapes through an unguarded caller — the verified one is `openTab`'s post-creation `tabsManager.tabChanged(...)` (`FulgurisBrowserHost.kt:3270`, outside the try block) → `TabsManager.onTabChanged` (`:1038`) → `host.setTabView` / `syncTabsToState` — or via the `newTab(tabInitializer, show)` callers not fully verified as guarded in this pass (`recoverClosedTab` `:3588`, duplicate `:3648`, refresh-tab `:3090`). **Top code suspect, but cannot be declared the cause without the stack trace.**
- **Confirming logcat:** `FATAL EXCEPTION: main … at com.dreamsofts.neodm.fulguris.view.WebPageTab.createWebView` / `…WebViewSettingsApplier.applyPreferences` / `…RealWebSettingsTarget.syncHeaders` / `androidx.webkit.WebViewCompat.getProfile` / `androidx.webkit.Profile.addCustomHeader` / `…DocumentStartScripts.installStaticDocumentStartScripts`.
- **Killing logcat:** a `FATAL EXCEPTION` whose stack does **not** pass through `createWebView`/`applyPreferences`/`syncHeaders`, or a crash with **no** `FATAL EXCEPTION` at all (→ A-2).

#### A-2 — Native WebView/renderer crash or low-memory kill (no Kotlin stack at all)
- **Mechanism:** a crash in `libwebviewchromium.so` (renderer SIGSEGV, `Fatal signal 11`) or the LMK killing the process on a low-RAM Poco M3. Nothing in Kotlin can catch this; `onRenderProcessGone` (guarded, `WebPageClient.kt:1325`, returns true) only handles renderer death the platform reports — a native crash in the browser process itself bypasses it. Fits every observation: app opens fine, crash during *any* tab load, no Kotlin exception, HealLog/NeoLog empty.
- **Confirming logcat:** `F libc: Fatal signal 11 (SIGSEGV) … libwebviewchromium.so`, or `ActivityManager: Process com.dreamsofts.neodm (pid …) has died`, `lowmemorykiller`, `chromium: [ERROR:aw_contents…]`, with **no** `AndroidRuntime FATAL EXCEPTION`.
- **Killing logcat:** any `FATAL EXCEPTION` with a Kotlin/Java stack (→ A-1 or A-3).

#### A-3 — `reload()` re-applies settings unguarded (not first load — lower rank)
- **File:** `WebPageTab.kt:1459-1480` (`reload()` calls `settingsApplier.applyPreferences(settingsTarget, url = null, reload = true)` with no `runCatching`; reached from `FulgurisBrowserHost.reloadCurrent`, `:3509`, incl. pull-to-refresh).
- **Mechanism:** same applier throw as A-1 (`applyPreferences` → `syncHeaders` → `getProfile`/`addCustomHeader`), but only on reload/retry, not on first navigation.
- **Confirming logcat:** `FATAL EXCEPTION … at WebPageTab.reload → WebViewSettingsApplier.applyPreferences → …syncHeaders`.
- **Killing it:** crash reproduces on a first navigation with no reload/pull-refresh/retry before it.

### A.2 Killed / closed — do not re-report as live
- **All WebView callbacks (KILLED as Kotlin-crash candidates):** every `WebViewClient`/`WebChromeClient` override is wrapped in `failOpenCallback` catching `Throwable` (`WebPageClient.kt:1468`; `onPageStarted` `:708`, `shouldOverrideUrlLoading` `:1042`, `onRenderProcessGone` `:1325`, `onReceivedError/SslError/HttpError` likewise; `WebPageChromeClient.kt` throughout incl. `onProgressChanged`, `onReceivedTitle/Icon`, `onJsAlert/Confirm/Prompt`, `onShowFileChooser`, `onCreateWindow`, `onPermissionRequest`, `onGeolocationPermissionsShowPrompt`). `shouldInterceptRequest` has its own try/catch (`WebPageClient.kt:474-504`), `onPageFinished` its own try/catch + `failOpenPageFinished` (`:562-569`). A throw in any of these is logged and swallowed — it cannot kill the process. Note `onPageStartedUnsafe` calls `applyPerSiteSettingsForNavigation` unguarded (`WebPageClient.kt:780`) — but it sits *inside* the `failOpenCallback` wrapper, so it is covered.
- **`loadUrl` itself (KILLED):** `WebPageTab.loadUrl` (`:1798`) — per-site settings in `runCatching`, `webView?.loadUrl(...)` in `runCatching`; `ensureLiveWebView` (`:1755`) rebuilds a dead view inside `runCatching`. The omnibox path (`FulgurisBrowserHost.openOrLoadUrl`, `:3352` → `loadUrl`) is guarded end to end.
- **Thaw / `webView!!` / persisted `-1` indices (CLOSED by the phone-failure audit):** thaw is try/catch with `thawFailure` recorded and the frozen initializer kept (`WebPageTab.kt:444`); `TabsManager.onTabChanged` null-checks the WebView and shows the dialog instead of dereferencing (`TabsManager.kt:1065`); `recentIndicesFor` / `resolveRestoreCurrentIndex` never persist `-1` (`TabsManager.kt:1334/1346`); clean-start signal fires in `notifyTabViewInitialized` (`FulgurisBrowserHost.kt:1115`).
- **Launch crash (CLOSED by phone evidence):** NavHost `startDestination "browser"` with no composable — the app now opens fine on verdict #3, so this is dead.
- **`JsBridge.handleM3u8Url` `body!!` (KILLED):** `JsBridge.kt:363` — `MediaUrlClassifier.isSmallJson(body)` returns false for null/empty (`MediaUrlClassifier.kt:196-197`), so `body!!` is only reached with a non-null body. JS-interface methods are also mostly try/catch-guarded and WebView swallows bridge exceptions rather than killing the process.
- **Site-specific paths (DEPRIORITISED per owner update 12:17 PKT):** redirect chains, popups/`onCreateWindow`, video/ads, `MediaProber`, download hand-off — all irrelevant to a plain Google-search crash. Not audited further.

### A.3 1DM comparison (compare, never copy)
- **1DM has the dialog-on-any-tab-creation-failure guard; we match it.** `TabsManager.newTab` in 1DM shows the non-cancelable dialog (error + exception class) on any construction failure, dismiss closes the browser at zero tabs (FEATURE_MAP §12). Ours now does the same (`onTabCreateFailed`, `FulgurisBrowserHost.kt:1170`).
- **1DM's `initializeSettings` is equally unguarded** — direct setters, only a null-WebView check (`LightningView.java:588-660`, decompiled). No guard to copy there; same exposure as ours.
- **1DM wraps UA metadata in try/catch `Throwable`; we match it** (`LightningView.applyUserAgentMetadata` vs `RealWebSettingsTarget.applyUserAgentMetadata`, `runCatching`).
- **Guard 1DM has and we MISS:** 1DM wraps both document-start installs in try/catch — `installStaticDocumentStartScripts` (try/catch `Exception` + `Log.e`) and `installLongPressCaptureScript` (try/catch `Exception`) in `LightningView.java`. Ours calls `WebViewCompat.addDocumentStartJavaScript` bare (`DocumentStartScripts.kt:1400-1403`). **Missing guard, directly in candidate A-1.**
- **No 1DM equivalent exists for the prime suspect:** 1DM has no `Profile` / `getProfile` / `addCustomHeader` path at all — headers go through the `mRequestHeaders` map + `synchronize`. Our `syncHeaders` is NeoDM-only; there is no 1DM guard to compare against, which is exactly why it is the least-proven step on this device/WebView.
- **1DM's `initWebView` is not decompiled** (jadx: "Method not decompiled", `LightningView.java:580-585`) — its internal guards cannot be compared; do not claim more than this.

### A.4 What is unprovable without the stack trace
The exact throwing line and class, whether the crash is Kotlin (`FATAL EXCEPTION`), native (`Fatal signal`), or an LMK/OOM kill, which sub-step of A-1 (if any), and whether the throw escaped via an unguarded caller or a thread with no guard — none of this can be proven from the tree or the 7-line export. What would settle it, in order: (a) `adb logcat` around the crash — the `AndroidRuntime FATAL EXCEPTION` stack, or its absence plus `Fatal signal`/`Process … has died` lines; (b) after the §D handler lands, a fresh Debug-logs export.

## Bug B — pause → resume stuck (P0, new)

After pressing PAUSE on a running download (Movies4u mkv, started 12:12:16), the download NEVER starts again. **Headline first: the HealLog excerpt proves nothing about pause/resume — there is no HealLog line for a plain pause or a plain resume anywhere in the engine.** `grep healLog` over `EngineImpl.kt` finds pause/resume-adjacent entries only for `CAP_RESET/RESUMED` (:1897) and `DISK_FULL/AUTO_RESUME` (:5321). `pause()` (`EngineImpl.kt:2456`), `resume()` (`:2506`), `finalizePause()` (`:7537`) and `startWorker()` (`:2732`) emit no HealLog and no logcat line on their success paths. Silence in the excerpt is exactly what the code produces on a normal pause — not evidence of anything.

### B.1 The path, as traced (all verified by reading the files)

**Pause.** List row tap → `DownloadsScreen.kt:115` `onAction = { state.toggleDownload(d.id) }` → `NeoState.kt:3887–3900` `toggleDownload` (`running ? engine.pause(id) : engine.resume(id)`) → `NeoViewModel.kt:166–172` `pause()` → `DownloadCommands.kt:291` (thin delegate) → `EngineImpl.pause()` (:2456). For a RUNNING row with a live handle it sets `handle.pauseRequested = true`, cancels the live call (:2486) and segment calls, then — only if `RETRY_WAIT` or parallel (`isParallel`, :2497) — cancels the job; otherwise it just `handle.job?.join()`s (:2501) and waits for the worker to notice the flag. Single-stream notices per read iteration (`downloadAttempt`, :6740) and checkpoints first; parallel notices via the supervisor loop and segment-attempt pause paths (`:4707`, `:5107`), with the segment-outcome send made `NonCancellable` so the supervisor can't hang. `finalizePause` (:7537) writes the row `RUNNING/RETRY_WAIT → PAUSED`, resets `retryCount`/`nextRetryAt`, writes the resume snapshot (`snapshotResumeRecord`, `runCatching`-guarded), removes the handle (`:7565`) and stops the host. Segment rows are **left `RUNNING` in Room** — resume relaunches them because `todo = segments.filter { state != DONE }` (`:3772`).

**Resume.** Same tap path in reverse → `EngineImpl.resume()` (:2506): guards are terminal-row → return, `RUNNING`/`PROBING` → return, **`workers.containsKey(id)` → return (:2517)**, `QUEUED` → promotion, else cancel stale resume job, `startWorker(id)` (:2557). `startWorker` (:2732) registers the handle **before** launching (`workers.putIfAbsent`, :2744 — a second start is a silent no-op) and `runWorker` then does, in order: pressure gate → space preflight → `PAUSED → RUNNING` transition (`:2894`, legal per `DownloadStateMachine.kt:56`) → network gate → resume re-probe (`runSingleStream` :3340, `runParallel`→`reProbeForResume` :5632) → transfer. No WorkManager is involved in downloads at all (WorkManager exists only for the schedule tick / chunk host) — so there is no unique-work/KEEP policy to block re-enqueue; the in-memory `workers` map is the only equivalent, and it is the guard at :2517/:2744.

**UI status mapping that matters:** `NeoViewModel.kt:466–478` maps `REFRESHING_LINK`, `RETRY_WAIT`, `WAITING_NETWORK`, `WAITING_LIMIT`, `QUEUED`, `PROBING` all to `DlStatus.Waiting`, and `FAILED`/`CANCELLED` to `Paused`. So "never starts again" as the owner experiences it could be any of PAUSED, WAITING_*, REFRESHING_LINK or RETRY_WAIT — the phone excerpt does not say which, and that distinction decides between the candidates below.

### B.2 Ranked candidates

#### B-1 (most likely for this file) — Resume re-probe hits 403/410 → row strands in `REFRESHING_LINK`
- **Files:** `EngineImpl.kt:3340–3350` (single-stream) / `:5632–5645` (`reProbeForResume`, parallel) → `enterRefreshingLink` `:5905` → `launchRefreshAwait` `:5941`.
- **Mechanism:** a Movies4u link is a signed, expiring movie-site URL. The first download started fine, but the resume re-probe is a *new* request against the same URL. A 403/410 there is classified `AUTH_EXPIRED` (`isAuthExpiredReason`, :5891) and the row goes `RUNNING → REFRESHING_LINK` with `errorReason = LINK_EXPIRED`. The refresh await then waits **with no timeout while the app is alive** (`:5941` KDoc, "has no fixed timeout") for `LinkRefresher.refresh()` to return a fresh link. If the refresher cannot re-capture a Movies4u link without the user re-opening the page (or the refresh silently never completes), the row sits in `REFRESHING_LINK` forever: no worker, no retry, no further trigger — and the UI shows it as "Waiting", i.e. "never starts again". If `linkRefresher` is null the row instead fails at once (`:5927`, `failRow LINK_EXPIRED` → FAILED, visible as "Failed"), so the stuck form requires the refresher to be present but never resolving. Note the parallel path differs subtly: `reProbeForResume` returns `AuthExpired` only when the id is not in `refreshedIds`, else `Terminal("LINK_EXPIRED")`.
- **Confirm:** logcat `NeoDM/probe host=<movies4u host> status=403` (diagnostic emitted by `probeFor`, `:701`) or `... status=410`, followed by *no* `NeoDM/transfer` line; Room row status `REFRESHING_LINK`, `errorReason=LINK_EXPIRED`.
- **Kill:** a `NeoDM/transfer host=... status=206` line after the resume tap, or the Room row still `PAUSED` (then it never got past `resume()`/the gates — see B-2/B-3).

#### B-2 — Pressure gate (thermal ≥ MODERATE) silently refuses the resume start
- **Files:** `EngineImpl.kt:2860–2863` (`runWorker`), `canStartNewDownloads` `:1286–1290`, `PressureReactor.onThermal` in `core-runtime/.../DeviceSignals.kt:255–260` (`newStartsAllowed = status < ThermalStatus.MODERATE`), `resumePressureDeferred` `:1293–1301`.
- **Mechanism:** `runWorker` checks the gate *before* the `PAUSED → RUNNING` transition. On refusal it does `pressureDeferredIds.add(id); return` — the row **stays PAUSED**, no event, no HealLog, no toast, and the handle is removed in `finally`. The deferred set is only ever drained by `resumePressureDeferred`, which resumes **only rows still `QUEUED`** (`:1300`) — a PAUSED deferred row is never auto-retried. Every further manual resume tap re-hits the same gate while the phone stays hot. A Poco M3 (low-end, 2014-era thermal headroom) downloading a multi-MB mkv with the WebView alive is exactly the device that trips MODERATE. `chargingOnly` is the same shape (`:1288`, `chargingOnlyEnabled` init `false` at :1267) but only if the user enabled it.
- **Confirm:** Room row still `PAUSED` after the resume tap, with *no* `NeoDM/transfer` line at all after the tap, and thermal status MODERATE+ at that time (or battery-saver/charging-only state).
- **Kill:** any `NeoDM/transfer host=... status=...` line after the resume tap (worker passed the gate), or thermal NONE/LIGHT at resume time.

#### B-3 — Stale live-worker handle makes `resume()` a silent no-op
- **Files:** `EngineImpl.kt:2517` (`if (workers.containsKey(id)) return`), `:2744` (`putIfAbsent` in `startWorker`); removal points `finalizePause` `:7565` and `runWorker` `finally` `:3095`.
- **Mechanism:** both guards return with no log, no event, no toast — a registered handle for a PAUSED row strands it permanently, and every further tap repeats the no-op. **No unclosed path that leaves a handle registered for a PAUSED row was found in the current tree:** `finalizePause` and the `runWorker` finally both remove it, and the one previously-known instance of this exact stranding (supervisor hung on `results.receive()`, handle never removed, resume dropped by `putIfAbsent`) is documented as fixed at `:3877–3880` via the `CancellationException`→outcome conversion plus `NonCancellable` send in `launchWorker`. The remaining theoretical window is a worker stuck in a non-cancellable blocking call during pause (e.g. `probeFor`'s blocking OkHttp execute during a resume re-probe — `currentCall` is only set inside `downloadAttempt`, `:6659`, not during the probe), which delays `pause()`'s `join()` but still finalises eventually. Ranked third because the mechanism is real and silent, but no live hole was found.
- **Confirm:** only via a debug dump — Room row `PAUSED` *and* `workers` still containing the id (no log line exposes this). Indirectly: row PAUSED + no `NeoDM/transfer` line + B-1/B-2 killed.
- **Kill:** a `NeoDM/transfer` line after the tap, or the row leaving PAUSED.

#### B-4 — Resume re-probe retryable failure → `RETRY_WAIT` → episode exhaustion → `QUEUED` + 30 s delayed restart (or `FAILED` at the bound)
- **Files:** `EngineImpl.kt:3360–3375` / `:5632` (re-probe retryable) → `waitForRetry` `:7026` → `handleEpisodeExhausted` `:6273`.
- **Mechanism:** a retryable re-probe failure parks the row in `RETRY_WAIT`, then on exhaustion re-queues it (`QUEUED`, `nextRetryAt = now + 30 s`, `queueRetryCount + 1`) with a `scope.launch` delayed restart that re-checks the row is still `QUEUED` before `startWorker`. If `queueRetryCount` is already ≥ 3 it fails outright (`failRow`). A resume that "never starts" for 30 s and then starts is this path, not a stuck bug; a resume that never starts *and* the row is `FAILED` with the re-probe reason is the bound being hit. The delayed restart can also be lost if the row's status/`nextRetryAt` changed in the meantime (a user pause in the window wins by design).
- **Confirm:** Room row `RETRY_WAIT` (with `nextRetryAt` in the future) or `QUEUED` with `queueRetryCount` incremented and `errorReason` = the probe failure; HealLog has no entry for this path either.
- **Kill:** row stays `PAUSED` (never entered the retry path) or completes after ~30 s.

#### B-5 — Network gate parks the resumed worker in `WAITING_NETWORK` (visible as "Waiting", self-healing)
- **Files:** `EngineImpl.kt:2926–2935` (gate in `runWorker`) → `parkForNetwork` `:1722`; `currentPolicyDecision` `:1641`, `NetworkPolicy.kt:139–140` (Wi-Fi-only: `row.wifiOnly || wifiOnlyGlobal`, wait when `!isWifi`).
- **Mechanism:** if Wi-Fi dropped / the phone moved to mobile data with Wi-Fi-only on (the Wi-Fi-only rule is KEPT) between pause and resume, the resumed worker parks as `WAITING_NETWORK` instead of transferring. This one *does* have a recovery path: `reevaluateNetworkPolicy` (`:1654–1679`) schedules a staggered resume via `scheduleResume` (`:1917`) when the network allows again. So it explains "doesn't start right now" but not "never starts", unless the network never becomes eligible again.
- **Confirm:** Room row `WAITING_NETWORK`, `errorReason=WIFI_ONLY` / `METERED_NOT_ALLOWED` / `NO_NETWORK`; UI shows the wait reason.
- **Kill:** row is `PAUSED` (gate never reached — resume died earlier) or Wi-Fi was up throughout.

#### B-6 — `Recovery.reconcile` / `restartModule` resting a resumed row — effectively ruled out for the tap-to-tap case
- **Files:** `Recovery.kt:109` (filter `it.id !in liveWorkerIds`), `EngineImpl.kt:5433` (`recovery.reconcile(workers.keys.toSet())` in `runRecoveryStep`), `restartModule` `:5368`.
- **Mechanism checked:** the CI-fix-33 filter means a row with a live worker is skipped entirely — and `startWorker` registers the handle synchronously before launch, so a resumed row is covered. A PAUSED row is *not* in `liveWorkerIds`, but reconcile is status-neutral for it (`Recovery.kt:reconcileOne`, `else -> Unit` — clamp only, status untouched). The only theoretical interleaving (reconcile running between `resume()`'s row read and `startWorker`'s registration) can only clamp offsets, and the clamp trusts `min(segment.downloadedBytes, file-length-based)` so it cannot roll back a committed checkpoint. Moreover `restartModule` is only triggered by a Doctor/supervisor restart, not by a user tap — it cannot explain a stall between two taps in one session. It matters only if the app was killed/restarted between pause and resume, in which case the smart-download path (`resumeInterruptedAfterKill`, `:5344`) re-queues killed rows only when the pref is on.
- **Confirm:** would need a `RECOVERY_*` HealLog entry (`runRecoveryStep` logs one per non-trivial finding, `:5437`) timestamped between the pause and the resume tap.
- **Kill:** no `RECOVERY_*` entry in that window; or the app was never restarted.

#### B-7 — Segment/part-file state after pause, and silent `catch`es — checked, low likelihood
- **Part files:** the writer is opened fresh on every run (`runSegmentWorkers` `:3712`, `downloadAttempt` `:6557`) and closed in `finally` (`:4220–4225`, `:6890–6896`); close failures are swallowed as non-fatal *after* fsync-at-checkpoint. Pause checkpoints before returning in every read loop (`:6740`, `:4707`). A corrupt/short segment is healed by `Recovery.clampSegments`, which reopens a `DONE`-but-short segment to `PENDING` (T085). The only writer-open failure mode is terminal and loud: `PART_OPEN_FAILED` HealLog (`:3722`, `:6559`) + `failRow` — it fails the row, it doesn't strand it.
- **Silent swallows that do exist:** (a) `NeoViewModel.resume()` `:174–178` is `runCatching { downloadCommands.resume(id) }` with **no `onFailure`** — an `IllegalStateException("DB_CORRUPT")` from `requireDatabaseHealthy` (`:1554`) or any engine throw vanishes with no toast and no log; same shape in `pause()` (`:166–172`). (b) `EngineImpl.resume()` itself has six silent `return`s (row gone, terminal, RUNNING/PROBING, stale handle, QUEUED→promotion). (c) `finalizePause`'s snapshot write is `runCatching`-guarded (`:7560`) — a snapshot failure is invisible but non-fatal (resume falls back to re-probe + segment table). None of these *causes* a stuck resume by itself, but (a)+(b) are why the phone gives the owner zero feedback when the resume dies inside the engine — they are the reason the HealLog excerpt is empty.

### B.3 UI tap reaching the engine — verified intact, not a candidate
List row: `DownloadsScreen.kt:115` → `NeoState.toggleDownload` (`:3887–3900`, `running ? pause : resume`, FAILED rows go to `redownload` instead) → `NeoViewModel` → `DownloadCommands` (`:291–297`, direct delegates, no swallowing there). Detail screen: `MainActivity.kt:1251–1260` `onPause`/`onResume` launch `downloadCommands.pause/resume(detailId)` with the correct id. No state guard swallows the tap for a PAUSED row — the row button shows Play for any non-Running, non-Done status (`DownloadsScreen.kt:439–441`). One UI wrinkle worth knowing: a row that lands in `REFRESHING_LINK`/`WAITING_*` shows "Waiting", so the owner tapping Play on it calls `resume()` on a row whose status is *not* PAUSED — which still goes through `startWorker` (only RUNNING/PROBING/terminal are excluded), so the tap is not lost; it just re-parks or re-enters refresh.

### B.4 1DM comparison (compare, never copy)
- 1DM pause (`DownloadService.java:3181` `updateStatusOnPause()` + `:3190` removal from the active `ConcurrentHashMap`, `resetRetries()`): a **DB state write plus map removal**, mirroring NeoDM's `finalizePause` + `workers.remove`. No material difference.
- 1DM resume is **not** a bare in-memory re-start: `action_download` re-enters through the service work queue, and the service persists pending work in a durable `download_service_work` SQLite table (`DownloadService.java:3720+`, the `m3376` dispatcher reads `download_service_work JOIN downloads`). A resume therefore survives a stale in-memory map and even a process death — the queue, not the live map, is the source of truth.
- **What 1DM does that NeoDM does not:** (1) resume via a durable work queue rather than a purely in-memory `workers`-map guard — NeoDM's `resume()` `:2517` / `startWorker` `:2744` silent no-ops have no durable fallback; a stale handle (B-3) is unrecoverable except by killing the app, whereas 1DM's queue would re-drive it. (2) 1DM's pause path has an explicit `cold_cancel` (`:3672–3684`) for a pause with no active entry — the pause still persists; NeoDM's `pause()` `:2483` returns silently when there is no handle, leaving a RUNNING row untouched. (3) 1DM carries the persisted `Resume` object (`com.aspsine.multithreaddownload.util.Resume` + `useDBResume`, FEATURE_MAP §11/§26) as the resume source of truth; NeoDM has the `ResumeStore` snapshot (`EngineImpl.kt:3017–3047`, `snapshotResumeRecord` on pause) but the resume path itself still re-probes and trusts the segment table — the snapshot is only a fallback when the segment table is empty. No code was copied; these are behavioural observations only.

### B.5 Reproduction test plan — top candidate (B-1, refresh-strand)
Nearest existing tests (all in `:core-engine`): `ResumeTest.kt` (`pause returns only after the offset is fsynced and checkpointed`, `:388`; `resume on terminal rows is a no-op`, `:369`; validator-mismatch/416/no-validator resume legs, `:198–294`), `ResumeHarnessTest.kt` (`pause-resume on an unchanged file fetches no byte range twice`, `:481`; `parallel pause-resume fetches no durable byte twice`, `:158`), `RecoveryTest.kt` (`reconcile skips a RUNNING row with a live worker…`, `:213`), `SmartResumeTest.kt` (`smart download on resumes a killed download…`, `:152`). The plan extends `ResumeHarnessTest` (harness = real engine + fake HTTP server, the pattern that proved F09) — **no new harness needed**.
1. `parallel resume re-probe 403 strands row in REFRESHING_LINK with no worker` (`ResumeHarnessTest`): enqueue a ≥2 MiB RANGE download (so `SegmentPlanner.plan` yields >1 segment), let bytes flow, `engine.pause(id)`, assert row `PAUSED` + `workers` empty + `.part` bytes preserved; then make the harness answer **403 to the resume re-probe only** (first probe 200, re-probe 403), `engine.resume(id)`, advance time, assert row == `REFRESHING_LINK` with `errorReason == LINK_EXPIRED`, no live worker, and that **no second transfer request is ever issued** (assert on the harness request log). This test *documents* the strand; it is expected to fail the "resumes" assertion until the refresh path is fixed.
2. `parallel resume re-probe 410 with null refresher fails honestly instead of stranding` (same class, engine built with `linkRefresher = null`): same setup, re-probe 410 → assert row == `FAILED`, `errorReason == LINK_EXPIRED` (the `:5927` branch) — pins that the stuck form needs a present-but-never-resolving refresher.
3. `refresh await that never resolves leaves row resumable by a second manual resume` (same class, fake `LinkRefresher` returning `null` after a delay / never completing): after the strand, `engine.resume(id)` again → assert it does **not** silently no-op: either a fresh worker starts or the row fails honestly. This is the regression test for the fix (timeout on the refresh await and/or `resume()` on a `REFRESHING_LINK` row re-driving the refresh).
4. `resume after pause re-probes once and transfers from the durable offset` (control leg, same class): re-probe 200 with matching validators → assert bytes resume from the checkpointed offset, no byte range fetched twice (extends the existing `:481` leg to the parallel path + the expired-link host shape).

### B.6 What cannot be proven without more phone evidence
- Which status the row was actually in when "resume never starts" was observed (`PAUSED` vs `REFRESHING_LINK` vs `WAITING_NETWORK` vs `RETRY_WAIT`/`QUEUED`) — the excerpt has no row dump and no pause/resume lines (which, per above, is normal). This single fact separates B-1, B-2, B-4 and B-5.
- Whether a `NeoDM/probe … status=403/410` line (B-1) or *no* `NeoDM/transfer` line at all after the tap (B-2/B-3) appeared in logcat — the HealLog excerpt is not logcat.
- Thermal state at resume time (B-2), and whether Wi-Fi-only was on / Wi-Fi dropped (B-5).
- Whether `LinkRefresher` is wired in the production app build (decides B-1's stuck form vs fail-fast) — the lane did not verify the production wiring; `linkRefresher` is a nullable constructor param (`EngineImpl.kt:235`).

## C. Parallel evidence path — hard E2E run 1 (47286549054)

Dispatched manually 2026-12-04 12:09 PKT, in progress at the time of writing. It loads tabs in every flow and captures per-flow logcat slices + cumulative logcat + screenshots, with a crash re-check per flow (runner `scripts/emulator-hard.sh`). **If the generic tab-load crash (Bug A) reproduces on the emulator, run 1's artifacts contain the stack trace we need.** What to look for when it lands:
- `AndroidRuntime FATAL EXCEPTION` in any per-flow logcat slice or the cumulative logcat — the full stack (check whether it passes through `createWebView` / `applyPreferences` / `syncHeaders` → A-1, or something else).
- Absence of any `FATAL EXCEPTION` **plus** `Fatal signal` / `Process com.dreamsofts.neodm (pid …) has died` / `lowmemorykiller` lines → A-2.
- Stage 1 / H02 (Google search) failing early would point at the generic first-load path; a crash only in later flows would point elsewhere.
- Caveat: the emulator is API 29 x86_64 with ARM translation, not the Poco M3's API 31 arm64 WebView 157 — a non-reproduction on the emulator does **not** kill A-1 (the `getProfile`/`addCustomHeader` step is WebView-version-dependent); it only means the phone stack trace is still needed.

## D. SEPARATE FINDING — diagnostics gap (not a crash mechanism)

**There is no uncaught-exception handler anywhere in the app, and no tab-load lifecycle event reaches either log the owner can export.** That is why the next phone crash would be equally undiagnosable.

- **No handler:** grep for `setDefaultUncaughtExceptionHandler` / `UncaughtExceptionHandler` across `app/`, `core-runtime/`, `core-engine/`, `feature-browser/`, `fulguris-core/` (main sources) returns **zero hits**. The only crash detector is the `SafeMode` marker file (`core-runtime/.../runtime/SafeMode.kt:98` `onProcessStart`, `:130` `markCleanStartup`, `:135` `rearmMarker`) — a boolean (marker present/absent), no exception class, message, stack, URL, or tab id.
- **The owner's 7-line export is the NeoLog export, not HealLog:** `DebugLogsScreen.kt:81-82` exports `NeoLog.exportText(...)`, "Save .txt" at `:140`. HealLog is a separate Room ring buffer (`core-runtime/.../runtime/HealLog.kt:39`, `suspend fun log`, sink = `HealLogDao.insertAndPrune` via `core-data/.../DataModule.kt:164-166`) exported only as a zip via `DiagnosticsExport.kt`. Either way the gap is the same — **nothing writes tab-load events into either**:
  - `FulgurisLog` (`fulguris-core/.../utils/FulgurisLog.kt`) writes to `android.util.Log` only — logcat-only, gone when the process dies unless adb is attached. All of `WebPageClient`/`WebPageTab`/`TabsManager` logging goes through it.
  - `FulgurisBrowserHost.onPageStarted` (`:1271`), `onPageFinished` (`:1295`), `onProgressChanged` (`:1382`), `onTabChanged` (`:1247`), `openOrLoadUrl` (`:3352`), `registerView` (`:4126`) contain **zero** `NeoLog` calls (host `NeoLog` calls are only the viewport log, sniffer lines, download hand-off, and tab-create-failed). `HealLog.log` callers are engine/runtime only (`EngineImpl`, `StallLadder`, `Supervisor`, `Doctor`) — zero browser callers.
  - So a tab can be created, loaded, and crash, and the export legitimately contains only session/download lines — exactly the 7 lines the owner sent.

**Concrete recommendation — exact files to touch (fix lane scope, not this diagnosis):**
1. **Install the handler in `NeoDMApplication.onCreate()`** (`app/src/main/java/com/dreamsofts/neodm/NeoDMApplication.kt`, `android:name=".NeoDMApplication"` in `app/src/main/AndroidManifest.xml:106`), immediately after `NeoLog.init(this)`. `Thread.setDefaultUncaughtExceptionHandler`, chaining to the previous handler. It must write **synchronously** to `NeoLog` (`app/src/main/java/com/dreamsofts/neodm/logging/NeoLog.kt:111` — `log()` appends to the rotating file synchronously under a lock, plus the logcat mirror; no coroutine, no Room) — thread name, exception class + message + full stack trace, sanitized current-tab URL (`NeoLog.sanitizeUrl`), WebView version — then delegate to the default handler. **Do not write the crash to HealLog**: `HealLog.log` is `suspend` and Room-backed (`HealLog.kt`, `DataModule.kt:164`) and cannot flush synchronously on a dying thread.
2. **Add tab-load lifecycle lines to NeoLog in the host** (`FulgurisBrowserHost.kt`): `openOrLoadUrl` (`:3352`), `onPageStarted` (`:1271`), `onPageFinished` (`:1295`), `onPageError`, `onTabChanged` (`:1247`), `registerView` (`:4126`), and the tab-create-failure paths (already partially logged). One line each: tab id + sanitized URL + stage (`load-started` / `page-started` / `page-finished` / `page-error <code>`). Do **not** bridge `FulgurisLog` to `NeoLog` as the shortcut — `FulgurisLog` lives in `:fulguris-core`, `NeoLog` in `:app`, so a direct call would invert the module dependency; the host callbacks are the correct seam.
3. **No export change needed:** `DebugLogsScreen.kt` already exports the NeoLog buffer; once (1)+(2) land, the owner's next export will contain the crash stack and the last load stage.

## E. Missing evidence + exact questions for the owner

**Bug A — still needed:**
1. A full logcat around the crash (`adb logcat` or a crash-report app) — the `AndroidRuntime FATAL EXCEPTION` stack, or its absence plus `Fatal signal` / `Process … has died` lines. (The Debug-logs export cannot contain it — see §D.)
2. Does the crash happen on the FIRST tab after a fresh launch, or only after opening a second/third tab?
3. Does it crash with the tab still blank/loading, or after the page visibly starts rendering?

**Bug B — still needed:**
4. After the next stuck resume, the row's shown state in Downloads: Paused / Waiting / "Link expired" / Failed? (This single fact separates B-1, B-2, B-4, B-5.)
5. Was the phone hot at resume time, and was it on Wi-Fi or mobile data? (B-2 thermal gate / B-5 Wi-Fi-only gate.)
6. Does killing the app and relaunching un-stick the download (resume then works), or does it stay stuck? (Separates a stale in-memory handle, B-3, from a persisted REFRESHING_LINK strand, B-1.)
7. Does the SAME pause/resume stick happen on a plain file (e.g. the pdf995 pdf), or only on the Movies4u link? (Separates an expiring-link strand, B-1, from a generic resume defect.)

**For both:** after the §D crash-capture + lifecycle logging lands and a new build is handed over, one fresh Debug-logs export right after a crash / stuck resume will contain the stack trace and the last load stage — that export is the single most valuable next artifact.

## F. Diagnostics fix IMPLEMENTED (2026-12-04, §D scope only)

**Scope kept:** only the proven §D gap. Bug A candidate A-1 and Bug B candidate B-1 are UNPROVEN and untouched — no code in `createWebView`, the resume path, or the engine was changed.

**1. Crash handler** — new `app/src/main/java/com/dreamsofts/neodm/logging/CrashHandler.kt`:
- `formatCrash(thread, throwable)`: `CRASH thread=<name> <class>: <message>` + full stack trace.
- `install(writer = NeoLog.e)`: captures the previous default handler, installs the new one; the body is fully `runCatching`-guarded (a logging failure can never throw out of the handler) and always chains to the previous handler, so the process still dies normally.
- Writes **synchronously** to NeoLog (buffer + rotating file, lock-held, no coroutine, no Room) — never to HealLog.
- Installed in `NeoDMApplication.onCreate()` (`NeoDMApplication.kt`, right after `NeoLog.init(this)`).
- Design note: the crash line itself carries thread/type/message/stack; the current-tab URL and WebView version come from the mechanisms that already exist — the preceding `page-started`/`load-started` line (§F.2) and the export header (`DebugLogsScreen` passes the live WebView version into `deviceInfo`) — so no new provider was added.

**2. Tab-load lifecycle lines** — `FulgurisBrowserHost.kt`, one `NeoLog.i(LogTags.BROWSER, …)` line each (stage + tab id + host only):
- `onTabChanged` (:1247): `tab-changed tab=<id> url=<host>`
- `onPageStarted` (:1271): `page-started tab=<id> url=<host>`
- `onPageFinished` (:1295, before the current-tab early return): `page-finished tab=<id> url=<host>`
- `openOrLoadUrl` (:3352): `load-started tab=<id|"new"> url=<host>`
- `registerView` (:4126): `view-registered tab=<id> url=<host>`
- New helper `NeoLog.hostOf(url)` (`NeoLog.kt`): host only, `"-"` when absent (home, about:blank, malformed) — never query strings, never paths. New tag `LogTags.CRASH = "crash"`, added to `LogTags.ALL` so the Debug logs screen can filter to it.

**3. Export — verified, no change:** `DebugLogsScreen.kt` already exports `NeoLog.exportText(NeoLog.deviceInfo(webViewVersion = …))` ("Save .txt"), i.e. the NeoLog buffer + header. The claim in §D holds: once this lands in a build, the owner's next export will contain the `CRASH` stack trace and the last load-stage line.

**Verification (local, scoped, this VM):**
- `CrashHandlerTest` (new, plain JUnit): **5/0** — format names thread/class/message/frame; install writes synchronously to buffer AND file; chains to the previous handler with the same thread/throwable; never throws when the writer throws (chain still runs); empty stack trace still names the exception.
- `NeoLogTest` (+1 `hostOf` test): **16/0** — host-only extraction, query/fragment/port stripped, `"-"` for about:blank/empty/malformed.
- `TabLoadLifecycleLogTest` (new, Robolectric, real host per `CrashLoopRearmTest` pattern): **5/0** — each of the five stages emits its line with the right tab id; `openOrLoadUrl` proves no query string is ever logged.
- **Total: 26 tests, 0 failures, 0 errors, 0 skipped** (JUnit XMLs parsed with ElementTree, fresh mtimes). `:app:assembleDebug` **green** (50 s, APK 120,495,447 bytes).
- One fix during the run: first compile failed (`Unresolved reference 'CrashHandler'`) — missing import in `NeoDMApplication.kt`, fixed, re-run green.

**What the next phone build captures:** any uncaught exception (any thread) lands as a `CRASH` entry — thread, exception class, message, full stack — in the buffer and the rotating file, plus the last `load-started` / `page-started` / `page-finished` line before it. One Debug-logs export right after a crash will now contain the exact throwing line.

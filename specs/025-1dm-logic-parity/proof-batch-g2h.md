# Proof — Spec 025 Batch G2 + H (Beta.6 stability core)

Date: 2026-12-02. Lane: G2+H implementation lane (subagent). Parent verifies
from disk/API before handover; nothing here is phone-verified — the owner's
phone verdict is the only VERIFIED.

## Scope

- **G2 (§11 + §26): 30 rows → 27 ticked** (25 done + 2 partial).
  Tick script: `/tmp/tick-g2.py`. `grep -c "2026-12-02 (G2" 1dm-parity.md = 27.
- **H (§12–§15): 45 rows → 32 done + 10 partial + 3 not started.**
  Tick script: `/tmp/tick-h.py` (applied 45, missing 0). Of the 32 done,
  30 carry the `2026-12-02 (H)` date and 2 are `done — keep` (spec 023
  B-02 stranded-tab rule, spec 023 B-04 CrashedTabCard, both extended in H).
- **Tests: 222 / 0 failures** (G2 107 + H 115), all parsed from JUnit XML
  with ElementTree, fresh mtimes. No full `:app` suite (OOM rule) — scoped
  runs only.

## G2 — what was built (30 rows)

Engine model + resume/boot/scheduler, `:core-engine` / `:core-data` /
`:app` / `:feature-downloads` / `:automation`:

1. **Per-part percents (§26)** — new pure `PartPercents.kt`
   (`compute(parts, totalBytes): Map<Int, Float>`; DONE = 1f; unknown total
   omits the part, never fabricates; clamps 0..1; omits zero-length parts).
   `DownloadEvent.Progress` + `DownloadProgress` + `WorkerHandle` +
   `DownloadSummary` carry `perPartPercents` (the 8-segment bar's feed).
   Test: `PartPercentsTest` (8).
2. **Retry model (§26 + §11)** — `ErrorClassifier.retryDelayMs` takes the
   row's `maxRetries` cap (single-stream worker, segment supervisor,
   retry-wait helper, `PlaylistDownloader`); the probe loop keeps the
   constant (no row exists yet). `updateRetryCount` + the stall-ladder
   record set `retriedInSession = true`; `DownloadDao.clearRetriedInSession()`
   (interface + Room + fakes) runs in the engine `ready` block.
3. **Smart-download resume-after-kill (§11)** — `EngineImpl.resumeInterruptedAfterKill`
   (gated on the `smartDownload` pref, OFF when settings are null);
   KILLED_RUNNING rows re-queue PAUSED→QUEUED with the same row id and byte
   count. The killed ids ride through the Doctor path
   (`DoctorReconcileOutcome.killedRunningIds`). Deliberately NOT in
   `Recovery.reconcile()` (T078 pins "reconcile() NEVER starts a download").
   Test: `SmartResumeTest` (4).
4. **Persisted Resume record (§26, `useDBResume`)** — repository
   `getResumeRecord` / `upsertResumeRecord` / `deleteResumeRecord`
   (interface + Room + `InMemoryRepository` + UI fakes); new pure
   `ResumeStore.kt` (hand-rolled strict JSON codec — no `org.json`, JVM
   stubs; `snapshot` / `isValidFor` / `restoreSegments`). The engine writes
   the record in `commitCheckpointSegments` and `finalizePause`, deletes it
   in `finalizeCancel`, reads it in `runWorker` when the segment table is
   empty AND `row.useDBResume` AND the record is valid.
   Test: `ResumeStoreTest` (7).
5. **Service command protocol (§11)** — new `DownloadServiceCommand.kt`:
   14 actions + `CommandResult` + `DownloadServiceCommandDispatcher`
   (AutoDownload/DownloadList resume all QUEUED; ForceDownload clears
   retryCount/nextRetryAt then resumes, never revives terminal rows;
   Pause/DeleteList best-effort per id; SystemDownloadComplete resolves
   the row by system id). Deferred actions answer `Unsupported` with an
   explicit reason (torrent = Batch M plan-only; userscript = Batch J;
   merge = waits for A/V legs; filename cache = NeoDM has none, dedupe is
   query-based). Test: `DownloadServiceCommandTest` (14, one per action).
6. **Per-download scheduler (§11)** — new pure `DownloadScheduleEvaluator.kt`
   (own-vs-global schedule, daily window with overnight wrap, Wi-Fi-only
   gating, effective speed limit, retryCount) + new
   `DownloadScheduleRunner.kt` (window open → apply schedule limit +
   resume only QUEUED rows or rows the scheduler itself paused — a
   user-paused row stays paused; window close → restore the row's own cap
   + pause only RUNNING rows; `alarmClock` arms the exact alarm for the
   next window start only with the grant). `notifyCompleted` gains the
   schedule param (disabled suppresses; sound sets the ringtone URI;
   vibration sets a 250 ms pattern). Tests: evaluator 8, runner 9.
7. **A/V split legs (§26, download-only)** — `EnqueueRequest.audioUri`
   + `RemuxStep.remuxPair` (two MediaExtractors, one MediaMuxer, video
   tracks first; temp file + atomic move; JVM stub degrades to
   KeptOriginal). Engine `downloadAudioLeg` (OWN validators — the row's
   etag/lastModified belong to the video leg; length change or no range
   support restarts the leg from 0, never splices; checkpoints
   `avAudioFinished`/`avAudioLength`/`avAudioAcceptRanges` every 1 MiB /
   1 s; transient failure → Paused, NEVER_RETRY → Failed, OUT_OF_SPACE →
   Paused; short read → Failed). `publishStep`: audio leg first (single
   funnel, covers the VERIFYING-recovery path), then pair-mux: Remuxed →
   delete the audio leg; KeptOriginal → `conversionNeeded=true` +
   `ffmpegConcatRequired=true`, publish the video leg as-is (audio leg
   stays at `<part>.audio` for the Batch I FFmpeg pass); NeedsSpace →
   `pauseWithReason(OUT_OF_SPACE)` + finalizePause.
   **Stream-mode root cause (found in testing):** the probe returns
   `totalBytes = null` for chunked responses BY DESIGN, so unknown length
   is NOT a failure — the leg reads to EOF (`Range: bytes=<start>-`),
   the final checkpoint records the arrived length, and in stream mode
   "short" means only "empty" (0 bytes → AUDIO_SHORT_READ). First run
   failed 2/3 with 180 s timeouts each (log `/tmp/g2-test-run6.log`).
   Test: `AvLegTest` (3).
8. **Clipboard capture foreground listener** (`MainActivity`) —
   `clipboardListener` registered in `onResume`, unregistered in `onPause`
   (Android 10+ forbids background reads). **Both the listener AND the
   existing onResume read are now gated by the `clipboardCapture` pref
   (default OFF)** — the prompt is opt-in, like 1DM's (deliberate
   behaviour change vs Phase 3.12's ungated prompt).
9. **`BootHandler` smart-resume hook** — optional seam
   (`smartResume` lambda + `smartDownloadEnabled`, default off); runs in
   `onBoot` after `chunkHost.start()` only when wired AND the pref is on;
   a failing resume never swallows the notification. Wired in
   `AppModule.provideBootHandler`. Required adding `suspend fun awaitReady()`
   to the `DownloadEngine` interface (EngineImpl already had it).
   Test: `BootHandlerTest` +3 (5 total).
10. **`DownloadService` rework (§11)** — rewritten (298 lines): onCreate
    ordering (foreground → receivers → `engine.awaitReady()`); dynamic
    receivers via `ContextCompat.registerReceiver` (NOT_EXPORTED):
    MEDIA_MOUNTED/REMOVED/EJECT (pause all RUNNING on remove/eject,
    resumeIfSpaceAvailable on mount), BATTERY_CHANGED (reads
    `PowerManager.isPowerSaveMode` — **there is NO
    `BatteryManager.EXTRA_POWER_SAVE_MODE` extra**; the first version
    invented it and failed to compile), DOWNLOAD_COMPLETE (system
    DownloadManager → dispatcher). `onStartCommand` maps intents via
    file-scope `parseDownloadServiceCommand` (testable without a service
    instance); `onTaskRemoved` (checkpoint + stop); `onTrimMemory` (pause
    on `TRIM_MEMORY_RUNNING_CRITICAL`+); `onDestroy` unregisters all
    three. Test: `DownloadServiceIntentTest` (22 — needs
    `@RunWith(RobolectricTestRunner::class)`; all 22 failed before it).
11. **Settings toggles** — `NeoState` + `NeoSettingsSync` + `SettingsScreen`
    DOWNLOADS group: `smartDownload` (default true), `clipboardCapture`
    (default false), `pauseOnBatterySaver` (default false).

### G2 test evidence (XML-parsed, fresh mtimes)

- `:core-engine` 36 (PartPercentsTest 8, ResumeStoreTest 7, SmartResumeTest 4,
  DownloadServiceCommandTest 14, AvLegTest 3) — `/tmp/g2-test-run13.log`.
- `:automation` 8 (DownloadCommandsTest) — run13.
- `:app` 55 (BootHandlerTest 5, DownloadServiceIntentTest 22,
  DownloadScheduleRunnerTest 9, ArchitectureTest 14, ChunkRunnerTest 5) —
  `/tmp/g2-test-run14.log`.
- `:feature-downloads` 8 (DownloadScheduleEvaluatorTest) — run14.
- **Total G2: 107 / 0 failures.**

### G2 honest boundaries (partial rows)

- **`hidden`** — flag in `DownloadEntity` + `DownloadSummary`; list
  exclusion ("show hidden") + editor toggle wiring NOT built (no `hidden`
  reference in feature-downloads).
- **`fileMissing`** — flag + summary; detection (scan published files,
  set the flag) + re-download action NOT built; `fileMissing = true` is
  never assigned anywhere in the tree.
- **Audio-leg gaps (recorded, not fixed):** no ETag column of its own — a
  same-length content change is undetectable; the leg relies on socket
  timeouts (no stall-watchdog yet); a pause during the VERIFYING-stage
  audio download leaves the row VERIFYING (finalizePause only flips
  RUNNING/RETRY_WAIT) — the next resume self-heals via publishStep.
- **Per-download `upLimitBytesPerSec`** is stored for parity, not enforced
  (download-only engine never uploads).

### G2 pre-existing failures (NOT mine, do not chase)

`DownloadDetailTest` "unknown length shows bytes only, no percentage" +
"paused row shows PAUSED with the durable offset" — proven pre-existing by
`specs/011-phase-6-7/logs/gate-detail-isolated.log` (Nov 28 gate: same 2
tests failed at the same lines 226/237). The semantics tree contains the
SegmentMap description with the right bytes but the progress Text node is
absent/split oddly — a Robolectric semantics artifact; the screen code +
`formatBytes` + strings are untouched since 2026-11-28. Do NOT rewrite the
screen or weaken the test to chase it (out of G2+H scope).

## H — what was built (§12–§15, 45 rows)

### P-2 (spec 022 deferred) — DONE

Canonical key = lowercased HOST. New pure top-level functions in
`SitePermissionStore.kt` (public — `:app` must see them):
`canonicalPermissionHost(raw)` + `mergePermissionGrant(a, b)` (DENY wins,
then ALLOW, then ASK — fail closed). `BrowserPrefsStore` get/set
canonicalise; `loadSitePermissions` canonicalises keys on load with
DENY-wins merge; new `migratePermissionKeys()` (idempotent; `set()` already
rewrites canonically). **This session also canonicalised the site-settings
store** (same bug class: `get`/`set` used raw `lowercase()`, and
`loadSiteSettings` read origin keys verbatim — now re-keyed on load).
`DomainSettings` map accesses canonicalised. `persistWebRtcGrant`
canonicalises at the call site. **`answerGeolocation` now persists** the
remember choice (DENY on user-deny+remember; ALLOW only when the grant
actually takes effect; nothing when the OS request is denied — the WebRTC
rule). Tests: `PermissionHostKeysTest` 11, `BrowserPrefsStoreTest` +4 P-2
(+3 §15 this session, 15 total).

### P-3 (spec 022 deferred) — DONE

New pure `PendingPermissionQueue.kt`: sealed `PendingPermissionRequest`
(WebRtc / Geolocation) + `PendingPermissionQueue` (ArrayDeque; `enqueue`
returns true when it became the head; `head()`; `completeHead()`;
`denyAll()` fires every callback with its deny value). The host's 5
single-slot fields replaced by ONE queue. `showGeolocationDialog` enqueues
and shows only when head (the clear-grant step moved into
`showNextPendingPermission()`, so a queued request never clears a live
grant before its turn). `onWebRtcPermissionRequest` keeps the stored-grant
fast path (auto-answer never enqueues). `answerPermissionRequest` /
`answerGeolocation` complete the head (wrong-kind head is left queued,
never eaten). Dismiss already denies (`BrowserPermissionDialog`'s
`onDismissRequest` → NeverAllow — the queue preserves it).
Test: `PendingPermissionQueueTest` 6.

### §12 Tabs — 14 rows: 8 done, 4 partial, 2 not started

- **Placement:** `openTab(url)` — blank url → `END_OF_TAB_LIST` ("+"
  blank tab, Chrome behaviour); non-blank url → `AFTER_CURRENT_TAB`
  (link / explicit URL open, 1DM + Chrome). All non-blank `openTab`
  callers verified as "open this link in a new tab". `openPopupTab`
  already `AFTER_CURRENT_TAB`; duplicate-tab path already `AFTER_CURRENT_TAB`.
- **Explicit-index insert:** new `newTabAt(tabInitializer, index)`
  (construction extracted to private `createTab`, `newTab` behaviour
  identical) + pure top-level `clampTabInsertIndex(index, size)` (1DM rule:
  `index < 0 || index >= size` → append). Test: `TabInsertIndexTest` 5.
- **Tab-create failure dialog:** `NeoState.tabCreateFailed` +
  `showTabCreateFailed()` / `dismissTabCreateFailed()` (clears + calls
  bridge); bridge `onTabCreateFailedDismissed()`; host finishes the
  activity when `tabsManager.size() == 0`; `openTab` wraps
  `tabsManager.newTab` in try/catch (returns the placeholder
  `BrowserTab(nextLocalId++, "New tab")` on failure); `showNoTabs`'s
  `newTab` call also guarded. UI: `TabCreateFailedDialog` (non-cancelable;
  "Close" → `dismissTabCreateFailed()`), composed in `NeoDmApp.kt`.
  Tests: 2 new in `NeoStateBrowserTest`.
- **Restore:** `setupTabs` already switches to the persisted current tab
  (`savedRecentTabsIndices.last()`). `restoreTabsOnStartup` is now a real
  setting end-to-end (mirroring `dntEnabled`): `EngineSettings` interface
  + `DataStoreEngineSettings` + `FakeEngineSettings` stub + `NeoState`
  (default true, no reload — applies on next startup) + `NeoSettingsSync`
  load/write-back with echo guard + `SettingsScreen` Browser group
  ToggleRow ("Restore tabs") + host `NeoFulgurisPrefs.restoreTabsOnStartup`
  now `get() = state.restoreTabsOnStartup`. Test: `DataModuleTest`
  round-trip (7 total).
- **Import** (`importTabStoreTabs`, one-time Beta.2 migration): pure
  `shouldImportPersistedTab(profile, url, savedSize)` (blank never imports;
  incognito row never re-opens — its URL must not survive a restart; lone
  saved home page reuses the existing home tab instead of a duplicate).
  The dead `nextTabIncognito` assignment in the loop removed.
  Test: `TabImportDecisionTest` 5.
- **`removeTab` synchronized:** `@Synchronized` on the private
  `removeTab(position)` in `TabsManager.kt`.
- **Session persist predicate:** `shouldPersistTabInSession(isIncognito,
  excludeFromSession)` (see §13). Test: `TabSessionPersistTest` 4.
- **Closed-tab restore:** already exists (spec 022 E-5) — verified, not
  rebuilt; blank tabs never enter Recently closed (added in H).
  Tab-count badge updates on add/remove via `tabNumberListeners` —
  verified, not rebuilt.
- **Partials:** the 9-arg Lightning `newTab` signature is not ported
  (NeoDM TabsManager API differs); restore via RECENT_TAB_INDICES
  (equivalent — no separate `blotab`/`blotabig` keys); URLs persist as
  `PersistedTab` records (url + title + scroll), richer than 1DM's
  StringPair; restore works, but incognito tabs are never restored
  (by design, pinned by test).
- **Not started:** "some flows open at `indexOfCurrentTab()` exactly"
  (no NeoDM flow needs exact-current placement); incognito URLs in a DB
  table deleted after restore (deliberate divergence — incognito URLs are
  never persisted in NeoDM).

### §13 Crash — 11 rows: 7 done, 3 partial, 1 not started

- `WebPageTab` gained `renderProcessCrashed: Boolean` (set from
  `detail.didCrash()` before calling the host) + `excludeFromSession:
  Boolean` (crash-loop protection). Stale-view branch now destroys the
  stale view silently (`runCatching { view.destroy() }`) + returns true.
  URL + title + scroll save already existed via `getModel()` /
  `webViewState()` (`webView?.saveState()`).
- Host: `crashRetries: ConcurrentHashMap<Int, Int>` + `crashCardShowing:
  AtomicBoolean(false)` (one-card guard — `onRenderProcessGone` can fire
  off the main thread) + `clearCrashCard()` helper (clears atomic + state
  flag; replaced all 5 `state.clearTabCrashed()` calls in the host — **I
  initially introduced a self-recursion by replacing the helper's own body
  too; caught and fixed it back**). `onRenderProcessGone` rewritten:
  background → sync only; killed + blank → silent remove (`deleteTabAt`,
  no card); else one-card guard (`compareAndSet`) + retry count++ +
  `showTabCrashed(url, canRetry = canRetryAfterCrash(retries))`.
  `onPageFinished` (current tab only) resets the retry count + clears
  `excludeFromSession`. `reloadCurrent` sets `tab.excludeFromSession =
  true` + clears the guard in BOTH crash branches. `deleteTabAt` drops
  the retry entry, skips Recently-closed capture for blank URLs, clears
  the guard when the closed tab is current.
- `TabCrashedInfo` gained `canRetry: Boolean = true`;
  `showTabCrashed(url, canRetry = true)`; `NeoState.closeCrashedTab()` +
  `closeBrowser()` → bridge `closeBrowser()` (host finishes the activity);
  `CrashedTabCard` now takes `onReload` (only when `canRetry`) +
  `onCloseTab` + `onCloseBrowser` ("Close tab" / "Close browser" buttons
  under Reload). Pure decision functions: `CRASH_RETRY_LIMIT = 3`,
  `shouldSilentlyRemoveCrashedTab(crashed, url)` (blank = null/blank/
  "about:blank" — **first version missed "about:blank" and failed its
  test; fixed the FUNCTION, not the test**), `canRetryAfterCrash(count)
  = count < 3`. Test: `CrashDecisionTest` 5.
- **Partials:** null-EWebView case returns true + destroys silently
  (NeoDM never returns false — the app never crashes on a gone renderer);
  `isLazyLoad()` has no NeoDM equivalent (no lazy-load concept in the tab
  model; the frozen initializer preserves the full model); the "delete the
  tab's saved URLs on retry" row is the `excludeFromSession` session-save
  omission (the engine session file IS NeoDM's live restore source;
  `TabStore`'s live list is empty by design after the one-time import) +
  threshold-3 + closing the tab removes it from the session — no TabStore
  row deletion exists.
- **Not started:** log tags `"Killed but recovered"` + `"WebViewCrash-"`
  (log-tag parity only; not in the §13 build list in FEATURE_MAP §13).

### §14 SSL — 8 rows: 7 done, 1 partial

- `DomainSettings` interface gained `ignoreSslErrors(domain)` +
  `httpsEverywhere(domain)`; app `NeoDomainSettings` implements both from
  `siteSettings(domain)`; both fulguris-core test fakes stubbed.
- `WebPageClient.onReceivedSslError` reworked: (1) remembered per-site
  ignore checked FIRST → `handler.proceed()`, no dialog; (2) one-time
  bypass set `sslBypassOnce: MutableSet<String>` — `remove(error.url)` →
  proceed (entry spent; a fresh navigation prompts again); (3)
  **cancel-first** — `handler.cancel()` BEFORE any dialog is built; (4)
  details via pure `joinSslErrorDetails(details)` (`" - "` joined, no
  "❌ ", no blank lines); (5) dialog callback on Proceed adds the URL to
  `sslBypassOnce` + `webPageTab.loadUrl(error.url)` (the handler is spent
  after cancel, so Proceed reloads). Stranded-tab rule (spec 023 B-02) in
  `answerSslError(false)` untouched. Test: `SslErrorDetailsTest` 3.
- **Third outcome:** kept the `FulgurisHost.showSslErrorDialog` Boolean
  callback UNCHANGED (avoids touching Lane 1's `FakeHost`); "Always ignore
  for this site" is a separate path: `NeoState.answerSslErrorAlwaysIgnore()`
  (captures the request's domain before clearing) → bridge
  `answerSslErrorAlwaysIgnore(domain)` → host persists the per-site flag
  (`siteSettings(host).copy(ignoreSSLErrors = true)` via `prefsStore.set` +
  `domainSettings.refreshSiteSettings`, in `hostScope`) + invokes
  `pendingSslResult(true)` (client reloads with the bypass). UI: third
  button "Always ignore for this site" in the Advanced section next to
  "Proceed anyway (unsafe)". Test in `NeoStateBrowserTest`.
- **SslState → UI wiring:** `NeoState.pageSslInvalid` (default false);
  host `updateSslState` sets it from `sslState == SslState.Invalid`;
  `OmniboxBar` lock is now `https && !pageSslInvalid` (invalid cert shows
  the "Not secure" warning triangle); `openSiteInfo` sets
  `siteInfoIsSecure = https && !pageSslInvalid`.
- **Partial:** `httpsEverywhere` accessor exists but no pipeline step
  consults it (Batch B follow-up).

### §15 Permissions — 12 rows: 10 done, 2 partial

- **Stored-grant consult (geolocation) — the P-2 gap:** `showGeolocationDialog`
  never consulted the stored grant (P-2 fixed the PERSIST, not the consult).
  Now: stored/session DENY → deny at once + blocked message; stored/session
  ALLOW → OS path without a dialog (no clear-grant — we are granting).
  WebRTC already consulted the store; it now also shows the blocked message
  on stored/session DENY.
- **Blocked message** — pure `blockedPermissionMessage(host, permission)`
  ("Location/Camera/Microphone blocked for <host>") + toast on stored/session
  DENY auto-deny for both WebRTC + geolocation (1DM's
  `showAccessBlockedMessage(7)` equivalent — a small notice, not silent).
- **Transient per-host map** — new pure `SessionPermissionOverrides`
  (canonical-host keys, never persisted, dies with the process) + pure
  `resolvePermissionGrant(session, stored)` (session wins). Held by the
  host, consulted FIRST in both request paths. Populated by: AllowThisTime
  (remember=false, allow=true, OS granted → session ALLOW), unremembered
  deny (→ session DENY), OS-denied allow-attempt (→ session DENY, so the
  site does not re-prompt this session). **Behaviour change vs the old
  comment:** an unremembered denial used to mean "ask again next visit";
  it now means "ask again next session" (1DM's transient-map semantics).
  Test: `SessionPermissionOverridesTest` 6.
- **`allowOpenExternalApp` + `askOpenTab`** — fields in `SiteSettings`
  (defaults true / false) + `BrowserPrefsStore` read/write (old rows read
  as defaults) + `DomainSettings` accessors + app impl + 2 fake stubs.
  Wiring: `allowOpenExternalApp` is the outer gate at the top of
  `WebPageClient.launchAppIfNeeded` (off → stay in the browser, no dialog;
  the launchApp YES/NO/ASK override still governs when on).
  **`askOpenTab` decision (recorded):** wired into `onCreateWindow`'s
  ALLOW path — the page-initiated new-tab requests the popup policy would
  otherwise allow (user-gesture `target=_blank` / `window.open` from an
  allowed site). The transport is held until the user answers; a denial
  drops it (the tab never opens). Blocked pop-ups keep the Batch C notice
  (no double gate); the user-initiated link menu is never gated (the user
  already chose it). UI: `OpenTabConfirmDialog` ("<domain> wants to open
  a new tab." / Allow / Block; dismiss = deny), `NeoState.openTabConfirm`
  + `show/answer/dismissOpenTabConfirm` + bridge `answerOpenTabConfirm`.
  Tests: `BrowserPrefsStoreTest` +3 (§15 flags round-trip, defaults,
  origin-key re-key), `NeoStateBrowserTest` +1 open-tab confirm test.
- **WebRTC leak guard** — accessor `blockWebRTCLeak(domain)` on
  `DomainSettings` + app impl + 2 fake stubs + pure decision function
  `shouldApplyWebRtcLeakGuard(blockWebRTCLeak, webRtcEnabled)` + test
  (`WebRtcLeakGuardTest` 3). **The injection itself is Batch D's
  document-start script — the split is recorded here.**
- **File chooser + camera capture** — the picker had NO camera option.
  Built: `FileProvider` (`${applicationId}.fileprovider`, cache-path
  `camera/`, `res/xml/file_paths.xml`); `MainActivity.takePictureLauncher`
  (TakePicture, photo → cache file, cancel → empty list) +
  `cameraPermissionLauncher` (RequestPermission; deny → empty list) +
  `createCameraPhotoUri()`; `NeoState.fileChooserOptions` +
  `FileChooserSource` (FILES / CAMERA) + `onFileChooserSource` hook +
  pure `shouldOfferCamera(acceptTypes)` (image type / `*/*` / no
  restriction → camera; document-only → never); `FileChooserSourceDialog`
  ("Take a photo or pick a file." / Camera / Files; dismiss = cancel via
  `browserBridge.answerFileChooser(emptyList())`). The hook routes: an
  image-accepting input shows the source choice; any other input goes
  straight to the picker with no extra tap. CAMERA permission is declared
  in the manifest already. Tests: `shouldOfferCamera` 7 assertions +
  options flow in `NeoStateBrowserTest`.
- **JS alert/confirm** — verified existing (spec 021 A-14): `jsDialog`
  state + `BrowserJsDialog` composition + host `answerJsAlert` /
  `answerJsConfirm` — ticked done, not rebuilt.
- **Partials:** the permission dialog IS dismissible (dismiss = NeverAllow)
  where 1DM's is non-cancelable — deliberate divergence; WebRTC leak
  guard injection is Batch D's (accessor + decision done here).

### H test evidence (XML-parsed, fresh mtimes)

- `:app` 82 — `BrowserPrefsStoreTest` 15, `PendingPermissionQueueTest` 6,
  `SessionPermissionOverridesTest` 6, `NeoStateBrowserTest` 45,
  `CrashDecisionTest` 5, `TabImportDecisionTest` 5.
  Logs: `/tmp/h-test-run18g.log` (66/0: the three §15 classes),
  `/tmp/h-test-run20c.log` (Crash/Import 10/0), `/tmp/h-test-run5.log`
  (P-2/P-3 batch, 57/0 at the time), `/tmp/h-test-run14.log`
  (DataModuleTest 7/0 + NeoStateBrowserTest 41/0 at the time).
- `:core-data` 7 — `DataModuleTest` (1 new restore-tabs round-trip).
- `:feature-browser` 11 — `PermissionHostKeysTest`
  (`/tmp/h-test-run19.log`, 11/0).
- `:fulguris-core` 15 — `TabInsertIndexTest` 5, `TabSessionPersistTest` 4,
  `SslErrorDetailsTest` 3, `WebRtcLeakGuardTest` 3
  (`/tmp/h-test-run20c.log`, 15/0).
- **Total H: 115 / 0 failures.**

## Deliberate behaviour changes (flag for the owner)

1. Mixed-content NEVER_ALLOW for all tabs (Batch A) + media-gesture true
   (Batch A) + tab placement current+1 (H §12) + popup default BLOCK +
   notice (Batch C).
2. Clipboard prompt is now opt-in-gated (G2 — `clipboardCapture` pref,
   default OFF; was ungated in Phase 3.12).
3. Restore-tabs is now a real toggle (H §12, default ON).
4. SSL: cancel-first + "Always ignore for this site" (H §14).
5. Crash card: no Reload at threshold 3; blank tabs never enter Recently
   closed (H §13).
6. Unremembered permission denial now means "ask again next session"
   (session DENY), not "ask again next visit" (H §15).
7. File inputs that accept images now show a Camera/Files choice (H §15).
8. Sites with `askOpenTab` on now confirm before opening a new tab
   (H §15 — default OFF, so nothing changes until a site is set).
9. Geolocation stored-ALLOW now skips the dialog (H §15 — was prompting
   every time despite the stored grant).

## Files changed (G2+H, this lane)

New: `core-engine/.../engine/PartPercents.kt`, `ResumeStore.kt`,
`DownloadServiceCommand.kt`; `feature-downloads/.../downloads/DownloadScheduleEvaluator.kt`;
`app/.../execution/DownloadScheduleRunner.kt`; `app/.../neo/PendingPermissionQueue.kt`,
`SessionPermissionOverrides.kt`; tests `PartPercentsTest`, `ResumeStoreTest`,
`SmartResumeTest`, `DownloadServiceCommandTest`, `AvLegTest`,
`DownloadScheduleEvaluatorTest`, `DownloadScheduleRunnerTest`,
`BootHandlerTest` (+3), `DownloadServiceIntentTest`, `PermissionHostKeysTest`,
`PendingPermissionQueueTest`, `TabInsertIndexTest`, `TabSessionPersistTest`,
`TabImportDecisionTest`, `CrashDecisionTest`, `SslErrorDetailsTest`,
`SessionPermissionOverridesTest`, `WebRtcLeakGuardTest`.
Edited (mine): `EngineImpl.kt`, `DownloadEngine.kt`, `ErrorClassifier.kt`,
`RecoveryReport.kt`, `Doctor.kt`, `PlaylistDownloader.kt`, `RemuxStep.kt`,
`DownloadEntity.kt`, `ResumeRecord.kt`, `DownloadDao.kt`,
`DownloadRepository.kt`, `EngineSettings.kt`, `DataStoreEngineSettings.kt`,
`DownloadService.kt` (rewritten), `BootReceiver.kt`, `MainActivity.kt`
(clipboard listener + file-chooser camera), `AppModule.kt`,
`DownloadNotifications.kt`, `SchedulerEngine.kt`, `NeoState.kt`,
`NeoSettingsSync.kt`, `SettingsScreen.kt`, `FulgurisBrowserHost.kt`,
`BrowserPrefsStore.kt`, `BrowserChrome.kt` (`SiteSettings` fields),
`DomainSettings.kt`, `WebPageClient.kt` (SSL rework + app-launch gate),
`WebPageTab.kt`, `TabsManager.kt`, `SitePermissionStore.kt`,
`BrowserDialogs.kt`, `NeoDmApp.kt`, `AndroidManifest.xml`,
`res/xml/file_paths.xml` (new), `TabStore.kt` (import decision),
`DataTest.kt` (fake stubs), test fakes for the new interface/repository
methods (`EngineTestFakes`, `DownloadDetailTest`, `DownloadsListTest`,
`DownloadCommandsTest`, `ArchitectureTest`, `ChunkRunnerTest`,
`FulgurisDownloadListenerTest`, `WebViewSettingsApplierTest`,
`NeoStateBrowserTest`, `NeoStateDownloadEditorTest`).

## Cross-lane edits this session (Lane 1's Batch D files — flag for review)

My §15 tests were blocked by Lane 1's in-flight Batch D code not compiling.
Three minimal, mechanical fixes, all in files Lane 1 owns, all flagged here
so Lane 1 / the parent can review them (no logic of theirs was changed):

1. `fulguris-core/.../documentstart/DocumentStartScripts.kt:250` — KDoc
   contained ``text/*`` inside a block comment; Kotlin's nested comments
   made it swallow the rest of the file ("Unclosed comment"). Changed one
   word to "text wildcard". (The same trap broke MY OWN two KDocs this
   session — `image/*` in `MainActivity.kt` and `NeoState.kt` — fixed the
   same way. Lesson: never write `image/*` / `text/*` inside a `/** */`
   comment.)
2. `fulguris-core/.../documentstart/JsBridge.kt:40,46` — two default
   lambdas `{}` did not match their declared types
   (`(String, String) -> Unit`, `(String, String, String) -> Unit`);
   changed to `{ _, _ -> }` / `{ _, _, _ -> }` (still no-ops).
3. `app/.../neo/FulgurisBrowserHost.kt:1588,1597` — Lane 1's
   `confirmHideElement` / `dismissHideElementConfirm` set
   `state.hideElementConfirm = null`, but the property has a `private set`
   in NeoState. Both assignments were dead: NeoState already clears the
   state before calling the bridge. Deleted the two lines (zero behaviour
   change). Lane 1 fixed the adjacent `WebPageTab` mediaCaptureSink JVM
   clash themselves (custom setter, 12:24:07) — I did not touch it.

## Not verified / open

- **Phone verdict:** nothing is VERIFIED until the owner confirms on his
  phone (Beta.6 APK comes after ALL batches A–H are green: parent-run VPS
  build + CI + phone verdict).
- **`DownloadProgress.maybeEmit` freeze** (stops emitting after
  `fullSpeedWhenAway` flips back) — NOT this lane's scope; needs an engine
  lane.
- **Batch D (document-start scripts + JsBridge)** is still running in
  parallel (Lane 1); the WebRTC leak-guard injection lands there.
- **Batch E, F, G1** are Lane 1's chain; G2+H are done from this lane's side.
- **C-01** (official Google G logo) still blocked on the owner's asset.
- **FFmpeg acquisition route** (Batch I): MediaMuxer covers MP4-holdable
  codecs; non-holdable codecs get `conversionNeeded=true` until FFmpeg lands.

# Proof — Spec 025 G2+H UX follow-up (UX-02, UX-03, UX-06, UX-11, UX-12, UX-15, UX-16, UX-23)

Date: 2026-12-02. Lane: G2+H UX follow-up (the 8 UX rows the G2+H lane did not
build — its brief predated the UX audit merge). All 8 rows done; checklist
§29 ticked in `1dm-parity.md`. Scoped tests only (shared 2048m daemon, fresh
log per run, ElementTree counts, XML freshness by mtime).

## Rows completed (8/8)

### UX-02 Browser history screen — done
- New pure model `HistoryFilters.kt` (`:app`, model package — NeoState does
  not import UI): `HistorySort` (newest / oldest / name A–Z), `HistoryRange`
  (all / today / last 7 / last 30 days), pure `sortHistory` (name = title
  case-insensitive, blank title falls back to URL, then newest first), pure
  `filterHistoryByRange` (today = calendar day in the device zone; 7/30d =
  rolling windows `now - Nd .. now`, future-dated entries excluded),
  `historyDayOf`.
- NeoState: `historySort` / `historyRange` (defaults newest / all) +
  `applyHistorySort` / `applyHistoryRange`; `historyLimitEntries` (default
  `MAX_HISTORY_ENTRIES` = 1000) + `HISTORY_LIMIT_MIN` = 100 +
  `applyHistoryLimitEntries` (clamps 100..1000, prunes the list, invokes
  `onHistoryChange` + `onHistoryLimitChange`) + `loadHistoryLimitEntries`
  (clamps, no persist, no prune); `setHistory` and `recordVisit` now prune
  by `historyLimitEntries`. Row actions: `openHistoryInNewTab` (bridge
  `openTab(url, false)`; no bridge → local tab + pageUrl),
  `openHistoryInBackgroundTab` (bridge `openTabInBackground`; no bridge →
  local tab, no pageUrl change), `openHistoryInIncognitoTab` (availability
  check + toast like `openIncognitoTab`; bridge `openTab(url, true)`),
  `copyHistoryLink` (bridge `copyLink`; no bridge → toast), `shareHistoryEntry`
  (bridge `shareUrl(url, title)`; no bridge → toast).
- Bridge gains `openTabInBackground(url, incognito)`, `shareUrl(url, title?)`,
  `copyLink(url)`. Host (`FulgurisBrowserHost`, `:app` — not a Batch E file):
  `openTabInBackground` mirrors `openTab` (same incognito guard,
  UrlInitializer, AFTER_CURRENT_TAB position, same tab-create-failure path)
  but skips `tabChanged` + `pageUrl`/`desktopSite` changes; `shareUrl` /
  `copyLink` mirror `shareCurrentPage` / `copyCurrentLink`.
- `HistoryStore`: `LIMIT_KEY` (int), `loadLimit()`, `saveLimit(limit)`
  (coerce 1..1000), `save()` now enforces the stored limit (was
  `take(MAX_ENTRIES)`). MainActivity loads the limit BEFORE the list and
  wires `onHistoryLimitChange` → `historyStore.saveLimit`.
- `HistoryScreen` (BrowserLibrary.kt) rewritten: pipeline range → search →
  sort, then day-group; range chips + sort menu + "Limit: N" button → limit
  dialog (100/250/500/1000); per-row trailing ⋮ menu (Open in new tab / Open
  in background tab / Open in incognito tab / Copy link / Share); Trash
  delete + "Clear all" kept. `LibraryRow` gains an optional `trailing` slot
  (Bookmarks callers unaffected).
- Limit semantics: the limit is a cap on stored entries, not a display
  filter — applying a lower limit prunes the stored list (and persists the
  pruned list). The dialog offers 100/250/500/1000; the clamp floor is 100.

### UX-03 Clear browsing data — done (already built, verified, not rebuilt)
- Already built in spec 021 A-06: menu item → `state.requestClearBrowsingData()`
  → `ClearBrowsingDataDialog` (time range Last 15 min / hour / 24h / 7d / 4w /
  All time + history/cookies/cache checkboxes) → `confirmClearBrowsingData`
  (NeoState). Covered by 4 existing NeoStateBrowserTest tests (dialog opens,
  All-time clears all + bridge Triple(true, true, true), Last-hour keeps older
  entries, nothing-checked does nothing). No code change needed.

### UX-06 Login using external browser — done (already built, 2 tests added)
- Already built: menu item "Open in external browser" → `state.openInExternalBrowser()`
  (toasts "Open a page first" when no page) → `FulgurisBrowserHost.openInExternalBrowser()`
  (Intent ACTION_VIEW with the current URL, NEW_TASK flag, toast "No browser
  can open this link" on failure). This lane added 2 NeoStateBrowserTest
  tests (calls bridge with a page; toasts + no call without a page) and the
  `openInExternalBrowserCalls` recording in FakeBridge.

### UX-11 Navigation-gesture override — done
- Settings: `EngineSettings` gains 4 keys (`gestureLeftTopToBottom` /
  `gestureLeftHeightDp` / `gestureRightTopToBottom` / `gestureRightHeightDp`,
  DataStore keys `gesture_left_*` / `gesture_right_*`, defaults true/200/
  true/200; height setter coerces 0..999); `FakeEngineSettings` mirrors them.
- NeoState fields (same defaults, no private set — sync assigns directly) +
  `onGestureOverrideChanged` hook + `applyGestureLeft` / `applyGestureRight`
  (clamp 0..999, no-op when unchanged, invoke hook).
- `NeoSettingsSync`: 4 load blocks + 4 write-back blocks; pure helpers
  `isValidGestureHeightInput` (0..999) + `parseGestureHeightDp`.
- SettingsScreen: `SectionTitle("ADVANCED")` + Group after RELIABILITY with
  1DM's caveat restated ("Override system navigation gesture — it depends on
  your device, so it may not work as expected."), per-edge ToggleRow ("Left
  edge swipe", "Top to bottom goes back") + SettingRow showing `"${dp} dp"`
  → `GestureHeightDialog` (0–999, 0 = off for that edge; Save validates via
  `parseGestureHeightDp`).
- Pure detector `GestureOverrideDetector.kt` (shared `GestureEdge` enum —
  the SettingsScreen-private copy was removed): the zone is a top-anchored
  strip of `heightDp` on the edge, 24 dp wide; a swipe starting inside it
  that travels down ≥ 48 dp with ≤ 24 dp horizontal drift fires BACK (left)
  / FORWARD (right). Only the release position counts — a swipe that turns
  back up before release is abandoned. `onCancel` forgets the gesture.
- Host wiring (`FulgurisBrowserHost`): `applyGestureOverride()` sets
  `systemGestureExclusionRects` on the current tab's WebView (top-anchored,
  24 dp wide per enabled edge; a not-yet-laid-out view retries via `post`
  so the right edge's rect is never computed from a zero width) + a
  non-consuming touch listener (always returns false, so scrolling and taps
  are unaffected) that feeds the detector and calls `goBackCurrent()` /
  `goForwardCurrent()`. Called from `registerView` (every newly hosted
  WebView) and via `state.onGestureOverrideChanged` (settings change).
- Defaults: both edges ON at 200 dp. Device-dependence caveat: the override
  depends on the device's gesture handling and may not work as expected on
  every device (stated in the Settings copy, as in 1DM).

### UX-12 Disabled file-picker guidance — done
- `MainActivity.launchFilePicker` checks `isFilePickerAvailable` (an
  `ACTION_GET_CONTENT` intent with the type, `queryIntentActivities` with
  `MATCH_DEFAULT_ONLY`) before launching: when no app can pick the type, the
  page's file request is answered empty (`fileChooserResult(emptyList())` —
  it never hangs) and `neoStateRef.filePickerUnavailable = true`.
- NeoState flag `filePickerUnavailable` + `dismissFilePickerUnavailable()`;
  `FilePickerUnavailableDialog` (BrowserDialogs.kt, composed in NeoDmApp next
  to the source-choice dialog): "No file picker found — enable or install the
  system Files app, then try again."
- Boundary: the CAMERA path is out of scope for this row (no camera app is a
  separate failure); the guidance covers the file picker only.

### UX-15 Per-download scheduler — done (dialog + persistence)
- `DownloadScheduleDao` gains `observeAll(): Flow<...>`; `DownloadRepository`
  gains `getSchedule` / `upsertSchedule` / `deleteSchedule` /
  `observeSchedules` (interface + Room impl with writeMutex +
  InMemoryRepository + the test fakes).
- `DownloadCommands` gains `observeSchedules()` / `getSchedule(id)` /
  `setSchedule(entity)` (stamps `updatedAt`) / `clearSchedule(id)`.
- `DownloadsListViewModel`: `RowUi.scheduled` (true when a schedule row
  exists, enabled or not); `scheduledIds` StateFlow from
  `commands.observeSchedules()` — declared BEFORE `rows` (property
  initializers run in declaration order; declaring it after caused an
  init-order NPE risk); `ScheduleDialogState` + `openScheduleDialog` /
  `closeScheduleDialog` / `saveSchedule` / `removeSchedule`.
- New `ScheduleDialog.kt`: enabled switch, start/end HH:MM fields, Wi-Fi-only
  switch (wifiOn/wifiOff mirror wifi), Remove button when a row exists,
  invalid times → inline error; pure `parseTimeOfDay` (STRICT HH:MM — 2-digit
  parts, "9:30" → null) + `formatMinutes`.
- `DownloadsListScreen`: per-row ⋮ menu ("Schedule…" on every row), "Scheduled"
  indicator under the status line (testTag `scheduled-indicator`), dialogs
  wired, `fileOpMessage` shown as a Toast then cleared.
- KNOWN GAP (flagged, not silently shipped): `DownloadScheduleRunner` has NO
  production driver — no call site outside its test. The per-download
  schedule rows persist and the runner honors them when driven, but nothing
  drives `evaluate()` on a tick or network change today. This is a G2-scope
  follow-up (the same gap affects the existing global scheduler UI). The
  UX-15 row (dialog + persistence) is complete; schedules do not fire until
  the driver lands.

### UX-16 Post-download file ops — done
- New pure `PostDownloadFileOps.kt` (`:core-engine`): `decodeAesKeyOrIv`
  (base64; keys 16/24/32 bytes, IV exactly 16; null on bad base64/wrong
  length), `decryptAesCbc` (AES/CBC/PKCS5Padding via CipherInputStream, 64 KiB
  buffer), `mergeStreams`, `splitBaseName` (strips trailing `.NNN` 3-digit
  suffix only), `findSplitParts` (contiguous run from 001), `findAllSplitParts`
  (every part, numeric order — force-merge path), `missingSplitParts`.
- New `PublishedFileOps.kt` (`:core-engine`): interface (`queryPublished`,
  `openInput`, `listPublished`, suspend `resolveCollision`, `insertStream` —
  insert with IS_PENDING, write, clear pending, return URI; write failure
  deletes the pending entry and rethrows) + `MediaStorePublishedFileOps` impl.
  `EngineModule.providePublishedFileOps` added.
- `DownloadCommands`: `FileOpResult` (`Done(fileName, uri, warning?)`,
  `NotFound`, `Unavailable`, `NoSplitParts`, `IncompleteParts(missing)`,
  `Failed(reason)`) + `decryptFile(id, keyB64, ivB64)` (Unavailable when ops
  null; NotFound for unknown id / no publishedUri; "Invalid key…"/"Invalid
  IV…" before touching the file; output `<name>.decrypted` via
  resolveCollision; wrong key → "Decryption failed — the key or IV is wrong,
  or the file is corrupt"; the original is kept) + `mergeSplitFiles(id, force)`
  (NoSplitParts when no parts or a lone part without force;
  IncompleteParts(missing) on a gap without force; force merges all found
  parts with warning "Merged without part N"; output `<base>` via
  resolveCollision; parts kept). `DefaultDownloadCommands` gains a nullable
  `publishedFileOps` param; `DownloadCommandsModule` injects it.
- ViewModel: `fileOpMessage` StateFlow + `clearFileOpMessage` +
  `decryptFile` / `mergeSplitFiles` + pure `fileOpMessageFor`. Row menu:
  "Decrypt file…", "Merge split files", "Force-merge" on COMPLETED rows only.
- Decrypt semantics: AES-CBC only; the key/IV are base64 text entered in the
  dialog (`DecryptDialog` in ScheduleDialog.kt); the decrypted file is a NEW
  file (`<name>.decrypted`), the original is never overwritten.

### UX-23 A/V links chooser dialog — done
- `DownloadEditorTarget` gains `audioUrl: String? = null` (url = video leg);
  new `NeoState.openDownloadEditorForAv(videoUrl, audioUrl, fileName?,
  mimeType?, sizeBytes?)` (entry point for Batch F's Grabber);
  `confirmDownloadEditor(name, parts, folder, videoUrl = null, audioUrl =
  null)` — edited URLs pass through, `EnqueueRequest.audioUri` set from the
  audio leg (existing `EnqueueRequest.audioUri` / `DownloadEntity.audioUri`
  from G2). The dialog shows editable "Video link" + "Audio link" fields
  when `target.audioUrl != null`; Start passes them. `openDownloadEditor(media)`
  unchanged (DetectedMedia has no audio URL field).

## Files changed

New files (9: 5 main + 4 test):
- `app/src/main/java/com/neodm/ui/model/HistoryFilters.kt` (UX-02)
- `app/src/main/java/com/dreamsofts/neodm/neo/GestureOverrideDetector.kt` (UX-11)
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/PostDownloadFileOps.kt` (UX-16)
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/PublishedFileOps.kt` (UX-16)
- `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/ScheduleDialog.kt` (UX-15/16)
- `app/src/test/java/com/dreamsofts/neodm/neo/GestureOverrideDetectorTest.kt` (UX-11)
- `app/src/test/java/com/dreamsofts/neodm/neo/GestureHeightInputTest.kt` (UX-11)
- `app/src/test/java/com/neodm/ui/model/HistoryFiltersTest.kt` (UX-02)
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/PostDownloadFileOpsTest.kt` (UX-16)

Edited (main):
- `app/src/main/java/com/neodm/ui/model/NeoState.kt` (UX-02/06/11/12/23)
- `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt` (UX-02/06/11)
- `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt` (UX-02/12)
- `app/src/main/java/com/neodm/ui/screens/BrowserLibrary.kt` (UX-02)
- `app/src/main/java/com/dreamsofts/neodm/neo/HistoryStore.kt` (UX-02)
- `app/src/main/java/com/dreamsofts/neodm/neo/NeoSettingsSync.kt` (UX-11)
- `app/src/main/java/com/neodm/ui/screens/SettingsScreen.kt` (UX-11)
- `app/src/main/java/com/neodm/ui/screens/BrowserDialogs.kt` (UX-12)
- `app/src/main/java/com/neodm/ui/NeoDmApp.kt` (UX-12)
- `app/src/main/java/com/neodm/ui/screens/DownloadEditorDialog.kt` (UX-23)
- `core-data/src/main/java/com/dreamsofts/neodm/data/DownloadScheduleEntity.kt` (UX-15, DAO `observeAll`)
- `core-data/src/main/java/com/dreamsofts/neodm/data/DownloadRepository.kt` (UX-15)
- `core-data/src/main/java/com/dreamsofts/neodm/data/EngineSettings.kt` (UX-11)
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/di/EngineModule.kt` (UX-16)
- `automation/src/main/java/com/dreamsofts/neodm/automation/DownloadCommands.kt` (UX-15/16)
- `automation/src/main/java/com/dreamsofts/neodm/automation/DownloadCommandsModule.kt` (UX-16)
- `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/DownloadsListViewModel.kt` (UX-15/16)
- `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/DownloadsListScreen.kt` (UX-15/16)

Edited (tests / fakes):
- `app/src/test/java/com/neodm/ui/model/NeoStateBrowserTest.kt` (UX-02/06/11/12)
- `app/src/test/java/com/neodm/ui/model/NeoStateDownloadEditorTest.kt` (UX-23)
- `automation/src/test/java/com/dreamsofts/neodm/automation/DownloadCommandsTest.kt` (UX-15/16)
- `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadsListTest.kt` (UX-15/16)
- `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadDetailTest.kt` (fake updated)
- `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AddDownloadTest.kt` (fake updated)
- `app/src/test/java/com/dreamsofts/neodm/quickaccess/QuickAccessTest.kt` (fake updated)
- `app/src/test/java/com/dreamsofts/neodm/UiRoutingTest.kt` (fake updated)
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineTestFakes.kt` (UX-11/15 fakes)

## Test results (scoped, 154 tests / 0 failures)

All runs: shared 2048m daemon (`-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`),
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, fresh log per run,
counts parsed from JUnit XML with ElementTree (mtime = UTC).

| Run | Log | Class(es) | Tests | Failures |
|---|---|---|---|---|
| 1 | `~/workspace/g2hux-postdownload7.log` | `:core-engine` PostDownloadFileOpsTest | 7 | 0 |
| 2 | `~/workspace/g2hux-commands2.log` | `:automation` DownloadCommandsTest | 16 | 0 |
| 3 | `~/workspace/g2hux-downloads2.log` | `:feature-downloads` DownloadsListTest + DownloadDetailTest | 16 + 3 | 0 |
| 4 | `~/workspace/g2hux-app3.log` | `:app` NeoStateBrowserTest + HistoryFiltersTest + NeoStateDownloadEditorTest + GestureOverrideDetectorTest + GestureHeightInputTest | 61 + 4 + 25 + 7 + 2 | 0 |
| 5 | `~/workspace/g2hux-app4.log` | `:app` QuickAccessTest + UiRoutingTest | 4 + 2 | 0 |
| 6 | `~/workspace/g2hux-downloads3.log` | `:feature-downloads` AddDownloadTest | 7 | 0 |

Total: **154 tests / 0 failures** (XML mtimes 13:28:40–13:35:22 UTC,
2026-12-02). The `:app` runs also prove the tree compiles against the
current `:fulguris-core` (Batch E's tree) — the 18:02 PKT
`ServiceWorkerDownloadBridge` / `DirectContext` compile breakage is gone.

## Fixes found during verification (all in this lane's scope)

1. **CipherInputStream swallows the wrong-key error (real bug, UX-16).**
   `PostDownloadFileOpsTest` failed once: `decryptAesCbc` with a wrong key
   threw `IOException` (cause `BadPaddingException`), not `BadPaddingException`
   — `CipherInputStream` wraps the padding failure. That meant
   `decryptFile`'s specific "the key or IV is wrong" branch could never
   fire; a wrong key would have reported the generic "Could not decrypt the
   file". Fixed in `decryptAesCbc`: the `IOException` is unwrapped and the
   crypto cause rethrown (documented in the KDoc), so callers see the crypto
   exception directly. Test passes as written (7/0).
2. **Trailing-lambda rebind (test-only, UX-16).** Adding `publishedFileOps`
   as the last `DefaultDownloadCommands` parameter re-bound the trailing
   lambda in two pre-existing `remove` tests from `deletePublishedFile` to
   `publishedFileOps`. Fixed with named arguments; also made the `finishedRow`
   test helper `suspend` (it calls suspend `repo.insert`). No other call
   sites affected (grep-verified).
3. **MainActivity field name (UX-12).** `launchFilePicker` referenced
   `neoState`, which is a `setContent` local — the field is `neoStateRef`.
   Fixed to `neoStateRef?.filePickerUnavailable = true`.
4. **JVM signature clash (UX-02).** `var historySort/historyRange/
   historyLimitEntries` with `private set` already generate JVM setters
   `setHistorySort/setHistoryRange/setHistoryLimitEntries`, clashing with
   the explicit functions of the same names. Renamed the functions to
   `applyHistorySort` / `applyHistoryRange` / `applyHistoryLimitEntries`
   (the codebase's `applyX` pattern) and updated the BrowserLibrary +
   test call sites. No other `setX` clash in NeoState (verified).

## Verification friction (environment, not code)

- `:app` tests could not run until ~18:28 PKT: Batch E was mid-flight in
  `:fulguris-core` (compile errors in `ServiceWorkerDownloadBridge.kt` /
  `DirectContext.kt` at 18:02 PKT) and its daemon held the journal-1 lock
  while building. Two runs failed on the journal lock (logs
  `g2hux-postdownload5/6.log`, owner PID 1828 — the shared 2048m daemon,
  actively building, not stale); waited for it to go idle and retried.
  One `:core-engine` run was killed by a service restart mid-build (log
  `g2hux-postdownload4.log`, 2 lines only) and was re-run.
- No full `:app` suite run (OOM rule). No SSH/VPS/push. No Batch E files
  edited. No engine download-path changes, no MCP/NIA/dual re-add, no
  Beta.5 APK touch, warn-before-data dialog untouched, custom Compose UI
  intact.

## Behaviour changes to flag in the Beta.6 handover

- UX-11: both gesture edges default ON at 200 dp — a top-to-bottom swipe
  from the left edge now goes back, from the right edge forward, and the
  system back gesture is excluded inside those strips. Device-dependent
  (stated in Settings).
- UX-12: a file input on a device with no picker app now answers the page
  empty immediately and shows a guidance dialog (previously the request
  would have gone to a launcher with no handler).
- UX-02: applying a lower history limit prunes the stored history (not
  just the display).
- UX-16: decrypt writes a NEW `<name>.decrypted` file; the original is
  never overwritten. Force-merge merges all found parts with a warning
  naming the missing part.

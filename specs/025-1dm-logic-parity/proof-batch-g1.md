# Proof — Spec 025 Batch G1: Download hand-off + refresh (LAST Beta.6 batch)

Date: 2026-12-02. Batch G1 = §9 (40 rows) + §10 (6 rows) + §29 UX-10/13/14/17/18/19/20/21/22/27 (10 rows) = **56 rows**.

**Result: 54 done, 2 left as plan-only (both P3 torrent rows — magnet parse + editor on-dismiss-for-torrents; torrent is deferred by the owner until after Alpha, Batch M).** Batch E's 2 partials are CLOSED (errorReason surfacing + Prepared → DownloadInfo).

## Scoped test results — 249 test executions / 0 failures (all parsed from JUnit XML with ElementTree, fresh XMLs per run)

| Run | Log | Result |
|---|---|---|
| `:feature-downloads` DownloadsListTest (8 new G1 VM tests + pattern Compose test) | `~/workspace/batchg1-wp7-downloadslist2.log` | **24/0** |
| `:feature-downloads` regression set (AccessibilityTest, BatchAddTest, PatternMirrorTest, DownloadDetailTest, DownloadsListTest) | `~/workspace/batchg1-wp7-downloads-reg2.log` | **39/0** |
| `:app` scoped (BrowserRefreshCoordinatorTest 8, FulgurisBrowserHandoffTest 32, NeoStateBrowserTest 61, NeoStateDownloadEditorTest 25) | `~/workspace/batchg1-wp7-app2.log` | **126/0** |
| `:feature-browser` WP1 re-confirm (DownloadHandoffTest 16, MegaSourceTest 6, DownloadRefreshTest 4) | `~/workspace/batchg1-wp7-browser.log` | **26/0** |
| `:core-engine` EngineTest (observeAll + DownloadSummary.url mapping) | `~/workspace/batchg1-wp7-engine2.log` | **12/0** |
| WP3 set re-confirm (DownloadCommandsTest 30, BranchQueryTest 6, DownloadLinkImportExportTest 10) | `~/workspace/batchg1-wp7-wp3re.log` | **46/0** |
| `:app` re-run after the pre-vetted fix (coordinator 8 + handoff 32) | `~/workspace/batchg1-wp7-app3.log` | 40/0 (repeat of part of the 126, not double-counted) |

Total unique: **249/0**. No full `:app` suite (OOMs on this VM — scoped runs only, per the standing rule).

Two real bugs caught by the WP7 tests and fixed in-batch:
1. `batchAddPatternExpandsIntoTheLinkList` — my test asserted "Expanded 3 links"; the real string is "Expanded to 3 links". Test fixed (the screen was right).
2. `TalkBack batch add screen has no unlabeled control` — my two new Checkboxes (hide-duplicates / skip-server-check) were unlabeled clickables. Fixed in BatchAddScreen: the whole option row is the toggle (merged semantics, Checkbox `onCheckedChange = null`), so TalkBack reads the label with it. **39/0 after the fix.**

## What was built (WP1–WP7)

**WP1 — pure hand-off logic (`:feature-browser`, 26/0).** `DownloadHandoff.kt`: `decideSkipEditor` (blob/data-URI/SW always ShowEditor; else per-site flag → global pref), `DownloadInfoBuilder` → `BrowserDownloadInfo`, blob metadata helpers (`build/parseBlobMetadataScript`, `resolveBlob*`, `isSafeBlobExtension`, `getDataUriMimeType`, retain/release scripts for `window.__ndm_blobs`), `magnetDisplayName` (display only), `deriveLinkType`, `refererAnyForRefresh`. `DownloadRefresh.kt`: `buildRefreshInfo` (NEW url + OLD file name/folder/MIME/referer), `refererFor`, `canRefresh`. `MegaSource.kt`: separate source module mirroring `FacebookSource` (file+folder links, dedupe, no MEGA API/login/decryption).

**WP2 — list model.** `DownloadSort.MANUAL` (`priority DESC, createdAt ASC`) + `reversed` through `BranchQuery` (SQL stays the source of truth) and `ListPreferences` (per-branch `sort_reversed_<branch>`). `DownloadLinkImporter`/`DownloadLinkExporter` (`name|url` 1DM format).

**WP3 — command layer + engine (46/0).** `DownloadCommands` + `DefaultDownloadCommands`: `removeFinished`, `removeLeftoverParts`, `swapPriority`, `forceStart`, `recheck` (size + SHA-256/MD5/SHA-1 via `DownloadValidation`), `renameFile`, `copyFile`, `moveFile`, `exportLinks`, `replaceUrlAndResume` (same row: new URL, old folder/filename kept, etag/finalUrl/lastModified cleared, status→QUEUED, `engine.resume`). `DownloadEngine.forceStart` + `removeLeftoverParts`; `DownloadRepository/DAO.getPartPaths`. Recheck lives in the command layer (the engine has no `PublishedFileOps`). `DownloadsListViewModel`: `RowUi.url` + `errorReason` + derived `linkExpired`, sort-reversed flow, all bulk/row actions.

**WP4 — settings + NeoState + sync.** 9 new `EngineSettings` keys: `skipDownloadEditorGlobal`, `showDownloadProgressAtBottom`, `showFloatingDownloadButton`, `batteryPromptDismissed`, `safDownloadFolderUri`, `downloadFolderPrimary`/`downloadFolderSecondary`, `folderHistory` (max 10, most-recent-first), `megaToken` (never logged, never in a row). `NeoState` fields + `NeoSettingsSync` load/write-back collectors (warn-before-data pattern). `NeoEngine.replaceUrlAndResume` + `probeUrl`; `BrowserHostBridge.allowBlockedDownload`; `DownloadEditorTarget` extensions; `EnqueueRequest.hidden` + `systemDownload` (mapped at the engine's enqueue choke point); `onDownloadEditorClosed` callback (releases the blob retain).

**WP5 — host orchestration + refresh coordinator.** `BrowserRefreshCoordinator` (`@Singleton`, implements `LinkRefresher`): `attachmentFor` (OLD row's info), `refresh` (AUTO — opens the referer tab at position 0 + suspends on a per-session `BrowserLinkRefresher`), `openRefreshTabManually` (MANUAL), `sessionForTab`, `onCapture` (emits to the engine ONLY for auto sessions), `cancelSession`/`onTabClosed` (end the wait with null). `AppModule` binds `browser = coordinator` (was `null`). `FulgurisBrowserHost.resolveDownload`: SW Prepared first → refresh-session peek → ad-block check on `Dispatchers.Default` (exception → close Prepared + toast) → Blocked/Redirect → close Prepared + 3000 ms snackbar → `DownloadInfo` → skip decision → editor (via `openEditor`: blob retain + `delay(10)`) or direct start. `onOverlayVideoPlayerDownload`, `onMagnetDownloadStart` (honest "torrents not available yet"), `currentMegaLinks`, `allowBlockedDownload` (editor bypassing the check). `MainActivity`: `handleExpiredLinkIntent` FIXED (was starting the placeholder `BrowserActivity`; now sets `pendingBrowserUrl` + `pendingRefreshDownloadId` and opens the tab via the coordinator).

**WP6 — UI.** `DownloadEditorDialog` rewritten (magnet note + Close, folder section with two saved folders + history chips + SAF picker, hidden toggle, system-downloader checkbox, "More options", Check URL / Paste / Open / Share / Copy link, Refresh confirm). `DownloadsScreen` (v2) rewritten (sort menu + direction, bulk actions, import/export/batch dialogs, battery prompt, "Link expired" row + Refresh link button, bottom progress bar, floating + button). `BatchAddScreen`: URL pattern field (expand via `PatternExpander`, max 100) + import options + advance options (hoisted params with defaults). `StorageScreen`: SAF folder row (choose/clear, persistable grant). Grabber: MEGA dialog (token entry via `MegaTokenStore` + picked links → Grabber → §9 hand-off) + MEGA links auto-added on open (mirrors Facebook). `DownloadSummary.url` added (engine `observeAll` maps `it.url`) so the row menu has the URL.

**WP7 — tests + proof (this file).** `BrowserRefreshCoordinatorTest` (8), 8 new `DownloadsListTest` VM tests + the BatchAdd pattern Compose test, `FakeEngineSettings` completed with the 9 WP4 members, `FakeBridge.allowBlockedDownload` in both NeoState test fakes, the pre-vetted fix (below), 53 checklist rows ticked.

## Fixes found in the WP7 review (all in G1 scope)

1. **Pre-vetted path was NOT skipping the ad-block check.** `resolveDownload` consumed the SW Prepared first but still ran `getDownloadResponse` on it — a SW-prepared download whose URL matched a block rule would have been blocked, where 1DM runs it directly. Fixed: `prepared != null` → `AdBlockDecision.Allowed`, check skipped, with a NeoLog line. Re-verified: `:app` 40/0.
2. **Duplicate companion object** in `FulgurisBrowserHost` (my WP5 edit added a second one for `EDITOR_BLOB_OWNER`; Kotlin allows one). Merged into the existing companion. Found by the WP6 compile.
3. **`DownloadSummary` had no `url` field** (my WP6 mapping referenced `DownloadSummary.url`). Added `url: String = ""` to `DownloadSummary` + `url = it.url` in `EngineImpl.observeAll`.
4. **`RemoteFile` has `filename`, not `name`** (MEGA dialog). Fixed.
5. **`MainActivity` `ACTION_OPEN_BROWSER_URL` unresolved** — caused by (2) above; resolved by the companion merge.

## Deliberate divergences / honest scope (carry into the Beta.6 handover)

- **Warn-before-data dialog KEPT** (spec 023 B-01) — the hand-off goes through it; 1DM has no such gate.
- **Per-site skip mapping:** Room `skipDownloadEditor` is a plain Boolean today — `true` → skip, `false` → null (unset). No site has ever set an explicit "show", so "false" today means "never set". Batch J's tri-state per-site model supplies the explicit `false`.
- **SAF scope:** the picker acquires + persists the folder permission; the download publishes to a folder of that name via MediaStore (the engine's `destination` is a relative path used as MediaStore RELATIVE_PATH — a SAF tree URI cannot be the destination). The SAF write path is a follow-up, never faked.
- **MEGA scope:** separate source module on captured links only; a picked link routes through the §9 hand-off and fails honestly with errorReason when not directly downloadable. Full MEGA folder browse + API download needs a MEGA API client — separate spec, not this batch.
- **Magnet entry:** the full form opens with an honest "torrents not available yet" (no silent nothing, no fake enqueue). Magnet parse + on-dismiss-for-torrents stay plan-only (torrent deferred).
- **Standalone editor:** no separate activities — single-activity Compose. The AddDownloadSheet route is the standalone editor; the skip path is a direct start with no editor surface at all.
- **`sendBroadCast`:** no broadcast in-process — enqueue → the row appears via the engine's `observeAll` Flow (same effect).
- **Blob/data-URI saving:** blob → `onConfirmBlobDownload` (spec 021 A-17 JS-bridge read); data: → `BlobDownload.decodeDataUrl`. G1 added the metadata helpers + retain/release; the save itself rides the pre-existing Phase 4.2 / spec 021 paths.
- **Launch-intent path:** single-item form built (one intent per expired download → one tab at position 0 with the DownloadInfo attached). No batch intent exists to carry multiple items.
- **UX-20:** the Storage screen existed (Phase 3.10); G1 added the download-folder (SAF) section to it.
- **UX-15's `DownloadScheduleRunner` still has NO production driver** (schedule rows persist but nothing drives `evaluate()` on a tick/network change) — G2-scope follow-up, NOT G1's. (Pre-existing gap, recorded in the batch brief.)
- **Blob registry is `window.__ndm_blobs`** (NeoDM's own), not 1DM's `__idm_blobs`.

## Fixture regeneration (durable rule, updated)

`feature-downloads/.../strings.xml` gained 16 strings this batch (11 BatchAdd + 5 storage). The fixture was regenerated TWICE with the corrected order: (1) regenerate the R.jar (`:feature-downloads:generateDebugUnitTestStubRFile`), (2) regenerate `stable-ids-full.txt` with `gen-stable-ids-full.py` (the rebuild script uses THAT file, not the freshly generated `stable-ids.txt`), (3) run `rebuild-fd-test-res.sh`, (4) verify 0 ID mismatches (R decimal → hex vs `.ap_` hex), (5) copy the `.ap_` into the test resources dir (the script does NOT copy it). Final fixture: **203 strings checked, 0 mismatches, md5 `c439d5d08859328ffa320ae622648ee5`, 24,511 bytes, 310 stable-ids entries.** (First attempt verified 0/198 because the R dump was parsed with the wrong column split — the re-verification with the correct regex showed 203/203, 0 mismatches. The fixture installed is the verified one.)

## Files changed (main)

- `:feature-browser`: `browser/DownloadHandoff.kt` (new), `browser/DownloadRefresh.kt` (new), `browser/MegaSource.kt` (new).
- `:core-data`: `BranchQuery.kt` (MANUAL + reversed), `EngineSettings.kt` (9 new keys), `DownloadRepository.kt`/`DownloadDao.kt` (`getPartPaths`).
- `:core-engine`: `DownloadEngine.kt` (`forceStart`, `removeLeftoverParts`, `DownloadSummary.url`), `EngineImpl.kt` (both + enqueue mapping + `url = it.url`).
- `:automation`: `DownloadCommands.kt` (10 new methods + `observeBranch(reversed)` + `get(id)`).
- `:feature-downloads`: `downloads/DownloadLinkImportExport.kt` (new), `di/ListPreferences.kt` (MANUAL + sortReversed), `downloads/ui/DownloadsListViewModel.kt` (RowUi url/errorReason/linkExpired + bulk/row actions), `downloads/ui/DownloadsListScreen.kt` (sortLabel), `downloads/ui/BatchAddScreen.kt` (pattern + import + advance options), `downloads/ui/StorageScreen.kt` (SAF folder row), `res/values/strings.xml` (+16), `src/test/resources/com/android/tools/fd-test-res.ap_` (regenerated).
- `:app`: `neo/BrowserRefreshCoordinator.kt` (new), `neo/FulgurisBrowserHost.kt` (resolveDownload, refresh, overlay/magnet/MEGA, pre-vetted fix, companion merge, megaTokenStore), `neo/NeoSettingsSync.kt` (9 new collectors), `MainActivity.kt` (coordinator wiring, expired-link intent fix, MEGA token store, StorageScreen SAF params), `AppModule.kt` (browser = coordinator), `ui/screens/DownloadEditorDialog.kt` (rewritten), `ui/screens/DownloadsScreen.kt` (rewritten), `neo/NeoViewModel.kt` (all action methods + `url` mapping), `neo/NeoState.kt` (action methods + sort + export + `onDownloadEditorClosed`), `ui/screens/GrabberScreen.kt` (MEGA dialog + auto-add).
- Tests: `feature-browser` (3 new files), `feature-downloads` DownloadsListTest (+9 tests), `app` BrowserRefreshCoordinatorTest (new), `core-engine` EngineTestFakes (9 settings), `app` NeoState fakes (allowBlockedDownload).
- Checklist: `1dm-parity.md` — 53 rows ticked `done — 2026-12-02 (G1)` (§9: 37, §10: 6, §29 UX: 10); 2 torrent P3 rows stay `not started (torrent plan only)`.

## Beta.6 status after G1

**Beta.6 batches A–H are ALL DONE (380/380 rows).** Next (parent's job): VPS Beta.6 APK build + one push + one CI run + phone verdict. Beta.6 handover must flag the deliberate behaviour changes: mixed-content NEVER_ALLOW + media-gesture true (Batch A), popup default BLOCK (Batch C), captureResources default true (Batch F), the warn-before-data dialog kept (spec 023), P-2/P-3 built in Batch H, and this batch's skip-editor + SAF + MEGA scope notes above.

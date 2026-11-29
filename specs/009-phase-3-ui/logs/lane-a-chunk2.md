# Lane A — Chunk 2 record (T012–T018: story 3.1 add-download flows)

Date: 2026-11-27 ~20:47–21:00 UTC. Lane A Phase B.
Rule: compile-check only, no test execution (the combined Phase 3+4
gate runs the suites once after the build).

## Status

- Written, compile PENDING — merged into the one Chunk 1+2 sandbox
  compile (slot scarcity: the 20-minute watcher found no free
  window; see `lane-a-chunk1.md`). The marker
  `logs/lane-a-ready-to-compile` arms the watcher; the compile log
  is `logs/lane-a-chunk1-compile.log`.
- T012 tests / T015 tests / T017 tests: `AddDownloadTest.kt` (8
  tests, Robolectric + `createComposeRule`).
- T013 share intent / T014 probe card / T016 add sheet fields:
  `AddDownloadSheet.kt` + `AddDownloadViewModel.kt` +
  `UrlExtractor.kt` + `ViewTarget.kt` + MainActivity Add route.
- T018 VIEW filters: manifest `ACTION_VIEW` filter + MainActivity
  `ViewTarget` gate.

## What changed (files)

### Tests first — `feature-downloads/.../downloads/AddDownloadTest.kt`
- 8 tests: first-URL extraction + probe card (name / "1.9 GB" /
  "Resumable"); no-URL text → "No link found", no row; HTML-trap
  probe → failure, no row; Paste reads the foreground clipboard;
  invalid URL rejected inline, no row; rename enqueues under the
  new name (`fileNameOverride = "renamed.bin"`); `.zip` VIEW offers
  NeoDM (mime + no-mime) and `.mp4` video does; plain `https://`
  navigation and an `image/jpeg` VIEW do not.
- Fakes in the test tree: `FakeDownloadCommands` (records probes /
  adds, adds no row), `FakeCategoryRepository`,
  `FakeQueueRepository` (seeded General + Video, Main +
  Synchronization).
- The ViewModel runs on an Unconfined test Main dispatcher
  (`Dispatchers.setMain` / `resetMain`); the auto-probe debounce is
  0 in tests. `probeNow()` is the deterministic path; the auto-probe
  is exercised through `setUrl` + `waitUntil`.

### Pure helpers
- NEW `UrlExtractor.kt`: `extractFirstUrl(text)` — first
  http/https/ftp/ftps URL; strips trailing `.,;:!?` and unmatched
  `)`; keeps balanced parens inside a real URL.
- NEW `ViewTarget.kt`: `isDownloadableViewTarget(url, mimeType)` —
  an explicit MIME wins (`text/html` / XHTML never; the download
  `application/*` set + `audio/*` + `video/*` yes; `text/*` /
  `image/*` no — viewing, not downloading); with no MIME the URL
  extension decides.

### `AddDownloadViewModel.kt` (plain ViewModel, QueueViewModel precedent)
- State: `urlText`, `urlError` ("No link found"), `probeState`
  (`Idle` / `Probing` / `Ready(probe, displaySize)` /
  `Failed(reason)`), `fileName` draft, `categoryId` / `queueId` /
  `startNow`, `showFileInfo`, `categoriesList` / `queuesList`,
  `addedId`. Defaults: General category, Main queue (resolved by
  name from the loaded lists).
- `setUrl` re-extracts, re-validates (`DownloadValidation.isValidUrl`
  — one rule, shared with the engine) and auto-probes after a 400 ms
  debounce, only when the URL changed and is still current. A zero
  debounce (tests) skips the `delay` entirely, so the probe runs
  eagerly instead of parking on a virtual clock.
- `probeNow()` (tests + Retry), `start()` (sends the override only
  when the user changed the name, sanitized with the engine's
  `FileNameSanitizer`; otherwise the probe name stands), `paste()`,
  file-info snapshot on open / restore on Cancel.
- `formatFileSize`: null → "unknown size", else one decimal
  (2,000,000,000 → "1.9 GB").
- Trap → "This link opened a web page, not a file"; known probe
  failure codes map to English, unknown codes are shown verbatim
  (never invented).
- `AddDownloadViewModelFactory` for MainActivity (plain ViewModel,
  no Hilt annotation — the factory is ~10 lines and zero codegen).

### `AddDownloadSheet.kt`
- `ModalBottomSheet`: title, link field (label exactly "File URL",
  testTag `urlField`) + Paste button (foreground clipboard via
  `LocalClipboardManager`), "No link found" error line, probe states
  (hint / Checking / probe card / failure + Retry), orange Start
  button (text exactly "Start", enabled only on `Ready`).
- Probe card (testTag `probeCard`, tap → file-info dialog): name,
  size, `Resumable` badge when the probe saw a 206, category /
  queue names, Start now / Later `FilterChip`s.
- File-info dialog: editable name (testTag `fileNameField`), size,
  category + queue `ExposedDropdownMenuBox`es, Start now / Later,
  Save (keeps the draft) / Cancel (restores the snapshot).
- Colors come from `MaterialTheme.colorScheme` (the app's
  `NeoDMTheme` supplies the tokens) — no duplicated palette.

### MainActivity + manifest (T013/T018)
- The Add route (`downloads/add`) is registered. It reads
  `savedStateHandle["shared_url"]` as a StateFlow (a value set just
  after navigation still arrives) and hosts the sheet with a
  factory-built ViewModel; dismiss / added both navigate up.
- The Downloads route gains the "Add download" FAB
  (contentDescription "Add download", the T011 benchmark anchor).
  Chunk 3's real list screen owns this FAB; it lives in MainActivity
  only until then.
- `handleQuickAccessIntent` gains `ACTION_VIEW`: the URL is stashed
  only when `ViewTarget` says it is a download; ordinary navigation
  never opens the sheet.
- Manifest: a scoped `ACTION_VIEW` filter — downloadable MIME types
  (scheme-less, so a file manager's `content://` open is claimed
  too) + `http`/`https` pathPatterns for zip/rar/7z/pdf/mp4/mkv/
  apk/docx. No `text/*` mime, no bare-https match.
- `@Inject` `categoryRepository` + `queueRepository` added
  (provided by DataModule, T009).

### Strings + deps
- `feature-downloads` strings.xml: 17 `add_*` entries. "File URL"
  and "Start" keep their exact text (T011 anchors).
- `feature-downloads/build.gradle.kts`: `implementation(project(":core-network"))`
  (the sheet's rename uses the engine's `FileNameSanitizer` — one
  rule, shared).

## Already landed by lane C — NOT redone
- The manifest `ACTION_SEND` filter (3.12 T081) and the
  `pendingShareUrl` / `openAddRequested` / `clipboardOffer` states +
  `handleQuickAccessIntent` + the Add-route effect in MainActivity
  already existed. This chunk only registers the Add route the
  effect was waiting for (`findNode` guard) and adds the `ACTION_VIEW`
  branch + filter.
- `ShareIntent.extractSharedUrl` (3.12) is the share parser — this
  chunk does not re-implement URL extraction for intents
  (`UrlExtractor` is the sheet/paste rule).

## Decisions (owner-delegated, for the gate / next lanes)
1. The sheet auto-probes on URL entry (no manual probe step) — the
   T011 benchmark assumes Start enables by itself after the probe.
2. The probe card and the file-info dialog show the same
   category/queue/Start-now-Later state (one draft in the ViewModel);
   the card is the display, the dialog is the editor.
3. `image/*` VIEWs are NOT download targets (viewing, not
   downloading) — a tap on a photo opens the viewer, never a row.
4. A second share while the sheet is open pushes a second Add route
   (lane C's effect has no already-there guard) — edge case, not
   fixed here; the combined gate / 3.12 owner can refine it.
5. The FAB lives in MainActivity until Chunk 3 (T020) moves it into
   the real list screen.
6. `urlError` / trap / failure messages are ViewModel-owned strings
   (not resources) so the Robolectric tests pin them exactly.

## Open items for the combined gate
- The Chunk 1+2 compile (watcher-armed) + the `4.json` copy into
  the real tree immediately after generation.
- Robolectric execution of `AddDownloadTest` (compile-check only
  here): the ModalBottomSheet + clipboard + Unconfined-Main paths
  are the risk points; the gate runs them.
- The manifest `ACTION_VIEW` filter is a declaration — the gate /
  on-device check confirms the chooser behaviour (a `.zip` link
  offers NeoDM, a plain `https://` page does not).

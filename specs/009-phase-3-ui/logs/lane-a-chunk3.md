# Lane A — Chunk 3 record (T019–T024: story 3.2 list + categories)

Date: 2026-11-27 ~21:00–21:10 UTC. Lane A Phase B.
Rule: compile-check only, no test execution (the combined Phase 3+4
gate runs the suites once after the build).

## Status

- Written; compile PENDING — merged into the one sandbox compile
  with Chunks 1+2 (slot scarcity; the marker-gated watcher fires
  it at the next free slot; log `logs/lane-a-chunk1-compile.log`).
  The first watcher (20:47–21:03 UTC) was SIGTERM'd before a slot
  opened; a second watcher was started at 21:04 UTC.
- T019 tests: `DownloadsListTest.kt` (Room leg + ViewModel legs +
  compose leg). T020 list: `DownloadsListViewModel.kt` +
  `DownloadsListScreen.kt` + `DownloadsHeroPanel.kt` + Room branch
  queries (`BranchQuery.kt`, DAO `@RawQuery`, repository methods).
  T021 hero panel: `DownloadsHeroPanel.kt`. T022 tests:
  `CategoryTest.kt`. T023 categories: `CategoryResolver.kt` +
  `CategoriesScreen.kt` + `CategoriesViewModel.kt` + the
  extension-based default wired into `AddDownloadViewModel`.
  T024 publish folders: done in Chunk 1 (T006) — no new work here.

## What changed (files)

### Room branch queries (core-data)
- NEW `BranchQuery.kt`: `DownloadSort` (NAME / SIZE / DATE /
  STATUS) + `BranchQueryBuilder.build(statuses, sort, groupByQueue)`
  — the SQL is built from enums only (status names as bound args,
  one of four fixed `ORDER BY` fragments), never from user input.
  Sort: NAME `COLLATE NOCASE ASC`; SIZE largest first, unknown
  totals last (`COALESCE(totalBytes, -1)`); DATE newest first;
  STATUS status name then newest first. `applyInMemory` mirrors the
  same ordering for the test fakes.
- `DownloadDao`: `@RawQuery observeBranchRaw` (Flow, observed
  entities) + `getBranchRaw` (one-shot).
- `DownloadRepository`: `observeBranch` / `getBranch(statuses,
  sort, groupByQueue)`; `RoomDownloadRepository` delegates through
  the builder. The three test fakes implement the same methods via
  `applyInMemory`: `InMemoryRepository` (core-engine test),
  `FakeDownloadRepository` (automation test), the detail test's
  object (feature-downloads test). `by delegate` wrappers needed no
  change.

### List ViewModel + screen
- `DownloadsListViewModel.kt`: plain ViewModel + factory. Branch /
  sort / filter StateFlows; sort/filter persist per branch in
  `ListPreferences` (a branch switch re-reads that branch's stored
  sort/filter). Rows = `observeBranch` (Room) combined with
  `DownloadCommands.list()` (live summaries — rate, status, bytes
  merged by id); no per-row `observe(id)` flow. Aggregate rate +
  running count for the hero panel. `branchStatuses` (companion):
  Active = every non-terminal status including PAUSED; Done =
  COMPLETED only; FAILED / CANCELLED / ERROR appear in All only.
  Terminal = {COMPLETED, FAILED, CANCELLED, ERROR}; non-terminal =
  the other ten.
- `DownloadsListScreen.kt`: hero panel on top; branch `TabRow`
  (All / Unfinished / Finished / Queues); filter chips (All /
  Active / Done) + sort menu; Queues branch groups consecutive rows
  under section headers (query orders by queue first) + a
  "Categories" button; empty state shown INSTEAD of the list (never
  squeezed above it); the screen owns the "Add download" FAB now
  (moved out of MainActivity). Rows use stable keys + contentType.
- Token row: ext badge (uppercased, max 4 chars), file name,
  8-segment bar (testTag `segments-N`), mono downloaded/total,
  engine-reported status text, live rate under a RUNNING row.
  "Done" is the token green `ok` #1E8E5A (not primary orange).
  Unknown total → segments unfilled, mono bytes only, no fake
  progress. `statusText` maps all 14 statuses to display text.
- `DownloadsHeroPanel.kt`: dark panel #2A241E in both themes
  (design-tokens.md), `DUAL CONNECTION` header, NeoNet diagram
  (abstract Canvas drawing — design, not data), big mono aggregate
  speed + running count. No per-network split: the engine exposes
  no per-network bytes, so none is invented.

### Categories
- `CategoryResolver.kt` (pure): `extensionOf` + `resolve`
  (extension match, case-insensitive; no match → General; no
  categories → null). A deleted category falls back to General at
  read time without moving any file.
- `CategoriesViewModel.kt` + `CategoriesScreen.kt`: the six
  built-ins (labelled, no edit/delete) + custom create/rename/
  delete (dialogs; the repository's validation surfaces verbatim).
  Delete confirms that existing downloads stay put and show under
  General.
- `AddDownloadViewModel` now resolves the category from the probe's
  extension (`.mp4` → Video, `.zip` → Compressed) until the user
  picks one by hand; a probe landing before the categories list
  loads re-resolves when the list arrives.
- `NeoDMDestination.Categories` added; MainActivity registers the
  route; the Queues branch links to it.

### MainActivity wiring
- The Downloads route hosts the real list (factory-built ViewModel;
  the Chunk 2 placeholder + MainActivity FAB are removed). Row tap
  → Detail route; Add FAB → Add route; Categories → Categories
  route.
- The Detail route hosts lane B/C's `DownloadDetailScreen`
  (engine + repository); its actions go through `DownloadCommands`
  (remove also navigates back).
- `@Inject` `downloadRepository` + `listPreferences` added
  (DataModule / DownloadsModule provide them).

### Tests
- `DownloadsListTest.kt`: Room leg (in-memory DB; Unfinished /
  Finished sets; NAME / SIZE orderings incl. null-total-last) +
  ViewModel legs (Done filter, Active keeps PAUSED, sort persists
  per branch through the real `ListPreferences` DataStore,
  kill/reopen = a new ViewModel over the same repo returns the
  identical ids) + compose leg (badge "MP4", mono
  "953.7 MB / 1.9 GB", "Downloading", "1.0 MB/s", `segments-4`,
  "Done"). Fakes local to the file (`FakeListRepository` via
  `applyInMemory`, `FakeListCommands` with settable summaries).
- `CategoryTest.kt`: six built-ins by extension (incl. case-insensitive
  `.MKV` and unknown → General); custom CRUD + delete → General
  fallback; deleted built-in (Video) → General.

## Decisions (owner-delegated, for the gate / next lanes)
1. The branch query is `@RawQuery` built from enums — no 16-query
   matrix, no user input in the SQL. The `DownloadSort` enum lives
   in `:core-data` (the boundary type); the feature layer maps its
   own `ListSort` onto it.
2. `DownloadStatus.ERROR` counts as terminal (Finished branch, All
   only) — it is a failure outcome like FAILED / CANCELLED.
3. The hero panel's per-network split is NOT built (no engine data
   for it) — aggregate + diagram only.
4. The list row's "Done" is the token green, not primary.
5. The Categories screen is reachable from the Queues branch (a
   `Categories` destination was added to the sealed nav — it was
   not in the T004 list, which predates the T023 wiring decision).
6. The Detail route is registered here (not lane B) so list rows
   open something — the screen itself is lane B/C's; this chunk
   only wires it through `DownloadCommands`.

## Open items for the combined gate
- The merged Chunk 1+2+3 compile (watcher-armed) + the `4.json`
  copy into the real tree immediately after generation (Chunk 3
  adds no schema change, so the `4.json` from this compile stays
  valid).
- `DownloadsListTest` / `CategoryTest` execution (compile-check
  only here): the Room-in-memory-on-Robolectric leg, the
  DataStore round-trip, and the ModalBottomSheet paths are the risk
  points; the gate runs them.
- A second share while the Add sheet is open still pushes a second
  Add route (carried from Chunk 2, decision 4 there).

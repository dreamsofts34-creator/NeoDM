# Proof — Gap 15 MainActivity reader hook (Spec 025, 2026-12-03)

## What was missing

F-HANDOFF built the batch-intent plumbing (`EXTRA_DOWNLOAD_IDS` +
`batchIntent` + `LinkExpiredNotifier.parseBatch` +
`BrowserRefreshCoordinator.openRefreshTabsForBatch` + coalesced batch
notification) but did NOT wire the reader:
`MainActivity.handleExpiredLinkIntent` still handled only the single
id, so tapping a batch "link expired" notification did nothing with
the ids. The exact hook text was already written in
`proof-gap-handoff.md`, section "The MainActivity hook" — applied
here verbatim in spirit (see below).

## Fix (one file only)

`app/src/main/java/com/dreamsofts/neodm/MainActivity.kt` — three
edits, nothing else touched in production code:

1. **Batch state var** next to `pendingRefreshDownloadId` (~line 328):

```kotlin
/** Spec 025 §4/§9 (gap fix 2026-12-03, Gap 15): the batch — the
 *  expired-download ids a batch launch intent carries (see
 *  `LinkExpiredNotifier.parseBatch`). Null = no batch pending (a
 *  single-item tap uses `pendingRefreshDownloadId` instead). */
private var pendingRefreshDownloadIds by mutableStateOf<List<Long>?>(null)
```

2. **Parse in `handleExpiredLinkIntent`** (~line 635), after the
existing single-id lines, before `pendingBrowserUrl = referrer`:

```kotlin
pendingRefreshDownloadIds = LinkExpiredNotifier.parseBatch(intent).takeIf { it.isNotEmpty() }
```

3. **Drive the batch in `LaunchedEffect(pendingBrowserUrl)`**
(~line 972), batch branch before the existing single branch, and
clear alongside the existing clears at the end of the effect:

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
// ... at the end of the effect, alongside the existing clears:
pendingRefreshDownloadIds = null
```

## Behaviour notes (checked, not assumed)

- `parseBatch` falls back to the legacy single id, so a single-expiry
  tap (which also carries the ids array, one entry) goes through the
  batch branch with one row. That is equivalent to the single branch:
  `openRefreshTabsForBatch` with one item does the same per-item work
  as `openRefreshTabManually` (same attachment, same manual session —
  `BrowserRefreshCoordinator.kt` lines 144–167). The single branch is
  kept unchanged as the fallback for a batch-less intent whose single
  id somehow survives without `parseBatch` seeing it; it is not dead
  code by design, it is the belt to the batch branch's braces.
- A batch whose rows are all gone (every `downloadCommands.get(id)`
  null — e.g. rows deleted between notification and tap) falls back
  to opening the referrer URL plainly, exactly like the single
  branch's missing-row fallback.
- The hook reads `downloadCommands.get(id)` (`DownloadEntity?`) per
  id and passes the surviving rows in intent order to
  `openRefreshTabsForBatch`, which opens one referer tab per item at
  position 0, each with its own manual session.

## Verification

Scoped run only (delta testing): `LinkExpiredNotifierTest` +
`BrowserRefreshCoordinatorTest`. No new hook test was added — an
Activity-level test of the hook is NOT feasible in plain-JVM `:app`
tests: no existing test launches `MainActivity` (its `onCreate` runs
the splash, engine settings, full DI field injection and the whole
`setContent` tree), and there is no harness for driving a launch
intent through it. The hook's pieces are covered instead: intent
build/parse (`LinkExpiredNotifierTest`) and the batch tab-opening
(`BrowserRefreshCoordinatorTest`), plus a full `:app` compile of the
edited `MainActivity.kt` (the test task compiles main sources).

- Run 1 (2026-12-03 ~06:15 PKT): `./gradlew
  :app:testDebugUnitTest --tests
  "com.dreamsofts.neodm.service.LinkExpiredNotifierTest" --tests
  "com.dreamsofts.neodm.neo.BrowserRefreshCoordinatorTest"` with the
  shared-daemon flags (`-Dorg.gradle.jvmargs="-Xmx2048m"
  -Djava.io.tmpdir=/home/hatch/workspace/tmp`,
  `JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`) —
  **BUILD SUCCESSFUL in 47s, green on attempt 1** (no journal-lock
  contention this run). Log: `/tmp/gap15-hook-test.log`.
- Test counts, parsed from JUnit XML with ElementTree (never regex),
  XML mtime verified fresh (age 4 s at read):
  - `LinkExpiredNotifierTest`: **5 tests, 0 failures, 0 errors,
    0 skipped**
  - `BrowserRefreshCoordinatorTest`: **11 tests, 0 failures,
    0 errors, 0 skipped** (8 pre-existing + 3 batch tests from
    F-HANDOFF)
  - Total: **16/0**.

No test was weakened, deleted or skipped. No push to GitHub, no CI,
no SSH/VPS — per lane scope. Clean-room: reimplementation in NeoDM's
own code only; no 1DM code, strings or assets copied.

## Checklist

Gap 15 row ("Launch-intent path", §10, line 367 of
`specs/025-1dm-logic-parity/1dm-parity.md`) flipped from `partial` to
`done — 2026-12-03` with these test counts.

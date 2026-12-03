# Proof — REGRESSION: global skip-editor flag ignored for SW-prepared downloads

## Verdict (read first)

**No production fix was made, deliberately — and no test was changed by
this lane.** The failing test named in the task,
`FulgurisBrowserHandoffTest > direct start carries the sw drain when the
editor is skipped`, **no longer exists in this tree**: the F-SW-TRIGGER
lane already corrected it (proof-gap-sw-trigger.md §5.1 Round 2) to the
§9-specified behaviour, as
`sw download opens the editor even when the editor is skipped globally`
(`FulgurisBrowserHandoffTest.kt:536`). The old test encoded the WRONG
expectation, and the task's own fallback clause covers exactly this
case: *"If the failing test turns out to encode the WRONG expectation
(i.e. the §9 rule genuinely requires the editor even when skip-editor
is on), do NOT change the test — prove that from the spec/checklist
with exact row references, and say so in the proof instead of forcing
a fix."* This proof is that demonstration.

The two expectations are mutually exclusive for the same input
(skip pref ON + SW-prepared download): the old test demanded the
editor target be null (direct start); the corrected test demands it
be non-null (editor opens). No production change can make both green.
Forcing the old expectation would break the specified §9 rule and the
corrected test, and would contradict the unit-level rule that
`decideSkipEditor` has encoded since Batch G1. The coherent
reconciliation is the one already in the tree: **§9 wins — a
service-worker download always opens the editor; the global skip pref
never applies to it** — and the drain still reaches the engine on
Start, which is what the corrected test asserts.

Two premises in the task's routing were factually wrong about the
current tree, and are corrected here:

1. The task describes the SW-TRIGGER "SW-always-editor" test as
   "(skip pref off)". In fact that test sets
   `state.skipDownloadEditorGlobal = true`
   (`FulgurisBrowserHandoffTest.kt:542`) and still expects the editor
   — the skip pref is ON in both tests. There is no "skip pref off"
   variant of the SW-always-editor test to pair with a "skip pref on"
   direct-start test.
2. The task (and proof-gap-audit.md's routing note) asks to keep
   "both tests green". Only one of the two tests exists anymore; the
   other was corrected, not deleted, by the SW-TRIGGER lane — the
   drain-to-engine assertion is unchanged, only the routing
   expectation changed to match §9.

## §1. Root cause — why the old test failed

The crash-hardening lane observed the failure against a mid-edit
tree state (proof-gap-crash-harden.md, "Open failure"): the SW-TRIGGER
lane's production rule had landed but the old test had not yet been
corrected. The decision is `DownloadHandoff.decideSkipEditor`
(`feature-browser/.../DownloadHandoff.kt:96-114`), called from
`FulgurisBrowserHost.kt:2491` (`globalSkipEditor =
state.skipDownloadEditorGlobal`):

```kotlin
if (isBlob || isDataUri || isServiceWorker) return SkipDecision.ShowEditor
val skip = perSiteSkip ?: globalSkipEditor
return if (skip) SkipDecision.DirectStart else SkipDecision.ShowEditor
```

With `isServiceWorker = true` (a `Prepared` exists), the function
returns `ShowEditor` before ever reading `globalSkipEditor`. The old
test set the global pref and expected `DirectStart` — that expectation
contradicted the function, its KDoc, its unit tests, and the §9
checklist rows (see §2). The editor opening was correct behaviour;
the test was wrong, not the code.

Timeline (UTC 2026-12-03):

- The old test ("direct start carries the drain when the editor is
  skipped") was written by the F-HANDOFF lane, before the SW-TRIGGER
  lane's §9 editor-routing work.
- ~02:33–02:42 UTC: the SW-TRIGGER lane edited
  `FulgurisBrowserHandoffTest.kt` (file grew 32 → 39 tests) and, in
  Round 2 of its lane, corrected the test to the specified behaviour
  (proof-gap-sw-trigger.md §5.1).
- During the same window the crash-hardening lane's `:app` run saw
  39 tests with exactly this 1 failure — a stale-tree observation,
  not a live regression.
- This lane (spawned from that observation) finds the tree already
  corrected: the old test name appears nowhere in `*.kt` (grep,
  2026-12-03 07:55 PKT); the corrected test is at
  `FulgurisBrowserHandoffTest.kt:536`.

## §2. Proof the old expectation was wrong — spec / checklist rows

### Checklist (`specs/025-1dm-logic-parity/1dm-parity.md`, §9, header line 315)

- **Line 338** — "Skip decision: `needsSpecialHandling` = URI starts
  `blob:` OR `data:` OR a SW `Prepared` exists → **always the dialog
  path**" — P0, `done — 2026-12-02 (G1): decideSkipEditor —
  blob/data-URI/SW always ShowEditor`.
- **Line 339** — "Skip decision: **otherwise** per-site
  `WebsiteSettingsInfo` … → `getSkipDownloadEditorOnBrowserDownload()`:
  `1` = skip, `0` = show, unset → global pref `w53.f12954`" —
  the per-site/global pref applies ONLY when the download is not
  special-handling. An SW `Prepared` is special-handling by line 338,
  so the global pref is never consulted for it.
- **Line 340** — "Skip path: if skip → … direct start, no dialog" —
  reachable only for non-special downloads (line 338 gates it).
- **Line 333** — "Two `showAddDialog` call sites: with SW `Prepared`
  (SW path) and without (normal path)" — the SW path goes through
  the editor by design.

### Production code (Batch G1, unchanged since)

- `DownloadHandoff.decideSkipEditor` KDoc
  (`DownloadHandoff.kt:88-95`): "blob / data-URI / service-worker
  downloads ALWAYS show the dialog (`needsSpecialHandling` — the
  editor is the only place their bytes are read / decoded /
  streamed)". The file header KDoc states the same rule.
- Host call site (`FulgurisBrowserHost.kt:2491-2507`): the skip
  decision feeds `openEditor(info)` vs `state.directStartDownload(info)`;
  for a `Prepared` the decision is `ShowEditor` by construction.

### Unit tests (Batch G1, unchanged since)

- `DownloadHandoffTest.skipDecisionBlobDataUriAndServiceWorkerAlwaysShowEditor`
  (`feature-browser/src/test/.../DownloadHandoffTest.kt:28-44`):
  asserts `ShowEditor` for blob, data-URI, AND service-worker with
  `perSiteSkip = true, globalSkipEditor = true` — i.e. the skip pref
  ON is explicitly the tested input, and the expected output is the
  editor. The old `:app` test contradicted this unit test, not just
  the checklist.
- `DownloadHandoffTest.skipDecisionPerSiteWinsOverGlobal` /
  `skipDecisionUnsetFallsBackToGlobal` (lines 46-71): the pref
  machinery is fully covered for non-special downloads — the skip
  pref is honoured exactly where §9 says it applies.

### Why the rule is coherent (not arbitrary)

The editor is the only place the worker's live stream is held while
the user decides (corrected test's own comment,
`FulgurisBrowserHandoffTest.kt:537-541`): "the live stream is held
by the editor while the user decides". A direct start would have to
drain a stream nobody is retaining. The direct-start path itself IS
drain-capable — `NeoState.directStartDownload`
(`NeoState.kt:3344-3389`) passes `swPrepared = info.swPrepared` and
records `lastConfirmedSwPreparedId` — but §9 keeps it unreachable
for SW downloads, and that capability is covered where it is
reachable: `NeoStateDownloadEditorTest.direct start carries the
captured session too` (`NeoStateDownloadEditorTest.kt:566-581`,
`assertSame(drain, request.swPrepared)`). Nothing about the drain
was lost when the old test was corrected: the corrected test asserts
the same drain-to-engine flow on confirm
(`engine.captures[0].swPrepared?.id == preparedId`,
`sourceType == SERVICE_WORKER`).

## §3. Files changed

**None.** No production file and no test file was edited by this
lane. The fix the task asked for would have required changing
`decideSkipEditor` to let the global pref override the SW rule —
that change would:

- contradict checklist §9 lines 338–340 (quoted in §2);
- break `DownloadHandoffTest.skipDecisionBlobDataUriAndServiceWorkerAlwaysShowEditor`
  (a Batch G1 unit test encoding the specified rule);
- break the corrected `:app` test
  `sw download opens the editor even when the editor is skipped globally`.

Per the task's fallback clause, the correct action is this proof,
not a forced fix. Sibling-lane regions were not touched at all
(`onPageStarted`/`onPageFinished`, `openPopupTab`, WebView callback
guards, multi-select enqueue, `EngineImpl.kt` progress emit).

## §4. Verification (test counts)

Runs (shared daemon rule: `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, scoped runs
only, counts parsed from JUnit XML with ElementTree, XML freshness
by mtime; fresh log per run; script `~/workspace/tmp/editor-skip-verify.sh`):

| # | Run | Result |
|---|---|---|
| 1 | `:feature-browser:testDebugUnitTest --tests DownloadHandoffTest` (log `editor-skip-run1-browser.log`, 03:06 UTC) | **PASS, BUILD SUCCESSFUL in 11 s: DownloadHandoffTest 21/0** (0 failures, 0 errors, 0 skipped; XML age 0 s at count time) — including `skipDecisionBlobDataUriAndServiceWorkerAlwaysShowEditor`, the unit-level §9 rule. |
| 2 | `:app:testDebugUnitTest --tests FulgurisBrowserHandoffTest, NeoStateDownloadEditorTest` (logs `editor-skip-run2-app.log`, `editor-skip-run2b-app.log`) | **BLOCKED — Gradle startup, infrastructure only, no tests ran:** both attempts failed acquiring the journal-1 lock (`Timeout waiting to lock journal cache … Owner PID: 26516`, a sibling lane's Gradle process). Retry-once consumed per the lane rule; the failure is the documented sibling-contention hazard, not a test result. |
| 3 | Same `:app` scope, re-run once the tree went quiet (log `editor-skip-run3-app.log`, 03:21 UTC) | **PASS, BUILD SUCCESSFUL in 1 m 42 s, exit 0: FulgurisBrowserHandoffTest 46/0 + NeoStateDownloadEditorTest 31/0 = 77/0** (0 failures, 0 errors, 0 skipped; both XMLs age 1 s at count time). Per-testcase parse of MY run's XMLs: `sw download opens the editor even when the editor is skipped globally` PASS; `first download of a worker-served url prepares through the worker and the editor carries the drain` PASS; `direct start carries the captured session too` PASS. |

Notes on the counts:

- `FulgurisBrowserHandoffTest` is 46 tests now, not the 39 the
  SW-TRIGGER proof recorded — sibling lanes added 7 tests since
  (including the multi-select SW lane's `multi-select direct start
  of a worker-servable url drains through the worker`, which also
  passed in my run; that is the multi-select enqueue path, a
  different path from the listener hand-off and out of this lane's
  scope). `NeoStateDownloadEditorTest` is still 31/0, matching the
  SW-TRIGGER proof.
- Corroboration (NOT claimed as my verification): while my run-2
  attempts were lock-blocked, a sibling's concurrent `:app` run
  left fresh XMLs in the same directory
  (`FulgurisBrowserHandoffTest` 46/0, age 51 s, same three named
  tests PASS). My run 3 then reproduced 46/0 independently, so the
  verdict does not rest on the sibling's run.
- The old test name (`direct start carries the sw drain when the
  editor is skipped`) occurs **0 times** in
  `FulgurisBrowserHandoffTest.kt` (grep, 03:22 UTC) and nowhere in
  any `*.kt` file — only the proof `.md` files mention it, as
  history. There is no failing test left to make green.

## §5. Follow-ups for the parent

1. **Close the regression as "not a bug — stale observation".**
   The crash-harden proof's "Open failure" and the
   proof-gap-audit.md routing note ("Fix lane must make skip-editor
   win…") both predate / miss the SW-TRIGGER Round 2 correction.
   The audit note's "keep both tests green" is unachievable as
   stated — the two tests demand opposite outputs for identical
   input — and its premise that the SW-always-editor test runs with
   "skip pref off" is wrong (the pref is ON in that test,
   line 542).
2. **No checklist change needed.** §9 lines 338–340 already say
   exactly what the tree does. If the owner ever wants the global
   skip pref to win over SW-always-editor, that is a spec change
   (owner decision + §9 row rewrite + `decideSkipEditor` +
   `DownloadHandoffTest` + the `:app` test), not a bug fix — do not
   let a future lane "fix" it silently.
3. **Guard for the future:** any lane touching `decideSkipEditor`
   or the host's skip decision must run `DownloadHandoffTest` +
   `FulgurisBrowserHandoffTest` together — the two classes encode
   the same rule at two levels, and drifting one without the other
   is exactly how this phantom regression was born.

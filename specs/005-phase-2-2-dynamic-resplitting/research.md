# Phase 2.2 — Research

**Feature**: `005-phase-2-2-dynamic-resplitting` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md`

All decisions below are sourced: either from the project's own docs/code
(verified by reading them on 2026-11-26) or from the cited external source.
Nothing here is guessed. Where the spec as written needs a verification
compromise, the finding is stated plainly instead of papered over
(Decision 12).

## Decision 1 — The split rule is the industry-standard halving rule, and it is already the spec's rule

- **Decision**: When a worker frees up, split the largest remaining segment
  at the midpoint of its *remaining* (not yet downloaded) range; first half
  `floor(remaining / 2)` bytes, second half takes the extra byte on odd
  remainders; split only when the remaining range is at least twice the
  1 MiB minimum (2 MiB gate). This is the spec's FR-001–FR-004 verbatim,
  and it is the same rule independent download managers document:
  Motrix (aria2 engine) documents "a range smaller than **twice the
  minimum segment size** will not be split again. With **1 MiB**, that
  threshold is **2 MiB**" (Motrix manual, Download Performance,
  https://www.motrix.app/manual/download-performance/), and SwiftDL
  documents "when a connection finishes its part, it takes over half of
  the largest part still remaining" (SwiftDL, MIT-licensed,
  https://www.ithub.directory/media-downloaders/swiftdl). Both are cited
  as *prior-art confirmation of the rule only* — aria2 is GPL-2.0 and is
  never embedded (constitution II); SwiftDL/Motrix code is not copied.
- **Rationale**: The rule needs no invention; the only design work is where
  it lives (pure planner, Decision 2) and how the running victim is
  stopped exactly at the split point (Decision 3).
- **Alternatives considered**: (a) Splitting the largest *original* segment
  instead of the largest *remaining* one — rejected: a nearly-finished
  large segment would be split pointlessly while a smaller but untouched
  segment waits. (b) Variance-adaptive chunking / tail-racing from the
  NIA v2 research (`docs/automation-design.md`) — explicitly out of scope
  for this micro-phase (spec Assumptions); the simple halving rule only.

## Decision 2 — Split logic is pure planner functions in `:core-engine`, same pattern as 2.1

- **Decision**: Extend `SegmentPlanner` (`core-engine/src/main/java/
  com/dreamsofts/neodm/engine/SegmentPlanner.kt`, read 2026-11-26) with
  pure functions, no Android, no network, no Room:
  - `splitFirstHalfBytes(remainingBytes: Long): Long?` — returns
    `floor(remaining / 2)` when `remaining >= 2 * MIN_SEGMENT_BYTES`,
    else `null` (not splittable).
  - `pickVictim(candidates: List<SplitCandidate>): SplitCandidate?` —
    largest `remainingBytes`; tie → lowest Room segment `id`
    (spec FR-016: "first in segment-table order (lowest segment id)").
    `SplitCandidate` carries `id`, `segmentIndex`, `startByte`,
    `endByteExclusive`, `liveDownloadedBytes` (in-memory offset).
  - `validateSplitTable(segments, totalBytes): Boolean` — the coverage
    invariant for tables that have been re-split: sort by `startByte`
    (NOT by index — see Decision 5), then contiguous, non-overlapping,
    covering `[0, totalBytes)` exactly once, every segment
    `>= MIN_SEGMENT_BYTES`, segment indices unique. The existing
    `validate()` stays as the initial-plan validator (it assumes
    `index == position`, which split tables violate by design).
- **Rationale**: Architecture §2.2 assigns the planner to `:core-engine`
  as pure logic ("Planner pure logic hai — koi Android, koi network
  nahi"); 2.1 proved the pattern (randomized simulation tests asserting
  the invariant after every step, research Decision 1). The simulation
  for SC-003 drives `pickVictim` + `splitFirstHalfBytes` over an
  in-memory table model.
- **Alternatives considered**: Putting the split decision in
  `EngineImpl` inline — rejected: untestable without the harness, and
  the randomized simulation (SC-003) needs the decision as a pure
  function. Putting it in `:core-data` — rejected: same as 2.1
  (constitution V; planning logic is engine-owned).

## Decision 3 — The victim stops itself at the split point: a volatile clip on its handle, checked per chunk

- **Decision**: The supervisor never changes a running worker's range
  from the outside. Instead it sets one volatile field on the victim's
  existing `SegmentHandle` — `clippedEndExclusive: Long?` (null = no
  clip) — and the victim's own `streamIntoSegment` loop
  (`EngineImpl.kt`, read 2026-11-26) honours it:
  - `streamIntoSegment` is the single funnel for all body bytes (both
    the 206 path and the 200-slice path via `fetchSegmentSlice` go
    through it), so the clip is enforced in exactly one place.
  - Per chunk iteration the effective end is
    `min(segEnd, handle.clippedEndExclusive ?: segEnd)`; the write is
    clipped there (`writeEnd = min(chunkEnd, effectiveEnd)`) and the
    loop exits when `downloaded >= effectiveEnd - segStart`.
  - The Split check runs **before** the EOF short-read check: after
    loop exit, if a clip was reached, the victim checkpoints at the
    clip length (fsync-then-commit, existing `checkpointSegment`) and
    returns a new `SegmentAttemptOutcome.Split`; only if no clip was
    reached does the existing `downloaded != segLength → TRUNCATED_BODY`
    logic apply. (Without this ordering a victim that stopped exactly
    at the clip would be misread as a truncated body and retried.)
  - The clip is advisory until the split is recorded in Room
    (Decision 6): if the supervisor dies / pause lands between the
    clip and the record, the victim's checkpoint at the clip stands and
    resume continues the original segment from its durable offset —
    no bytes are lost, only a steal opportunity is.
- **Rationale**: This closes the write-past-split race by construction.
  The only writer of a segment's bytes is its own worker, and that
  worker reads the clip itself before every write — there is no window
  in which an external actor shortens the range while a write is
  already in flight, because the write's bound is computed from the
  clip in the same iteration. The alternative (supervisor rewriting the
  victim's `segEnd` mid-loop, or cancelling the victim's call and
  restarting it at the split point) would either race with an in-flight
  8 KiB chunk or waste a connection round-trip per steal.
- **Alternatives considered**: (a) Cancel the victim's call and restart
  it at the new end — rejected: a cancel + re-request per steal costs
  a handshake and re-opens the connection; the clip costs nothing.
  (b) A per-segment `Mutex` around each chunk write with the split
  taking the same lock — rejected: it serializes the hot path for a
  race the single-writer clip already closes. (c) Letting the victim
  run to its old end and giving the thief a *different* segment —
  rejected: that is not re-splitting a running segment (spec US2/FR-002).
- **Sourcing**: `@Volatile` + `ConcurrentHashMap` are already the
  established pattern in this file (`WorkerHandle`/`SegmentHandle`
  fields are `@Volatile`; handles live in `ConcurrentHashMap`s). No new
  concurrency primitive is introduced for the clip itself.

## Decision 4 — No separate split lock: serialization comes from the single supervisor coroutine + the Room re-validation

- **Decision**: Steal decisions are serialized because there is exactly
  one supervisor coroutine processing worker completions sequentially
  (Decision 7). No additional `Mutex` guards the split. Atomicity
  against segment completion (spec FR-008/FR-017) is provided by three
  mechanisms, each already proven in this codebase:
  1. **Victim cooperation** (Decision 3): the victim checks the clip
     before marking DONE, in its own sequential code — a segment is
     either stopped at the clip (Split outcome) or completed (DONE),
     never both.
  2. **Room re-validation at record time** (Decision 6): the split
     transaction re-reads the victim row and aborts (no changes) if it
     is DONE — this covers the residual window where the victim
     completed between the pick and the record. On abort the supervisor
     re-picks once against the fresh table (bounded: each abort means a
     segment just completed, and completions are finite).
  3. **Room transaction atomicity**: the record itself is one
     `withTransaction` (Decision 6) — it commits whole or not at all.
- **Rationale**: A `Mutex` around pick+clip+record would add a lock
  that can only be taken by one coroutine (the supervisor) in the first
  place — it guards nothing. The kotlinx.coroutines `Mutex` docs
  (https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.sync/-mutex/)
  confirm `withLock` may hold across suspend calls, but that
  capability is not needed here; adding the lock would be cargo-cult
  synchronization and a deadlock risk if a future caller ever held it
  across a worker join. The spec's FR-017 ("serialized under the same
  atomic split decision") is satisfied by (1)+(2)+(3): each steal
  re-evaluates the largest remaining segment only after the previous
  split is recorded, because steals are processed one at a time.
- **Alternatives considered**: A per-download `Mutex` held across
  pick → clip → victim-acknowledge → record — rejected: the victim
  acknowledges asynchronously (it returns Split via the outcome
  channel), so the lock would be held across an unbounded wait for
  another coroutine, blocking pause/cancel paths that need the
  supervisor. The chosen design never blocks the supervisor on a
  worker: the clip is fire-and-forget, the victim reports back.

## Decision 5 — New segments get a fresh index (max+1); never renumber live segments

- **Decision**: A stolen half is inserted as a new `SegmentEntity` with
  `segmentIndex = max(existing indices) + 1`. Existing rows are never
  renumbered. All coverage logic sorts by `startByte`, not by index
  (Decision 2's `validateSplitTable`; engine-side checks likewise).
- **Rationale**: Verified by reading the code on 2026-11-26:
  `segmentHandles` is keyed by `SegmentKey(downloadId, segmentIndex)`
  and `runSegment` re-reads its row by `segmentIndex` every loop
  iteration (`EngineImpl.kt:905`). Renumbering a live segment's index
  would silently rebind its handle to a different row (or orphan it)
  while its worker is running — a correctness bug, not a cosmetic
  issue. Fresh-index append keeps every live handle valid. Room
  imposes no uniqueness constraint on `(downloadId, segmentIndex)`
  (`SegmentEntity` has only `Index("downloadId")`, read 2026-11-26),
  so no migration or constraint change is needed.
- **Alternatives considered**: (a) Renumbering subsequent segments so
  index order stays byte order — rejected for the handle-rebinding
  reason above. (b) A separate `order` column — rejected: schema
  change for zero benefit; `startByte` already defines the order.
- **Checked**: every `getSegments` consumer is order-independent —
  `EngineImpl` (todo filter, completion gate, per-index lookup,
  restart) and `Recovery` (per-segment trust rule) never assume index
  order (grep, 2026-11-26). The only index-order assumption in the
  codebase is `SegmentPlanner.validate` (test-only, initial plans),
  which is why split tables get their own validator.

## Decision 6 — The split is recorded by one Room transaction; the victim's state gates the commit

- **Decision**: New `DownloadRepository.splitSegment(downloadId,
  victimId, splitPoint, newSegmentIndex, now)` — one
  `db.withTransaction` (same pattern as `checkpointSegments`,
  `DownloadRepository.kt:102-110`, read 2026-11-26):
  1. Re-read the victim row. If `state == DONE` → abort, return null
     (no changes; Decision 4's gate).
  2. Set the victim row to `endByte = splitPoint - 1`,
     `downloadedBytes` unchanged (its durable value is ≤ the clip
     length — the victim checkpointed at the clip before reporting
     Split), `state = DONE` if `downloadedBytes == splitPoint -
     startByte`, else `RUNNING`.
  3. Insert the new row: `startByte = splitPoint`,
     `endByte = <victim's old endByte>`, `downloadedBytes = 0`,
     `state = PENDING`, `segmentIndex = newSegmentIndex`.
  4. Recompute `downloads.downloadedBytes` as the sum of all segments
     inside the same transaction (the `checkpointSegmentsTx` sum rule,
     2.1 research Decision 7).
  - The transaction body is extracted as an internal function (same
    pattern as `checkpointSegmentsTx`) so the sum/abort rules are
    unit-testable without Room. It also carries a test-only fault
    hook, invoked after the victim row is shortened and before the
    stolen half is inserted (default no-op, never armed outside
    tests), so T006a can throw *inside* the real Room transaction
    and prove a mid-transaction failure leaves the table
    byte-identical — a failing test double that throws before any
    write cannot prove that.
  - If the transaction throws, the supervisor relaunches a worker for
    the **original** segment from its durable offset (the victim
    checkpointed at the clip, so at most the clip-to-durable gap is
    re-downloaded — inside the documented checkpoint bound, spec
    FR-015). The download never strands a range with no worker.
    The same relaunch applies on a *successful* split that leaves
    the victim RUNNING (durable bytes short of its shortened length,
    T020a): the original (shortened) segment gets a worker as well
    as the thief.
- **Rationale**: Constitution VI / plan §2.3 — Room is the single source
  of truth; a SQLite transaction is atomic by itself, so no sidecar
  file and no two-phase commit are needed. The victim's durable offset
  is the crash bound: a crash after the record leaves a self-consistent
  table (original DONE-or-RUNNING up to the split, new row PENDING
  from the split); a crash before the record leaves the original
  segment intact with its checkpoint at-or-before the clip.
- **Alternatives considered**: Recording the split with two separate
  DAO calls (update + insert) outside a transaction — rejected: a
  crash between them leaves overlapping or gapped coverage. Updating
  the victim row from the supervisor's in-memory live offset instead
  of the durable value — rejected: live bytes are not fsynced; the DB
  must never claim bytes that are not on disk (constitution VI).

## Decision 7 — The supervisor becomes completion-driven (outcome Channel); the fixed `awaitAll` fan-out cannot host steals

- **Decision**: Replace `runSegmentWorkers`' fixed
  `coroutineScope { todo.map { async }.awaitAll() }` (EngineImpl.kt,
  read 2026-11-26) with a supervisor loop over a
  `Channel<SegmentOutcome>` (unlimited capacity, so a finishing worker
  never blocks sending its outcome):
  - Each segment worker sends exactly one outcome on completion
    (Done / Split / Terminal / Paused / Cancelled / FileChanged /
    LinkExpired) and then returns; the supervisor owns all
    launch/record/steal decisions.
  - On a Done or Split outcome the supervisor attempts one steal
    (`trySteal`): pick the largest remaining segment from live handles
    + Room rows, set the victim's clip (Decision 3); on the victim's
    Split outcome, record the split (Decision 6) and launch the thief
    for the new row (handle registered via `putIfAbsent` **before**
    launch — the Phase 1 register-before-launch rule, per segment).
  - On a Split outcome whose record aborts (victim completed first),
    re-pick once against the fresh table.
  - On a record failure, relaunch the original segment (Decision 6).
  - The loop ends when no worker is running AND no PENDING/RUNNING
    segment remains in Room; then the existing completion gate runs
    unchanged (all DONE + total == totalBytes, else
    `SEGMENT_INCOMPLETE`).
  - Terminal / FileChanged / LinkExpired / Paused / Cancelled outcomes
    keep their 2.1 handling: no fail-fast sibling cancellation
    (supervisor awaits all live workers before failing — FR-024 from
    2.1, SC-003a determinism); no steal is attempted after a terminal
    outcome.
  - Worker slots: a steal launches **at most one** worker per freed
    slot, and only in response to a completion — live workers never
    exceed the initial fan-out count, which is ≤ the per-file cap
    (spec FR-006). The cap holds by construction, not by a counter —
    but it is *measured* by a counter: the supervisor maintains a
    test-visible `peakLiveWorkers` (per download), updated on every
    handle register/remove, and T029 asserts peak ≤ cap (contract
    §2.5). The harness connections log cannot measure this: it is a
    cumulative TCP-accept log, and each thief opens a new connection,
    so cumulative distinct ports can exceed cap + 1 even when live
    workers never exceed the cap.
- **Rationale**: `awaitAll` over a fixed list cannot express "launch a
  new worker when one finishes" — the worker set is dynamic. A
  `Channel` of outcomes is the standard kotlinx.coroutines pattern for
  a supervisor collecting completions from a changing set of children;
  `select { deferred.onAwait {} }` over a mutating list is the
  alternative, but the channel also carries the Split handshake
  (victim reports → supervisor records → thief launches) without
  re-awaiting a list that is being mutated. `Channel.UNLIMITED` is
  chosen so outcome delivery can never stall a worker that is trying
  to finish (a rendezvous channel would block the sender until the
  supervisor receives — harmless in practice since the supervisor is
  always receiving, but unlimited removes the coupling entirely).
- **Alternatives considered**: (a) Keeping `awaitAll` and running steals
  as a second fan-out phase after all workers finish — rejected: that
  is not work-stealing, it is a second pass; the slow worker would
  still set the finish time. (b) `select` + `onAwait` over a
  `MutableList<Deferred>` — workable, but the list mutation + select
  rebuild per completion is more code for the same semantics, and the
  Split handshake still needs a separate signal. (c) A shared
  `Mutex`-guarded work queue polled by workers — rejected: workers
  would need to poll (or be woken), adding latency and a second
  synchronization design where the supervisor already owns launches.
- **Sourcing**: `Channel` / `select` + `Deferred.onAwait` are
  kotlinx.coroutines core primitives (kotlinx.coroutines docs,
  https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-deferred/on-await.html;
  core module README lists Channel send/receive and select clauses).
  No new dependency — coroutines 1.11.0 is already pinned.

## Decision 8 — Progress must not dip when a victim's handle is removed: supervisor-side settled-bytes accumulator

- **Decision**: The supervisor keeps a `settledBytes: Long` counter.
  When an outcome is processed, the finishing handle's final
  `downloadedBytes` is added to `settledBytes` **before** the handle is
  removed from `segmentHandles`; progress is computed as
  `doneBytes (previous runs) + settledBytes + sum(live handles)`.
  (Done → the segment's full length; Split → the clipped length;
  Terminal/Paused → the handle's last live value.)
- **Rationale**: Verified by reading `segmentHandlesTotal` +
  `DownloadProgress.maybeEmit` (EngineImpl.kt): progress is
  `doneBytes + sum(live handles)`. In 2.1 handles were removed only in
  the fan-out `finally`, after all workers finished, so the sum was
  stable mid-run. With dynamic steals, a victim's handle is removed
  mid-run while its bytes are durable in Room — without the accumulator
  the reported total would drop by up to the clipped length at every
  steal. The accumulator moves bytes from "live" to "settled" exactly
  once per outcome, so the total is monotonic.
- **Alternatives considered**: Re-reading Room totals on every progress
  emit — rejected: a DB read per emit on the hot path; the in-memory
  accumulator is the same "live progress in memory" rule architecture
  §2.4 already states.

## Decision 9 — Harness: a new `slow-range` scenario throttles by exact Range start, not by connection

- **Decision**: New scenario `slow-range` in `:harness`
  (`FaultScenarios.kt` pattern, registered in `ScenarioRegistry`):
  serve `serveDeterministic` (range-ok, 206/416/200 rules unchanged),
  then set `throttleBytesPerSecond` **only when the request's parsed
  Range start equals the `slowStart` query parameter** (parsed with
  the existing `RangeSupport.parseRange(req.range, size)` —
  `ServeHelpers.kt` / `RangeSupport.kt`, read 2026-11-26). Query params:
  `slowStart` (bytes, default `fileSize - fileSize / 4`, i.e. the last
  quarter) and `slowRate` (bytes/s, default `4 MiB/s`). The probe
  (`Range: bytes=0-0`) never matches (its start is 0); a thief's range
  starts at the split point, never at `slowStart`, so thieves always
  run full speed; the victim's in-flight response keeps trickling at
  the throttled rate after the clip, which is exactly the behaviour
  being measured.
- **Rationale**: The existing `slow` scenario throttles **every**
  request to `--slow-rate` (256 KiB/s) — with it, a thief stealing half
  of the slow segment would be throttled exactly as much as the victim,
  and no speedup could ever be measured. SC-001 needs *one* slow
  connection and the rest fast. Throttling by Range start is
  deterministic for the initial attempt (a worker's first request
  starts exactly at its segment start) and needs no server-side
  connection identity — `HarnessRequest` carries no remote port or
  connection id (ServeModel.kt, read 2026-11-26), so per-connection
  throttling would require extending the request model and the Ktor /
  Netty adapters. Range-start matching achieves the same observable
  behaviour (exactly one segment slow) with zero transport changes.
- **Alternatives considered**: (a) Per-connection throttling via a new
  `remotePort` field on `HarnessRequest` + "throttle the Nth distinct
  port" state in `ServeContext` — rejected: touches both transport
  adapters, depends on connection-accept ordering (racy which worker
  is slow — harmless for correctness but noisy for the timing bar),
  and a retry would open a new unthrottled connection. Range-start is
  deterministic and adapter-free. (b) Reusing `slow` with a faster
  `--slow-rate` — rejected: it throttles all connections equally, so
  the finish time is still set by the slowest *share*, and stealing
  changes nothing. (c) Throttling by "Range start inside a window"
  — rejected: a thief's range starts inside the slow segment's window,
  so it would be throttled too; exact-start equality is what keeps
  thieves fast.
- **Known limitation (stated, not hidden)**: a *retry* of the slow
  segment resumes from a mid-segment offset, whose Range start no
  longer equals `slowStart`, so a retried slow segment would run full
  speed. The SC-001 run has no failures, hence no retries; the
  limitation affects only fault-injection variants, and the test
  asserts the Range log shows the slow segment's initial request at
  `slowStart` so a silent change of behaviour would fail the test
  instead of passing quietly.

## Decision 10 — SC-001 parameters: 64 MiB, 4 connections, slow segment = last quarter at 4 MiB/s

- **Decision**: SC-001 runs on the 64 MiB harness file (`--file-size
  64MiB`, same as 2.1 — the 10 MiB default caps segments at 10),
  `requestedConnections = 4` (segments of 16 MiB),
  `slowStart = 48 MiB` (the last segment),
  `slowRate = 4 MiB/s`. Baseline = the same run with re-splitting
  disabled via the test-only flag (Decision 11). Both runs assert hash
  match; the timed run asserts `timeWithStealing <= 0.70 *
  timeBaseline`.
- **Rationale**: 4 connections is the smallest count that shows the
  effect clearly (3 fast workers free up while 1 is slow) and keeps
  the test fast. The rate: 2.1's SC-004 measured ~90 MB/s
  single-stream and ~122 MB/s aggregate at 8 connections on localhost
  (plan.md, 2.1 proof) — roughly ~15 MB/s per connection in that
  environment — so 4 MiB/s is roughly a quarter of a fast connection,
  matching the spec's "roughly a quarter of the speed of the others".
  Baseline expectation is ~4 s (16 MiB at 4 MiB/s, fast segments
  overlap it); with stealing the slow worker's share shrinks
  geometrically as each freed worker halves its remainder, so the
  total should land well under the 70% bar. **No time is claimed in
  advance** — the Implement stage measures both runs and records the
  actual figures in the proof; if the measured fast rate differs
  materially from ~15 MB/s per connection, the Implement stage adjusts
  `slowRate` (it is a query parameter, not a code change) so the slow
  connection is genuinely ~1/4 speed, and records the adjustment.
- **Alternatives considered**: 8 connections / 8 MiB segments —
  rejected for SC-001: more moving parts, shorter slow tail, and the
  same effect; 4 is the minimal clear demonstration. A fixed 256 KiB/s
  (`slow` default) — rejected: at 1/60th of a fast connection the
  baseline takes ~64 s, far too slow for a gate test.

## Decision 11 — Baseline runs need a test-only disable flag on the engine (same seam pattern as Phase 1)

- **Decision**: `EngineImpl` gains a constructor parameter
  `resplittingEnabled: Boolean = true` (default on). Tests pass `false`
  for the single-split baseline run. It is never read from Settings,
  never exposed in UI, and never flipped in production code — a
  testability seam only.
- **Rationale**: SC-001 requires the *same scenario* with re-splitting
  disabled; there is no other way to produce a single-split baseline
  on the same file/server (requestedConnections=1 changes the segment
  sizes and the parallelism entirely). Precedent in this exact file:
  the stall-watchdog threshold is an injectable constructor parameter
  (2 s in tests, 20 s production — `EngineImpl.kt`, Phase 1 FR-033),
  and `delayMs`/`nowMs`/`random` are injectable for the same reason.
  A default-`true` flag follows that established pattern.
- **Alternatives considered**: A `FaultHooks` flag — rejected:
  `FaultHooks` is for fault injection (failures), not for disabling a
  feature; conflating them would let a fault hook silently change
  engine behaviour in non-test paths. A build-type check
  (`BuildConfig.DEBUG`) — rejected: the baseline must run in the same
  test JVM as the enabled run, and production code must not branch on
  build type for engine behaviour.

## Decision 12 — SC-005 (killed mid-split) cannot be proven literally in-process; the honest two-part verification

- **Finding**: A true process kill *at the instant of the split* is not
  deterministically injectable: the split record is a single SQLite
  transaction (microseconds), and the test JVM cannot kill itself
  between the clip and the commit on demand. Claiming a literal
  mid-split kill test would be theatre. (Same standing as 2.1's T039:
  engine-kill is simulated as pause + rollback; true OS process-kill
  stays an on-device row.)
- **Decision**: Prove SC-005 in two parts, and record the deviation in
  the plan so the Analyze gate sees it:
  - **SC-005a (transaction atomicity, Room-level fault test +
    supervisor relaunch test)**:
    a test-only fault hook inside `splitSegmentTx` throws AFTER the
    victim row is shortened but BEFORE the stolen half is inserted,
    against a real Room database; assert the segment table is
    byte-identical to before the attempt (no partial split) — T006a.
    Separately, an engine fault test (T032) throws from `splitSegment`
    and asserts the download still completes with the correct hash
    via the original-segment relaunch. This proves the "abandoned
    cleanly" half of the spec edge case. (A failing repository double
    that throws before any write would prove only throw-handling, not
    mid-transaction atomicity — which is why the Room-level hook
    exists.)
  - **SC-005b (pause-after-split + resume, harness test)**: run a
    `slow-range` download, poll Room until the segment count exceeds
    the initial 4 (a split has been recorded), pause, resume, assert
    the final hash matches and no range was fetched twice (existing
    `assertNoRangeFetchedTwice` helper pattern from
    `ResumeHarnessTest`), and assert zero bytes re-downloaded after
    the resume (FR-015 bound for a clean stop, measured from the
    request log). This proves the "recorded table resumes
    correctly" half.
  - **Open on-device row**: a true `kill -9` mid-download followed by
    resume (the 2.1 T039 pattern, extended to a download that has
    already re-split) stays open for the owner's device testing; it is
    recorded as open in the proof, never reported as passed.
- **Alternatives considered**: (a) Timing a kill with sleeps —
  rejected: flaky by construction, would pass/fail on scheduler luck.
  (b) Dropping SC-005 — rejected: the atomicity property is real and
  testable via (a); only the literal kill timing is untestable.

## Decision 13 — Zero new dependencies; no schema migration; no new UI

- **Decision**: No new dependency (coroutines 1.11.0 `Channel`/`Mutex`
  are already on the classpath; Room 2.8.5, OkHttp 5.4.0 unchanged).
  No Room schema change: the split reuses `segments` rows and the
  existing `SegmentState` values (no new state — the victim stays
  RUNNING until the record marks it DONE, Decision 6); `SegmentDao`
  needs no new query unless the Implement stage finds one is cleaner
  than the existing `getForDownload` + `update` + `insert` inside the
  transaction (a `maxSegmentIndex` query is permitted if it simplifies
  the fresh-index computation, still no migration). No user-facing UI:
  FR-012's observability is satisfied by extending
  `DownloadEvent.Progress` with the live segment count and the
  per-segment ranges (T022a, asserted by T015a) — the pre-2.2
  `Progress` event carries only totals
  (`downloadedBytes, totalBytes, bytesPerSecond`), so the earlier
  claim that "progress events already report the totals" did not
  satisfy FR-012 as written; the extension is required work in this
  phase. The debug screen needs no new control, and the Compose UI
  Libraries skill was consulted: it governs user-facing UI, and this
  phase ships no user-facing screen.
- **Rationale**: Spec Assumptions ("zero new dependencies unless the
  plan justifies one", carried from 2.1) and constitution II (license
  check has nothing new to clear).
- **Alternatives considered**: A new `SPLIT` segment state — rejected:
  it would be observable in no useful way (the split is an event, not
  a durable state) and would add a state-machine transition for
  nothing.

## Decision 14 — What this phase does NOT change (scope guard)

- **Decision**: Unchanged: `SegmentPlanner.plan()` initial split rule
  (1 MiB floor, remainder-to-last); `ConnectionPolicy` caps; probe
  behaviour; per-segment retry policy (max 5 attempts/episode,
  backoff, never-retry taxonomy — the stolen half retries as an
  ordinary segment, spec FR-018); stall watchdog (20 s production);
  checkpoint cadence and fsync-before-commit; `Recovery` trust rule
  (it is per segment and order-independent — Decision 5); verify+
  publish (single pass, untouched); `runSingleStream` (STREAM mode,
  spec FR-009 — re-splitting never applies there); the 128-connection
  path (no new thread cost: a steal reuses a freed worker thread, it
  never adds a thread beyond the initial fan-out).
- **Rationale**: The spec's scope is the steal loop only; every other
  behaviour is a regression risk if touched. Delta testing (owner
  rule) follows the same boundary: only the suites the tasks name run.

## Open items (not hidden, to be closed by the Implement / Analyze stages)

1. **SC-001 measured figures**: the actual baseline vs stealing times
   and the actual fast-connection rate on the sandbox (Decision 10) —
   recorded in the proof, with `slowRate` adjusted if the ~1/4 ratio
   does not hold.
2. **SC-005 literal kill**: open on-device row (Decision 12).
3. **On-device rows stay open**: LOW-tier cap behaviour with stealing
   (stealing never raises the cap, but the check needs a real LOW
   device); 1 GiB benchmark not re-run in this phase — a
   delta-testing judgment, not a no-change fact: the steal loop
   replacement plus the per-chunk clip check in `streamIntoSegment`
   ARE hot-path changes, but throughput is measured at 64 MiB by
   SC-001/SC-002, so the 1 GiB re-run stays an open row for the final
   full-plan gate.

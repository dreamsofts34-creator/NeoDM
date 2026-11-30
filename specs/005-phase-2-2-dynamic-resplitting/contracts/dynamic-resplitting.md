# Contract: Dynamic Re-splitting (Work Stealing)

**Feature**: `005-phase-2-2-dynamic-resplitting` | **Date**: 2026-11-26
**Spec**: `../spec.md` | **Plan**: `../plan.md` | **Research**: `../research.md`
| **Data model**: `../data-model.md`

Three contracts: the pure split decision (planner), the engine's
split protocol (supervisor ↔ victim ↔ thief), and the harness
`slow-range` scenario. All are internal contracts (no public API, no
user-facing surface) — they exist so the Implement team and the
Analyze gate agree on exact behaviour.

## 1. Pure split decision (`SegmentPlanner`, `:core-engine`)

```kotlin
/** A segment as the steal decision sees it. `id` is the Room row id. */
data class SplitCandidate(
    val id: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByteExclusive: Long,
    /** Live in-memory downloaded bytes (handle value, NOT the Room checkpoint). */
    val liveDownloadedBytes: Long,
) {
    /** Not yet downloaded: [startByte + liveDownloadedBytes, endByteExclusive). */
    val remainingBytes: Long get() = endByteExclusive - startByte - liveDownloadedBytes
}

// Room stores `endByte` INCLUSIVE: a candidate built from a Room row
// takes `endByteExclusive = row.endByte + 1` — never the stored value
// used directly (an off-by-one here is a 1-byte gap/overlap).

/**
 * First-half length for a split of [remainingBytes], or null when the
 * remainder must not be split: remaining < 2 * MIN_SEGMENT_BYTES.
 * First half is floor(remaining / 2); the second half takes the extra
 * byte on odd remainders (spec FR-003).
 */
fun SegmentPlanner.splitFirstHalfBytes(remainingBytes: Long): Long?

/**
 * The victim: largest remainingBytes; tie → lowest Room `id`
 * (spec FR-016, deterministic). Candidates with remainingBytes <
 * 2 * MIN_SEGMENT_BYTES are not eligible; returns null when none is.
 */
fun SegmentPlanner.pickVictim(candidates: List<SplitCandidate>): SplitCandidate?

/**
 * Coverage invariant for split tables: sort by startByte, then
 * contiguous, non-overlapping, covering [0, totalBytes) exactly once;
 * every segment >= MIN_SEGMENT_BYTES; segment indices unique.
 * (Unlike `validate()`, index order is NOT byte order here.)
 */
fun SegmentPlanner.validateSplitTable(segments: List<PlannedSegment>, totalBytes: Long): Boolean
```

Rules:

- `MIN_SEGMENT_BYTES = 1 MiB`, `MIN_SPLIT_BYTES = 2 MiB` — unchanged
  from 2.1 (`SegmentPlanner.kt`).
- `splitPoint = victim.startByte + victim.liveDownloadedBytes +
  splitFirstHalfBytes(victim.remainingBytes)`. The victim keeps
  `[startByte, splitPoint)`, the thief takes `[splitPoint,
  endByteExclusive)`. Both halves are ≥ 1 MiB by the gate.
- All arithmetic in `Long`. `liveDownloadedBytes` is clamped by the
  caller to `[0, length]` — a candidate with
  `liveDownloadedBytes >= length` has `remainingBytes <= 0` and is
  never picked.

## 2. Engine split protocol (`EngineImpl`, `:core-engine`)

### 2.1 Victim clip (handle field)

```kotlin
// On SegmentHandle (in addition to the existing fields):
/** Split point (exclusive end) set by the supervisor, or null. Volatile; advisory until recorded in Room. */
@Volatile var clippedEndExclusive: Long? = null
```

- The supervisor sets `clippedEndExclusive` on the victim's handle.
  Only the victim's own worker reads it, once per chunk iteration, to
  compute the effective end `min(segEnd, clippedEndExclusive ?:
  segEnd)` and clip the write there.
- The victim's stream loop exits when `downloaded >= effectiveEnd -
  segStart`. On exit, **before** the EOF short-read check: if a clip
  was reached, checkpoint at the clip length (fsync-then-commit) and
  return `SegmentAttemptOutcome.Split`; otherwise the existing
  `TRUNCATED_BODY` / completion logic applies.
- `Split` exists on BOTH outcome hierarchies — they are different
  types for different layers, and adding it to only one does not
  compile:
  - `SegmentAttemptOutcome.Split` (`EngineImpl.kt:199`): what
    `streamIntoSegment` returns when the victim clips (T026).
  - `SegmentOutcome.Split` (`EngineImpl.kt:187`): what `runSegment`
    returns to the supervisor. `runSegment` maps the attempt-level
    Split to `SegmentOutcome.Split` immediately (add the mapping arm
    next to the existing attempt→outcome mapping in `runSegment`),
    with no retry loop; the supervisor consumes it in §2.3 (T020).

### 2.2 Supervisor steal (`trySteal`, called only from the supervisor's outcome-processing loop)

```
trySteal():
  if (!resplittingEnabled) return
  if (live worker count >= per-file cap) return        // never exceeds the cap (FR-006)
  candidates = live RUNNING segments, each as a SplitCandidate
      (liveDownloadedBytes from its SegmentHandle;
       segments with no live handle — e.g. between attempts — are skipped:
       a steal against them could stall in a retry delay)
      // FR-001 (as amended in the spec): ONLY segments with a live
      // RUNNING worker are candidates. A PENDING segment with no live
      // handle — e.g. one in retry backoff — is NOT a candidate even
      // when it holds the largest remaining range.
  victim = SegmentPlanner.pickVictim(candidates) ?: return
  firstHalf = SegmentPlanner.splitFirstHalfBytes(victim.remainingBytes) ?: return
  splitPoint = victim.startByte + victim.liveDownloadedBytes + firstHalf
  victim.handle.clippedEndExclusive = splitPoint      // fire-and-forget; victim reports back
  // NOTE: no record yet — the record happens on the victim's Split outcome (2.3).
```

- Steals are serialized by construction: `trySteal` runs only on the
  single supervisor coroutine, one completion at a time; each steal
  re-evaluates the largest remaining segment after the previous split
  was recorded (spec FR-017).
- At most one worker is launched per freed slot, and only in response
  to a completion — live workers never exceed the initial fan-out
  (≤ cap).

### 2.3 Split recording (on `SegmentOutcome.Split`)

```
on Split(victim):
  // splitPoint is READ BACK from victim.handle.clippedEndExclusive
  // (set by trySteal, §2.2) — it is the retained record of the split
  // point and is never recomputed from live progress at record time.
  splitPoint = victim.handle.clippedEndExclusive
      ?: fail (no clip was set — this is a bug, never a re-pick)
  result = repository.splitSegment(downloadId, victim.id, splitPoint, newIndex = maxIndex + 1, now)
  if (result == null):            // victim completed first (Room re-check) — abort cleanly
      re-pick once against the fresh table (one more trySteal); return
  if (splitSegment threw):        // transaction failed — table unchanged (atomic)
      relaunch a worker for the ORIGINAL segment from its durable offset; return
  if (victim row is still RUNNING):  // split recorded, but durable bytes short of the shortened length
      relaunch a worker for the ORIGINAL (shortened) segment from its durable offset
      (its checkpoint at the clip did not land; the relaunch re-downloads at most
      the clip-to-durable gap, inside the FR-015 checkpoint bound)
  thiefRow = repository.getSegments(downloadId).first { id == result }
  register thief handle via putIfAbsent BEFORE launch (Phase 1 rule)
  launch runSegment(thiefRow, thiefHandle, ...) on workerDispatcher
```

- The thief is an ordinary segment worker: same ranged `GET` +
  `If-Range`, same per-segment retry policy (max 5 attempts/episode),
  same stall watchdog, same checkpoint cadence (spec FR-018).
- If the supervisor is paused/cancelled between the clip and the
  record, the split is abandoned: the victim's checkpoint at the clip
  stands, resume continues the original segment from its durable
  offset (spec FR-011). The recorded table is always self-consistent.
- If the victim's checkpoint at the clip fails (DB error), the victim
  still returns `Split` — the clip is a fact about the bytes already
  in the `.part` file, not about the DB commit — and the
  still-RUNNING branch above covers the gap (contract §2.1, T026).
  The checkpoint failure must never be reported as a
  retryable/terminal outcome instead of `Split`.

### 2.4 Completion-driven fan-out (replaces the fixed `awaitAll`)

- `runSegmentWorkers` runs a supervisor loop over a
  `Channel<SegmentOutcome>` (`Channel.UNLIMITED`): each worker sends
  exactly one outcome on completion; the supervisor processes
  outcomes sequentially (steal attempts on Done/Split, existing
  handling for Terminal/FileChanged/LinkExpired/Paused/Cancelled).
- The loop ends when no worker is running AND no PENDING/RUNNING
  segment remains in Room; then the existing completion gate runs
  (all DONE + total == totalBytes, else `SEGMENT_INCOMPLETE`).
- The supervisor's Room snapshot is refreshed from Room after every
  received outcome (not only after a recorded split): the snapshot
  taken before launch holds every row as PENDING (workers mark rows
  RUNNING only after they start), so steal candidates built from the
  stale snapshot would never find a RUNNING victim and no steal would
  ever happen.
- Once an ending outcome is recorded (Terminal / Paused / Cancelled /
  FileChanged / LinkExpired), the loop ends without relaunching any
  stranded segment: a terminally failed segment's row stays RUNNING in
  Room, so relaunching it would loop forever on a persistent failure
  and silently "repair" a one-shot fault (404/507) with a second
  request instead of failing the download at once. The defensive
  stranded-relaunch applies only while no ending outcome is recorded.
- No fail-fast sibling cancellation (2.1 FR-024 preserved): a Terminal
  outcome is recorded and the supervisor keeps awaiting live workers;
  no steal is attempted after a terminal outcome.
- Progress: supervisor keeps `settledBytes` — on each outcome, the
  finishing handle's final `downloadedBytes` is added to it before
  the handle is removed; progress = `doneBytes + settledBytes +
  sum(live handles)`, so the reported total never dips at a steal.
  Progress emissions also carry the live segment count and
  per-segment ranges (FR-012, §2.6).

### 2.5 Peak live-worker counter (SC-004 measurement)

- The supervisor maintains a test-visible `peakLiveWorkers` counter
  (per download), updated on every segment-handle register/remove:
  `peakLiveWorkers = max(peakLiveWorkers, live handle count)`.
- SC-004 asserts `peakLiveWorkers <= per-file cap` after the run.
  The harness `GET /__harness/connections` log is a cumulative
  TCP-accept log, not live connections — each thief opens a new
  connection, so cumulative distinct ports can exceed cap + 1 even
  when live workers never exceed the cap (and pool reuse can mask a
  real excess). It is a diagnostic only, never the cap proof.

### 2.6 Progress observability (FR-012)

- `DownloadEvent.Progress` carries the live segment count and the
  per-segment ranges (`segmentCount: Int`,
  `segmentRanges: List<Pair<Long, Long>>` of
  `[startByte, endByteExclusive)` per segment), taken from the
  supervisor's Room snapshot at emit time. A re-split is therefore
  visible in progress reporting itself as the count growing and the
  ranges changing. (The pre-2.2 `Progress` event carries only totals;
  the segment table alone does not satisfy FR-012.)

### 2.7 Test-only seam

```kotlin
class EngineImpl(..., resplittingEnabled: Boolean = true, ...)
```

- Default `true`; tests pass `false` for the single-split baseline
  (SC-001). Never read from Settings, never exposed in UI, never
  flipped in production code.

## 3. Harness `slow-range` scenario (`:harness`)

- **Name**: `slow-range`. Registered in `ScenarioRegistry` next to
  `slow`. Serves `serveDeterministic` (range-ok: 206/416/200 rules
  unchanged).
- **Query parameters** (on the download URL, e.g.
  `/slow-range/file.bin?slowStart=50331648&slowRate=4194304`):
  - `slowStart` — byte offset; default `fileSize - fileSize / 4`.
  - `slowRate` — bytes/s; default `4 MiB/s` (4194304).
- **Throttle rule**: after `serveDeterministic`, if the parsed Range
  start (`RangeSupport.parseRange(req.range, size)` →
  `RangeDecision.Serve(range).start`) **equals** `slowStart`, set
  `throttleBytesPerSecond = slowRate` on the `ServeResult`; otherwise
  no throttle. The probe (`Range: bytes=0-0`) and any thief range
  (starting at a split point ≠ `slowStart`) are never throttled.
- **Contract tests** (`:harness:test`): a request with
  `Range: bytes=<slowStart>-...` is throttled; a request with any
  other Range start is not; the probe range is not; unknown
  `slowStart`/`slowRate` values (non-numeric, negative) fall back to
  the defaults rather than failing the request.
- **Known limitation**: a retry of the slow segment resumes from a
  mid-segment offset, whose Range start no longer equals `slowStart`,
  so a retried slow segment runs full speed. The SC-001 run has no
  failures, hence no retries; engine tests assert the slow segment's
  initial request appears at `slowStart` in the request log.

# Feature Specification: Phase 2.2 — Dynamic Re-splitting (Work Stealing)

**Feature Branch**: `005-phase-2-2-dynamic-resplitting`

**Created**: 2026-11-26

**Status**: Draft

**Input**: User description: "Phase 2.2 Dynamic re-splitting (work stealing) — a free connection splits the largest remaining segment in half; a slow worker's segment can re-split. Done: harness slow-connection scenario clearly faster than single-split; no byte overlap/gap (hash match)."

**Sources**: `docs/plan.md` §2.2 (Rev 3), `docs/architecture.md` §2.2, `docs/features.md` (Dynamic segmentation, v1), `.specify/memory/constitution.md` (principles III, V, VI, VII, X). Builds on Phase 2.1 (spec 004): pure-Kotlin segment planner, N parallel workers, segment table in Room, minimum segment size 1 MiB, per-file connection caps (default 8, normal maximum 32, advanced toggle up to 128). Verification instrument is the fault-injection harness from Phase 0.4 (spec 002).

## Clarifications

### Session 2026-11-26

- Q: When two or more remaining segments tie for the largest remaining range, which one is split? → A: The first in segment-table order (lowest segment id) — deterministic tie-break.
- Q: When a remaining range has an odd byte count, which half gets the extra byte at the midpoint split? → A: The second half — the first half is floor(remaining / 2) bytes and the second half takes the remainder.
- Q: For a running worker's segment, which progress value defines its remaining range at split time, and what happens to bytes already read but not yet written? → A: The live in-memory downloaded offset (architecture §2.4: live progress is kept in memory), not the last Room checkpoint; the running worker clips its next write at the new end and any buffered chunk is truncated there, so no byte is written twice.
- Q: When several workers free up at the same moment, how are their steals ordered? → A: Serialized under the same atomic split decision — each steal re-evaluates the largest remaining segment only after the previous split is recorded.
- Q: What happens to the stolen half if the stealing worker's connection fails? → A: The split persists with no merge-back; the new half is an ordinary segment under the Phase 2.1 per-segment retry policy (backoff, max 5 attempts per episode, re-queue from durable offset; never-retry fails the download per the same taxonomy).

## User Scenarios & Testing *(mandatory)*

The "user" of this feature is the downloader itself and the developer proving it: a download where one connection is slow no longer waits for that one slow worker while the others sit idle. The moment a worker finishes its segment, it steals half of the biggest remaining piece of work — including half of a still-running slow worker's segment — so the file finishes clearly faster, with exactly the same bytes.

### User Story 1 - A finished worker steals half of the largest remaining segment (Priority: P1)

A download is running with several workers. One worker finishes its segment while other segments are still downloading. Instead of idling, that free worker takes half of the largest remaining segment and starts downloading it. The download finishes sooner than it would have if the finished worker had simply waited.

**Why this priority**: This is the core rule of the feature (plan §2.2: "when a connection is free, the largest remaining segment is halved"). If a free worker cannot pick up more work, the engine leaves speed on the table on every uneven download.

**Independent Test**: Against the harness, run a `slow-range` download (4 connections, 64 MiB file, last segment throttled) so unevenness is created deterministically: the three fast segments finish first while the slow segment still has a large remainder (≥ 2 MiB), so it is deterministically the largest remaining segment when a worker frees up. Assert the free worker steals its second half (segment count in Room grows past the initial 4), measure total time with and without re-splitting, and verify the hash matches the source in both cases. (A `range-ok` run with 4 equal segments cannot realise this test: all workers finish together, so no segment is ever "much larger than the rest" — unevenness on a fresh download only exists because one segment is slow.)

**Acceptance Scenarios**:

1. **Given** a download in progress with at least one worker finished and at least one remaining segment large enough to split, **When** the finished worker looks for more work, **Then** the largest remaining segment is split in half, the free worker takes the second half, and the download completes with a hash matching the source.
2. **Given** a download in progress, **When** a worker finishes and no remaining segment is large enough to split, **Then** the worker stays idle (no segment smaller than the minimum is created) and the download still completes correctly.
3. **Given** a completed re-split download, **When** its bytes are compared with the source, **Then** every byte range is present exactly once — no byte is missing, duplicated, or written at the wrong offset.

### User Story 2 - A slow worker's segment gets re-split while it is still running (Priority: P1)

One worker is downloading far more slowly than the others (a throttled connection). When another worker finishes, the slow worker's still-unfinished segment is the largest remaining piece of work, so it is halved: the slow worker keeps the first half and the free worker takes the second half. The download no longer waits on the single slowest connection.

**Why this priority**: This is the case that actually matters in practice — one slow connection is the usual reason a multi-connection download drags. Without re-splitting a running segment, the download's finish time is set by its slowest worker no matter how many connections are free.

**Independent Test**: Harness slow-connection scenario — one segment's connection is deliberately throttled (e.g. to roughly a quarter of the speed of the others) while the rest run at full speed; compare total time against the same scenario with re-splitting disabled (single-split baseline) and verify the hash matches.

**Acceptance Scenarios**:

1. **Given** a download where one worker's connection is throttled and the other workers finish first, **When** a free worker looks for more work, **Then** the slow worker's remaining segment is halved, the slow worker's range is shortened to the first half, the free worker takes the second half, and the final hash matches the source.
2. **Given** the same throttled scenario, **When** total time is compared with the single-split baseline, **Then** the re-split download is clearly faster (see SC-001).
3. **Given** a segment being re-split while its worker is mid-download, **When** the split happens, **Then** no byte is downloaded twice and no byte is skipped — the split point is a single clean boundary and the two halves together cover exactly the original remaining range.

### User Story 3 - Re-splitting never breaks the segment table, the caps, or crash recovery (Priority: P2)

Re-splitting changes the segment table while a download is running, so it must respect every invariant Phase 2.1 established: the table still covers the file exactly once, the worker count never exceeds the per-file connection cap, and a crash in the middle of a split still resumes correctly from the single source of truth.

**Why this priority**: Speed is worthless if the split corrupts the file, spawns more connections than the device or host allows, or loses track of what was downloaded after a crash. These are the guards that make the feature safe to ship.

**Independent Test**: Randomized planner simulation (sizes, connection counts, slow-worker patterns) asserting exact coverage after every split; engine-side peak live-worker assertion (never exceeds the cap — measured in-process, not from the harness connection log, which is cumulative); a two-part crash proof (SC-005a transaction atomicity + SC-005b pause-after-split resume), with the true OS kill mid-split as an explicitly open on-device row.

**Acceptance Scenarios**:

1. **Given** any file size, connection count, and pattern of slow workers, **When** the planner is exercised by randomized simulation, **Then** after every split the segment table is contiguous, non-overlapping, and spans exactly `[0, totalBytes)`.
2. **Given** a download at the per-file connection cap, **When** workers finish and segments remain, **Then** no new worker is started beyond the cap — re-splitting only uses connections that are already free within the cap.
3. **Given** a download that is paused or the app is killed while a re-split is in flight, **When** the download resumes, **Then** it resumes from the recorded segment table with no byte re-downloaded beyond the documented crash bound and the final hash matches.

### Edge Cases

- What happens when the largest remaining segment is smaller than twice the minimum segment size (cannot form two valid halves)? No split happens; the free worker stays idle.
- What happens when a worker finishes its segment at the exact moment a re-split of that same segment is being decided? The split decision and the completion must be atomic with respect to each other — the segment is either split (and both halves are tracked) or completed (and never split); never both, never neither.
- What happens when the download is paused or cancelled while a re-split is in progress? The split either completes and is recorded before the pause/cancel takes effect, or it is abandoned cleanly with the original segment intact; the recorded table is always self-consistent.
- What happens when the file has no range support (single-stream mode from Phase 1)? There is nothing to split — re-splitting does not apply and the download proceeds single-stream.
- What happens when a remaining segment belongs to a worker that is not currently running — e.g. a PENDING segment in retry backoff with no live handle? It is NOT a steal candidate: only segments with a live RUNNING worker (a live handle) are eligible (FR-001). A steal against a segment with no live handle could stall in a retry delay, so PENDING segments are skipped even when they hold the largest remaining range.
- What happens when a split is recorded but the victim's durable bytes are short of its shortened length (its checkpoint at the clip did not land)? The split transaction leaves the victim RUNNING, and the supervisor relaunches a worker for the original (shortened) segment from its durable offset, which drives it to DONE — no range is ever left with no worker (FR-008, data-model.md state transitions).
- What happens when the last remaining segment is nearly complete (only a few bytes left)? It is below the minimum split size, so it is never split; the finishing worker simply completes it.
- What happens when a re-split target segment's worker has already downloaded past the would-be split point? The split uses the segment's *remaining* (not yet downloaded) range, and only if that remainder is still large enough to form two valid halves.
- What happens when two or more remaining segments tie for the largest range? The first in segment-table order (lowest segment id) is split — the choice is deterministic (FR-016).
- What happens when several workers free up at the same moment? Their steals are serialized under one atomic split decision; each steal re-evaluates the largest remaining segment after the previous split is recorded (FR-017).
- What happens when a remaining range has an odd byte count? The first half is floor(remaining / 2) bytes and the second half takes the extra byte (FR-003).
- What happens if the stealing worker's connection fails? The split persists with no merge-back; the new half retries as an ordinary segment under the Phase 2.1 per-segment retry policy (FR-018).
- What happens on a LOW-tier device with a small connection cap? Re-splitting still applies within the cap — it never raises the cap and never spawns a worker the tier does not allow.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: When a worker finishes its segment and at least one connection is free within the per-file cap, the engine MUST re-split the largest remaining segment into two halves and assign the second half to the free worker. Only segments with a live RUNNING worker (a live segment handle) are eligible candidates: a PENDING segment with no live handle — e.g. one in retry backoff — MUST be skipped even when it holds the largest remaining range, because a steal against it could stall in a retry delay.
- **FR-002**: A segment that is currently being downloaded by a running worker MUST be eligible for re-splitting: the running worker's range MUST be shortened to the first half and the new worker MUST take the second half, with a single clean split boundary. The split MUST be computed from the running worker's live in-memory downloaded offset (architecture §2.4), not its last Room checkpoint, and the running worker MUST clip its next write at the new end (any buffered chunk truncated there), so no byte is written twice.
- **FR-003**: The split point MUST be the midpoint of the segment's remaining (not yet downloaded) range, so the two halves are as equal as possible. When the remaining range has an odd byte count, the first half MUST be floor(remaining / 2) bytes and the second half MUST take the extra byte.
- **FR-004**: A segment MUST only be re-split when its remaining range is at least twice the minimum segment size (2 MiB, given the 1 MiB minimum from Phase 2.1) — so neither half is ever smaller than 1 MiB.
- **FR-005**: The segment table MUST remain contiguous, non-overlapping, and exactly covering `[0, totalBytes)` after every re-split, by construction and by test.
- **FR-006**: The total number of live workers for a file MUST never exceed the per-file connection cap (default 8, normal maximum 32, advanced toggle up to 128); re-splitting MUST only use connections that are already free within that cap.
- **FR-007**: A re-split MUST be recorded in the segment table (the single source of truth, constitution VI) before the new worker starts downloading its half, so a crash at any point leaves a self-consistent table to resume from.
- **FR-008**: The decision to split and the recording of the split MUST be atomic with respect to segment completion — a segment MUST never be both completed and split, and a split MUST never lose bytes that were already downloaded.
- **FR-009**: Re-splitting MUST NOT apply to downloads without range support (single-stream mode); those downloads MUST proceed unchanged.
- **FR-010**: When no remaining segment is large enough to split, a free worker MUST stay idle rather than creating an undersized segment or duplicating work.
- **FR-011**: Pause and cancel MUST be safe during a re-split: the recorded segment table MUST always be self-consistent when the download stops, and resume MUST continue from the recorded table.
- **FR-012**: Re-split events MUST be observable in the engine's progress reporting: `DownloadEvent.Progress` MUST carry the live segment count and the per-segment ranges, so a re-split is visible as the count growing and the ranges changing — without inventing a status the engine does not actually report — statuses show only what the engine reports (constitution VI). (The pre-2.2 `Progress` event carries only totals, so this phase extends it; the segment table alone does not satisfy this requirement.)
- **FR-013**: The planner's split logic MUST remain pure logic (no Android, no network — architecture §2.2), verifiable by randomized simulation the way Mister tests its planner.
- **FR-014**: Re-splitting MUST respect the device tier: it MUST never raise the per-file connection cap for the tier and MUST NOT spawn workers beyond what the tier allows.
- **FR-015**: A re-split MUST NOT re-download any byte that was already downloaded and recorded; the only re-download allowed after a crash is the documented checkpoint bound (constitution VI / architecture §2.4): a process-kill costs zero re-downloaded bytes, and a power-loss costs at most one checkpoint interval — the throttled periodic flush, every 1–2 s or a few MB — per active segment. The bound is asserted by test (T031: zero re-download after a clean pause-resume; T006a/T032: at most the clip-to-durable gap after a failed split record).
- **FR-016**: When two or more remaining segments tie for the largest remaining range, the engine MUST split the first one in segment-table order (lowest segment id); the choice MUST be deterministic.
- **FR-017**: When several workers free up at the same moment, their steals MUST be serialized under the same atomic split decision (FR-008): each steal MUST re-evaluate the largest remaining segment only after the previous split has been recorded.
- **FR-018**: If a stealing worker's connection fails, the split MUST persist — segments are never merged back. The new half MUST be treated as an ordinary segment under the Phase 2.1 per-segment retry policy (spec 004 FR-024/FR-025: backoff, max 5 attempts per episode, re-queue from durable offset; a never-retry failure fails the download per the same taxonomy).

### Key Entities

- **Segment**: A byte range `[start, end)` of the file owned by one worker, with a recorded downloaded offset. Re-splitting replaces one segment row with two rows whose ranges together equal the original remaining range exactly.
- **Remaining range**: The not-yet-downloaded portion of a segment (`[downloadedOffset, end)`). The split point is its midpoint; a segment is splittable only when its remaining range is at least 2 MiB.
- **Free connection**: A worker slot within the per-file connection cap that is not currently downloading. A re-split is triggered only when such a slot exists.
- **Segment table**: The complete, ordered set of segments for a download, stored as the single source of truth. It always covers the file exactly once, before and after every split.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: In the harness slow-connection scenario (one segment's connection throttled to roughly a quarter of the speed of the others, the rest at full speed), the download with re-splitting finishes in at most 70% of the time of the same scenario with re-splitting disabled (single-split baseline) — a clearly faster result, not a marginal one.
- **SC-002**: The slow-connection scenario download completes with a SHA-256 hash matching the source — no byte overlap, no byte gap, no byte written at the wrong offset.
- **SC-003**: Randomized planner simulation over file sizes, connection counts, and slow-worker patterns always yields a segment table that is contiguous, non-overlapping, and exactly covering `[0, totalBytes)` after every split (zero violations across the simulation run).
- **SC-004**: In every harness run, the number of live workers for a file never exceeds the per-file connection cap in force (default 8 unless the advanced toggle is set). Measured engine-side as the peak live-worker count recorded in-process during the run — NOT from the harness connection log, which is a cumulative TCP-accept log and cannot distinguish live concurrency from connections already closed.
- **SC-005**: A download killed mid-split and resumed completes with the correct hash and with no byte re-downloaded beyond the documented checkpoint bound (FR-015). **Qualification — this criterion is proven in two parts, not by a literal kill test:** SC-005a proves split-transaction atomicity (a fault inside the real Room transaction leaves the segment table byte-identical) and SC-005b proves pause-after-split resume; the literal `kill -9` mid-split followed by resume is an explicitly open on-device row, because kill timing cannot be injected deterministically in-process. The proof MUST NOT mark SC-005 "proven" on the substitute alone — it records SC-005a + SC-005b as proven and the literal kill as OPEN.
- **SC-006**: A download with no range support (single-stream mode) is unaffected by this feature — it completes with the correct hash and no re-split is ever attempted.

## Assumptions

- Minimum segment size is 1 MiB (decided in Phase 2.1 clarifications), so a segment needs at least 2 MiB remaining to be splittable; this is carried forward, not re-decided here.
- Per-file connection caps are default 8, normal maximum 32, advanced toggle up to 128 (architecture §2.2, Phase 2.1). Per-host learned limits (plan §2.6) do not exist yet, so the configured cap is the only limit in force for this micro-phase; when 2.6 lands, its learned limit also bounds re-splitting.
- The trigger for a re-split is a free connection, not a speed measurement: the engine does not need to decide that a worker is "slow" — whenever a worker frees up and a splittable segment remains, the largest one is halved. This is the plan's rule verbatim and avoids a speed-threshold heuristic.
- The "clearly faster" bar in SC-001 (at most 70% of baseline time) is a chosen threshold for the defined harness scenario; the plan stage measures the actual figure against it.
- The variance-adaptive chunking, tail-racing, and predictive techniques from the NIA v2 research (`docs/automation-design.md`) are NOT part of this micro-phase — 2.2 implements the simple halving rule from plan §2.2 only; adaptive techniques are later work and must be A/B-measured in the harness before any claim is made about them.
- On-device rows stay open where no phone is available (owner rule: the owner tests on his device after the full plan is built); harness verification is the gate for this micro-phase.
- Re-splitting has no user-facing toggle in this micro-phase: it is always active whenever range mode, a free connection, and a splittable segment coincide — plan §2.2 states it as the engine's unconditional core rule and neither the plan nor the architecture defines a toggle for it.
- Zero new dependencies unless the plan justifies one (carried from Phase 2.1).

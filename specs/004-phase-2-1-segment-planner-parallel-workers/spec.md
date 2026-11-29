# Feature Specification: Phase 2.1 — Segment Planner + Parallel Workers

**Feature Branch**: `004-phase-2-1-segment-planner-parallel-workers`

**Created**: 2026-11-26

**Status**: Draft

**Input**: User description: "Phase 2.1 — Segment planner + parallel workers (docs/plan.md §2.1): pure-Kotlin segment planner + N parallel OkHttp workers writing their segments at offsets into the .part file. HTTP/1.1-only download client (HTTP/2 multiplexes one host onto a single TCP connection, killing the multi-connection benefit — Mister also uses a separate HTTP/1.1 connection per worker). Connections: default 8 per file, normal maximum 32, 'many connections' advanced toggle up to 128. Dispatcher.maxRequests/maxRequestsPerHost and ConnectionPool.maxIdleConnections sized to the worker count; probe client stays separate. Planner simulation tests (random scenarios, as Mister tests its planner). Verification: planner unit/simulation tests pass; harness downloads at 8/16/32 connections with hash match; on the HTTP/2-only harness server N separate TCP connections must actually open (proven from server logs) — otherwise 2.1 does not pass. Builds on Phase 1 (specs/003-phase-1-engine-vertical-slice/): single-stream EngineImpl worker, Room v1 schema, probe, StallWatchdog, ErrorClassifier. Zero new dependencies unless the plan justifies one. On-device rows stay open where no phone is available."

**Sources**: `docs/plan.md` §2.1 (Rev 3), `docs/architecture.md` §1.3, §2.2–§2.4, §3, §14.1, `docs/review.md` G-01, G-02, `.specify/memory/constitution.md` (principles I, II, III, V, VI, VII, X). Builds on Phase 1 (spec 003): single-stream `EngineImpl` worker, Room v1 schema (`downloads` + `segments`), probe, StallWatchdog, ErrorClassifier. Verification instrument is the fault-injection harness from Phase 0.4 (spec 002), including its HTTP/2-only server scenario.

## Clarifications

### Session 2026-11-26

- Q: Below what file size does the engine stay single-stream instead of splitting into segments? → A: 2 MiB — a file splits only when it can form at least 2 segments of the 1 MiB minimum segment size (totalBytes ≥ 2 MiB); smaller files stay single-stream.
- Q: What is the smallest byte range a segment may cover? → A: 1 MiB — no segment may be smaller than 1 MiB; if totalBytes / N would fall below 1 MiB, the planner uses fewer segments, down to one (single-stream).
- Q: When the file size is not evenly divisible by the connection count, where do the remainder bytes go? → A: To the last segment — the first N−1 segments are exactly floor(totalBytes / N) bytes each and the last segment takes the remainder.
- Q: What is the exact checkpoint-flush rule when FR-022 says "1–2 s on HIGH-tier, or every few MB"? → A: HIGH-tier flushes at most every 1 s, and any tier also flushes once 4 MiB have been downloaded since the last checkpoint, whichever comes first.
- Q: What are the concrete Dispatcher/ConnectionPool numbers in FR-014, given the per-tier parallel-files caps? → A: maxRequestsPerHost ≥ per-file maximum (128 advanced on HIGH, 32 MID, 16 LOW); maxRequests ≥ per-file maximum × parallel-files cap (LOW 16×2=32, MID 32×3=96, HIGH 128×4=512); maxIdleConnections ≥ per-file maximum. Parallel-files caps are from architecture §14.1 (LOW 2, MID 3, HIGH 4).

## User Scenarios & Testing *(mandatory)*

The "user" of this feature is the downloader itself and the developer proving it: a file that used to trickle through one connection now downloads through N parallel connections, each writing its own byte range into the same `.part` file, finishing faster with the exact same bytes — and provably through N real TCP connections, not N multiplexed streams on one connection.

### User Story 1 - A file downloads faster through parallel workers (Priority: P1)

A download with range support and a known size is split into segments, one worker per segment, all running at once. The file finishes faster than the Phase 1 single-stream path and its hash matches the source exactly.

**Why this priority**: This is the whole point of 2.1 — the engine's step from vertical slice to Mister-level multi-connection downloading. If parallel workers do not speed up a download without corrupting it, nothing else in Phase 2 has a foundation.

**Independent Test**: Against the harness, download the same file at 1 connection (Phase 1 baseline), then at 8, 16 and 32 connections; compare wall-clock time and verify the SHA-256 hash matches the source at every connection count.

**Acceptance Scenarios**:

1. **Given** a range-supporting server and a file large enough to split, **When** the download runs with the default connection count, **Then** 8 workers run concurrently, each fetching a distinct byte range, and the final hash matches the source.
2. **Given** the same file and server, **When** the connection count is set to 16 and then 32, **Then** the download still completes with a matching hash at both counts.
3. **Given** a completed parallel download, **When** its bytes are compared with the source, **Then** every byte range is present exactly once — no byte is missing, duplicated, or written at the wrong offset.

### User Story 2 - N connections means N real worker TCP connections (+ 1 probe) (Priority: P1)

On a server that only speaks HTTP/2, the download client must never negotiate HTTP/2 — and where a server offers both HTTP/2 and HTTP/1.1, the download must still open N separate TCP connections, one per worker, instead of letting the HTTP client multiplex all workers onto a single connection and silently losing the multi-connection benefit. The HTTP/1.1-only client mandated by FR-014 cannot complete any download against an HTTP/2-only server: RFC 7301 requires a fatal `no_application_protocol` alert when the ALPN lists share no member, so a literal "completed N-connection download on the HTTP/2-only server" is impossible by design (constitution VI). SC-003 is therefore proven in two parts (SC-003a + SC-003b).

**Why this priority**: This is the trap the plan and architecture docs explicitly call out (G-02): an HTTP/2 client collapses "32 connections" into 1 connection's 32 streams. Without proof from the server side, the feature could look parallel while being single-connection underneath.

**Independent Test**: (a) Negative control SC-003a: run a download at N connections against the harness HTTP/2-only server; the handshake must fail for every worker and the server `ConnectionLog` must show exactly N+1 distinct TCP connections (distinct remote ports: snapshot before enqueue, count after the terminal state, and prove the +1 is the probe via the `RequestLog` cross-check — exactly one request with `Range: bytes=0-0`). (b) Positive proof SC-003b: run a download at N connections against the new `tls-both` harness listener (ALPN `[h2, http/1.1]`); every worker must negotiate `http/1.1`, the `ConnectionLog` must show exactly N+1 distinct TCP connections (same race-free counting rule), and the hash must match.

**Acceptance Scenarios**:

1. **Given** an HTTP/2-only harness server and a download at 8 and then 16 connections, **When** the download runs, **Then** the handshake fails for every worker (no HTTP/2 is ever negotiated), the server `ConnectionLog` shows 9 and then 17 distinct TCP connections from the client (counted race-free: snapshot before enqueue, N+1 after the terminal state, the +1 proven to be the probe by the `RequestLog` cross-check), and the download ends FAILED with a clear TLS reason after one failure episode (no infinite retry).
2. **Given** the `tls-both` harness listener (which offers both HTTP/2 and HTTP/1.1) and a download at 8 and then 16 connections, **When** the download runs, **Then** every worker negotiates `http/1.1` (asserted client-side via `Response.protocol()`), the server `ConnectionLog` shows exactly N+1 distinct TCP connections (same race-free counting rule), and the SHA-256 hash matches the source.
3. **Given** the download client configuration, **When** it is inspected, **Then** the download client is restricted to HTTP/1.1 and the probe client is a separate client (probe behavior from Phase 1 is unchanged).

### User Story 3 - The segment table never overlaps, never gaps (Priority: P1)

The planner's segment table always covers the file exactly once: segments are contiguous, non-overlapping, and together span `[0, totalBytes)`. This holds for every file size, connection count, and failure/recovery path — proven by randomized simulation, the way Mister tests its planner.

**Why this priority**: An overlap writes two versions of the same bytes; a gap leaves a hole. Either one silently corrupts the file, and the corruption only shows up at verify time (or never, if no expected hash was supplied). The invariant must hold by construction and by test, not by luck.

**Independent Test**: Run planner simulation tests over randomized scenarios (random file sizes, connection counts, worker speeds, worker failures, pauses) and assert after every step that the segment set is contiguous, non-overlapping, and complete; then run the same property against the harness with real downloads and hash checks.

**Acceptance Scenarios**:

1. **Given** any file size and connection count in the simulation, **When** the planner builds the initial segment table, **Then** the segments are contiguous, non-overlapping, and cover the whole file exactly once.
2. **Given** a simulated run with random worker failures and restarts, **When** the planner re-assigns unfinished work, **Then** the segment set still covers the file exactly once — no range is ever assigned to two workers at the same time.
3. **Given** a real harness download at 8/16/32 connections, **When** it completes, **Then** the hash matches the source (the end-to-end proof of the no-overlap/no-gap invariant).

### User Story 4 - Pause, resume and crash recovery work per segment (Priority: P2)

Pausing, resuming, killing the app, or losing power mid-download does not lose or duplicate work: each segment resumes from its own durable offset, and the file still completes with a matching hash.

**Why this priority**: Parallelism must not weaken the crash-safety promise Phase 1 proved (constitution VI). With N workers the durable-offset bookkeeping is per segment, so the recovery path has N times the surface for the same class of bug.

**Independent Test**: Against the harness: pause → resume a parallel download (verify no byte range is fetched twice, from the harness request log); kill the app mid-download and reopen it (verify zero bytes re-downloaded after a process kill); check the per-segment durable offsets in the stored record.

**Acceptance Scenarios**:

1. **Given** a parallel download in progress, **When** it is paused and resumed, **Then** every segment resumes from its own durable offset (no range fetched twice) and the final hash matches.
2. **Given** a parallel download in progress, **When** the app process is killed and reopened, **Then** the download state returns from storage, each segment resumes from its durable offset, and zero bytes are re-downloaded. Local proof of this row is an engine restart against the same persisted Room DB and `.part` file (T039) — a JVM test cannot kill and reopen a real app process; the true OS process-kill run on a phone stays an open on-device row (see SC-006).
3. **Given** a parallel download in progress, **When** power is lost / the device reboots, **Then** at most one checkpoint interval of work per active segment is re-downloaded and the final hash still matches.
4. **Given** a resumed parallel download whose server file changed (validator mismatch), **When** resume is attempted, **Then** the engine refuses to splice and restarts from zero with a clear "file changed" reason (Phase 1 resume safety, applied to all segments).

### User Story 5 - Connection counts follow the device and the advanced toggle (Priority: P2)

The number of connections per file defaults to 8, never exceeds 32 normally, and reaches 128 only when the user has switched on the "many connections" advanced setting — with low-end devices capped lower by their tier.

**Why this priority**: The plan corrected the old "default 32" to Mister's real default of 8 (G-01) precisely because aggressive defaults risk battery drain, NAT/CDN throttling, and bans on mobile. The caps are a safety property, not a preference.

**Independent Test**: Read the effective connection count for a download on each device tier with the toggle off and on; assert it never exceeds the tier cap and the normal/advanced ceilings; start a download on a LOW-tier device and assert at most the LOW-tier default workers run.

**Acceptance Scenarios**:

1. **Given** default settings, **When** a download starts, **Then** it uses 8 connections per file (4 on a LOW-tier device).
2. **Given** the "many connections" advanced setting is off, **When** a connection count is requested above 32 (16 on LOW tier), **Then** the effective count is capped at 32 (16 on LOW tier).
3. **Given** the "many connections" advanced setting is on, **When** a download starts on a HIGH-tier device, **Then** it may use up to 128 connections; on a LOW-tier device it stays capped at 16.
4. **Given** the advanced setting is stored, **When** the app restarts, **Then** the setting persists (stored setting, not memory).

### User Story 6 - A stalled or failed worker does not stall the download (Priority: P2)

A worker that stops receiving bytes, or fails with a retryable error, has its unfinished segment re-queued from its durable offset under the Phase 1 error taxonomy and retry policy — the download does not hang on one dead connection.

**Why this priority**: With N workers the chance that at least one stalls or fails is N times higher. Phase 1 proved the stall/retry behavior for one worker; 2.1 must prove it holds per worker without affecting the healthy workers.

**Independent Test**: Against the harness: stall one worker's connection (no bytes for >20 s) while others proceed — the stalled segment is re-queued from its offset and the download completes with a matching hash; drop one worker's connection with a retryable error — it retries with backoff while the other workers continue.

**Acceptance Scenarios**:

1. **Given** a parallel download where one worker receives no bytes for more than 20 seconds, **When** the stall is detected, **Then** that worker's connection is dropped and its unfinished segment is re-queued from its durable offset, while the other workers keep running.
2. **Given** a worker that fails with a retryable error (timeout, reset, 429, 5xx except 507), **When** the error is classified, **Then** the segment retries with the Phase 1 backoff (2 s doubling, 60 s cap, ±25% jitter, max 5 attempts per episode) without restarting the whole download.
3. **Given** a worker that fails with a never-retry error (400/401/403/404/405/410/413/415/422/451/507), **When** the error is classified, **Then** the download fails at once with a clear reason and no retry — except that connection-limit evidence (new-connection 403/429/RST while existing connections run) is **not** handled here: it is Phase 2.6's behavior and is recorded as a known limitation of this phase (see FR-024).

### Edge Cases

- No-range server (200 to a ranged request, or no `Accept-Ranges`): the engine stays in Phase 1 single-stream STREAM mode — parallel workers are never started, and this is a mode, not an error.
- Unknown/chunked length: same single-stream fallback; no segment table is built because there is nothing to split.
- File smaller than the parallel threshold (2 MiB, FR-008): single-stream; the threshold decision is recorded, not silently parallelized.
- File size not evenly divisible by the connection count: the remainder bytes go to the last segment — the first N−1 segments are exactly `floor(totalBytes / N)` bytes each and the last segment takes the remainder (so its size is `floor(totalBytes / N) + (totalBytes mod N)`); the segment table still covers the file exactly once. (Clarified 2026-11-26.)
- Server closes one worker's connection mid-segment: that segment is re-queued from its durable offset; other workers are unaffected.
- A worker finishes early while others are still running: it does not start new work in this phase (dynamic re-splitting / work-stealing is Phase 2.2, explicitly out of scope) — it simply idles until the download completes.
- Pause during a worker's in-flight write: bytes are fsynced before the stored record claims them (Phase 1 durability ordering, per segment); resume trusts only the durable offset.
- `.part` file missing or shorter than a segment's durable offset at recovery: only the verified durable portion is trusted; the affected segment restarts from its verified offset.
- Power loss between a segment's byte write and its checkpoint: at most one checkpoint interval of that segment is re-downloaded (same bound as Phase 1, per active segment).
- Host that rejects connections above a small limit (e.g. 403 on the 5th connection): in this phase the download fails per the never-retry taxonomy (FR-024) — host-limit learning that would settle at the host's limit is Phase 2.6, not 2.1. The harness scenario for this host is a documented limitation, not a 2.1 pass criterion.
- 128 connections on a constrained device: tier caps (FR-006) win over the advanced toggle; the toggle never overrides the LOW-tier ceiling.
- Dispatcher/pool exhaustion when several files run at once: the sizing rules (FR-014) cover per-file max × parallel-files cap, so starting a new file never starves or deadlocks already-running workers.

## Requirements *(mandatory)*

### Functional Requirements

#### Planner (pure Kotlin)

- **FR-001**: The segment planner MUST be pure Kotlin — no Android APIs, no network access, no UI — so it can be tested by unit and randomized simulation tests on the JVM.
- **FR-002**: Given a known total size and a connection count N, the planner MUST build an initial segment table of at most N segments that is contiguous, non-overlapping, and covers `[0, totalBytes)` exactly once.
- **FR-003**: Segment boundaries MUST be byte-exact: each segment has a start byte (inclusive) and an end byte (exclusive, except the last segment which ends at `totalBytes`); the planner MUST handle a total size that is not evenly divisible by N without leaving a gap or an overlap. **Stored convention (Room, Phase 1):** the planner's exclusive end is stored in the `segments` table as an *inclusive* `endByte = endByteExclusive - 1` (so the last segment stores `totalBytes - 1`); a ranged request therefore uses `Range: bytes=<start>-<endByte>` (the stored inclusive value, with no further `-1`), and any reader converting back to exclusive form adds 1. Applying `-1` to the stored inclusive value would request one byte short (see `data-model.md`).
- **FR-004**: The planner MUST persist the segment table in the Room `segments` table (Phase 1 schema) as the single source of truth; there MUST be no sidecar file holding a second copy of segment state.
- **FR-005**: Each segment MUST carry its own durable progress (`downloadedBytes`, committed only after fsync per FR-021) and state, so pause/resume/recovery operate per segment and never need to re-derive progress from the `.part` file alone.
- **FR-006**: The planner MUST NOT re-split segments in this phase. When a worker finishes early, its connection idles; when a worker fails or stalls, its unfinished segment is re-queued whole from its durable offset. Dynamic re-splitting / work-stealing is Phase 2.2 and MUST NOT be built here.
- **FR-007**: The planner MUST refuse to build a segment table when range support is not proven (probe reported no-range) or the size is unknown; in those cases the engine MUST use Phase 1 single-stream STREAM mode.
- **FR-008**: Files below a minimum size MUST stay single-stream instead of being split. The threshold is **2 MiB**: the engine splits a file only when it can form at least 2 segments of the minimum segment size (FR-009), i.e. `totalBytes >= 2 MiB`. A file below 2 MiB stays single-stream. (Clarified 2026-11-26: the threshold is derived from the FR-009 floor — `2 × 1 MiB` — following aria2's rule that a file is never split into less than twice the minimum split size; aria2's own 20 MiB default is desktop-scale and is not adopted for mobile. Starting default; Phase 2.13 / Phase 6 may retune it with measured evidence.)
- **FR-009**: No segment may be smaller than a minimum segment size of **1 MiB**. If the file size divided by the connection count would produce segments below the floor, the planner MUST use fewer segments (down to one — single-stream). The effective segment count is therefore `min(effectiveConnections, floor(totalBytes / 1 MiB))`, and it is at least 2 whenever the file splits at all (FR-008). **If the effective connection count is 1 (`requestedConnections = 1`, or clamped to 1), `plan()` returns `emptyList()` — the STREAM single-stream path — never a 1-segment table** (a 1-segment table would contradict the data-model rule that a RANGE download has N ≥ 2 rows). (Clarified 2026-11-26: 1 MiB keeps the per-connection handshake/request cost worth paying on mobile — a segment is 8–32 copy buffers at the architecture §14.1 buffer sizes of 32–128 KiB — while still letting an 8 MiB file use all 8 default connections. Starting default; Phase 2.13 / Phase 6 may retune it with measured evidence.)

#### Workers (parallel download)

- **FR-010**: The engine MUST run up to N parallel workers for one download (N = the effective connection count for that download), each worker fetching exactly one segment via a ranged `GET` with `Range: bytes=<start>-<endByteExclusive-1>` (equivalently `<start>-<stored endByte>`: the stored Room `endByte` is inclusive, the planner's `endByteExclusive` is exclusive) and `Accept-Encoding: identity`.
- **FR-011**: Each worker MUST write only inside its own segment's byte range, at the correct offset in the shared `.part` file (random-access writes via `FileChannel`); a worker MUST NEVER write outside its segment.
- **FR-012**: Each worker MUST send `If-Range` with the stored strong ETag (or Last-Modified fallback) on its ranged requests, exactly as Phase 1 resume does; a 200 response to a worker's ranged request MUST discard the partial segment and restart that segment from zero (never splice), and a 416 MUST be handled with a clear reason (re-probe / restart), not a retry loop.
- **FR-013**: Worker lifecycle MUST preserve the Phase 1 race fix: a worker's handle is registered **before** it is launched (register-before-launch, atomic `putIfAbsent`), the handle is passed to the worker as a parameter, and removal uses `remove(id, handle)` so a finished worker never drops a newer handle. The fix proven in Phase 1 for one worker MUST hold for N concurrent workers.
- **FR-014**: The download client MUST be a dedicated OkHttp client with `protocols = [HTTP_1_1]` only. Its `Dispatcher.maxRequests` and `Dispatcher.maxRequestsPerHost` and its `ConnectionPool.maxIdleConnections` MUST be sized to the worker count: `maxRequestsPerHost` MUST be at least the maximum per-file connection count (128 when the advanced toggle is on), `maxRequests` MUST be at least the per-file maximum multiplied by the parallel-files cap for the device tier, and `maxIdleConnections` MUST be at least the maximum per-file connection count — so starting or running several files can neither starve nor deadlock running workers. Concretely, with the parallel-files caps from architecture §14.1 (LOW 2, MID 3, HIGH 4): LOW `maxRequestsPerHost` ≥ 16, `maxRequests` ≥ 32; MID `maxRequestsPerHost` ≥ 32, `maxRequests` ≥ 96; HIGH `maxRequestsPerHost` ≥ 128, `maxRequests` ≥ 512; `maxIdleConnections` ≥ the same per-file maximum on each tier. (Clarified 2026-11-26.)
- **FR-015**: The probe client MUST stay a separate OkHttp client from the download client (unchanged from Phase 1); probe behavior, probe results, and the probe's HTTP settings MUST NOT change in this phase.
- **FR-016**: The `.part` file MUST be created and space-reserved before any worker starts (Phase 1 preflight + `StorageManager.allocateBytes` / `posix_fallocate`, covering file size plus the publish copy); no worker may start writing before the reservation succeeds.

#### Connection counts

- **FR-017**: The default connections per file MUST be 8 (Mister's default, plan G-01), except on LOW-tier devices where the default MUST be 4 (architecture §14.1 tier table).
- **FR-018**: Without the advanced toggle, the connections per file MUST be capped at 32 (16 on LOW-tier devices).
- **FR-019**: With the "many connections" advanced setting switched on, the connections per file MUST be capped at 128 — except on LOW-tier devices, where the cap stays 16, and on MID-tier devices, where the cap stays 32 (architecture §14.1: only HIGH tier reaches 128). The tier cap MUST always win over the toggle. Requested counts ≤ 0 (possible from the debug-trigger connection-count field, T033) MUST be clamped to 1 by `ConnectionPolicy` — the policy is the user-input boundary and never throws; `SegmentPlanner.plan()` still throws `IllegalArgumentException` for `requestedConnections < 1` (contract `segment-planner.md`).
- **FR-020**: The "many connections" setting MUST be stored persistently (DataStore) and MUST survive app restarts. Its user-facing Settings UI belongs to Phase 3.6; in this phase the setting is driven from the debug/test trigger only, so the engine and its tests can exercise all three ceilings (8 / 32 / 128) without user-facing screens.

#### Durability, retry, stall (per segment, reusing Phase 1)

- **FR-021**: Durability ordering MUST be per segment, exactly as Phase 1 (FR-035 of spec 003): segment bytes written to `.part` → `FileChannel.force(false)` (fsync) → only then the Room `segments` row's `downloadedBytes` is committed. The reverse order MUST NOT occur for any segment.
- **FR-022**: Segment checkpoints MUST happen on segment completion plus a throttled periodic flush (at most every 3 s on LOW-tier, 2 s on MID-tier, 1 s on HIGH-tier — the architecture §14.1 "1–2 s" range is fixed at 1 s — and additionally once 4 MiB have been downloaded since the last checkpoint, whichever comes first) in one batched transaction — NOT on every buffer write. Live progress is kept in memory; the stored record holds checkpointed progress. (Clarified 2026-11-26.)
- **FR-023**: Recovery on app start MUST read RUNNING/PAUSED records from Room, check the `.part` size and validators per segment, and resume each segment from its durable offset. Process-kill/force-stop/swipe-away MUST cost zero re-downloaded bytes; power-loss/reboot MUST cost at most one checkpoint interval of re-downloaded work per active segment, and the final hash MUST still match.
- **FR-024**: Each worker MUST reuse the Phase 1 error taxonomy and retry policy (ErrorClassifier + backoff: initial 2 s, doubling, 60 s cap, ±25% jitter, max 5 attempts per failure episode; `Retry-After` honoured on 429 and 503, capped at 300 s; never-retry 400/401/403/404/405/410/413/415/422/451/507) applied per segment, without restarting the whole download. **Supervisor semantics:** a terminal (never-retry) failure does NOT cancel sibling workers mid-attempt (no fail-fast): the supervisor launches all N segment workers, awaits all of them (`awaitAll`), and only then fails the download (`failRow`) with the recorded reason. "Fails at once" means no retry episode is started, not that siblings are cut off — this is what makes the SC-003a connection count deterministic (all N workers attempt their handshake). Connection-limit evidence (a new connection getting 403/429/RST while existing connections still run) is NOT classified or acted on in this phase — that is Phase 2.6 (per-host learned limits); in 2.1 such a failure follows the never-retry path and the download fails with the recorded reason.
- **FR-025**: The Phase 1 StallWatchdog MUST apply per worker: a worker receiving no bytes for more than 20 seconds on an open connection MUST have its connection dropped and its unfinished segment re-queued from its durable offset, while healthy workers keep running. The stall re-queue counts as one retry attempt for that segment's episode (Phase 1 FR-032).
- **FR-026**: Pause MUST save every segment's durable offset; resume MUST re-probe and compare validators, and on mismatch MUST restart the whole download from zero (never splice), with a clear "file changed" reason. Resume of one segment MUST NOT require re-downloading any other segment's durable bytes.
- **FR-027**: On completion the engine MUST verify + publish exactly as Phase 1 (single-pass streaming SHA-256 while copying to the MediaStore pending entry; hash/size pass criterion unchanged). Parallelism MUST NOT change the verify+publish path: the `.part` file is verified whole, after all segments are done.

#### Scope boundaries (what this phase does NOT build)

- **FR-028**: NO dynamic re-splitting / work-stealing (Phase 2.2), NO per-host learned limits (2.6), NO speed limiter (2.5), NO retry/backoff changes beyond applying Phase 1's policy per segment (2.4 extensions such as link refresh are out of scope).
- **FR-029**: NO FTP/FTPS (2.9), NO proxy support (2.10), NO network policy / connectivity callbacks (2.11), NO execution ladder (2.8), NO self-heal core beyond the Phase 1 health skeleton (2.12), NO low-end performance foundation beyond the tier caps in FR-017–FR-019 (2.13).
- **FR-030**: NO user-facing screens beyond the debug/test trigger (extended to set the connection count and the advanced toggle for verification) and the debug Health screen. No download list, no add-download dialog, no Settings screens (the toggle's UI is Phase 3.6), no categories, queues, or scheduler.
- **FR-031**: NO NIA adaptive intelligence (no BBR model, no per-host predictive profiles, no content-aware priority, no NIA toggle, no thermal/battery shaping) — the engine uses the fixed connection counts in FR-017–FR-019. NO browser, extractor, torrent, MCP/remote, or automation command layer; the engine MUST NOT depend on any of them.
- **FR-032**: ZERO new dependencies in this phase. The work uses only the dependencies already in the Phase 0/1 version catalog (OkHttp, Room, Coroutines, Hilt). If the plan team finds a dependency is unavoidable, it MUST pass the license check (permissive only, no GPL) per constitution II and the justification MUST be recorded in the plan — the spec does not authorize one.
- **FR-033**: The Room v1 schema from Phase 1 MUST be reused as-is unless the plan team proves a new column is unavoidable; if a migration is required, it MUST be a tested Room migration (never a destructive fallback) and the `segments` table remains the single source of truth for segment state.

### Key Entities

- **Segment**: one byte range of a download — start byte (inclusive), end byte (exclusive), downloaded bytes (committed only after fsync), state (pending / running / done / failed). In this phase a download has up to N segments; in Phase 1 it had exactly one.
- **Planner**: pure-Kotlin logic that builds the segment table from (total size, connection count) and re-queues unfinished segments from their durable offsets. No Android, no network, no UI.
- **Worker**: one concurrent fetcher bound to exactly one segment — one HTTP/1.1 connection, one ranged `GET`, writes only inside its segment's range. Workers are independent: one worker's stall or failure never stops the others.
- **DownloadHttpClient**: the dedicated HTTP/1.1-only OkHttp client for workers, with a Dispatcher and ConnectionPool sized to the worker count. Distinct from the probe client.
- **ConnectionCount (effective)**: the per-download worker count actually used — the minimum of (requested count, normal/advanced ceiling, device-tier cap). Default 8 (LOW: 4); normal ceiling 32 (LOW: 16); advanced ceiling 128 (LOW: 16, MID: 32, HIGH: 128).
- **ManyConnectionsSetting**: the persisted advanced toggle (DataStore) that lifts the normal ceiling to the advanced ceiling, subject to the tier cap. No user-facing UI in this phase; driven from the debug trigger.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Planner unit and randomized simulation tests pass: for every simulated scenario the segment table is contiguous, non-overlapping, and covers the file exactly once, including after random worker failures and restarts.
- **SC-002**: Harness downloads at 8, 16 and 32 connections each complete with the file's SHA-256 hash matching the source.
- **SC-003**: Two-part proof (the literal "completed download on the HTTP/2-only server" is impossible by design — FR-014's HTTP/1.1-only client fails the RFC 7301 ALPN handshake there, so the spec states the two-part form, not the literal form). **SC-003a** — negative control on the HTTP/2-only harness server: at 8 and 16 connections the handshake fails for every worker, the server `ConnectionLog` shows exactly N+1 distinct TCP connections (counted race-free: snapshot before enqueue, N+1 after the terminal state, the +1 proven to be the probe by the `RequestLog` cross-check), and the download ends FAILED with a clear TLS reason after one failure episode. **SC-003b** — positive proof on the `tls-both` listener (ALPN `[h2, http/1.1]`): at 8 and 16 connections every worker negotiates `http/1.1`, the `ConnectionLog` shows exactly N+1 distinct TCP connections (same race-free counting rule), and the SHA-256 hash matches. If any count does not equal N+1, Phase 2.1 does **not** pass.
- **SC-004**: A parallel download at 8 connections finishes faster than the Phase 1 single-stream baseline for the same file on the same harness server (wall-clock time, same file and server; the speedup is reported as a measured number, not claimed).
- **SC-005**: Pause → resume on a parallel download resumes every segment from its durable offset (no byte range fetched twice, verified against the harness request log) and the final hash matches.
- **SC-006**: After a process kill mid-download and reopen, the download finishes with a matching hash and zero bytes re-downloaded — locally proven by an engine restart against the same persisted Room DB and `.part` file (T039); the true OS process-kill run on a phone stays an open on-device row, never reported as passed. After a reboot, re-downloaded bytes are at most one checkpoint interval per active segment and the final hash matches (reboot row: open, needs a phone).
- **SC-007**: A download on a server without range support (or with unknown length) completes correctly in single-stream mode with a matching hash — parallel workers are never started for it.
- **SC-008**: No Phase 2.1 verification depends on an unproven claim: every "done" statement cites a unit/simulation test, a harness run (with server logs where connection counts are claimed), or an on-device check. On-device rows that cannot run without a phone stay open in the proof record and are never reported as passed.

## Assumptions

- The fault-injection harness from Phase 0.4 (spec 002) exists and is the verification instrument; its HTTP/2-only server scenario can log distinct TCP connections (distinct remote ports / connection IDs) so SC-003 can be proven from server logs, and its deterministic-stream fixtures can serve files large enough to split at 8/16/32 connections.
- The Phase 1 implementation exists as specified in spec 003 and proven in its `proof.md`: single-stream `EngineImpl` worker (including the register-before-launch race fix), Room v1 schema, probe (GET Range 0-0 first), StallWatchdog (20 s), ErrorClassifier with the FR-031/FR-032 taxonomy and backoff numbers, fsync-before-commit durability, and single-pass verify+publish. This phase extends that worker to N workers; it does not redesign it.
- The "many connections" advanced toggle's user-facing Settings UI is Phase 3.6 work; in this phase the setting exists only as a persisted DataStore value driven from the debug/test trigger, which is enough to verify all three ceilings.
- Connection-count numbers (default 8, normal max 32, advanced max 128; tier table LOW 4/16, MID 8/32, HIGH 8/32 with 128 advanced) are taken from `docs/plan.md` §2.1 and `docs/architecture.md` §2.2/§14.1, which record them as Mister's settings corrected for mobile (review.md G-01). They are starting defaults; Phase 6 adaptive policy may retune them later with measured evidence.
- The HTTP/1.1-only requirement is taken from `docs/architecture.md` §1.3/§2.3 and review.md G-02 (OkHttp multiplexes one host's HTTP/2 requests onto a single TCP connection; Mister uses a separate HTTP/1.1 connection per worker). No new research was needed beyond the project docs for this spec.
- Verification is local only (sandbox Gradle runs): no GitHub push and no CI in this phase, per the owner's local-first rule — all phases complete locally first.
- On-device checks (real phone runs, e.g. the process-kill/reboot rows of SC-006 where they need a phone) stay open where no phone is available, per the owner's device-testing rule (he tests on his own device after the full plan is built); they are recorded as open, not passed.
- No user-facing screens ship in this phase beyond the debug/test trigger and debug Health screen; the Compose UI libraries skill therefore applies only to keeping the debug trigger consistent with the existing debug UI, not to any new user-facing component.
- The numeric defaults clarified on 2026-11-26 (minimum file size 2 MiB, minimum segment size 1 MiB, remainder to the last segment, HIGH-tier checkpoint 1 s / 4 MiB flush, concrete Dispatcher/pool numbers) are starting defaults, resolved by `/speckit-clarify` from project context and external reference (aria2's 2× minimum-split rule); the plan team must use these values, not invent others, and Phase 2.13 / Phase 6 may retune them only with measured evidence.

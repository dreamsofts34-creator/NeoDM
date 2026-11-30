# Phase 2.1 — Research

**Feature**: `004-phase-2-1-segment-planner-parallel-workers` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md`

All decisions below are sourced: either from the project's own docs/code
(verified by reading them on 2026-11-26) or from the cited external source.
Nothing here is guessed. Where the spec as written cannot be verified
literally, the finding is stated plainly instead of papered over
(Decision 8).

## Decision 1 — Planner is pure Kotlin in `:core-engine`, exact split rule

- **Decision**: New `SegmentPlanner` (pure Kotlin, no Android, no network,
  no UI) in `:core-engine`. Split rule, using only the numbers the spec
  clarified on 2026-11-26:
  - `MIN_SEGMENT_BYTES = 1 MiB` (FR-009); `MIN_SPLIT_BYTES = 2 MiB`
    (FR-008, = 2 × 1 MiB, following aria2's rule that a file is never
    split into less than twice the minimum split size).
  - `effectiveSegments = min(effectiveConnections, floor(totalBytes / 1 MiB))`;
    split only when `totalBytes >= 2 MiB` (then `effectiveSegments >= 2`).
  - Boundaries: first N−1 segments are exactly `floor(totalBytes / N)`
    bytes; the last segment takes the remainder, i.e. its size is
    `floor(totalBytes / N) + (totalBytes mod N)` (clarified 2026-11-26).
    Segment `i` covers `[i*base, (i+1)*base)` for `i < N-1` and the last
    covers `[(N-1)*base, totalBytes)`. All arithmetic in `Long` (64-bit,
    no 32-bit truncation — Phase 1 FR-009 pattern).
  - The planner exposes a pure `validate(segments, totalBytes,
    expectedStream: Boolean = false): Boolean` (contiguous,
    non-overlapping, covers `[0, totalBytes)` exactly once) so the
    randomized simulation tests can assert the invariant after every
    step, including after simulated failures/restarts. The
    `expectedStream` parameter (Repair round 2) scopes validation to
    RANGE plans: a scenario whose effective count is 1 passes
    `expectedStream = true`, so its valid empty (STREAM) plan does not
    fail validation.
- **Rationale**: The rule is fully determined by the spec's clarifications;
  the only design work is putting it in one testable place. Pure Kotlin
  lets the simulation tests run on the JVM (architecture §2.2: "Planner
  pure logic hai — koi Android, koi network nahi").
- **Alternatives considered**: (a) Even split with remainder spread one byte
  per leading segment — rejected: the spec fixes remainder-to-last, and
  spreading complicates the invariant. (b) Putting the planner in
  `:core-data` next to the `segments` table — rejected: constitution V
  (data never does network/planning logic is engine-owned; architecture
  §1 assigns the planner to `:core-engine`).

## Decision 2 — Effective connection count is a pure function of (requested, toggle, tier)

- **Decision**: New pure function `ConnectionPolicy.effectiveConnections(
  requested: Int?, manyConnections: Boolean, tier: DeviceTier): Int`
  in `:core-engine`:
  - Default when nothing requested: 8, except LOW tier 4 (FR-017).
  - Normal ceiling: 32, except LOW tier 16 (FR-018).
  - Advanced ceiling (toggle on): 128 on HIGH, 32 on MID, 16 on LOW
    (FR-019 — the tier cap always wins over the toggle).
  - `effective = min(requested ?: default, ceiling)`; requested values
    below 1 clamp to 1 (single-stream path, not an error). An effective
    count of 1 means `SegmentPlanner.plan()` returns `emptyList()` —
    the STREAM path — never a 1-segment table (FR-009, contract
    `segment-planner.md`).
  - Tier values come from `DeviceProfile.tier` (`:core-runtime`,
    already exists) and architecture §14.1's tier table.
- **Rationale**: A pure function is unit-testable without Android for all
  3 tiers × toggle on/off × requested values — the whole of User Story 5
  except the persistence row (Decision 9).
- **Alternatives considered**: Storing the effective count per download in
  Room — rejected: it is derivable (segment-row count = effective N, see
  Decision 10), and a stored copy could drift from the segment table.

## Decision 3 — Download client: HTTP/1.1-only, sized once at the global maximum

- **Decision**: Keep the existing `DownloadHttpClient.create()` shape
  (`protocols = [HTTP_1_1]`, `retryOnConnectionFailure = false`,
  `followRedirects = false`, `readTimeout = 0`) and add one sizing step:
  a single shared download client built with
  `Dispatcher().apply { maxRequests = 512; maxRequestsPerHost = 128 }`
  and `ConnectionPool(maxIdleConnections = 128, keepAliveDuration = 5 min)`.
  The numbers are the HIGH-tier advanced maximums from FR-014; they
  satisfy every tier's "at least" rule (LOW 16/32, MID 32/96, HIGH
  128/512) in one client, so the client is never rebuilt when the tier
  or the toggle changes. The probe client is untouched (FR-015).
- **Rationale**: (a) HTTP/1.1 is sequential per connection — one request
  occupies one TCP connection — so N concurrent ranged requests open N
  TCP connections; HTTP/2 would multiplex them onto one (OkHttp docs:
  "HTTP/1.x connections can carry either zero or one streams. HTTP/2
  connections can carry any number of streams" — OkHttp `Connection`
  docs; also Phase 1 research Decision 1). (b) Sizing once at the max
  is safe because pool/dispatcher slots cost nothing until used: idle
  connections only exist if that many were actually opened, and on a
  LOW device at most 16 workers can ever exist.
- **Critical nuance — Dispatcher limits do NOT throttle this engine**:
  OkHttp's `maxRequests` / `maxRequestsPerHost` gate only **async**
  `enqueue()` calls; synchronous `execute()` calls are merely tracked in
  `runningSyncCalls` with no limit check (OkHttp `Dispatcher` source:
  `executed()` just adds to the queue; `enqueue()` checks the limits).
  Phase 1's worker uses synchronous `call.execute()` inside
  `withContext(ioDispatcher)` (`EngineImpl.kt:515`), and 2.1 keeps that
  (Decision 5). Therefore the FR-014 numbers are set because the spec
  mandates them and they are correct if any async call is ever made —
  but the **real** concurrency bound in 2.1 is the number of segment
  worker coroutines (Decision 6). The plan states this honestly so no
  later stage mistakes the Dispatcher numbers for the enforcement
  mechanism. Likewise `ConnectionPool.maxIdleConnections` caps only
  *idle* connections, not active ones (OkHttp `ConnectionPool` docs,
  default 5 idle / 5 min keep-alive); active connections are bounded by
  the worker count.
- **Alternatives considered**: (a) Rebuilding the client per tier/toggle —
  rejected: churn, and a mid-download toggle flip must not disturb
  running workers. (b) Switching workers to async `enqueue()` so the
  Dispatcher enforces the cap — rejected: the Phase 1 read loop,
  stall-watchdog cancel (`call.cancel()`), and fsync ordering all assume
  synchronous `execute()` on a worker thread; restructuring around
  callbacks buys nothing because the blocking-thread cost is identical
  (one thread per active call either way).

## Decision 4 — One shared `SegmentWriter` per download; positional writes are thread-safe

- **Decision**: Reuse the Phase 1 `SegmentWriter` (one instance, one
  `FileChannel`, per download), shared by all segment workers. Each
  worker writes only inside its own `[startByte, endByte)` via the
  existing positional `write(bytes, length, offset)`.
- **Rationale**: `FileChannel` is specified thread-safe: "File channels
  are safe for use by multiple concurrent threads… those [operations]
  that take an explicit position, may proceed concurrently"
  (Android `FileChannel` API reference, developer.android.com). The
  existing `write()` allocates a fresh `ByteBuffer` per call from the
  caller's own byte array, so no buffer is shared between workers.
  `force()` (fsync) flushes the whole file, so a per-segment
  fsync-before-commit still holds — it is a superset of what the segment
  needs — and bytes another worker wrote but has not yet claimed are
  flushed harmlessly without being committed (Decision 7).
- **Alternatives considered**: (a) One `SegmentWriter`/`FileChannel` per
  segment — valid (same-file views are consistent within one program,
  per the same Javadoc) but adds N channels, N opens, and a close-
  coordination problem for no benefit. (b) A write lock serializing all
  workers — rejected: it would serialize the hot path and defeat
  parallelism; the ranges are disjoint by construction, so no lock is
  needed. (c) Memory-mapped writes — rejected: mapping a reserved
  multi-hundred-MB `.part` file risks address-space pressure on LOW
  devices and adds nothing over positional writes.

## Decision 5 — Worker structure: one supervisor Job per download, one handle per segment

- **Decision**: `EngineImpl` keeps its existing `workers:
  ConcurrentHashMap<Long, WorkerHandle>` map, but the handle becomes the
  **supervisor** for one download (one `Job`, pause/cancel flags, plus a
  per-download `SegmentWriter` and a `CountDownLatch`-equivalent /
  `async`+`awaitAll` join). Segment workers get their own
  `segmentHandles: ConcurrentHashMap<SegmentKey(downloadId, segmentIndex),
  SegmentHandle>` where `SegmentHandle` carries the segment's `Job`,
  its `AtomicReference<Call?>`, its `lastByteAtMs`, and its in-memory
  retry-attempt counter. The Phase 1 race fix is applied **per segment**:
  each segment handle is registered with atomic `putIfAbsent` **before**
  its coroutine is launched, the handle is passed to the segment worker
  as a parameter, and removal uses `remove(key, handle)` (FR-013).
  The supervisor `runWorker` flow becomes: probe → plan (or STREAM
  fallback) → insert segment rows in one Room transaction → preflight +
  reserve → launch N segment workers → await all → all DONE ⇒ existing
  `publishStep`; any terminal failure ⇒ `failRow`; pause/cancel ⇒ set
  flags on the supervisor, cancel every segment `Call`, and join all
  segment workers before `finalizePause`/`finalizeCancel` (pause returns
  only after every segment's offset is fsynced and checkpointed, as
  Phase 1 guarantees for one worker).
  **Supervisor semantics (SC-003a determinism, FR-024):** the
  supervisor does NOT fail-fast on a terminal failure — it never
  cancels sibling workers mid-attempt. It launches all N workers,
  awaits all of them, and only then calls `failRow`. "Fails at once"
  means no retry episode is started, not that siblings are cut off;
  without this, a first worker's TLS failure on the h2-only server
  could cancel its siblings before they opened a connection and the
  SC-003a count would be unguaranteed.
- **Rationale**: This is the minimal generalization of the proven Phase 1
  shape: the supervisor preserves the exact `startWorker` register-
  before-launch fix, and per-segment handles give pause/cancel/stall a
  precise target (a stalled segment's `Call` can be cancelled without
  touching healthy workers — FR-025).
- **Alternatives considered**: (a) One `WorkerHandle` per segment in the
  existing map keyed by download id — impossible: the map is keyed by
  download id and `pause(id)`/`cancel(id)` address the download, not a
  segment. (b) A flat `async` per segment without handles — rejected:
  no way to cancel one segment's call on stall without a handle.

## Decision 6 — Segment workers run on a dedicated bounded dispatcher, not `Dispatchers.IO`

- **Decision**: `EngineImpl` takes an injected `workerDispatcher:
  CoroutineDispatcher` (default in production: a cached thread pool with
  a `neodm-worker` thread factory, exposed via `asCoroutineDispatcher()`).
  All segment-worker coroutines — including the single STREAM-mode worker
  — run on it. Its size is bounded by construction: at most
  `maxRequests` (512) workers can ever exist (per-file cap × parallel-
  files cap, FR-014), and in practice far fewer.
- **Rationale**: `Dispatchers.IO` is capped at 64 threads by default
  (kotlinx-coroutines `Dispatchers.IO` default parallelism = 64). A
  128-connection download of blocking synchronous `execute()` calls
  would starve on `Dispatchers.IO`: 64 workers would run and 64 would
  wait for a thread, silently halving the parallelism the planner
  promised. A dedicated pool is the only way to host up to 128 blocking
  workers per file. (Precedent in-repo: the harness test fakes already
  use `Executors.newCachedThreadPool()` for the same reason.)
- **Alternatives considered**: `Dispatchers.IO.limitedParallelism(512)` —
  rejected: `limitedParallelism` caps the view, not the backing pool;
  the 64-thread pool ceiling still binds blocking calls. Fixed pool of
  512 threads — rejected: wasteful when idle; a cached pool grows on
  demand and reaps idle threads after 60 s.

## Decision 7 — Checkpoints: one batched multi-segment transaction; download total = sum of segments

- **Decision**: Add `DownloadRepository.checkpointSegments(downloadId,
  checkpoints: Map<segmentId, downloadedBytes>, now: Long)` implemented
  as a single Room `withTransaction`: update every listed segment row,
  then set `downloads.downloadedBytes` to the **sum of all segments'**
  `downloadedBytes` (read inside the same transaction) and update
  `updatedAt`. The existing single-segment `checkpoint(...)` becomes a
  thin delegate to it (STREAM mode = the 1-segment case of the same code
  path). Checkpoint cadence is unchanged from Phase 1/FR-022: on segment
  completion plus a throttled periodic flush — at most every 3 s LOW /
  2 s MID / 1 s HIGH (HIGH fixed at 1 s per the 2026-11-26 clarification)
  and additionally once 4 MiB have been downloaded since the last
  checkpoint, whichever comes first. Live progress stays in memory; the
  stored record holds checkpointed progress. A segment worker's
  checkpoint is always `writer.force()` **then** `checkpointSegments`
  (FR-021, per segment — the Phase 1 durability ordering, unchanged).
- **Rationale**: The Phase 1 `checkpoint(downloadId, segmentId, …)` writes
  `downloads.downloadedBytes = <that one segment's bytes>`, which is
  only correct when a download has exactly one segment. With N segments
  it would corrupt the download total (last writer wins). The sum rule
  is the only correct generalization, and doing it inside one transaction
  keeps download + segments consistent (no torn read can show a total
  that matches neither the segments nor the file).
- **Alternatives considered**: (a) Keeping per-segment checkpoints and
  computing the download total on read (sum in the query) — rejected:
  `downloads.downloadedBytes` is read in many places (progress events,
  recovery trust rule, publish gate) and every reader would need the
  same sum logic; one write-side sum is cheaper and keeps the column
  truthful. (b) Per-segment `force()` on a per-segment channel — see
  Decision 4; one shared channel's `force()` is a superset flush.

## Decision 8 — SC-003 (N TCP connections) cannot be proven literally on the h2-only server — two-part proof instead

- **Finding (verified, not guessed)**: The harness `http2-only` listener
  (port 18444) offers ALPN `h2` only with
  `SelectorFailureBehavior.FATAL_ALERT`. The download client offers ALPN
  `http/1.1` only. RFC 7301 requires a fatal `no_application_protocol`
  alert when the lists have no common member — and the harness's own
  research already records this: "on the TLS HTTP/2-only listener
  HTTP/1.1 must fail at the handshake" (spec 002 `research.md`) and
  Phase 1 research records the h2-only server as "**Not a Phase 1
  download target**: the download client is HTTP/1.1-only by design, so
  it fails the h2-only handshake by design… Full use is Phase 2.1
  (N TCP connections proof)". Therefore a *completed download* against
  the h2-only server is impossible by design — SC-003's literal wording
  ("an N-connection download" on that server) cannot produce a download
  at all, let alone N parallel ones. The spec's own assumption ("its
  HTTP/2-only server scenario can log distinct TCP connections") is
  only half true today: the harness `RequestLog`/`LogEntry` records
  method/path/range/status/bytes — it has **no remote port or connection
  id**, and `H2OnlyServer` records nothing at TCP-accept time. So today
  the server side cannot prove any connection count.
- **Decision**: Prove SC-003 in two parts, and record the deviation from
  the spec's literal wording in the plan so the Analyze gate sees it:
  - **SC-003a (negative control, existing h2-only listener)**: run a
    download at 8 and 16 connections against port 18444. Expected: the
    TLS handshake fails for every worker (classified, never retried
    forever — one failure episode, then FAILED with a clear reason),
    proving the client never negotiates h2. The new harness
    `ConnectionLog` (Decision 8b) must show exactly N+1 distinct accepted
    TCP connections (distinct remote ports — N workers + 1 probe, race-free rule) — proving one TCP connection
    per worker even in failure, i.e. no multiplexing even exists to
    collapse onto.
  - **SC-003b (positive proof, NEW harness listener `tls-both`)**: add a
    TLS listener (proposed port 18445) whose ALPN offers `[h2,
    http/1.1]` and which serves HTTP/1.1 on the fallback pipeline and
    HTTP/2 on the h2 pipeline (same `ScenarioEngine` dispatch, same
    `range-ok` behaviour). Run downloads at 8 and 16 there. Expected:
    every worker negotiates `http/1.1` (assert client-side via
    `Response.protocol()` / connection protocol), the `ConnectionLog`
    shows exactly N+1 distinct remote ports (N workers + 1 probe, race-free rule), and the SHA-256 hash matches.
    This is the proof that matters in production terms: even where the
    server *offers* h2, the client still opens N worker TCP connections (+ 1 probe connection).
  - **SC-003b note**: the h2-only server's *probe* behaviour is
    unchanged (the probe client has default protocols and may negotiate
    h2 — Phase 1 behaviour).
- **Decision 8b — `ConnectionLog`**: Add to `:harness` a
  `ConnectionLog` (in-memory, same pattern as `RequestLog`): one entry
  per accepted TCP connection — `remotePort`, `acceptedAt`, `listener`
  (`http`/`https`/`h2`/`tls-both`). Both Netty listeners (h2-only and
  tls-both) record at `initChannel` time, before ALPN. Expose via
  `GET /__harness/connections` (JSON array, same style as
  `/__harness/log`) and an in-process `snapshot()`. The Ktor listeners
  do not get connection logging (out of scope; the proof only needs the
  two Netty listeners).
  **Probe pollution (Repair round 1, corrected 2026-11-26):** `EngineImpl`
  probes first (`probeWithRetry`, same URL) with the probe client on
  default protocols, so the probe opens one extra TCP connection on
  the same listener (negotiating h2 on both listeners) that
  `ConnectionLog` records before ALPN. The probe runs INSIDE the
  download flow (`probeWithRetry` at `EngineImpl.kt:183`, before
  `startWorker` at `:220`), and no timing-based snapshot can exclude
  it: `EngineImpl.emit` is `events.emit` on a `MutableSharedFlow`
  with `extraBufferCapacity = 256` (`EngineImpl.kt:135`), so the
  post-probe `StateChanged(QUEUED)` emit at `:219` returns
  immediately and `startWorker` at `:220` launches workers before
  any test observer can react (tests poll Room every 50 ms; localhost
  accepts land in well under 50 ms) — a post-probe snapshot reads 0,
  not N. Count race-free instead: record the last `ConnectionLog`
  sequence number BEFORE enqueue; after the download reaches its
  terminal state, count entries with a higher sequence (and the
  matching listener label) and expect exactly **N+1** distinct remote
  ports. Prove the +1 is the probe via the `RequestLog` cross-check:
  exactly one request carries `Range: bytes=0-0` (the probe,
  `OkHttpProbeClient.RANGE_HEADER`) — worker ranges are never `0-0`
  (segments are ≥ 1 MiB) and on h2-only workers make zero requests.
  The contract (`harness-connection-log.md`) states the same race-free
  counting rule — T035/T036 say so explicitly. Precondition: the 8-
  and 16-connection downloads run as separate test methods with a
  fresh `EngineTestKit` per method (existing `@Before`) — a shared kit
  would reuse pooled probe and worker connections and break the N+1
  count (see T035/T036).
- **Alternatives considered**: (a) Counting connections from
  `RequestLog` — impossible: no connection field, and failed handshakes
  never produce a request. (b) Client-side counting via OkHttp
  `EventListener` (`connectEnd`/`connectionAcquired`) — useful as a
  cross-check in engine tests, but the spec demands *server-side* proof;
  client-side alone would not satisfy SC-003. (c) Rewording SC-003 to
  drop the h2-only server — rejected: the negative control is valuable
  evidence that the client never negotiates h2; the two-part proof keeps
  the server and adds the missing positive half.

## Decision 9 — "Many connections" toggle: Preferences DataStore, no Room migration

- **Decision**: New `EngineSettings` in `:core-data` backed by Jetpack
  Preferences DataStore (`datastore-preferences` 1.3.0, already in the
  version catalog — no new dependency): key
  `booleanPreferencesKey("many_connections")`, default `false`; a
  `Flow<Boolean>` read and a suspend `setManyConnections(Boolean)`
  write; Hilt-provided as a `@Singleton` from `DataModule` (new
  `provideEngineSettings`). The debug/test trigger (Decision 12) is the
  only writer in this phase (FR-020); the Settings UI is Phase 3.6.
  `DataStore.data` is a `Flow` and `edit()` is a suspend transactional
  write (Android DataStore docs) — the toggle survives restarts because
  it is a persisted file, not memory.
- **Rationale**: A single boolean is exactly what Preferences DataStore
  is for; Room would be a second source of truth for a setting.
- **Alternatives considered**: (a) A Room column on `downloads` — rejected:
  the toggle is global, not per-download, and FR-033 forbids a migration
  unless unavoidable. (b) `SharedPreferences` — rejected: deprecated
  pattern, not async-safe; DataStore is the catalogued dependency.
  **No Room migration in 2.1**: the segment rows themselves encode the
  effective N (one row per segment), `SegmentState` already has
  PENDING/RUNNING/DONE/FAILED, and `TransferKind` already has RANGE /
  STREAM (Decision 10). Nothing in the schema needs a new column.

## Decision 10 — No schema change; STREAM vs RANGE is a `TransferKind`, set at plan time

- **Decision**: Reuse Room v1 as-is (FR-033). At enqueue time, after the
  probe: if `!rangeSupported || totalBytes == null || totalBytes < 2 MiB`
  → `TransferKind.STREAM`, one segment row exactly as Phase 1
  (`segmentIndex 0, startByte 0, endByte = totalBytes - 1 or null`),
  single worker, Phase 1 behaviour byte-for-byte. Otherwise →
  `TransferKind.RANGE`, N segment rows inserted in one Room transaction
  before any worker starts (FR-004 — Room is the single source of
  truth; no sidecar file). `DownloadEntity.downloadedBytes` remains the
  sum of segments (Decision 7).
- **Rationale**: The Phase 1 schema was designed for this: the KDoc on
  `SegmentEntity` says "Exactly **one** row per download in Phase 1…
  the row exists from day one so Phase 2's planner adds rows instead of
  migrating the table." `TransferKind.STREAM` already exists for the
  fallback. The mode decision is recorded in the row, not silently
  parallelized (spec edge case: sub-2 MiB files stay single-stream).
- **Alternatives considered**: A new `mode` column — rejected, see
  Decision 9.

## Decision 11 — Per-segment retry, stall, and resume reuse Phase 1 code unchanged in policy

- **Decision**: Each segment worker is a Phase 1 `downloadAttempt`
  generalized from `(row, offset)` to `(row, segment, offset)`:
  ranged `GET` with `Range: bytes=<start>-<end-1>` where `start =
  segment.startByte + segment.downloadedBytes` and `end =
  segment.endByte` (exclusive), `Accept-Encoding: identity`,
  `If-Range` with the stored strong ETag (or Last-Modified fallback)
  exactly as Phase 1 resume does (FR-012). Response handling per
  segment: 206 → check `Content-Range` start against the requested
  offset; 200 to a ranged request → discard that segment's partial
  bytes and restart *that segment* from zero (never splice); 416 →
  clear reason (re-probe / restart), no retry loop. Errors go through
  the existing `ErrorClassifier` + backoff (2 s doubling, 60 s cap,
  ±25% jitter, max 5 attempts per failure episode, `Retry-After`
  honoured on 429/503 capped at 300 s, never-retry list unchanged —
  FR-024). Each segment worker owns one `StallWatchdog` instance
  (20 s default, injectable threshold as in Phase 1) watching its own
  `lastByteAtMs`; on stall its `Call` is cancelled and its unfinished
  segment is re-queued from its durable offset, counting as one attempt
  of that segment's episode (FR-025). Per-segment attempt counters live
  in memory on the `SegmentHandle`; the download row's `retryCount`
  records the max attempts across segments (diagnostics only).
  Connection-limit evidence (new connection 403/429/RST while others
  run) follows the never-retry path in this phase and is recorded as a
  known limitation — per-host learned limits are Phase 2.6 (FR-024,
  FR-028).
- **Rationale**: Policy reuse is the spec's explicit requirement; the
  only new code is the per-segment plumbing (which offset, which row to
  checkpoint, which call to cancel). One watchdog per worker is required
  because a single shared watchdog cannot tell which worker went silent.
- **Alternatives considered**: A shared watchdog with per-worker
  timestamps — rejected: same object count in effect, worse ownership.
  Per-segment persisted retry counters — rejected: episode counters are
  transient (reset on success); persisting them adds schema for no
  recovery benefit (recovery re-derives from durable offsets).

## Decision 12 — Debug trigger extension only; no new UI library, no user-facing screen

- **Decision**: Extend the existing `:app` `DebugDownloadScreen` with
  two debug-only controls: a connection-count field (requested N) and a
  "many connections" toggle wired to `EngineSettings`. They reuse the
  existing `NeoDMTheme` + `design-tokens.md` tokens and the Material 3
  components already on the screen (FR-030). The Compose UI Libraries
  skill was consulted: it governs *user-facing* UI (Composive /
  Composables UI / catalog libraries); this phase ships no user-facing
  screen, and the debug trigger is an existing screen — no new library
  component is introduced, and no dependency is added (FR-032).
- **Rationale**: The spec is explicit that the toggle's Settings UI is
  Phase 3.6 and the debug trigger is the only control surface in 2.1.
- **Alternatives considered**: Building the Settings toggle now — rejected
  (out of scope, FR-030). Adding a library component to the debug screen
  — rejected: the screen already has what it needs; a library would be
  decoration, not a component the screen lacks.

## Decision 13 — Recovery is per segment; `.part` trust rule generalizes

- **Decision**: Generalize `Recovery` (Phase 1) from one segment to all:
  for each segment row, `trustedBytes(segment) = min(segment
  .downloadedBytes, max(0, file.length() - segment.startByte))`
  clamped to the segment length (`endByte - startByte`); if the `.part`
  file is missing, every segment trusts 0. A row whose file is shorter
  than a segment's committed offset clamps that segment down (and the
  download total is recomputed as the sum — Decision 7). RUNNING rows
  still reconcile to PAUSED; VERIFYING/PUBLISHING rows keep the Phase 1
  publish-recovery rule (pending entry deleted, complete `.part` →
  re-publish, incomplete → PAUSED). Resume re-probes validators **once
  per download** (not per segment) and on mismatch restarts the whole
  download from zero with `FILE_CHANGED` (FR-026); on match, every
  segment resumes from its own durable offset and no other segment's
  durable bytes are re-downloaded.
- **Rationale**: The Phase 1 trust rule (`min(file.length(),
  downloadedBytes)`) is only correct for a segment starting at 0. The
  generalized rule is the same idea applied per range. Re-probing once
  per download (not N times) avoids N identical probe requests.
- **Alternatives considered**: Re-probing per segment — rejected: N
  identical requests, same answer. Trusting `.part` length alone without
  the Room offset — rejected: length can exceed committed bytes after a
  crash between write and checkpoint (Phase 1's exact reasoning).

## Decision 14 — Verification file sizes: 64 MiB for 32 connections, 10 MiB is not enough

- **Decision**: Harness runs for 2.1 use `--file-size 64MiB` (the harness
  `HarnessConfig.fileSize`, default 10 MiB, is a CLI flag — no harness
  change needed for size). At 32 connections the 1 MiB floor caps the
  segment count at `floor(totalBytes / 1 MiB)`: a 10 MiB file can only
  form 10 segments, so a "32-connection" run on the default file would
  silently run 10 workers. 64 MiB gives 32 × 2 MiB segments. SC-004
  (speedup vs Phase 1 single-stream baseline) uses the same 64 MiB file
  and server for both runs and reports the measured wall-clock ratio —
  no speedup number is claimed in advance.
- **Rationale**: The floor rule (Decision 1) makes file size a test-design
  input, not a detail. This also bounds the harness soak: 64 MiB × a
  handful of runs is cheap; the 1 GiB benchmark stays a Phase 1/on-device
  row.
- **Alternatives considered**: 32 MiB exactly (32 × 1 MiB) — rejected:
  minimum-size segments make the run fragile (any off-by-one in the
  planner collapses a segment below the floor); 2 MiB segments give
  headroom.

## Decision 15 — Zero new dependencies

- **Decision**: No new dependency (FR-032). Everything uses the pinned
  catalog: OkHttp 5.4.0, Room 2.8.5, Coroutines 1.11.0, Hilt 2.60.1,
  DataStore Preferences 1.3.0 (already catalogued, first use in this
  phase), Kotlin 2.4.21, AGP 9.5.3. The Netty `tls-both` listener reuses
  the harness's existing pinned Netty 4.2.17.Final (same version Ktor
  3.6.0 bundles — already the pattern `H2OnlyServer` uses).
- **Rationale**: Nothing in the design needs a library the project does
  not already have. The license check (constitution II) therefore has
  nothing new to clear.

## Open items (not hidden, to be closed by the Implement / Analyze stages)

1. **SC-003 wording vs harness reality (Decision 8)**: the two-part proof
   deviates from the spec's literal "N-connection download on the
   HTTP/2-only server". **Closed by Repair round 1 (2026-11-26):**
   the two-part form is now written into spec.md (SC-003 + User Story
   2), so the spec and the plan agree; the literal reading would
   require a download client that negotiates h2, which contradicts
   FR-014 and constitution VI.
2. **On-device rows stay open**: SC-006's reboot row, the 1 GiB
   benchmark, and the LOW-tier device-cap check need a real phone; per
   the owner's device-testing rule they are recorded as open in the
   proof, never reported as passed.
3. **128-connection thread cost**: a cached worker pool can grow to 512
   threads worst-case (4 HIGH-tier files × 128). Realistic use is far
   lower (default 8), but the Implement team must name the pool threads
   and the proof must record peak thread count on the 128-connection run.
   If it proves pathological, Phase 2.13 (not 2.1) owns the retune.
4. **Harness `tls-both` port**: 18445 proposed; the Implement team
   confirms it is free in the harness port set and records the final
   number in `HarnessConfig` (must not collide with http 18080 / https
   18443 / h2 18444).

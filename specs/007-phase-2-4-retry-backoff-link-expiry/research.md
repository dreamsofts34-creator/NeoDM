# Phase 2.4 — Research

**Feature**: `007-phase-2-4-retry-backoff-link-expiry` | **Date**: 2026-11-27
**Spec**: `spec.md` | **Plan**: `plan.md`

All decisions below are sourced: either from the project's own docs/code
(verified by reading them on 2026-11-27) or from the cited external source.
Nothing here is guessed. Where reading the code turned up a gap between
what the spec assumes already exists and what actually exists, the finding
is stated plainly instead of papered over (Decisions 2, 5, 6, 7, 9, 12).

## What already exists (verified by reading the code, 2026-11-27)

Most of 2.4's machinery was built in Phases 1–2.3 and only needs the
evidence rule, the refresh flow, and the queue-level re-try wired on top —
this phase is not a rewrite:

- **Error taxonomy + backoff** — `ErrorClassifier`
  (`core-engine/.../ErrorClassifier.kt`): retryable = timeouts, resets,
  408, 429, 5xx except 507; never-retry = 400/401/403/404/405/410/413/
  415/422/451/507; `Retry-After` honoured on 429 and 503, capped at
  300 s (`RetryAfter.CAP_MS`); exponential backoff 2 s doubling, 60 s
  cap, ±25% jitter; max 5 attempts per episode
  (`MAX_ATTEMPTS_PER_EPISODE = 5`). `RetryAfter.parse`
  (`core-network/.../RetryAfter.kt`) handles both wire forms
  (delay-seconds and IMF-fixdate HTTP-date) and returns null on
  missing/unparseable headers — the caller then falls back to backoff.
  No jitter is ever applied to a parsed `Retry-After` value.
- **Per-segment retry** — `EngineImpl.runSegment`
  (`core-engine/.../EngineImpl.kt:1242`): a segment worker loops its
  own attempts, `segHandle.attempts++` per retryable failure, delay from
  `ErrorClassifier.retryDelayMs`, resumes from its durable offset; after
  the 5th failure it returns `SegmentOutcome.Terminal(reason)` today,
  which the supervisor turns into `ParallelOutcome.Failed` → `failRow`
  FAILED. That terminal-on-exhaustion is exactly what FR-011 changes
  (Decision 8). `updateRetryCount` records the max per-segment attempt
  count on the Room row (`retryCount`).
- **Stall detection** — `StallWatchdog`
  (`core-engine/.../StallWatchdog.kt`, default threshold 20 s):
  `watch()` polls `lastByteAtMs` ~1 s and cancels the call once; the
  read loop then surfaces a retryable failure and re-queues from the
  durable offset. The stall re-queue already counts as one retry
  attempt, because the worker's retry loop increments `attempts` for
  every `Retryable` outcome. Every segment handle (`SegmentHandle`)
  and the single-stream handle (`WorkerHandle`) already carry a
  volatile `lastByteAtMs`, updated on every chunk read — the exact
  instrument the FR-004 "actively transferring" definition needs
  (Decision 2).
- **Link expiry, Phase 1 shape** — `LinkRefresher`
  (`core-engine/.../LinkRefresher.kt`): `suspend fun refresh(downloadId:
  Long): String?`, nullable injection via Hilt `Optional<LinkRefresher>`
  (`di/EngineModule.kt`), null in production today. Two call sites,
  both inline and both pre-2.4 in shape: `downloadAttempt` (410 →
  refresh inline → `RestartFromZero("LINK_REFRESHED")`, null → Terminal
  `LINK_EXPIRED`) and `runParallel` (`ParallelOutcome.LinkExpired` →
  refresh inline → URL swap + `restartDownload`, null → FAILED).
  `REFRESHING_LINK` and `RETRY_WAIT` exist in `DownloadStatus` and in
  the transition table (`DownloadStateMachine`: `RUNNING →
  REFRESHING_LINK`, `REFRESHING_LINK → RUNNING/FAILED/CANCELLED`);
  `RETRY_WAIT` is reachable (single-stream `waitForRetry`), while
  `REFRESHING_LINK` is never entered — it is dormant (Decision 6).
- **Validator-safe resume** — `reProbeForResume` (ETag / Last-Modified
  compare, mismatch → whole-download restart, no validators → restart),
  200-to-ranged → discard segment + re-probe (`handleRangeIgnored`),
  416 → bounded segment reset (max 2), `trustedSegmentBytes` clamps
  the live offset to what the `.part` actually holds. The refresh path
  reuses these rules unchanged (FR-009).
- **Recovery** — `Recovery.reconcile()` covers RUNNING, PAUSED,
  VERIFYING, PUBLISHING and RETRY_WAIT rows; RETRY_WAIT rows keep their
  status and `nextRetryAt`; crashed RUNNING rows rest at PAUSED.
  `REFRESHING_LINK` rows are **not** in the reconcile list today
  (Decision 6). `EngineImpl.ready` runs reconcile once per engine
  start and re-starts only `republishIds` (VERIFYING rows).
- **Events / health channel** — `DownloadEvent` (`DownloadEngine.kt`):
  `StateChanged`, `Progress`, `Completed`, `Failed`, `RecoveryReport`;
  emitted on a `MutableSharedFlow` keyed by download id. `HealthBus`
  (`HealthReport`, never throws) + `HealLog` exist for module health.
  There is **no** retry/refresh/host-limit event yet (Decision 10).
- **Room state** — `DownloadEntity` already carries `retryCount`,
  `nextRetryAt`, `errorReason`, `referrer`, `etag`, `etagWeak`,
  `lastModified`, `totalBytes`, `fileName`. There is **no**
  `queueRetryCount` column (Decision 11). Database is schema **v1**,
  `exportSchema = true`, no migration registered yet
  (`NeoDMDatabase.kt`, `DataModule.provideDatabase`).
- **Harness** — `ErrorScenarios`: `rate-limited-429` (first request
  429 + `Retry-After: <n>`, default 5 s, then range-ok),
  `unavailable-503` (same shape), `connection-limit` (connection N+1,
  default N=2, answers 403 `{"error":"connection_limit"}`, earlier
  connections unaffected, 8 KiB chunks with a small delay so overlap
  is observable), `disk-full` (507). `SignedUrl.signedUrlExpiry`:
  expired URLs answer 410 `link_expired`, bad signature 403, in-window
  range-ok; issuance via `GET /__harness/sign`, TTL configurable
  (`--signed-url-ttl`, default 30 s). `FaultScenarios`:
  `dropped-connection`, `reset-connection` (TCP RST via SO_LINGER 0
  at `--fault-offset`), `truncated-body`. `HarnessConfig.retryAfter`
  (seconds, default 5) drives the 429/503 scenarios.
  `EngineTestKit`: in-memory repository, `delayMs` records delays
  instead of waiting them, stall threshold injectable (default 2 s in
  tests), `linkRefresher` injectable, fake publisher/preflight.
- **Queue** — there is **no queue engine and no concurrency limiter**
  yet (Phase 3.4). `enqueue` probes then calls `startWorker`
  immediately; every download starts at once. `DownloadEntity` has
  `priority` (default 0, unused) and `queueId` (null in Phase 1).
  `DownloadDao.observeAll` orders by `createdAt DESC`;
  `getByStatus` orders by `createdAt ASC` (Decision 7).
- **Notifications** — `:app` has only the dataSync foreground service
  (`DownloadService.kt`, channel `neodm_downloads`,
  `IMPORTANCE_LOW`, ongoing). No code observes `DownloadEvent` in
  `:app` today and no link-expired notification exists (Decision 12).

## Decision 1 — The carried-forward numbers are used as written

- **Decision**: Backoff 2 s → doubling → 60 s cap, ±25% jitter on
  exponential backoff only; `Retry-After` honoured on 429/503, capped
  at 300 s, never shortened by jitter; 5 attempts per episode; stall
  threshold 20 s; queue-level re-try delay ≥ 30 s; queue-level bound 3.
- **Rationale**: Spec Clarifications fixes these from Phase 1
  (spec 003 FR-031/FR-032) and the 2026-11-27 clarify run; the plan
  team must use them, not invent others.
- **Alternatives considered**: Retuning any number on "best practice"
  grounds — rejected; a later phase may retune only with measured
  evidence (constitution III).

## Decision 2 — The 403 evidence rule is a pure classifier over data the engine already tracks

- **Decision**: Add `ErrorClassifier.classifyWithEvidence(...)`, a
  pure function taking the failure (status code or exception), the
  failing attempt's start time (`attemptBeganMs`), and the sibling
  workers' activity snapshots, returning one of `HOST_LIMIT`,
  `AUTH_EXPIRED`, `RETRYABLE`, `NEVER_RETRY`. The engine records
  `attemptBeganMs` on each handle just before `call.execute()` and
  passes it in. A sibling counts as actively transferring iff its
  `lastByteAtMs > attemptBeganMs` — i.e. it received at least one byte
  since the failing attempt began. The check is applied at all three
  failure sites: `segmentAttempt`, `fetchSegmentSlice`, and
  `downloadAttempt` (single-stream), plus the probe path
  (`probeWithRetry` / `reProbeForResume`: a probe has no siblings, so
  a 403 there is `AUTH_EXPIRED` by definition).
- **Rationale**: The spec's adopted definition ("≥1 byte since the
  failing connection's attempt began") is directly observable from
  `lastByteAtMs`, which is already updated on every chunk read and
  already exists for stall detection (spec 004 FR-025). No new
  instrumentation is needed. The strict `>` matters: `lastByteAtMs`
  is also assigned at attempt start (before any byte arrives), so
  `>=` would count a sibling that has received nothing. A sibling in
  backoff or stalled has a stale `lastByteAtMs` and fails the check
  automatically — exactly the spec's edge cases.
- **Tie-break**: `System.currentTimeMillis()` has ms resolution; a
  byte arriving in the same millisecond as the attempt began is
  indistinguishable from no byte. Ties fail safe toward
  `AUTH_EXPIRED` (refresh path) rather than `HOST_LIMIT`, because
  misreading an expired link as a host limit retries a dead URL
  forever, while misreading a host limit as expired costs one
  user-assisted refresh. Documented in the contract, not silently
  assumed.
- **Alternatives considered**: A per-worker byte counter snapshotted
  at attempt begin (exact, but a new field on every handle plus a
  snapshot per attempt for a tie that fails safe anyway) — rejected
  as unneeded complexity. Reusing the stall threshold (20 s) as the
  activity test — rejected; the spec's definition is "since the
  attempt began", not "within 20 s".

## Decision 3 — RST detection is a message heuristic, proven by a new harness hook

- **Decision**: A transport failure counts as a reset for FR-004
  when the `IOException` message contains "connection reset"
  (case-insensitive, covers OkHttp's `SocketException: Connection
  reset` / `Connection reset by peer`). The check lives in
  `ErrorClassifier.isReset(e)` next to `isTruncation(e)`, unit-tested
  with synthetic exceptions.
- **Rationale**: OkHttp surfaces a connect-time TCP RST as a plain
  `SocketException`; there is no typed RST signal in the OkHttp API
  the engine can match on, so a message match is the available
  discriminator. It only gates the evidence rule — a reset with no
  transferring siblings is still an ordinary retryable failure
  (FR-001), so a false positive can only misroute when siblings are
  transferring, and then the consequence is emitting host-limit
  evidence instead of retrying, which is observable and safe.
- **Gap found**: the harness `reset-connection` scenario only RSTs
  **non-range** requests (single-stream path) and fires mid-body at
  `--fault-offset`; there is no hook for an RST **on a new
  connection** (connect-time RST on a ranged segment request). The
  Implement stage adds that hook (spec Assumptions: the plan team
  adds the hook) — a `reset-on-connect` variant — and if it proves
  impractical, the RST leg is proven by a fake `Call.Factory` unit
  test in `:core-engine` instead, with the compromise recorded in
  `proof.md`. The mid-body reset path is already proven by the
  existing scenario.

## Decision 4 — Host-wide `Retry-After` is an in-memory per-host not-before map, checked before every new request

- **Decision**: New `HostWaitRegistry` in `:core-engine` (pure Kotlin,
  unit-tested): a `ConcurrentHashMap<String, Long>` of
  host → not-before epoch ms. `record(host, waitMs)` stores
  `max(existing, now + waitMs)`; `waitUntil(host)` returns the stored
  not-before or null. The engine consults it before **every** new
  request to that host — enqueue probe, resume re-probe, segment
  attempt, slice fetch, single-stream attempt — and suspends on the
  injected `delayMs` until the not-before passes. In-flight requests
  are never cancelled. Host key is the lower-cased URL host
  (`java.net.URL.host`). A `Retry-After` parsed as null (unparseable)
  records nothing — standard backoff governs.
- **Rationale**: FR-013 is host-scoped ("no new request to that
  host"), not download-scoped, so the state must live outside any
  one download's worker. `ConcurrentHashMap` gives thread-safe
  reads/writes across segment workers without a lock on the request
  path; the map holds one `Long` per host, so memory cost is
  negligible. Checking pre-request (rather than only at retry time)
  is what makes the guarantee cover sibling workers and other
  downloads. The registry is deliberately in-memory: a `Retry-After`
  wait is minutes at most, and a process death ends the wait anyway
  (recovery re-probes, and a server that still rate-limits answers
  429 again — no correctness depends on the map surviving).
- **Alternatives considered**: Persisting not-before in Room —
  rejected; a restart must not inherit a stale wait the server may
  no longer enforce, and FR-014's persisted fields do not include
  it. An OkHttp interceptor enforcing the gate — rejected; the probe
  client and the download client are separate `Call.Factory`
  instances, and the engine (not the transport) owns the policy.
  `Retry-After` as a floor is RFC 9110 §10.2.3: the field "indicates
  how long the user agent ought to wait before making a follow-up
  request" (verified by web search 2026-11-27; see Sources).
  Jitter is never applied to the parsed value — the existing
  `RetryAfter.parse` already returns it unjittered, and
  `ErrorClassifier.retryDelayMs` returns it directly.

## Decision 5 — `LinkRefresher` changes shape: it returns validators, not just a URL

- **Decision**: The contract becomes
  `suspend fun refresh(download: DownloadEntity): RefreshedLink?`
  with `data class RefreshedLink(url: String, fileName: String?,
  totalBytes: Long?, etag: String?)`. The engine passes the stored
  row (so the implementor can read `referrer`, `fileName`,
  `totalBytes`, `etag` without a second lookup); the implementor
  returns the fresh URL **plus** the validators it observed for the
  new file. The engine validates before use (FR-009): all present
  validators must match the stored ones; a mismatch restarts from
  zero with reason `REFRESHED_FILE_CHANGED`; a match resumes from
  the durable offset. A null return, no registered implementor, or a
  403/410 on first use of the fresh URL all end FAILED with
  `LINK_EXPIRED` — the refresher is never looped (FR-010). The old
  `refresh(downloadId: Long): String?` signature is replaced, not
  overloaded; the two inline call sites in `EngineImpl`
  (`downloadAttempt` 410 path, `runParallel` `LinkExpired` path)
  are deleted and funnel into the single supervisor-level refresh
  flow (Decision 6).
- **Rationale**: The spec (FR-007) defines the contract as
  `refresh(download): RefreshedLink?` — "a fresh URL plus the
  validators to check it against". The Phase 1 shape (`String?` by
  id) cannot carry validators, so it cannot implement FR-009's
  match rule; keeping it would force the engine to re-probe for
  validators it already has, or to trust the URL blindly. Passing
  the row also matches how the browser/extractor implementors will
  work in 4.4/5.5: they match a new download event against the
  stored file name + size + ETag (plan §4.4), which they can only do
  from the row.
- **Alternatives considered**: Keeping `String?` and re-probing the
  fresh URL inside the engine for validators — rejected; it doubles
  the requests and still cannot distinguish "validator differs"
  from "probe failed". Returning the validators as a separate
  `probe()` call on the refresher — rejected; one call, one result,
  is the contract the spec names.

## Decision 6 — `REFRESHING_LINK` is a parked state: the worker ends, the refresh waits in engine scope

- **Decision**: Entering `REFRESHING_LINK` is a supervisor-level
  transition (`RUNNING → REFRESHING_LINK`, persisted on the Room row
  with `errorReason = LINK_EXPIRED`), followed by: emit
  `DownloadEvent.LinkExpired` (carrying referrer, file name, total
  size, ETag), **end the worker job** (release the queue run slot —
  `workers.remove`, `maybeStopHost`), and, only if a `LinkRefresher`
  is registered, launch a lightweight await in the engine scope
  that calls `linkRefresher.refresh(row)` and suspends until it
  returns. The await holds no slot, consumes no network, polls
  nothing. On a fresh link: validate (Decision 5), then
  `startWorker` to resume from the durable offset (or restart from
  zero on mismatch). On null / no implementor: FAILED `LINK_EXPIRED`
  immediately. On user cancel: the await is cancelled
  (`refreshJobs: ConcurrentHashMap<Long, Job>`, cancelled from
  `cancel(id)`), row → CANCELLED. On process death: the row stays
  `REFRESHING_LINK` in Room; `Recovery.reconcile()` gains
  `REFRESHING_LINK` in its status list (clamp only, status
  untouched) and `EngineImpl.ready` re-enters the refresh wait for
  those rows, re-emitting `LinkExpired` once per engine start so
  the notification is re-posted once (FR-012). No timeout while the
  app is alive.
- **Rationale**: The spec's wait is passive by design ("holds no
  queue run slot, consumes no network, and polls nothing — so a
  timeout would buy nothing"). Awaiting inside the worker would hold
  the slot and block the supervisor; awaiting in engine scope keeps
  the worker lifecycle honest (a worker is a transfer, not a wait).
  The `refreshJobs` map is the only way `cancel(id)` can reach an
  await that has no worker — without it, cancelling a refreshing
  download would leave a suspended coroutine holding the row.
  Re-entry on restart must go through `ready`, because `resume()`
  is a user action and a restart is not one; the row must not
  auto-start transferring, only auto-resume *waiting*.
- **Coroutine mechanics (sourced)**: `delay()` and any suspending
  call check cancellation and throw `CancellationException`
  (kotlinlang.org, "Cancellation and timeouts" — verified by web
  search 2026-11-27). The refresher implementor's suspension is
  therefore cancellable by cancelling the awaiting job, provided the
  implementor itself suspends on a cancellable primitive and does
  not swallow `CancellationException` — stated as a contract
  requirement in `contracts/`, since a future implementor that
  blocks on a non-cancellable wait would strand the row.
- **Alternatives considered**: Blocking the worker on `refresh()`
  — rejected; it holds the run slot and contradicts FR-012. A
  callback/`CompletableDeferred` delivered by the app layer instead
  of the injected interface — rejected; it would be the second
  refresh path FR-007 forbids. A fixed timeout — rejected by the
  spec's adopted default (clarify run 2026-11-27).

## Decision 7 — Queue-level re-try without a queue engine: QUEUED + `nextRetryAt` + delayed restart

- **Decision**: On episode exhaustion the download is re-queued by
  writing `status = QUEUED`, `nextRetryAt = now + 30_000 ms`
  (`QUEUE_RETRY_DELAY_MS`, the spec's "at least 30 s"), `retryCount
  = 0` (fresh episode), `queueRetryCount + 1`, `errorReason` kept,
  and scheduling a delayed restart: a supervisor-scope coroutine
  that suspends on the injected `delayMs` until `nextRetryAt` and
  then calls `startWorker(id)` **only if** the row is still QUEUED
  with that same `nextRetryAt` (guard against a user pause/cancel
  in the meantime). When `queueRetryCount` is already 3 at an
  episode exhaustion — i.e. after exactly 3 queue-level re-tries
  have been used, on the 4th episode exhaustion overall — the
  download goes FAILED with the recorded reason instead (re-queue
  while count < 3, FAILED when count == 3). The delayed restart
  is the only scheduling this phase builds.
- **Rationale**: No queue engine exists until Phase 3.4, so "end of
  the queue" has no data structure to point at. The QUEUED +
  `nextRetryAt` row is the durable fact a future scheduler orders
  by (`getByStatus` already orders `createdAt ASC`; the 3.4 engine
  will order by `nextRetryAt`), and the ≥30 s delay is the
  user-visible fairness guarantee today: a download enqueued during
  the wait starts immediately, the re-queued one does not.
- **Stated limitation (honest, not papered over)**: full queue
  fairness — "other queued downloads run before it" under a
  concurrency cap — cannot be proven until Phase 3.4 adds the cap,
  because today every enqueue starts immediately. The 2.4 harness
  test proves the delay, the ordering field, and that a fresh
  download starts during the wait; the cap-based fairness test is a
  3.4 row. The plan records this in Risks and the proof records it
  as a known limitation, not as a pass.
- **Alternatives considered**: Building a minimal concurrency
  limiter now — rejected; that is Phase 3.4's deliverable and
  building half of it here would fork the queue design. An immediate
  `delayMs(30_000)` inside the worker — rejected; it holds the run
  slot for 30 s and contradicts FR-017 ("a download in RETRY_WAIT
  or REFRESHING_LINK MUST NOT block the queue"). A WorkManager /
  JobScheduler delayed job — rejected; the execution ladder
  (plan §2.8) reserves background scheduling for later phases, and
  a 30 s in-process delay needs no system scheduler while the app
  is alive; if the process dies mid-wait, recovery finds a QUEUED
  row with a `nextRetryAt` in the past and `resume()`/restart
  starts it (documented in the contract).

## Decision 8 — Episode exhaustion becomes a distinct outcome, not a terminal failure

- **Decision**: New outcomes `SegmentOutcome.EpisodeExhausted(reason)`,
  `ParallelOutcome.EpisodeExhausted(reason)` and
  `AttemptOutcome.EpisodeExhausted(reason)` (single-stream). `runSegment`
  returns it when `segHandle.attempts` exceeds 5 (today it returns
  `Terminal`); the supervisor records the **first** exhaustion reason
  and awaits all live workers first (the 2.1 `awaitAll` semantics —
  no fail-fast, siblings are not cut off mid-attempt), then calls the
  queue-level re-try handler (Decision 7). A never-retry failure still returns
  `Terminal` and still fails the download after siblings finish
  (FR-015). The single-stream loop maps a null delay from
  `retryDelayMs` on an already-retryable outcome to exhaustion
  (null ⟺ cap reached, since the outcome is retryable by
  construction). The probe path is excluded: exhaustion of the
  **initial enqueue probe** still fails the download (nothing has
  been downloaded, there is no progress to protect, and a re-queue
  would only re-probe); only in-flight (RUNNING) episodes go to the
  queue end. The resume re-probe (`reProbeForResume`) exhaustion
  does go to the queue end — the download is in-flight there. This
  carve-out is now also recorded in spec FR-011, not only here.
- **Rationale**: Today exhaustion and never-retry share the
  `Terminal` outcome, so the supervisor cannot tell "tried 5 times,
  try again later" from "will never succeed". A distinct outcome is
  the smallest change that carries the distinction, and it keeps the
  `awaitAll` rule in one place (the supervisor already awaits all
  workers before acting on any ending outcome).
- **Alternatives considered**: A boolean flag on `Terminal` —
  rejected; a sealed outcome is the codebase's existing pattern for
  exactly this ("what the supervisor decides on") and a flag would
  be read in three places instead of matched once.

## Decision 9 — The tail problem: a per-run, in-memory host-limit cap

- **Finding (gap, stated plainly)**: FR-004 says a host-limited
  segment "returns to the planner at its durable offset" and "no
  replacement connection to that host is opened while siblings run".
  Without anything else, the supervisor's stranded-segment guard
  (relaunch PENDING/RUNNING segments when `liveWorkers == 0`) would
  relaunch that segment the moment the last sibling finishes — with
  no siblings transferring, the next 403 would be classified
  `AUTH_EXPIRED` and a healthy download would be sent to
  `REFRESHING_LINK`. The harness `connection-limit` scenario
  (limit 2, 4-segment download) would fail SC-002 at the tail.
- **Decision**: When host-limit evidence is emitted for a download, the
  supervisor records an in-memory, per-run cap for that download:
  `observedHostLimit = <live transferring workers at the time>`,
  and the launch gate becomes
  `liveWorkers >= min(plannedCap, observedHostLimit ?: plannedCap)`.
  The host-limited segment stays PENDING and is launched only when
  a slot frees **within the capped concurrency** — i.e. the download
  continues at the observed limit and finishes with a matching hash.
  The cap is per-run and in-memory only: it is never persisted, never
  shared across downloads, and never changes any download's starting
  connection count.
- **Rationale**: The harness scenario's own expected behaviour is
  "the engine respects the host's connection limit (at most N
  concurrent connections) and queues or retries the rest" — queuing
  the rest behind a cap is the stated expectation. The cap is the
  minimal mechanism that makes FR-004's "no replacement connection
  while siblings run" true at the tail as well as mid-run.
- **Boundary vs Phase 2.6 (explicit)**: This is not 2.6's settling
  logic. No host-history table is written, no limit is learned
  across downloads, no starting connection count is adapted, and the
  cap dies with the run. The only thing that crosses the phase
  boundary is the `HostLimitEvidence` event (Decision 10), which is
  what 2.6 learns from. Spec FR-005 explicitly adopts the cap as a
  2.4 mechanism, settling the boundary: the fallback (relaunch the
  segment after siblings finish and accept the tail 403 → refresh
  misroute) fails SC-002 and is recorded here as a rejected
  alternative, not a live option.

## Decision 10 — Retry/refresh/host-limit are explicit events on the existing channel

- **Decision**: Add to `DownloadEvent` (id rides on the flow pair,
  as today): `RetryScheduled(reason, attempt, nextRetryAtMs)`,
  `EpisodeExhausted(reason, queueRetryCount)`,
  `LinkExpired(referrer, fileName, totalBytes, etag)`,
  `LinkRefreshed(newUrl, resumedFromOffsetBytes)`,
  `HostLimitEvidence(host, signal, timestampMs)`. Every emission
  happens at the moment the engine takes the decision, with the
  Room row already updated (FR-014: the row reflects the engine's
  actual state at every step). No new channel, no new screen.
- **Rationale**: FR-014 requires every one of these to be emitted
  "through the engine's existing event/health channel". The
  `DownloadEvent` flow is that channel; `StateChanged` alone cannot
  carry a host, a signal, or a referrer. `HealthBus` is for module
  health (OK/DEGRADED/FAILED), not per-download decisions — using it
  would conflate the two. The `LinkExpired` payload is exactly what
  the app notification (Decision 12) and the future 4.4 implementor
  need, so the event is the contract between engine and app.
- **Alternatives considered**: Reusing `StateChanged` with the
  reason string as the only carrier — rejected; a reason code cannot
  carry a referrer or a host. Emitting via `HealLog` — rejected;
  HealLog is the healing audit trail, and a retry is not healing.

## Decision 11 — `queueRetryCount` needs a Room migration, v1 → v2

- **Decision**: Add `queueRetryCount: Int = 0` to `DownloadEntity`
  (with a `@ColumnInfo(defaultValue = "0")` so existing rows read
  0), bump `NeoDMDatabase` to version 2, add
  `Migration(1, 2)` executing
  `ALTER TABLE downloads ADD COLUMN queueRetryCount INTEGER NOT NULL
  DEFAULT 0`, register it with `.addMigrations(...)` in
  `DataModule.provideDatabase`, and commit the regenerated schema
  JSON under `core-data/schemas/`. Never use
  `fallbackToDestructiveMigration` — it deletes all download state.
  A migration test (Room `MigrationTestHelper` or an in-memory
  open-with-schema) proves a v1 database opens as v2 with
  `queueRetryCount = 0` on every pre-existing row.
- **Rationale**: FR-014 requires the counter persisted in the Room
  row so a restart cannot reset the 3-re-try bound (constitution
  VI: Room is the single source of truth). Room requires a version
  bump plus a `Migration` when the schema changes, and throws
  `IllegalStateException` ("A migration from 1 to 2 is necessary")
  otherwise; destructive fallback is data loss
  (developer.android.com Room migrations guidance and the
  corroborating sources found by web search 2026-11-27 — see
  Sources). No other column is added: per-segment attempt counts
  stay in-memory (Decision 13), and the host not-before map is
  in-memory (Decision 4).
- **Alternatives considered**: Storing the counter in DataStore —
  rejected; it would split the single source of truth for one row's
  state across two stores. AutoMigration — acceptable in principle
  (Room 2.4+ supports `@AutoMigration(from = 1, to = 2)` for a
  column add), but an explicit `Migration` is chosen because the
  project has no auto-migration precedent and the explicit SQL is
  one line and directly testable.

## Decision 12 — The link-expired notification is an app-layer observer; the tap carries the referrer for Phase 4.4

- **Decision**: `:app` gains a `LinkExpiredNotifier` (new file,
  not in the engine — constitution V: engine never knows UI) that
  collects `engine.observe(id)` / the engine event flow for
  `DownloadEvent.LinkExpired` and posts a notification on a new
  channel `neodm_link_expired` (`IMPORTANCE_HIGH`, one notification
  per download id) with the text "Link expired — tap to refresh"
  (professional English, minimal copy per the owner's Settings copy
  rule spirit) and a tap `PendingIntent` carrying the stored
  referrer URL as an extra, targeted at the app's entry activity.
  Until Phase 4.4 lands the in-app browser, the tap opens the app
  (where the row shows `REFRESHING_LINK`); the referrer extra is the
  handoff the 4.4 handler will consume. The notifier is best-effort
  with respect to `POST_NOTIFICATIONS` (API 33+): if the permission
  is denied, no notification is posted, nothing crashes, and the
  engine event + persisted `REFRESHING_LINK` row remain the
  guarantees. The notification is re-posted once on restart because
  the engine re-emits `LinkExpired` once per engine start for each
  `REFRESHING_LINK` row (Decision 6); the notifier does not dedupe
  across restarts, only within a run.
- **Rationale**: FR-008 requires the notification and the tap; the
  spec's own assumption says the tap-through is proven by the event
  in 2.4 and the full flow stays an on-device row for 4.4. Posting
  from `:app` (not the engine, not the foreground service) keeps the
  engine UI-free and the service's single ongoing notification
  untouched. `IMPORTANCE_HIGH` (not LOW like the service channel)
  is chosen because this notification asks the user to act; a LOW
  notification would be silent and the download would wait
  unnoticed.
- **Alternatives considered**: Posting from `DownloadService` —
  rejected; the service owns the ongoing FGS notification and no
  download state. Building the referrer-page opening now —
  rejected; that is the 4.4 browser implementor, and a 2.4
  half-browser (e.g. a Custom Tab) would be a second refresh path
  in disguise.

## Decision 13 — Per-segment attempt counts stay in-memory; across a restart they seed from the persisted row

- **Decision**: `SegmentHandle.attempts` stays in-memory during a
  run. On worker start after a restart, each segment worker seeds
  its attempt count from the persisted row `retryCount` (the max
  across segments, maintained by `updateRetryCount`). A pause
  discards the episode (FR-019): `pause()` clears `retryCount` to 0
  on the row, so resume starts a fresh episode. A split never resets
  a retry budget (FR-018): the thief inherits the victim's attempt
  count at split time, and a backoff segment is never a steal
  candidate (only live RUNNING workers are — spec 005 FR-001, and
  the supervisor's `trySteal` already filters to `RUNNING` rows
  with live handles).
- **Rationale**: Adding a per-segment `attempts` column would be a
  second schema change for state that is only meaningful inside one
  episode; the row-level `retryCount` already persists the max, so
  seeding from it bounds total attempts across a restart without a
  new column. Seeding from the max is conservative (a segment that
  failed once restarts at the max), which can only shorten an
  episode, never extend it past 5 — the safe direction for FR-017's
  "bounded end to end". Pause-discard follows FR-019 exactly ("the
  interrupted episode's retry count is discarded").
- **Alternatives considered**: A `SegmentEntity.attempts` column —
  rejected as above. Seeding from 0 after a restart (fresh episode
  per crash) — rejected; a crash loop could then retry 5 × N times
  and the bound would be restart-resettable, which FR-011's
  persisted `queueRetryCount` exists precisely to prevent.

## Decision 14 — Verification: harness hooks to add, and what stays on-device

- **Decision**: The Implement stage adds three harness hooks (spec
  Assumptions explicitly allow this — "the plan team adds the hook"):
  (1) `forbidden-first-request` — every request 403 (probe + first
  worker), proving FR-006's first-request leg; (2)
  `forbidden-all-connections` — serves normally, then 403 on every
  connection after `--fault-offset`, proving FR-006's mid-download
  leg; (3) `reset-on-connect` — TCP RST before any byte on a ranged
  request, proving FR-004's RST leg (Decision 3). Existing hooks
  cover the rest: `rate-limited-429` (with `HarnessConfig.retryAfter`
  set to 600 to prove the 300 s cap — the wait is asserted from the
  recorded `delayMs`, not wall time), `unavailable-503`,
  `connection-limit` (limit 2), `signed-url-expiry` (short
  `--signed-url-ttl` so expiry lands mid-download), `dropped-connection`,
  `reset-connection`, `truncated-body`. Unit tests cover the pure
  pieces: `ErrorClassifier` evidence classification (all five
  outcomes, tie-break), `HostWaitRegistry` (record/max/gate),
  `RetryAfter` (already covered), `DownloadStateMachine`
  (`REFRESHING_LINK` transitions), `Recovery` (`REFRESHING_LINK`
  clamp + re-entry), Room migration 1→2.
- **On-device rows (stay open, per owner rule)**: notification
  tap-through to the referrer page; the literal expired-link flow on
  a real device; `POST_NOTIFICATIONS` denied behaviour. The harness
  proves the engine contract and the event payload (SC-003
  qualification).

## Decision 15 — What is NOT built (scope guard)

- **Decision**: No speed limiter (2.5), no host-history table /
  settling / adaptive start count (2.6 — only the evidence event),
  no `WAITING_NETWORK` or network callbacks (2.11), no Supervisor /
  Doctor / heal ladder (2.12 — only the link-refresh step the ladder
  will call), no multi-queue system (3.x), no browser or extractor
  `LinkRefresher` implementor (4.4/5.5), no silent background WebView
  refresh — ever. SC-008 is verified by inspection: the engine has
  exactly one refresh call site (the supervisor-level flow in
  `EngineImpl`), and a grep for `WebView` / `refresh(` outside it
  finds nothing; the Implement stage records the grep in `proof.md`.
- **Rationale**: Spec FR-020 and the scope boundary. The grep is the
  cheapest honest proof for a negative requirement.

## Sources

- Project sources (read 2026-11-27): `docs/plan.md` §2.4, §2.6,
  §2.8, §4.4, §5.5; `docs/architecture.md` §2.7, §3;
  `docs/review.md` G-09, G-10; specs 003/004/005/006
  (`spec.md`, `plan.md`, `research.md` where cited);
  `core-engine/.../EngineImpl.kt` (2,366 lines),
  `ErrorClassifier.kt`, `DownloadStateMachine.kt`,
  `DownloadEngine.kt`, `LinkRefresher.kt`, `Recovery.kt`,
  `StallWatchdog.kt`, `di/EngineModule.kt`;
  `core-data/.../DownloadEntity.kt`, `DownloadStatus.kt`,
  `DownloadRepository.kt`, `DownloadDao.kt`, `NeoDMDatabase.kt`,
  `DataModule.kt`; `core-network/.../RetryAfter.kt`;
  `harness/.../ErrorScenarios.kt`, `SignedUrl.kt`,
  `FaultScenarios.kt`, `HarnessConfig.kt`, `RequestLog.kt`;
  `core-engine/src/test/.../EngineTestKit.kt`;
  `app/.../DownloadService.kt`.
- RFC 9110 §10.2.3 (`Retry-After` — delay-seconds or HTTP-date, a
  floor on the wait): https://http.dev/retry-after and
  https://developers.google.com/crawling/docs/crawlers-fetchers/reduce-crawl-rate
  (both retrieved 2026-11-27; the field is "how long the user agent
  ought to wait before making a follow-up request").
- Kotlin coroutines cancellation (`delay()` throws
  `CancellationException` when the job is cancelled; cancellation is
  cooperative): https://kotlinlang.org/docs/reference/coroutines/cancellation-and-timeouts.html
  (retrieved 2026-11-27).
- Room migrations (version bump + `Migration` with `ALTER TABLE …
  ADD COLUMN … DEFAULT …`, registered via `addMigrations()`;
  `fallbackToDestructiveMigration` deletes all data):
  https://infinum.com/handbook/android/common-android/room-migrations
  and https://dev.to/myougatheaxo/room-database-migrations-changing-your-schema-without-losing-user-data-54ha
  (retrieved 2026-11-27).
- OkHttp RST surfacing: no separate source needed — the decision
  rests on the project's own harness (`reset-connection`,
  SO_LINGER 0) and the `IOException` type the engine already
  matches; the message heuristic is flagged as such in Decision 3
  and unit-tested with synthetic exceptions.

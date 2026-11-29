# Contract: Retry + Backoff + Link Expiry (Phase 2.4)

**Feature**: `007-phase-2-4-retry-backoff-link-expiry` | **Date**: 2026-11-27
**Spec**: `../spec.md` | **Plan**: `../plan.md` | **Research**: `../research.md`
**Data model**: `../data-model.md`

This is the engine contract the Implement stage builds against and the
Analyze gate checks. Nothing in this file is a suggestion: the numbers,
the outcomes, and the forbidden paths are the spec's.

## §1. Taxonomy and backoff (carried forward, unchanged)

| Class | Members |
|---|---|
| Retryable | Timeouts, resets, 408, 429, 5xx except 507 |
| Never-retry | 400, 401, 403, 404, 405, 410, 413, 415, 422, 451, 507 — with 403 re-read through §2, never the static list alone |
| Local disk-full (ENOSPC) | **Not** a taxonomy class: pauses with `OUT_OF_SPACE` |
| Server 507 | Never-retry → FAILED `SERVER_STORAGE_FULL` |

- Exponential backoff: 2 s, doubling per attempt, capped at 60 s,
  ±25% jitter. Jitter applies to exponential backoff **only**.
- `Retry-After` honoured on 429 and 503, capped at 300 s. The wait is
  **at least** the requested interval; jitter may only extend it, never
  shorten it. Unparseable `Retry-After` is treated as absent (standard
  backoff governs, never a crash, never an infinite wait).
- At most **5** retry attempts per failure episode, per segment.
  A stall re-queue counts as one attempt. Host-limit evidence (§2)
  consumes **no** attempt.
- No retry without a delay. A tight retry loop is impossible by
  construction: every retry path passes through a recorded delay
  (`delayMs`), and the harness request log must show the delay before
  every re-request.

## §2. The 403 evidence rule (G-09)

A 403/429/RST on a **new** connection is classified by evidence, at
the moment of failure, by `ErrorClassifier.classifyWithEvidence`:

| Evidence | Classification | Consequence |
|---|---|---|
| At least one sibling worker to the same host received ≥1 byte since the failing attempt began (`sibling.lastByteAtMs > attemptBeganMs`) | `HOST_LIMIT` | Not an error. No retry attempt consumed. Segment returns to the planner at its durable offset (state PENDING). No replacement connection to that host while siblings run. `HostLimitEvidence` event emitted (host, signal, timestamp). Per-run cap set (§5). |
| First request (probe or first worker) returns 403/410 | `AUTH_EXPIRED` | §3 refresh flow. No retry episode. (403/410 only: a first-request 429 or RST is `RETRYABLE`, see the row below.) |
| 403/410 on all connections (no sibling transferring) | `AUTH_EXPIRED` | §3 refresh flow. No retry episode. (403/410 only: a 429 or RST with no sibling transferring is `RETRYABLE`, see the row below.) |
| 403/410 with no siblings at all (single worker / single-stream) | `AUTH_EXPIRED` | §3 refresh flow. |
| 429 or RST with no sibling transferring (first request, single worker, or all siblings idle/in backoff) | `RETRYABLE` | Normal retryable backoff per §1 (FR-001): a retry episode is started, no refresh flow. If the 429 carries `Retry-After`, the host-wide wait in §5 (FR-013) also applies. |

- Signal names: `FORBIDDEN_403`, `RATE_LIMITED_429`,
  `CONNECTION_RESET`. RST is detected by message heuristic
  (`ErrorClassifier.isReset`, "connection reset", case-insensitive).
- Sibling in backoff or stalled (no bytes for >20 s) does not count:
  the `> attemptBeganMs` test excludes both automatically.
- Same-millisecond ties fail safe toward `AUTH_EXPIRED`.
- A 410 is always `AUTH_EXPIRED` (link expired), never `HOST_LIMIT`.
- The `AUTH_EXPIRED` rows above are scoped to 403/410 only. A 429 or
  RST never takes the refresh path for lack of a transferring
  sibling: with no sibling transferring it is `RETRYABLE` (normal
  backoff, §1), not `REFRESHING_LINK` — routing it to refresh would
  contradict FR-001 (429/resets are retryable) and FR-013 (429
  `Retry-After`).

## §3. Link refresh — exactly one contract (G-10)

```kotlin
interface LinkRefresher {
    suspend fun refresh(download: DownloadEntity): RefreshedLink?
}

data class RefreshedLink(
    val url: String,
    val fileName: String?,
    val totalBytes: Long?,
    val etag: String?,
)
```

- Defined in `:core-engine`, injected from outside (Hilt
  `Optional<LinkRefresher>`, null in production in this phase).
  The engine never knows the implementor. Browser (4.4) and
  extractor (5.5) are implementors; no production implementor ships
  here; the contract is proven by a harness test double.
- **No second refresh path may be built.** No silent background
  WebView refresh — in this phase or any later phase.
- Flow: `RUNNING → REFRESHING_LINK` (row persisted,
  `errorReason = LINK_EXPIRED`, `DownloadEvent.LinkExpired` emitted
  with referrer / file name / total size / ETag) → worker job ends
  (run slot released) → engine-scope await calls `refresh(row)` →
  - fresh link, validators match → re-probe the fresh URL, resume
    from the durable offset, zero bytes re-downloaded,
    `LinkRefreshed(newUrl, resumedFromOffsetBytes)` emitted,
    `REFRESHING_LINK → RUNNING`;
  - fresh link, any supplied validator differs → discard the
    `.part`, restart from zero with reason
    `REFRESHED_FILE_CHANGED`, never splice,
    `LinkRefreshed(newUrl, 0)` emitted;
  - fresh link, but the re-probe / first use answers 403/410 →
    FAILED `LINK_EXPIRED`. The refresher is **not** called again;
  - `refresh` returns null, or no implementor is registered →
    FAILED `LINK_EXPIRED` immediately. Never retries the dead URL,
    never waits forever for an implementor that does not exist;
  - user cancels while waiting → CANCELLED, no partial publish,
    the await is cancelled (the implementor's suspension must be
    cancellable — it must not swallow `CancellationException`);
  - process death → row stays `REFRESHING_LINK`; on restart the
    refresh wait is re-entered and the expiry notification is
    re-posted once. **No fixed timeout while the app is alive.**
- Refresh is user-assisted, never silent: the engine emits the
  event; `:app` posts the notification ("Link expired — tap to
  refresh", channel `neodm_link_expired`, `IMPORTANCE_HIGH`); the
  tap carries the stored referrer URL for the Phase 4.4 handler.
  A refreshed link for an already-cancelled download is discarded.
- The refreshed link inherits the validator-safe resume rules
  (200-to-ranged discards the partial file; 416 handled, never a
  loop; no strong validator means resume is unsafe).

## §4. Queue-level re-try

- When a retryable episode is exhausted (5 attempts), the download
  does **not** fail yet: it is re-queued at the end of its queue
  with `nextRetryAt = now + 30_000 ms` (minimum), `retryCount`
  reset to 0 (fresh episode), `queueRetryCount + 1`,
  `errorReason` kept, status `QUEUED`. A delayed restart (engine
  scope, injected `delayMs`) calls `startWorker` after
  `nextRetryAt` only if the row is still QUEUED with that same
  `nextRetryAt`. Other queued downloads start during the wait.
- After **3** queue-level re-tries the download goes FAILED with the
  recorded reason and stops cycling — counting rule, exact: re-queue
  while `queueRetryCount < 3`; on an episode exhaustion with
  `queueRetryCount == 3` (the 4th episode exhaustion overall) the
  download goes FAILED. `queueRetryCount` is persisted
  (schema v2) and resets on success or on a manual retry (fresh
  `enqueue`). A user `resume()` on a QUEUED re-try row bypasses the
  wait but does not reset `queueRetryCount`.
- Episode exhaustion is a distinct outcome
  (`EpisodeExhausted(reason)`) from never-retry `Terminal(reason)`.
  The supervisor awaits all live workers before acting on either
  (no fail-fast, siblings not cut off mid-attempt). Exhaustion of
  the **initial enqueue probe** still fails the download; exhaustion
  of a resume re-probe goes to the queue end (spec FR-011 carve-out).
- A user pause cancels any in-flight backoff: status PAUSED,
  the interrupted episode's `retryCount` is discarded (reset to 0),
  resume starts a fresh episode.

## §5. Host-wide `Retry-After` and the per-run host-limit cap

- `HostWaitRegistry` (in-memory, `:core-engine`):
  `record(host, waitMs)` stores `max(existing, now + waitMs)`;
  consulted before **every** new request to that host (enqueue
  probe, resume re-probe, segment attempt, slice fetch,
  single-stream attempt). In-flight requests are never cancelled.
  Host key: lower-cased URL host.
- Per-run host-limit cap (in-memory, supervisor-local): when a
  `HOST_LIMIT` signal fires, `observedHostLimit` = live
  transferring workers at that moment; the launch gate becomes
  `liveWorkers >= min(plannedCap, observedHostLimit ?: plannedCap)`.
  The cap dies with the run. It is **not** Phase 2.6: no table is
  written, no limit is learned across downloads, no starting
  connection count is adapted. Spec FR-005 explicitly adopts this
  cap as a 2.4 mechanism.
- A segment in retry backoff is never a steal candidate; a split
  never resets a retry budget (the thief inherits the victim's
  attempt count).

## §6. Visibility (FR-014)

- Persisted on the Room row at every step: `retryCount`,
  `queueRetryCount`, `nextRetryAt`, `errorReason`. Status shows only
  what the engine reports (`RETRY_WAIT`, `REFRESHING_LINK`, never a
  guessed stage).
- Emitted on the existing `DownloadEvent` channel: `RetryScheduled`,
  `EpisodeExhausted`, `LinkExpired`, `LinkRefreshed`,
  `HostLimitEvidence` (payloads in `../data-model.md` §5).

## §7. Single-stream (STREAM) downloads

§1–§6 apply unchanged: a single-stream failure retries from its
durable offset after re-probe; an expired single-stream link follows
the same `REFRESHING_LINK` flow. With one worker there can be no
"new connection while old runs" signal, so a 403 on that worker is
`AUTH_EXPIRED`.

## §8. Forbidden

The speed limiter (2.5), per-host learned-limits table and settling
logic (2.6), `WAITING_NETWORK` and network callbacks (2.11),
Supervisor / Doctor / heal ladder (2.12), the multi-queue system
(Phase 3.x), the browser or extractor `LinkRefresher` implementors
(4.4/5.5), any silent background WebView refresh. The harness must
cover: 429, 503, connection drop, expired-link, host-limit 403,
all-connections 403 — each with its expected behaviour.

# Contract Delta: Engine 2.1 (changes to Phase 1 contracts)

**Feature**: `004-phase-2-1-segment-planner-parallel-workers` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Research**: `research.md` (§ Decisions 3, 5–7, 11, 13)
**Base contracts**: `specs/003-phase-1-engine-vertical-slice/contracts/
download-engine.md`, `probe.md`, `health.md` — all still in force except
where this delta says otherwise.

## 1. `EnqueueRequest` — one optional field

```kotlin
data class EnqueueRequest(
    val url: String,
    val fileNameOverride: String? = null,
    val expectedHash: String? = null,
    /** Requested connections per file; null = policy default (8 / LOW 4).
     *  The effective count is min(requested, ceiling) per ConnectionPolicy;
     *  debug/test trigger only in this phase. */
    val requestedConnections: Int? = null,
)
```

All existing call sites keep working (new field defaults to `null`).

## 2. `DownloadEngine` interface — unchanged

`enqueue / pause / resume / cancel / observe / observeAll` signatures do
not change. `DownloadEvent.Progress.downloadedBytes` is now the sum of
segment progress (same shape, same meaning). No new event types in 2.1.
**Progress conflation:** progress events are emitted at most at the
checkpoint cadence (LOW 3 s / MID 2 s / HIGH 1 s, FR-022) — never per
buffer write (task T032a).

## 3. `DownloadRepository` — one new method, one delegate

```kotlin
/**
 * One batched checkpoint: every listed segment's downloadedBytes plus
 * downloads.downloadedBytes (= sum of ALL segments' downloadedBytes,
 * read inside the same transaction) and updatedAt.
 * Callers must have fsynced before calling (FR-021).
 */
suspend fun checkpointSegments(
    downloadId: Long,
    checkpoints: Map</* segmentId */ Long, /* downloadedBytes */ Long>,
    now: Long,
)
```

The existing `checkpoint(downloadId, segmentId, downloadedBytes, now)`
becomes a thin delegate to `checkpointSegments` with a singleton map
(STREAM mode = the 1-segment case). No other repository method changes.
`RoomDownloadRepository` implements `checkpointSegments` with a single
`db.withTransaction { … }`.

## 4. `DownloadHttpClient` — sizing only, behaviour unchanged

```kotlin
fun create(): OkHttpClient // as Phase 1, plus:
    .dispatcher(Dispatcher().apply { maxRequests = 512; maxRequestsPerHost = 128 })
    .connectionPool(ConnectionPool(128, 5, TimeUnit.MINUTES))
```

`protocols = [HTTP_1_1]`, `retryOnConnectionFailure = false`,
`followRedirects = false`, `readTimeout = 0` — all unchanged.
`createProbeClient()` unchanged. **Honest note (research Decision 3)**:
the Dispatcher limits gate only async `enqueue()` calls; this engine
uses synchronous `execute()`, so the real concurrency bound is the
segment-worker count (Decision 5/6 in the plan). The numbers are set
because FR-014 mandates them, not because they throttle sync calls.

## 5. Worker model (internal to `:core-engine`, no public interface change)

- One supervisor `Job` per download in the existing `workers` map
  (register-before-launch preserved). The supervisor launches all N
  segment workers and awaits all of them before failing the download
  on a terminal failure — no fail-fast cancellation of siblings
  (FR-024, SC-003a determinism).
- One `SegmentHandle` per segment in a new
  `ConcurrentHashMap<SegmentKey(downloadId, segmentIndex), SegmentHandle>`
  (register-before-launch per segment, `remove(key, handle)`).
- `SegmentHandle`: `job`, `currentCall: AtomicReference<Call?>`,
  `lastByteAtMs`, in-memory `attempts` counter.
- Segment workers run on an injected `workerDispatcher` (dedicated
  cached pool, `neodm-worker` threads) — **not** `Dispatchers.IO`
  (64-thread ceiling would halve a 128-worker download).
- One shared `SegmentWriter`/`FileChannel` per download; workers write
  only inside their own range (positional writes are thread-safe per
  the `FileChannel` contract).
- One `StallWatchdog` per segment worker (20 s default, injectable
  threshold as in Phase 1).

## 6. `Recovery` — per-segment trust rule

```
trustedBytes(segment) = min(segment.downloadedBytes,
                            max(0, file.length() - segment.startByte))
                        clamped to segment length
```

Missing `.part` ⇒ 0 for every segment. RUNNING → PAUSED and the
VERIFYING/PUBLISHING publish-recovery rules are unchanged; the clamp
now iterates all segments and recomputes the download total as their sum.

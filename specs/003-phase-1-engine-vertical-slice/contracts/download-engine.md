# Contract: `DownloadEngine` (`:core-engine` public surface)

**Feature**: `003-phase-1-engine-vertical-slice` | **Spec**: FR-015, FR-016,
FR-021–FR-028, FR-031–FR-038 | **Data model**: `../data-model.md`

The engine never knows UI (constitution V). It exposes exactly this
surface; everything else is internal. No UI class, no Compose, no
`Context` for business logic (a `Context` reaches the engine only
through the `ExecutionHost` / storage collaborators injected by `:app`).

## Interface (Kotlin, `:core-engine`)

```kotlin
interface DownloadEngine {
    /** Probe + insert the row (QUEUED → PROBING → QUEUED-with-probe, or FAILED). */
    suspend fun enqueue(request: EnqueueRequest): Long // download id

    suspend fun pause(id: Long)
    suspend fun resume(id: Long)
    suspend fun cancel(id: Long)

    /** Live events for one download (progress, state, errors). */
    fun observe(id: Long): Flow<DownloadEvent>

    /** Summaries for every download, newest first (debug list later; Phase 3 UI). */
    fun observeAll(): Flow<List<DownloadSummary>>
}
```

## Types

```kotlin
data class EnqueueRequest(
    val url: String,
    val fileNameOverride: String? = null,   // null in Phase 1 (no add-dialog yet)
    val expectedHash: String? = null,       // 64-char lowercase hex SHA-256, validated
)

sealed interface DownloadEvent {
    data class StateChanged(val status: DownloadStatus, val reason: String? = null) : DownloadEvent
    data class Progress(val downloadedBytes: Long, val totalBytes: Long?, val bytesPerSecond: Long) : DownloadEvent
    // totalBytes == null → UI shows bytes only, never a fabricated percentage (spec edge case)
    data class Completed(val publishedUri: String, val sha256: String) : DownloadEvent
    data class Failed(val reason: String) : DownloadEvent
}

data class DownloadSummary(
    val id: Long, val fileName: String, val status: DownloadStatus,
    val downloadedBytes: Long, val totalBytes: Long?,
)
```

`DownloadStatus` is the enum from `data-model.md` (all 14 states,
dormant ones included).

## Behavioural contract (what callers may rely on)

1. `enqueue` runs the probe first; a failed probe (trap, too many
   redirects, TLS error) creates **no** RUNNING download — the row is
   FAILED with the probe's reason, or no row at all if the URL itself
   is malformed (invalid URL → `IllegalArgumentException` before any
   I/O).
2. `pause` is durable: it returns only after the offset is fsynced
   and the Room checkpoint is committed (FR-024). Pausing a download
   that is not RUNNING is a no-op (not an error).
3. `resume` re-probes and compares validators before any byte is
   written; on mismatch it restarts from zero with reason
   `FILE_CHANGED` (FR-025/FR-030). `resume` on a COMPLETED/FAILED/
   CANCELLED row is a no-op (FAILED re-enqueues only via a fresh
   `enqueue` — see the state table).
4. `cancel` stops the worker, deletes the `.part`, and deletes any
   pending MediaStore entry; the row becomes CANCELLED (cancel means
   gone — no history row is kept beyond the CANCELLED row itself).
5. Events are conflated: progress is emitted at most at the
   checkpoint cadence (LOW 3 s / MID 2 s / HIGH 1–2 s) plus on state
   changes — the engine never floods observers per buffer write
   (architecture.md §6 rule 3).
6. The engine never calls the browser, the extractor, or any network
   code outside `:core-network` (architecture test enforces the
   boundary).

## Injected contracts (interfaces only in Phase 1)

```kotlin
/** Expired-link refresh. NO implementor is wired in Phase 1 (FR-046). */
interface LinkRefresher {
    /** Returns a fresh URL for the download, or null when refresh is impossible. */
    suspend fun refresh(downloadId: Long): String?
}

/** Execution host (UIDT / FGS / WorkManager). Phase 1 binds the dataSync FGS only. */
interface ExecutionHost {
    fun start()
    fun stop()
}
```

`LinkRefresher` is injected as a **nullable** dependency; when null,
a 410/expired link fails with `LINK_EXPIRED` instead of refreshing.
The engine must compile and run with it absent — a test asserts the
engine works with a null refresher.

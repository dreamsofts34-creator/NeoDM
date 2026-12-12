package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import com.dreamsofts.neodm.data.CategoryRepository
import com.dreamsofts.neodm.data.DataStoreEngineSettings
import com.dreamsofts.neodm.data.DatabaseHealth
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.data.HashIndexDao
import com.dreamsofts.neodm.data.HashIndexEntity
import com.dreamsofts.neodm.data.HlsAesKeyStore
import com.dreamsofts.neodm.data.NeoDMDatabase
import com.dreamsofts.neodm.data.PlaylistSegmentDao
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.PublishState
import com.dreamsofts.neodm.data.QueueEntity
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.network.ContentDisposition
import com.dreamsofts.neodm.network.FileNameSanitizer
import com.dreamsofts.neodm.network.FtpProbeClient
import com.dreamsofts.neodm.network.OkHttpProbeClient
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.network.ProxyClientFactory
import com.dreamsofts.neodm.network.ProxyConfig
import com.dreamsofts.neodm.network.ProxyKind
import com.dreamsofts.neodm.network.ProxyUnsupportedException
import com.dreamsofts.neodm.network.SpeedLimiter
import com.dreamsofts.neodm.network.ThrottledSource
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.BrowserUserAgentProvider
import com.dreamsofts.neodm.runtime.DefaultPresenceProvider
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceSignals
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.Doctor
import com.dreamsofts.neodm.runtime.DoctorHealth
import com.dreamsofts.neodm.runtime.DoctorRebuildOutcome
import com.dreamsofts.neodm.runtime.DoctorReconcileOutcome
import com.dreamsofts.neodm.runtime.FaultHooks
import com.dreamsofts.neodm.runtime.HealLog
import com.dreamsofts.neodm.runtime.Health
import com.dreamsofts.neodm.runtime.HealthBus
import com.dreamsofts.neodm.runtime.HealthReport
import com.dreamsofts.neodm.runtime.JournalSnapshot
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.PresenceProvider
import com.dreamsofts.neodm.runtime.PressureReactor
import com.dreamsofts.neodm.runtime.ThermalStatus
import com.dreamsofts.neodm.runtime.QueueCapStore
import com.dreamsofts.neodm.runtime.RestUnsupportedException
import com.dreamsofts.neodm.runtime.SnapshotDownload
import com.dreamsofts.neodm.runtime.SnapshotSegment
import com.dreamsofts.neodm.runtime.TransportConnection
import com.dreamsofts.neodm.runtime.TransportRange
import com.dreamsofts.neodm.runtime.TransportValidators
import com.dreamsofts.neodm.runtime.readCappedBytes
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okio.BufferedSource
import okio.Source
import okio.buffer
import okio.source

private val workerThreadCounter = AtomicLong(0)

/**
 * Dedicated segment-worker dispatcher (research Decision 6, FR-014).
 *
 * Phase 2.13 (contracts §9.3, research Decision 2.13-2): a FIXED pool
 * bounded by the tier knob (`profile.maxConcurrentWorkers` — LOW 32 /
 * MID 96 / HIGH 128), replacing the old unbounded cached pool. The
 * bound is what keeps a many-download burst from exploding the thread
 * count on a low-end device; HIGH's 128 keeps the 2.1 SC-003
 * 128-connection proof intact. Threads are named `neodm-worker-*`
 * (the T056 peak-thread sampler counts that prefix) and daemon, so a
 * test JVM exits without an explicit shutdown. Production provides one
 * `@Singleton` instance via [di.EngineModule]; tests own one per kit.
 */
internal fun newWorkerDispatcher(
    profile: DeviceProfile = DeviceProfile(DeviceTier.MID, 2_000),
): CoroutineDispatcher =
    Executors.newFixedThreadPool(profile.maxConcurrentWorkers) { runnable ->
        Thread(runnable, "neodm-worker-${workerThreadCounter.incrementAndGet()}").apply {
            isDaemon = true
        }
    }.asCoroutineDispatcher()

/**
 * Phase 3.14 (T103): the WAITING_NETWORK re-check delay — the 2.4
 * backoff plus a deterministic per-download stagger (0–4 s by row
 * id), so twenty rows parked for the same reason do not all re-check
 * in the same second when the network returns.
 */
/**
 * Phase 2.11 resume delay (FR-1102, contracts §7.3): the 2.4 backoff
 * numbers, reused unchanged (2 s doubling, 60 s cap, ±25% jitter).
 * The resumes are staggered BY that jitter — each download draws its
 * own jitter, never a thundering herd.
 *
 * Gate fix 2026-11-28: the old form added an `(id % 5) * 1_000` stagger
 * (0–4 s) on top of the backoff. That invented a new timing number the
 * spec forbids ("no new numbers are invented for it", research line 54)
 * and pushed real delays to 2.5–6.5 s for ids 1–4 — outside the
 * specced 1.5–2.5 s window the NetworkPolicy tests assert. Removed;
 * the jitter alone staggers.
 */
internal fun resumeDelayMs(attempt: Int, random: () -> Double = Math::random): Long =
    ErrorClassifier.backoffMs(attempt, random)

/** At most this many error-body bytes are read for the diagnostic prefix. */
private const val ERROR_BODY_PREFIX_MAX_BYTES: Int = 512

/**
 * Reads at most [ERROR_BODY_PREFIX_MAX_BYTES] bytes of an error
 * body and sanitizes it to printable text (CI-fix-31, FR-004 gate
 * fix: the harness `connection-limit` scenario — and any real host
 * that reports its limit this way — names the refusal in the body,
 * so the literal `connection_limit` code in this prefix is host-limit
 * evidence for the 403 branches). Any read failure means "no
 * signal" — never a failure of its own. The body stream is consumed
 * by this call: error attempts end here, so the bytes are never read
 * again — except the 403 branches, which share this one prefix for
 * both the signal and the diagnostic.
 *
 * CI-fix-33 (run-7 crash): the old body called
 * `InputStream.readNBytes(512)` — a Java 11 / Android API 33+ API
 * that does not exist at runtime on API 29–32, so the emulator
 * (API 29) and the owner's phone (API 29–31) crashed with
 * `NoSuchMethodError` on ANY error response, 3× in run 7. The old
 * `catch (Exception)` guard could not catch it (`Error`, not
 * `Exception`). The read now goes through [readCappedBytes] — a
 * manual `read(byte[], int, int)` loop, API level 1 — and this
 * function catches [Throwable], so no failure of the read, the
 * UTF-8 conversion, or the sanitising can ever escape. `internal`
 * (not private) so [CiFix33Test] can prove the guard directly.
 */
internal fun readErrorBodyPrefixFrom(stream: java.io.InputStream): String {
    return try {
        val bytes = readCappedBytes(stream, ERROR_BODY_PREFIX_MAX_BYTES)
        String(bytes, Charsets.UTF_8)
            .map { ch -> if (ch.code in 32..126 || ch == '\n' || ch == '\t') ch else ' ' }
            .joinToString("")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(300)
    } catch (_: Throwable) {
        ""
    }
}

/**
 * Segmented download worker (T030–T032, contracts/engine-2.1-delta.md).
 *
 * The supervisor ([runWorker]) owns one [WorkerHandle] per download and
 * fans out over the [SegmentPlanner] table: one segment worker per
 * segment on the dedicated [workerDispatcher] pool, each issuing
 * `Range: bytes=<start>-<stored endByte>` (the stored endByte is
 * INCLUSIVE) and writing at absolute offsets into the shared `.part`
 * through one [SegmentWriter] per download (positional writes are
 * thread-safe). A finished-early worker steals half of the largest
 * remaining segment (Phase 2.2 work-stealing): the supervisor clips the
 * victim at the split point, records the split in one Room transaction,
 * and launches the thief on the freed slot. B19 (CP-ENG-5, P2-ENG-5):
 * on a terminal failure the supervisor stops the siblings at once
 * (checkpoint, cancel calls, cancel jobs) instead of awaiting the
 * slowest transfer — but it still awaits every live worker's
 * [SegmentOutcome.Aborted] before returning the failure, so the
 * first-wins failure reason stays deterministic (FR-024, SC-003a
 * determinism). LinkExpired / Paused / Cancelled still await all live
 * workers with no fail-fast stop.
 *
 * The Phase 1 single-stream path ([runSingleStream]) is unchanged for
 * `STREAM` downloads (no range support, sub-2 MiB, unknown length).
 * The Phase 1 launch-then-register race fix is preserved: the
 * supervisor handle is registered via atomic `putIfAbsent` before
 * launch, and every segment handle the same way
 * (`segmentHandles.putIfAbsent`, handle passed as a parameter,
 * `remove(key, handle)` semantics).
 *
 * Resume (T031/FR-026): the supervisor re-probes once per run when
 * durable bytes exist; a segment worker resumes from its durable
 * offset (`start = startByte + downloadedBytes`), sends `If-Range`
 * with the stored strong ETag (or Last-Modified fallback), and on a
 * 200 discards only that segment's partials, re-probes, and — when
 * the validators match — slice-consumes the plain GET body into the
 * segment's range. A validator mismatch restarts the WHOLE download
 * (never splice); 416 resets the segment to zero and re-requests,
 * bounded to 2 restarts.
 *
 * Progress events are conflated to the checkpoint cadence (LOW 3 s /
 * MID 2 s / HIGH 1 s) via a shared per-download emitter with a
 * `Mutex.tryLock` skip — never per buffer write, never per worker.
 */
class EngineImpl(
    private val repository: DownloadRepository,
    private val probeClient: ProbeClient,
    private val downloadClient: Call.Factory,
    private val partDir: File,
    private val deviceProfile: DeviceProfile,
    private val healthBus: HealthBus,
    private val healLog: HealLog,
    private val spacePreflight: SpacePreflight,
    private val publisher: Publisher,
    private val recovery: Recovery,
    private val linkRefresher: LinkRefresher?,
    private val executionHost: ExecutionHost?,
    private val faultHooks: FaultHooks?,
    private val scope: CoroutineScope,
    /** Injectable delay (tests record it instead of waiting). Defaults to real `delay`. */
    private val delayMs: suspend (Long) -> Unit = { delay(it) },
    /**
     * Stall-watchdog silence threshold (FR-033: 20 s in production).
     * Injectable for the same reason as [delayMs]: the watchdog runs on
     * real time, so with the 20 s default a stalled attempt costs a real
     * 20 s and the full retry sequence can exceed a test's 60 s window
     * even though the engine is recovering correctly. Tests pass a short
     * threshold (2 s); production keeps the default.
     */
    private val stallWatchdogThresholdMs: Long = StallWatchdog.DEFAULT_THRESHOLD_MS,
    /**
     * B-1 (phone verdict #3, 2026-12-04): bound on the link-refresh
     * await ([launchRefreshAwait]). Production default is
     * [DEFAULT_REFRESH_TIMEOUT_MS]; tests pass a short value so the
     * honest-failure leg runs in seconds instead of minutes.
     */
    private val refreshTimeoutMs: Long = DEFAULT_REFRESH_TIMEOUT_MS,
    /**
     * Phase 2.2 test seam (research Decision 11): dynamic re-splitting
     * (work stealing) is always on in production. Tests pass `false` for
     * the single-split baseline (SC-001). Never read from Settings, never
     * exposed in UI, never flipped in production code. `internal` (not
     * private) so tests can assert the default-on seam (FR-002/FR-017).
     */
    internal val resplittingEnabled: Boolean = true,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val random: () -> Double = Math::random,
    /**
     * Phase 2.3 test seam (contract §9.1, FR-017): the no-fsync variant.
     * When false, `SegmentWriter.force()` is a no-op while the engine
     * still commits — the exact commit-without-force path, used only to
     * prove the ordering rule matters (SC-008). Constructor-only, default
     * on, never read from Settings, never exposed in UI, never flipped in
     * production code. `internal` (not private) so tests can assert the
     * default-on seam, like [resplittingEnabled].
     */
    internal val fsyncEnabled: Boolean = true,
    /**
     * Phase 2.3 test seam (contract §9.2, research Decision 13): the
     * bytes-since-checkpoint threshold (spec value 4 MiB). The SC-007
     * suppressed run sets it to `Long.MAX_VALUE` together with
     * `checkpointIntervalMs = Long.MAX_VALUE` on the test `DeviceProfile`.
     */
    private val checkpointBytesThreshold: Long = CHECKPOINT_BYTES,
    /**
     * Phase 8.1 (FR-804–FR-807): the checkpoint coordinator's tuning —
     * which optimisation candidates are on. Production uses the default
     * (all three on); the gate A/B toggles individual flags to measure
     * one candidate alone. Constructor-only, never read from Settings,
     * never exposed in UI, never flipped in production code.
     */
    private val checkpointTuning: CheckpointTuning = CheckpointTuning.DEFAULT,
    private val writerFactory: (File) -> SegmentWriter = { SegmentWriter(it, fsyncEnabled) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** DataStore toggle for the 128-connection ceiling (FR-020); null in unit tests that do not set it. */
    private val engineSettings: EngineSettings? = null,
    /**
     * Spec 025 Batch F (UX-28): the stored HLS AES keys (the user
     * supplied them for streams whose key URI cannot be fetched).
     * Null in unit tests that do not set it — the network fetch is
     * the only path then.
     */
    private val hlsAesKeyStore: HlsAesKeyStore? = null,
    /**
     * Dedicated segment-worker dispatcher (FR-014): one bounded pool for
     * the whole app (Phase 2.13: fixed size from the tier knob, never
     * the old unbounded cached pool). Defaults to a fresh pool per
     * engine; production provides one `@Singleton` instance via
     * [di.EngineModule].
     */
    private val workerDispatcher: CoroutineDispatcher = newWorkerDispatcher(deviceProfile),
    /**
     * Phase 2.3 (contract §7.3): the database health check, run in
     * `ready` before `reconcile()`. Production wires the real
     * `DatabaseHealthGate` here via [di.EngineModule]; null (the default)
     * skips the gate — unit tests that do not construct a Room database.
     */
    private val healthCheck: (suspend () -> DatabaseHealth)? = null,
    /**
     * Phase 2.5 (contracts §1.9): user-presence source for the
     * full-speed-when-away bypass. Null = no provider registered:
     * presence defaults to present (caps apply — the safe default).
     * Production passes the app's `AppPresenceProvider` via
     * [di.EngineModule].
     */
    private val presenceProvider: PresenceProvider? = null,
    /**
     * Phase 2.5 (contracts §1.1): the speed limiter (one global bucket
     * + one per-download bucket per running download). Tests pass a
     * prebuilt limiter; production lets the engine build one from
     * [presenceProvider] and the live full-speed-when-away toggle.
     */
    private val speedLimiter: SpeedLimiter? = null,
    /**
     * Phase 2.6 (contracts §2): per-host learned limits — the read/write
     * side of the one `host_history` table. Null = no learning (tests
     * that do not construct one, and any engine built before 2.6):
     * the launch gate, evidence consumer, and completion consumer all
     * no-op. Tests pass a prebuilt [HostHistory] over an in-memory DAO;
     * production wires the Room-backed one via [di.EngineModule].
     */
    private val hostHistory: HostHistory? = null,
    /**
     * Phase 2.9 (FR-901, contracts §5): the non-HTTP transports
     * (FTP/FTPS adapters). HTTP is never in this list — the engine
     * builds its [HttpTransport] from [downloadClient] itself — so an
     * engine built without FTP wiring behaves exactly as before.
     * Tests pass prebuilt adapters; production wires them via
     * [di.EngineModule].
     */
    private val transports: List<Transport> = emptyList(),
    /**
     * Phase 2.9 (US-9.1): the FTP/FTPS probe. Null = no FTP probe
     * wired (engines built before 2.9): an `ftp(s)://` URL falls
     * through to the HTTP probe, which fails it exactly as before.
     * Production wires the Commons Net probe via [di.EngineModule].
     */
    private val ftpProbeClient: FtpProbeClient? = null,
    /**
     * Phase 2.10 (FR-1001–FR-1006, contracts §6): the proxy factory
     * — builds per-download proxied clients (HTTP/SOCKS) and
     * per-download FTP transports/probes from the live proxy config.
     * Null = no proxy support (engines built before 2.10): the engine
     * behaves exactly as before, using the injected [transports] and
     * the singleton [httpTransport]. Production wires the factory via
     * [di.EngineModule]; tests pass one built from the kit's base
     * clients. A null factory with a proxy configured in settings is
     * impossible in production — the factory is always wired there —
     * so a proxy can never be silently ignored for lack of a factory.
     */
    private val proxyClientFactory: ProxyClientFactory? = null,
    /**
     * Phase 2.11 (contracts §7, FR-1101–FR-1109): the connectivity
     * source for the network policy — the `WAITING_NETWORK` entry/exit
     * rules, the Wi-Fi-only / metered evaluations, and the captive-
     * portal detection all read it. Null = no policy wired (engines
     * built before 2.11, and tests that do not construct one): every
     * network is allowed and the engine behaves exactly as before.
     * Production wires the `ConnectivityManager` implementation via
     * [di.EngineModule]; tests pass a [FakeNetworkPolicy].
     */
    private val networkPolicy: NetworkPolicy? = null,
    /**
     * Phase 2.12 (T084, contracts §8.3): the mirror hook for the stall
     * ladder. Null = no implementor in this phase: the ladder skips
     * the step with a HealLog entry, never faked as a recovery.
     * Tests pass a fake to prove the hook's wiring; production passes
     * null until a phase adds mirrors.
     */
    private val mirrorProvider: MirrorProvider? = null,
    /**
     * Phase 3.14 (T097/T100): the 3.6 credential store, for resolving
     * header values (Cookie, site Basic auth) from their aliases.
     * Null = no store wired (engines built before 3.6): credential
     * headers are skipped, never faked.
     */
    private val credentialStore: CredentialStore? = null,
    /**
     * Phase 3.14 (T097): the per-site rule source, by host. Null = no
     * rules wired: the row's own Referer/User-Agent still apply.
     */
    private val siteRuleProvider: HeaderProfiles.SiteRuleProvider? = null,
    /**
     * CI-fix-30 (F09): the browser's User-Agent, consulted only when
     * neither the row nor its site rule carries one — a probe or
     * transfer request must never go out with no User-Agent to a
     * host that 403s UA-less clients (curl-verified 2026-12-03).
     * Null = no provider wired (unit tests): the old behaviour holds
     * (no UA sent when the row and rule have none).
     */
    private val browserUserAgentProvider: BrowserUserAgentProvider? = null,
    /**
     * Phase 3.5 (T044, contracts §5.4): the queue data-cap store — the
     * read side of the `queues` cap columns. Null = no cap support
     * wired (engines built before 3.5, and tests that do not construct
     * one): the cap path no-ops and no download ever parks for a
     * limit. The write side is the checkpoint transaction itself
     * (core-data `checkpointSegmentsTx`), never this engine.
     */
    private val queueCapStore: QueueCapStore? = null,
    /**
     * Phase 2.12 (T086/T087, contracts §8.4–§8.5): the startup
     * Doctor, injected by tests that drive it with fake steps. Null
     * in production construction — [di.EngineModule] passes the
     * journal snapshot + database instead, and the engine builds the
     * Doctor itself in [ready] from those pieces (the Doctor's
     * reconcile step must close over this engine's `recovery` +
     * event emission, which do not exist yet at construction time).
     * Null in tests that do not construct one: the legacy inline
     * health-gate + reconcile path runs exactly as before.
     */
    private val doctor: Doctor? = null,
    /**
     * Phase 2.12 (T087): the journal snapshot (atomic JSON file).
     * The engine writes it on state change (throttled to 5 min) and
     * the Doctor reads it only when Room is corrupt. Null = no
     * snapshots (engines built before 2.12, and tests that do not
     * construct one).
     */
    private val journalSnapshot: JournalSnapshot? = null,
    /**
     * Phase 2.12 (T087, contracts §8.5): the Room database, for the
     * snapshot rebuild (close → quarantine the corrupt file →
     * re-insert snapshot rows). Null = no rebuild possible: a corrupt
     * database fails safe exactly as before 2.12.
     */
    private val database: NeoDMDatabase? = null,
    /**
     * Phase 2.12 (T087): the database file (`neodm.db`), for the
     * rebuild's quarantine step. Null = no rebuild possible.
     */
    private val databaseFile: File? = null,
    /**
     * Phase 2.13 (T101, contracts §9.2): the shared read-buffer pool
     * (tier-sized). Null = the engine builds one from [deviceProfile]
     * (tests that do not construct one, and engines built before
     * 2.13): the read loops and the publish copy still pool — the
     * pool is never optional, only its construction site is.
     * Production passes the `@Singleton` pool via [di.EngineModule],
     * shared with the publisher.
     */
    private val bufferPool: BufferPool? = null,
    /**
     * Phase 2.13 (T104, contracts §9.5): the live device signals
     * (trim memory, thermal, battery saver, charging). Null = no
     * reactions (engines built before 2.13, and tests that do not
     * construct one): the engine behaves exactly as before, with no
     * pressure caps and no start refusals. Production wires the
     * Android implementation via [di.EngineModule]; tests pass a
     * [FakeDeviceSignals].
     */
    private val deviceSignals: DeviceSignals? = null,
    /**
     * Phase 2.13 (T104): the reaction policy over [deviceSignals] +
     * the pool. Null = built from the pool + signals when signals are
     * present; tests pass a prebuilt reactor to drive it directly.
     */
    private val pressureReactor: PressureReactor? = null,
    /**
     * Phase 3.4 (T034, FR-3.4-02): per-queue concurrency cap source — the
     * queue row's `maxConcurrent` (1–8), by queue id (null = Main). Null =
     * no queue table readable yet (before the v3→v4 migration lands):
     * promotion uses the spec default cap 4. Production wires this to the
     * queue row (EngineModule, T034) — a suspend lambda, because it reads
     * Room. Tests pass a plain lambda to pin a queue's cap without a
     * database (a non-suspend lambda is a valid suspend lambda).
     */
    private val queueMaxConcurrent: (suspend (Long?) -> Int?)? = null,
    /**
     * Phase 3.2 (T024, FR-3.2-02/06): the category table, read at
     * publish time to resolve `categoryId` → target folder. Null = no
     * category table readable (engines built before 3.2, and tests
     * that do not construct one): every publish lands in `Download/`,
     * exactly as before. Production wires the Room-backed repository
     * via [di.EngineModule]; tests pass a prebuilt one.
     */
    private val categoryRepository: CategoryRepository? = null,
    /**
     * Phase 5.3 (FR-511/512, T114/T115): the playlist segment DAO —
     * the read/write side of `playlist_segments`. Null = no playlist
     * support wired (engines built before 5.3, and tests that do not
     * construct one): a PLAYLIST enqueue is rejected at enqueue time
     * (`PLAYLIST_UNSUPPORTED`), and the playlist run path never runs.
     * Production wires the Room DAO via [di.EngineModule]; the
     * engine resolves it from [database] when the param is null, so a
     * production engine built with a database always has it.
     */
    private val playlistSegmentDao: PlaylistSegmentDao? = null,
    /**
     * Phase 6.3 (T031, FR-636, contract §4.5): the `hash_index` write
     * side. At completion the engine writes the whole-file SHA-256 +
     * partial hash in the same single pass as the 2.7 verify (the
     * hashes ride `PublishResult`), and looks the SHA-256 up first —
     * a row owned by another download emits
     * [DownloadEvent.DuplicateDetected]. Null = no index (tests that
     * do not construct one, and any engine built before 6.3):
     * completion behaves exactly as before. Production wires the Room
     * DAO via [di.EngineModule].
     */
    private val hashIndexDao: HashIndexDao? = null,
    /**
     * Phase 2.3 fail-safe flag (contract §7.3): false after the health
     * gate fails; [enqueue] / [resume] / [startWorker] / [pause] then
     * reject immediately with reason `DB_CORRUPT` instead of touching
     * Room, while read-only observation is untouched. Constructor-
     * injected, default true in tests.
     */
    @Volatile
    var databaseHealthy: Boolean = true,
) : DownloadEngine {

    /**
     * Phase 2.9 (FR-901): the HTTP transport, built from the existing
     * download client. HTTP behaviour is unchanged — the request
     * construction moved into [HttpTransport] verbatim.
     */
    private val httpTransport = HttpTransport(downloadClient)

    /**
     * Phase 2.10 (FR-1001–FR-1003, contracts §6.1/§6.3): the
     * effective proxy config for [row] — the row's per-download
     * override (host + port, both set) wins; otherwise the global
     * config from [engineSettings]. The kind always comes from the
     * global `proxy_type` setting (there is no per-download kind —
     * see `ProxySupport.kt`). Null = no proxy (or an incomplete
     * global config: host without port, or port without host — the
     * config is not complete yet, e.g. between the UI's two setter
     * calls, so it is treated as unset rather than failing every
     * download; the Phase 3 UI enforces both-or-neither at write
     * time, like the row rule). Reads the live settings on every
     * call, so a proxy change applies to new connections only
     * (FR-1006) — a download already running keeps the client it
     * started with.
     */
    private suspend fun proxyConfigFor(row: DownloadEntity): ProxyConfig? =
        proxyConfigFor(row.proxyHost, row.proxyPort, row.proxyCredentialRef)

    /**
     * Phase 3.1 (T006/Q1): the row-less core — a probe without a row
     * passes its override (or nulls) here, and the same both-or-neither
     * rule applies: an override with both host and port wins, anything
     * else falls through to the global settings. The kind is always the
     * global `proxy_type` — there is no per-download or per-probe kind.
     */
    private suspend fun proxyConfigFor(
        host: String?,
        port: Int?,
        credentialRef: String?,
    ): ProxyConfig? {
        val rowOverride = host != null && port != null
        val resolvedHost = if (rowOverride) host else engineSettings?.proxyHost?.first()
        val resolvedPort = if (rowOverride) port else engineSettings?.proxyPort?.first()
        if (resolvedHost == null || resolvedPort == null) return null
        val kind = when (engineSettings?.proxyType?.first()?.lowercase()) {
            "socks" -> ProxyKind.SOCKS
            else -> ProxyKind.HTTP
        }
        val credential = if (rowOverride) {
            credentialRef?.takeIf { it.isNotEmpty() }?.let { CredentialRef(it) }
        } else {
            engineSettings?.proxyCredentialRef?.first()
                ?.takeIf { it.isNotEmpty() }?.let { CredentialRef(it) }
        }
        return ProxyConfig(resolvedHost, resolvedPort, kind, credential)
    }

    /**
     * Phase 2.9: the transport for a URL, by scheme. An injected
     * transport wins when it claims the scheme; HTTP(S) falls back to
     * [httpTransport]. An unknown scheme fails loudly — the engine
     * never silently downloads a scheme it does not understand over
     * HTTP.
     *
     * Phase 2.10 (FR-1001–FR-1003, contracts §6.1–§6.3): when a proxy
     * is configured for this download, the transports are built fresh
     * from [proxyClientFactory] with that download's config — the
     * per-download OkHttp client (proxy selector + authenticator) for
     * HTTP(S), a fresh FTP/FTPS transport carrying the SOCKS factory
     * for FTP(S). An HTTP-only proxy + FTP(S) throws
     * [ProxyUnsupportedException] here, before any connection (the
     * worker's `IOException` catch turns it into terminal
     * `PROXY_UNSUPPORTED`). When no proxy is configured, this is
     * exactly the pre-2.10 path — the injected transports and the
     * singleton [httpTransport] — so proxy-less downloads are
     * untouched.
     */
    private suspend fun transportFor(row: DownloadEntity, url: String): Transport {
        // Follow-up fix 2026-11-27: URI, not URL — URL rejects `ftps`
        // (see enqueue above); a failed parse still yields "".
        val scheme = try {
            java.net.URI(url).scheme?.lowercase() ?: ""
        } catch (_: Exception) {
            ""
        }
        val factory = proxyClientFactory
        val config = factory?.let { proxyConfigFor(row) }
        if (factory != null && config != null) {
            if (scheme == "http" || scheme == "https") {
                return HttpTransport(factory.downloadClientFor(config))
            }
            if (scheme == "ftp" || scheme == "ftps") {
                if (config.kind == ProxyKind.HTTP) {
                    throw ProxyUnsupportedException(
                        "FTP requires a SOCKS proxy; the configured proxy is HTTP-only",
                    )
                }
                return if (scheme == "ftp") {
                    FtpTransportAdapter(factory.ftpTransportFor(config))
                } else {
                    FtpsTransportAdapter(factory.ftpsTransportFor(config))
                }
            }
            throw IllegalArgumentException("unsupported URL scheme '$scheme'")
        }
        transports.firstOrNull { scheme in it.schemes }?.let { return it }
        if (scheme == "http" || scheme == "https") return httpTransport
        throw IllegalArgumentException("unsupported URL scheme '$scheme'")
    }

    /**
     * Phase 2.9: the probe for a URL — the FTP probe for `ftp(s)://`
     * URLs when one is wired, else the HTTP probe. The FTP probe logs
     * in with the same credential the transfer will use.
     *
     * Phase 2.10 (FR-1001, contracts §6.1/§6.2): the probe goes
     * through the download's proxy too — a probe that bypassed the
     * proxy would be a request the proxy never saw, and the SC-10.1
     * proof ("every request appears in the proxy log") would be
     * false. When a proxy is configured, the probe client is built
     * fresh from [proxyClientFactory] with this download's config;
     * an HTTP-only proxy + FTP(S) fails here with
     * `PROXY_UNSUPPORTED` without connecting. When no proxy is
     * configured, this is exactly the pre-2.10 path.
     */
    private suspend fun probeFor(
        url: String,
        credential: CredentialRef?,
        proxyConfig: ProxyConfig?,
        row: DownloadEntity? = null,
    ): ProbeResult {
        // Follow-up fix 2026-11-27: URI, not URL — URL rejects `ftps`
        // (see enqueue above); a failed parse still yields "".
        val scheme = try {
            java.net.URI(url).scheme?.lowercase() ?: ""
        } catch (_: Exception) {
            ""
        }
        val factory = proxyClientFactory
        val config = proxyConfig
        if (scheme == "ftp" || scheme == "ftps") {
            if (config?.kind == ProxyKind.HTTP) {
                return failedProbe(url, "PROXY_UNSUPPORTED")
            }
            if (factory != null && config != null) {
                return factory.ftpProbeClientFor(config).probe(url, credential)
            }
            if (ftpProbeClient != null) {
                return ftpProbeClient.probe(url, credential)
            }
            return probeClient.probe(url)
        }
        // The headers are built once: the probe and the diagnostic
        // below read the same map, so the logged UA presence is the
        // sent one (not a second, possibly different resolution).
        val headers = headersFor(row)
        val probeOnce: suspend (Map<String, String>) -> ProbeResult = { sentHeaders ->
            if (factory != null && config != null) {
                OkHttpProbeClient(factory.probeClientFor(config)).probe(url, sentHeaders)
            } else {
                probeClient.probe(url, sentHeaders)
            }
        }
        val result = probeOnce(headers)
        logProbeDiagnostic(url, headers, result)
        // Build-13 phone verdict (2026-12-11): a 403 on a probe that
        // carried a Referer is retried once WITHOUT the Referer (and
        // without the page Cookie) — video CDNs such as video.twimg.com
        // reject a foreign Referer as anti-hotlink (reproduced by curl
        // on the logged URL: no headers → 200, UA only → 200, UA +
        // Referer:play.niazitv.pk → 403 even with a full browser header
        // set, UA + Referer:twitter.com → 200/206; the
        // douyin-tiktok-downloader README documents the same CDN class:
        // "the CDN rejects cross-origin Referer as anti-hotlink"). A
        // retry that succeeds records the row, so the transfer sends
        // the same working set ([headersFor] consults the record); a
        // retry that still 403s returns the original 403 — the caller
        // fails it honestly, never refreshes it (a 403 is not an
        // expired link, see [isAuthExpiredReason]).
        if (result.failureReason == "FORBIDDEN" && row != null &&
            headers.keys.any { it.equals("Referer", ignoreCase = true) }
        ) {
            val stripped = headers.filterKeys {
                !it.equals("Referer", ignoreCase = true) &&
                    !it.equals("Cookie", ignoreCase = true)
            }
            val retried = probeOnce(stripped)
            logProbeDiagnostic(url, stripped, retried)
            if (retried.failureReason == null) {
                refererStrippedRowIds.add(row.id)
                return retried
            }
        }
        return result
    }

    /**
     * CI-fix-30 (F09): the redacted probe line run 5 proves the exact
     * transport status from — HTTP status + UA presence, never the
     * URL (host only), cookies, or tokens. The Room heal log alone
     * could not prove the probe's exception or the transfer's status
     * in run 4, which is why the cause stayed unisolated.
     */
    private fun logProbeDiagnostic(url: String, headers: Map<String, String>, result: ProbeResult) {
        val host = HostWaitRegistry.hostOf(url) ?: "unknown-host"
        val ua = if (headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) "present" else "absent"
        val status = result.httpStatus?.toString() ?: "none"
        val reason = result.failureReason ?: "ok"
        healLog.logDiagnostic("NeoDM/probe", "host=$host status=$status reason=$reason ua=$ua")
        // CI-fix-38 (B1): the probe result — range support, size,
        // validators, chunked, Content-Range, redirect count. The
        // phone Debug export answers "why no multithreading" and
        // "why did the resume restart" from this line alone.
        healLog.logDiagnostic(
            "NeoDM/probe",
            "Probe result host=$host status=$status rangeSupported=${result.rangeSupported} totalBytes=${result.totalBytes} etag=${if (result.etag != null) "present" else "absent"} lastModified=${if (result.lastModified != null) "present" else "absent"} chunked=${result.chunked} contentRange=${result.contentRange ?: "absent"} redirects=${result.redirectTrail.size}",
        )
    }

    /**
     * B4 (CP-403, P1-ENG-6): the transfer-time Referer-strip retry —
     * the probe rule ([probeFor]) carried into the transfer paths
     * ([segmentAttempt], [downloadAttempt]). Opens with [headers]; a
     * 403 answer to a Referer-carrying request is re-opened once
     * without Referer/Cookie. A retry that answers 2xx records the
     * row in [refererStrippedRowIds], so [headersFor] strips every
     * later request in the same run. A retry that still 403s (or
     * answers anything else) returns the retried connection — the
     * caller's status handling classifies it exactly as it would
     * the first 403, so a genuinely AUTH_EXPIRED 403 still reaches
     * the refresh flow and a 403 after a refresh still fails
     * honestly as LINK_EXPIRED. One diagnostic line names the 403,
     * so a single-stream strip retry shows exactly one 403 in the
     * log. A close failure on the discarded first connection must
     * never fail the retry.
     */
    private suspend fun openWithRefererStripRetry(
        row: DownloadEntity,
        headers: Map<String, String>,
        open: suspend (Map<String, String>) -> TransportConnection,
    ): TransportConnection {
        val first = open(headers)
        if (first.status != 403) return first
        // B4 gate fix (parent, 2026-12-11): do NOT early-return when the
        // row is already recorded stripped. Parallel segments race: a
        // sibling can record the row AFTER this attempt computed its
        // headers (with the Referer) but BEFORE this 403 arrives — and
        // returning the 403 then sends the segment into the evidence
        // rule, which misclassifies it as AUTH_EXPIRED and parks the
        // download in the refresh flow forever (proven by the parallel
        // TwimgRefererHarnessTest leg timing out at 180 s). The record
        // check is also redundant: when headersFor already stripped,
        // these headers carry no Referer and the check below returns
        // first anyway. A 403 on a Referer-carrying request is always
        // strip-retried once, record or not.
        if (!headers.keys.any { it.equals("Referer", ignoreCase = true) }) return first
        val stripped = headers.filterKeys {
            !it.equals("Referer", ignoreCase = true) &&
                !it.equals("Cookie", ignoreCase = true)
        }
        healLog.logDiagnostic(
            "NeoDM/transfer",
            "Referer-strip retry id=${row.id} host=${HostWaitRegistry.hostOf(row.finalUrl ?: row.url) ?: "unknown-host"} status=403",
        )
        runCatching { first.close() }
        val retried = open(stripped)
        if (retried.status in 200..299) refererStrippedRowIds.add(row.id)
        return retried
    }

    /**
     * Phase 3.14 (T097): the request headers for [row] — its Referer
     * and User-Agent, its cookie, and its site's auth/profile headers.
     * Null row (the standalone [DownloadEngine.probe], which runs
     * before any row exists) sends no custom headers; every row-backed
     * probe passes the row, so the probe carries the same Referer /
     * credentials as the transfer (gate fix 2026-11-28: probeWithRetry
     * used to drop the row, and the probe went out header-less).
     */
    private suspend fun headersFor(row: DownloadEntity?): Map<String, String> {
        if (row == null) return emptyMap()
        val host = HeaderProfiles.hostOf(row.finalUrl ?: row.url)
        val rule = if (host != null) {
            runCatching { siteRuleProvider?.ruleFor(host) }.getOrNull()
        } else {
            null
        }
        // CI-fix-30 (F09): the WebView UA is the last-resort UA — the
        // provider is read per request (it caches the string itself),
        // so a row that gains a UA later still wins over the fallback.
        val fallbackUa = runCatching { browserUserAgentProvider?.userAgent() }.getOrNull()
        val headers = HeaderProfiles.headersFor(row, rule, credentialStore, fallbackUa)
        // Build-13 phone verdict (2026-12-11): this row's Referer is
        // poison for its host — the probe proved it (403 with Referer,
        // 200/206 without). The transfer must send the same working set
        // as the successful probe retry, not re-derive the poisoned
        // one; every segment request reads this function, so the strip
        // covers the whole transfer.
        return if (refererStrippedRowIds.contains(row.id)) {
            headers.filterKeys {
                !it.equals("Referer", ignoreCase = true) &&
                    !it.equals("Cookie", ignoreCase = true)
            }
        } else {
            headers
        }
    }

    /** A failed [ProbeResult] with [reason] (mirrors the FTP probe's `failed()`). */
    private fun failedProbe(url: String, reason: String): ProbeResult = ProbeResult(
        finalUrl = url,
        redirectTrail = emptyList(),
        totalBytes = null,
        rangeSupported = false,
        etag = null,
        etagWeak = null,
        lastModified = null,
        fileName = "download",
        mimeType = null,
        isTrap = false,
        failureReason = reason,
    )

    /** Phase 2.9: the row's stored credential reference, if any. */
    private fun credentialFor(row: DownloadEntity): CredentialRef? =
        row.ftpCredentialRef?.takeIf { it.isNotEmpty() }?.let { CredentialRef(it) }

    /**
     * One stall-ladder episode shared by every segment of a run that
     * stalled on the same network event (phone verdict 2026-12-08:
     * 8 segments stalling at once ran 8 ladders — 16 probes in <1 s
     * plus 8 refresh tabs).
     *
     * The episode is created by the first segment to reach the ladder
     * ([runStallLadderShared]); every other segment stalling on the
     * same event joins it ([result]) instead of running its own ladder
     * — one recycle probe, one reduce, at most one link refresh per
     * episode. [startedAtMs] is the episode's start instant: a segment
     * that received no byte after it started belongs to the same event
     * and reuses the completed result; a segment that received bytes
     * after it started stalled on a new event and starts a fresh
     * episode. The per-segment episode rule
     * ([SegmentHandle.stallLadderRunAtMs] + [stallLadderDue]) is
     * unchanged — joining still counts as healing via the ladder for
     * that segment (CI-fix-37: no backoff, no attempt consumed).
     */
    private class LadderEpisode(
        val startedAtMs: Long,
        val result: CompletableDeferred<StallLadderResult>,
    )

    private class WorkerHandle(
        /** Set by [startWorker] right after launch; null only in the
         * microsecond before that assignment, which no caller can observe
         * (the id is not returned until `enqueue` finishes). */
        @Volatile var job: Job? = null,
        @Volatile var pauseRequested: Boolean = false,
        @Volatile var cancelRequested: Boolean = false,
        val currentCall: AtomicReference<TransportConnection?> = AtomicReference(null),
        /**
         * Sim run 5 (S01/S02/S03): the in-flight connection *attempt*
         * for the single-stream path — the [OpenAttemptHandle] the
         * transport registered before its blocking open returned.
         * `currentCall` only exists after the open returns, so a
         * worker stalled waiting for response headers has no
         * cancellable connection; this is what `pause()` and the
         * stall watchdog cancel instead. Cleared when the open
         * returns (the connection then owns the transfer); a stale
         * handle is harmless (cancelling a finished call is a
         * no-op) but clearing keeps the pause path precise.
         */
        val pendingCall: AtomicReference<OpenAttemptHandle?> = AtomicReference(null),
        /**
         * B10 (CP-ENG-2): every in-flight playlist transfer cancel
         * for this run — each segment open attempt and each open
         * connection's body cancel, registered by the downloader
         * through [EnginePlaylistHost.playlistCancels] as the
         * transfer starts and removed when it ends. `pendingCall`
         * above holds only the LATEST open (P1-ENG-3: up to 8
         * parallel opens share the slot, so pause() could cancel
         * only one); this set holds all of them, so pause() /
         * cancel() wake every parallel segment at once. Cancelling
         * a finished transfer is a no-op; the set is per-run (the
         * handle is per `startWorker` call) and dies with it.
         */
        val playlistCancels: MutableSet<() -> Unit> = ConcurrentHashMap.newKeySet(),
        /**
         * B13 (CP-ENG-4, P1-ENG-7): the per-run slice-fetch claim —
         * the first segment in this run whose ranged GET answered
         * 200 owns the ONE whole-file slice ([handleRangeIgnored]).
         * A second 200 in the same run finds the claim taken and
         * falls back the whole download to single-stream
         * resume-by-skip instead of slicing again. Atomic: segment
         * workers race into [handleRangeIgnored] concurrently, and
         * exactly one may win. Per-run (the handle is per
         * `startWorker` call), so no reset is ever needed.
         */
        val sliceFetchClaimed: AtomicBoolean = AtomicBoolean(false),
        /**
         * B13 (CP-ENG-4, P1-ENG-7): the parallel fan-out fell back
         * to single-stream in this run ([runParallel] saw
         * [ParallelOutcome.FallbackSingleStream]). [runSingleStream]
         * reads it twice: it skips the
         * [tryUpgradeStreamToParallel] re-plan (the host probes
         * range-capable, so an unguarded upgrade would re-plan the
         * same fan-out and ping-pong with the fallback forever) and
         * it resumes by skipping even though the re-probe claims
         * ranges (a ranged request to this host answers 200, so the
         * skip is the only way the transfer completes).
         */
        @Volatile var rangeIgnoredFallback: Boolean = false,
        @Volatile var lastByteAtMs: Long = 0,
        /**
         * Phase 2.5 (T027, contracts §1.7): epoch ms of the last
         * throttle-wait slice — the stall watchdog reads
         * max(`lastByteAtMs`, `throttleWaitAtMs`), so a throttled worker
         * never looks stalled. 0 = never throttled.
         */
        @Volatile var throttleWaitAtMs: Long = 0,
        /**
         * Phase 2.5 (T029, FR-514): true once any read of this download
         * waited for throttle tokens. 2.6's completion path reads it to
         * exclude throttled downloads from `avgThroughput`.
         */
        @Volatile var wasThrottled: Boolean = false,
        /**
         * Phase 3.2 (T006/Q4, FR-3.2-03): the last emitted progress
         * rate (bytes/sec) for this download. [observeAll] merges it
         * into the summary; a stopped worker leaves no handle, so a
         * non-running row reads 0. Written only by [emit], the single
         * event choke point.
         */
        @Volatile var lastBytesPerSecond: Long = 0,
        /**
         * Spec 025 G2 (§26): the last emitted per-part percents
         * (1DM's `DownloadInfo.percents`), merged into the summary
         * by [observeAll] for the 8-segment bar. Written only by
         * [emit], alongside the rate; a stopped worker leaves no
         * handle, so a non-running row reads empty.
         */
        @Volatile var lastPerPartPercents: Map<Int, Float> = emptyMap(),
        /**
         * Build 14 phone verdict, Bug 1 (2026-12-11): the last
         * emitted resume-by-skip position for this download — how
         * much of the durable prefix the current attempt has
         * re-read (`lastSkippedBytes`, of `lastSkipTotalBytes` total).
         * Merged into the summary by [observeAll] so the row can
         * show the skip honestly. Written only by [emit], alongside
         * the rate; a stopped worker leaves no handle, so a
         * non-running row reads 0 / 0.
         */
        @Volatile var lastSkippedBytes: Long = 0,
        @Volatile var lastSkipTotalBytes: Long = 0,
        /**
         * Phase 2.6 (T033/T035, FR-603/FR-604): true once host-limit
         * evidence fired during this run. The completion consumer reads
         * it to suppress the +1 raise for an evidence run (SC-6.1) —
         * a run that shed connections must not raise the limit it just
         * lowered. Reset per run: the handle is per `startWorker` call.
         */
        @Volatile var hostLimitEvidenceSeen: Boolean = false,
        /**
         * Phase 2.11 (T063, contracts §7.1–§7.3): true once a network
         * change (or the runWorker gate, or a portal answer) asked this
         * run to park in `WAITING_NETWORK`. The read loops and the
         * retry-wait path check it alongside `pauseRequested` /
         * `cancelRequested` — cancel wins, then pause, then the network
         * wait — and stop transferring at the next check instead of
         * opening (or keeping open) a connection the policy forbids.
         * The park itself is written by [parkForNetwork]; this flag is
         * only the in-flight signal. Reset per run: the handle is per
         * `startWorker` call.
         */
        @Volatile var networkWaitRequested: Boolean = false,
        /**
         * Phase 2.11 (T063): the wait reason the park carries
         * (`WIFI_ONLY` / `METERED_NOT_ALLOWED` / `CAPTIVE_PORTAL` /
         * null for plain loss) — set together with
         * [networkWaitRequested] by [requestNetworkPark], read by the
         * finalizer. Null until a park is requested.
         */
        @Volatile var networkWaitReason: NetworkWaitReason? = null,
        /**
         * B19 (CP-ENG-5, P2-ENG-5): true once a sibling's Terminal /
         * FileChanged outcome asked this run to stop early. The
         * supervisor sets it (first terminal outcome only) and cancels
         * the sibling calls + jobs; the woken workers checkpoint and
         * return [SegmentOutcome.Aborted] — a neutral outcome that
         * records nothing — instead of finishing their transfer. The
         * supervisor still awaits every live worker before returning
         * the failure, and the return-when precedence is unchanged
         * (cancel/pause/network still beat the failure). Reset per
         * run: the handle is per `startWorker` call.
         */
        @Volatile var terminalStopRequested: Boolean = false,
        /**
         * Phase 3.5 (T044, contracts §5.4): true once a checkpoint
         * found this run's queue cap spent and asked this run to park
         * in `WAITING_LIMIT`. Mirrors [networkWaitRequested]: the read
         * loops and the retry-wait path check it alongside
         * `pauseRequested` / `cancelRequested` — cancel wins, then
         * pause, then the network wait, then the limit park — and the
         * park itself is written by [parkForLimit]; this flag is only
         * the in-flight signal. Reset per run: the handle is per
         * `startWorker` call.
         */
        @Volatile var limitParkRequested: Boolean = false,
        /**
         * Phase 2.6 (T035, FR-605): epoch ms when this run's transfer
         * started (set in [runWorker] just before the fan-out). The
         * completion consumer derives the throughput sample from it.
         * 0 = this run never transferred (e.g. a VERIFYING-recovery
         * row) — no sample is recorded for those runs.
         */
        @Volatile var transferStartedAtMs: Long = 0,
        /**
         * Phase 2.4 (T018): epoch ms just before `call.execute()` for the
         * current attempt. A sibling counts as actively transferring iff
         * its `lastByteAtMs > attemptBeganMs` (FR-004).
         */
        @Volatile var attemptBeganMs: Long = 0,
        /**
         * Phase 2.12 (T083/T095, contracts §8.2): set by the stall
         * watchdog when a connection goes silent past the threshold.
         * The segment/single-stream retry loop reads it to run the
         * heal ladder; the ladder's Recovered path clears it.
         */
        @Volatile var stallDetected: Boolean = false,
        /**
         * Phase 2.12 (T095): one-shot chaos guards — each injected
         * fault fires at most once per download run, so a chaos test
         * is deterministic (the fault fires, the heal runs, the
         * download recovers or fails honestly — never an infinite
         * fault loop). Reset per run: the handle is per `startWorker`
         * call.
         */
        @Volatile var stallInjected: Boolean = false,
        @Volatile var workerKilled: Boolean = false,
        @Volatile var partDamagedInjected: Boolean = false,
        @Volatile var diskFullInjected: Boolean = false,
        @Volatile var flapInjected: Boolean = false,
        /**
         * Phase 2.12 (T083): epoch ms of the last stall-ladder run for
         * the single-stream path, which has one connection — the run
         * handle IS that connection's episode state. The episode rule:
         * the ladder runs again only when bytes flowed since the last
         * run (`lastByteAtMs > stallLadderRunAtMs`) — a stall that
         * never recovers does not re-run the ladder forever; the normal
         * retry episode ends it. 0 = the ladder never ran for this run.
         * Parallel segment workers keep their OWN timestamp on
         * [SegmentHandle.stallLadderRunAtMs] (CI-fix-37): a shared
         * per-run timestamp let one segment's ladder run consume the
         * episode for a sibling stalling at the same time.
         */
        @Volatile var stallLadderRunAtMs: Long = 0,
        /**
         * Phase 2.12 (T083, FR-1201): the ladder's run-local connection
         * reduction for this download (halved per reduce step, floor
         * 1). Bounds relaunches/steals for the rest of the run; never
         * a learned-limit change, never host-limit evidence (T036).
         * Null = no reduction applied this run.
         */
        @Volatile var healConnectionCap: Int? = null,
        /**
         * Stall-ladder episode coalescing (phone verdict 2026-12-08):
         * the in-flight or just-completed ladder episode for this run
         * (see [LadderEpisode]). One ladder per stall event, shared by
         * every segment that stalled on it — the reduce step halves
         * [healConnectionCap] once per episode instead of once per
         * segment, and the refresh step opens one tab instead of one
         * per segment. Reset per run: the handle is per `startWorker`
         * call.
         */
        val ladderEpisode: AtomicReference<LadderEpisode?> = AtomicReference(null),
    )

    private sealed interface AttemptOutcome {
        data class Downloaded(val totalDownloaded: Long) : AttemptOutcome
        data class Retryable(
            val reason: String,
            val status: Int?,
            val retryAfter: String?,
            /** Parsed Retry-After wait in ms (probe failures only). */
            val retryAfterMs: Long? = null,
        ) : AttemptOutcome
        data class Terminal(val reason: String) : AttemptOutcome
        data class RestartFromZero(val reason: String) : AttemptOutcome
        data class Paused(val reason: String? = null) : AttemptOutcome
        data object Cancelled : AttemptOutcome
        /**
         * Phase 2.4 (T038, contract §4): the retryable episode is
         * exhausted (5 attempts) — distinct from never-retry [Terminal].
         * The caller hands the download to the queue-level re-try
         * handler, it does not fail it outright.
         */
        data class EpisodeExhausted(val reason: String) : AttemptOutcome
        /**
         * Phase 2.4 (T026, contract §3): the link expired (403/410
         * classified AUTH_EXPIRED). The caller enters the supervisor-level
         * `REFRESHING_LINK` flow.
         */
        data object LinkExpired : AttemptOutcome
        /**
         * Phase 2.11 (T063/T067, contracts §7): the network policy asked
         * this run to park in `WAITING_NETWORK` — the network was lost,
         * became a disallowed one, or answered a captive-portal page.
         * [reason] is null for a plain loss. The caller parks the row
         * (never fails it) and ends the worker; the resume loop restarts
         * it after the staggered backoff delay.
         */
        data class NetworkWait(val reason: NetworkWaitReason?) : AttemptOutcome
    }

    /** One segment worker's identity in [segmentHandles]. */
    private data class SegmentKey(val downloadId: Long, val segmentIndex: Int)

    /** Per-segment worker handle — the segment-level twin of [WorkerHandle]. */
    private class SegmentHandle(
        /** Set by the supervisor right after launch; the worker runs with this handle as a parameter. */
        @Volatile var job: Job? = null,
        val currentCall: AtomicReference<TransportConnection?> = AtomicReference(null),
        /**
         * Sim run 5 (S01/S02/S03): the in-flight connection *attempt*
         * for this segment — the [OpenAttemptHandle] the transport
         * registered before its blocking open returned. Same gap as
         * the run handle's twin: `currentCall` only exists after the
         * open returns, so a segment worker stalled waiting for
         * response headers has no cancellable connection until this
         * is set. Cancelled by [cancelSegmentCalls] and by the
         * segment's stall watchdog; cleared when the open returns.
         */
        val pendingCall: AtomicReference<OpenAttemptHandle?> = AtomicReference(null),
        @Volatile var lastByteAtMs: Long = 0,
        /**
         * Phase 2.5 (T027, contracts §1.7): epoch ms of the last
         * throttle-wait slice — the stall watchdog reads
         * max(`lastByteAtMs`, `throttleWaitAtMs`), so a throttled segment
         * worker never looks stalled. 0 = never throttled.
         */
        @Volatile var throttleWaitAtMs: Long = 0,
        /** In-memory per-segment attempts counter (FR-024: max 5 per episode). */
        @Volatile var attempts: Int = 0,
        /** In-memory progress for this segment (durable + in-flight bytes). */
        @Volatile var downloadedBytes: Long = 0,
        /**
         * Phase 2.2 (T017): split point (exclusive end) set by the
         * supervisor, or null. Volatile; advisory until recorded in Room.
         * Only the victim's own worker reads it, once per chunk iteration.
         */
        @Volatile var clippedEndExclusive: Long? = null,
        /**
         * Phase 2.4 (T018): epoch ms just before `call.execute()` for the
         * current attempt (FR-004 evidence rule).
         */
        @Volatile var attemptBeganMs: Long = 0,
        /**
         * Gate fix (Phase 2, FR-004): this attempt's starting byte
         * count (`downloadedBytes` at attempt start). A sibling counts
         * as transferring only when it received a byte in this attempt
         * (`downloadedBytes > attemptStartBytes`) — `lastByteAtMs` is
         * also set at attempt start (for the stall watchdog), so it
         * alone cannot prove a byte arrived: a sibling that merely
         * started after the failing attempt would otherwise count as
         * transferring and a 403 on every connection would
         * misclassify as host-limit evidence instead of AUTH_EXPIRED.
         */
        @Volatile var attemptStartBytes: Long = 0,
        /**
         * Phase 2.4 (T014/FR-018): true while this segment's worker is
         * parked in retry backoff. A backoff segment is never a steal
         * candidate — only segments with a live RUNNING worker are.
         */
        @Volatile var inBackoff: Boolean = false,
        /**
         * Phase 2.12 (T083, contracts §8.2): set by this segment's
         * stall watchdog when its connection goes silent past the
         * threshold. The segment retry loop reads it to run the heal
         * ladder; the ladder's Recovered path clears it.
         */
        @Volatile var stallDetected: Boolean = false,
        /**
         * CI-fix-37: epoch ms of the last stall-ladder run for THIS
         * segment's connection — not the download (the single-stream
         * path keeps its own timestamp on the run handle, which is its
         * one connection). The episode rule is per connection: the
         * ladder runs again only when this segment received bytes
         * since the last run (`lastByteAtMs > stallLadderRunAtMs`) —
         * a stall that never recovers does not re-run the ladder
         * forever; the normal retry episode ends it. 0 = the ladder
         * never ran for this segment. Per-segment because the old
         * shared per-run timestamp let one segment's ladder run
         * consume the episode for a sibling stalling at the same time
         * (a common-cause load stall): the sibling found the ladder
         * "not due" and paid a normal retry backoff instead of healing
         * for free — a spurious `delays` entry that failed the
         * connection-limit leg's "no retry consumed" assertion in CI.
         */
        @Volatile var stallLadderRunAtMs: Long = 0,
    )

    /** What one segment worker returns to the supervisor. */
    private sealed interface SegmentOutcome {
        data object Done : SegmentOutcome
        data class Terminal(val reason: String) : SegmentOutcome
        data class Paused(val reason: String? = null) : SegmentOutcome
        data object Cancelled : SegmentOutcome
        /** Validators mismatched on re-probe: the supervisor restarts the whole download. */
        data class FileChanged(val probe: ProbeResult) : SegmentOutcome
        /** The link expired and a refresher exists: the supervisor refreshes and restarts. */
        data object LinkExpired : SegmentOutcome
        /**
         * Phase 2.4 (T038, contract §4): this segment's retryable episode
         * is exhausted (5 attempts). The supervisor awaits all live
         * workers first, then hands the download to the queue-level
         * re-try handler — it is not a terminal failure.
         */
        data class EpisodeExhausted(val reason: String) : SegmentOutcome
        /**
         * Phase 2.4 (T021, FR-004): a new connection failed with
         * 403/429/RST while a sibling transfers — host-limit evidence,
         * not an error. No retry attempt is consumed; the segment returns
         * to the planner at its durable offset.
         */
        data class HostLimit(val signal: String, val host: String) : SegmentOutcome
        /**
         * Phase 2.2 (T017): the victim stopped exactly at the supervisor's
         * clip point; the supervisor records the split (contract §2.3).
         */
        data object Split : SegmentOutcome
        /**
         * B13 (CP-ENG-4, P1-ENG-7): a second segment in this run
         * also got 200 — the host probes range-capable but answers
         * 200 to segment GETs. The supervisor stops launching,
         * awaits the live workers (FR-024), and returns
         * [ParallelOutcome.FallbackSingleStream]; [runParallel]
         * falls the whole download back to single-stream
         * resume-by-skip instead of slicing once per segment.
         */
        data object FallbackSingleStream : SegmentOutcome
        /**
         * Phase 2.11 (T063/T067, contracts §7): a segment worker parked
         * for the network (see [AttemptOutcome.NetworkWait]). The
         * supervisor records the reason, stops launching new workers,
         * and returns [ParallelOutcome.NetworkWait] once every live
         * worker has settled — the download parks, it never fails.
         */
        data class NetworkWait(val reason: NetworkWaitReason?) : SegmentOutcome
        /**
         * B19 (CP-ENG-5, P2-ENG-5): a worker stopped by the
         * supervisor's terminal-stop — a sibling failed terminally
         * (or the file changed) and this worker was woken instead of
         * finishing its transfer. Neutral by design: the supervisor
         * records nothing for it, relaunches nothing, and the
         * already-recorded first terminal reason / probe decides the
         * run. Carried as its own outcome because every existing one
         * would lie or side-effect: Done (not done), Split (a bogus
         * split), HostLimit (host-limit cap + evidence), LinkExpired
         * (refresh/restart), EpisodeExhausted (queue re-try),
         * NetworkWait (would win precedence over the failure in the
         * return-when), Paused/Cancelled (wrong row status).
         */
        data object Aborted : SegmentOutcome
    }

    /** What one segment HTTP attempt returns to its worker loop. */
    private sealed interface SegmentAttemptOutcome {
        data object Done : SegmentAttemptOutcome
        data class Retryable(val reason: String, val status: Int?, val retryAfter: String?) : SegmentAttemptOutcome
        data class Terminal(val reason: String) : SegmentAttemptOutcome
        data class Paused(val reason: String? = null) : SegmentAttemptOutcome
        data object Cancelled : SegmentAttemptOutcome
        /** 416: reset this segment to zero and re-request, bounded to 2 restarts. */
        data class RestartSegment(val reason: String) : SegmentAttemptOutcome
        /** Validators mismatched on the re-probe after a 200: restart the whole download. */
        data class FileChanged(val probe: ProbeResult) : SegmentAttemptOutcome
        /** 410 with a refresher: the supervisor refreshes and restarts the whole download. */
        data object LinkExpired : SegmentAttemptOutcome
        /** Phase 2.4 (FR-004): host-limit evidence — no retry consumed, segment returns to the planner. */
        data class HostLimit(val signal: String) : SegmentAttemptOutcome
        /**
         * Phase 2.11 (T063/T067, contracts §7): the network policy asked
         * this segment to park in `WAITING_NETWORK` (see
         * [AttemptOutcome.NetworkWait]). The worker maps it immediately
         * to [SegmentOutcome.NetworkWait] with no retry loop.
         */
        data class NetworkWait(val reason: NetworkWaitReason?) : SegmentAttemptOutcome
        /**
         * B13 (CP-ENG-4, P1-ENG-7): this segment's ranged GET
         * answered 200 but the run's one slice fetch is already
         * claimed — the worker maps it immediately to
         * [SegmentOutcome.FallbackSingleStream] with no retry loop,
         * no reset, no re-probe. The supervisor falls the whole
         * download back to single-stream resume-by-skip.
         */
        data object FallbackSingleStream : SegmentAttemptOutcome
        /**
         * Phase 2.2 (T017): the victim stopped exactly at the supervisor's
         * clip point. `runSegment` maps this immediately to
         * [SegmentOutcome.Split] with no retry loop.
         */
        data object Split : SegmentAttemptOutcome
        /**
         * B19 (CP-ENG-5, P2-ENG-5): the attempt stopped by the
         * supervisor's terminal-stop — a sibling failed terminally (or
         * the file changed). `runSegment` maps it immediately to
         * [SegmentOutcome.Aborted] with no retry loop, exactly like
         * Split. The attempt-level carrier for the read loop's
         * loop-top / cancel-catch / failure-classifier exits.
         */
        data object Aborted : SegmentAttemptOutcome
    }

    /** What the supervisor's segment fan-out returns to [runParallel]. */
    private sealed interface ParallelOutcome {
        data object Completed : ParallelOutcome
        data class Paused(val reason: String? = null) : ParallelOutcome
        data object Cancelled : ParallelOutcome
        data class Failed(val reason: String) : ParallelOutcome
        data class FileChanged(val probe: ProbeResult) : ParallelOutcome
        data object LinkExpired : ParallelOutcome
        /** Phase 2.4 (T038): a segment's episode is exhausted — queue-level re-try, not FAILED. */
        data class EpisodeExhausted(val reason: String) : ParallelOutcome
        /**
         * B13 (CP-ENG-4, P1-ENG-7): a second segment in this run
         * also got 200 — the host probes range-capable but answers
         * 200 to segment GETs. The caller falls the whole download
         * back to single-stream resume-by-skip: ONE plain GET, the
         * durable prefix discarded once, instead of one slice fetch
         * per planned segment (~N× the file size).
         */
        data object FallbackSingleStream : ParallelOutcome
        /**
         * Phase 2.11 (T063/T067, contracts §7): the segment fan-out
         * parked for the network (see [AttemptOutcome.NetworkWait]).
         * The caller parks the row and ends the worker.
         */
        data class NetworkWait(val reason: NetworkWaitReason?) : ParallelOutcome
    }

    /** The supervisor's resume re-probe decision (FR-026). */
    private sealed interface ReprobeDecision {
        data object Ok : ReprobeDecision
        /**
         * CI-fix-38 round 2: [reason] is the restart reason recorded
         * on the row — "FILE_CHANGED" for a validator mismatch, or
         * "RESUME_UNSAFE_NO_VALIDATOR" when neither side has a
         * validator to compare (never splice blindly). Defaults to
         * "FILE_CHANGED" so pre-existing constructions are unchanged.
         */
        data class Restart(val probe: ProbeResult, val reason: String = "FILE_CHANGED") : ReprobeDecision
        data class Retryable(val outcome: AttemptOutcome.Retryable) : ReprobeDecision
        data class Terminal(val reason: String) : ReprobeDecision
        /** Phase 2.4 (T020/FR-006): the re-probe answered 403/410 — auth/expired, refresh flow. */
        data object AuthExpired : ReprobeDecision
        /**
         * Phase 2.11 (T067, contracts §7.5): the re-probe answered a
         * captive-portal page (`isTrap` with a non-HTML file expected).
         * The caller parks in `WAITING_NETWORK` with `CAPTIVE_PORTAL`
         * instead of restarting or failing.
         */
        data object Portal : ReprobeDecision
    }

    /**
     * Resume identity model (engine-power fix 2026-12-05). The
     * validators that prove a re-probed file is the SAME file the
     * partial bytes belong to, in order:
     *
     * 1. Strong ETag (exact match).
     * 2. Weak ETag (RFC 9110 §8.8.3 weak comparison — equal opaque
     *    tags mean the same file). Identity ONLY: a weak ETag is
     *    never sent as `If-Range` (the transport sends the strong
     *    ETag else Last-Modified only), so this comparison never
     *    touches the wire protocol. A `W/` tag compares against a
     *    `W/` tag, a strong tag against a strong tag; a strong-vs-
     *    weak pair with the same opaque tag also matches (the
     *    opaque tag is what identifies the representation).
     * 3. `Last-Modified` (exact match).
     * 4. Whole-file content hash (`X-Goog-Hash` / `Content-MD5`,
     *    captured on 200 responses only — see `ProbeResult`).
     *    Google Drive video-download links send no ETag and no
     *    Last-Modified — this hash is their only validator (proven
     *    live 2026-12-05: the signed endpoint answers every ranged
     *    GET with 200 and no validators except `X-Goog-Hash`).
     *
     * A mismatch on ANY validator both sides present proves the
     * file changed → restart from zero. No validator on EITHER
     * side → the resume is unsafe → restart from zero (the
     * "never splice blindly" guard). At least one validator
     * matching (and none mismatching) proves identity → resume
     * from the durable offset, by range when the server honours
     * it, by skipping the durable prefix when it answers 200
     * (FR-026 refinement — the parallel path already skips on a
     * 200 via `handleRangeIgnored`; the single-stream path is the
     * only one that restarted).
     */
    private fun etagIdentity(etag: String?, etagWeak: String?): String? {
        // The opaque tag, without the `W/` prefix: `W/"abc"` and
        // `"abc"` are the same representation for identity purposes.
        etag?.let { return it.trim().removePrefix("W/").removeSurrounding("\"") }
        etagWeak?.let { return it.trim().removePrefix("W/").removeSurrounding("\"") }
        return null
    }

    /** True when both sides present an ETag identity and they differ. */
    private fun etagMismatch(
        rowEtag: String?, rowEtagWeak: String?,
        probeEtag: String?, probeEtagWeak: String?,
    ): Boolean {
        val row = etagIdentity(rowEtag, rowEtagWeak) ?: return false
        val probe = etagIdentity(probeEtag, probeEtagWeak) ?: return false
        return row != probe
    }

    /** True when the row carries at least one resume validator. */
    private fun hasValidators(
        etag: String?, etagWeak: String?, lastModified: String?, contentHash: String?,
    ): Boolean = etag != null || etagWeak != null || lastModified != null || contentHash != null

    /**
     * B-4 (2026-12-08): the mirror of the both-null guard — the row
     * carries validators but the re-probe returned NONE of them. The
     * three comparison arms all return false when a side is missing,
     * so without this the resume would proceed with zero identity
     * proof and splice blindly onto the old bytes. The resume paths
     * and [handleRangeIgnored] all restart (FILE_CHANGED /
     * RESUME_UNSAFE_NO_VALIDATOR) on this, never resume.
     */
    private fun validatorsVanished(
        rowEtag: String?, rowEtagWeak: String?, rowLastModified: String?, rowContentHash: String?,
        probeEtag: String?, probeEtagWeak: String?, probeLastModified: String?, probeContentHash: String?,
    ): Boolean = hasValidators(rowEtag, rowEtagWeak, rowLastModified, rowContentHash) &&
        !hasValidators(probeEtag, probeEtagWeak, probeLastModified, probeContentHash)

    /** True when both sides present a content hash and they differ. */
    private fun contentHashMismatch(rowHash: String?, probeHash: String?): Boolean =
        rowHash != null && probeHash != null && rowHash != probeHash

    /**
     * B13 (CP-ENG-4, P2-ENG-8): the audio leg's own validator
     * comparison — the exact video-leg arms
     * ([etagMismatch] / Last-Modified / [contentHashMismatch] /
     * [validatorsVanished]), applied to the AUDIO leg's stored
     * validators (`avAudioEtag` / `avAudioEtagWeak` /
     * `avAudioLastModified` / `avAudioContentHash`) against the
     * audio probe's. The row's video-leg ETag / Last-Modified must
     * never validate the audio leg. False when the row carries no
     * audio validators yet (first run — nothing to compare against;
     * the probe's validators are adopted instead, see
     * [downloadAudioLeg]).
     */
    private fun audioValidatorsChanged(row: DownloadEntity, probe: ProbeResult): Boolean {
        if (!hasValidators(
                row.avAudioEtag, row.avAudioEtagWeak, row.avAudioLastModified, row.avAudioContentHash,
            )
        ) return false
        if (etagMismatch(row.avAudioEtag, row.avAudioEtagWeak, probe.etag, probe.etagWeak)) return true
        if (row.avAudioLastModified != null && probe.lastModified != row.avAudioLastModified) return true
        if (contentHashMismatch(row.avAudioContentHash, probe.contentHash)) return true
        if (validatorsVanished(
                row.avAudioEtag, row.avAudioEtagWeak, row.avAudioLastModified, row.avAudioContentHash,
                probe.etag, probe.etagWeak, probe.lastModified, probe.contentHash,
            )
        ) return true
        return false
    }

    /**
     * Shared per-download progress state (T032a): throttles Progress
     * events to the checkpoint cadence across all segment workers.
     * `lastEmitMs` starts at run start, so the first periodic emit waits
     * a full interval; the final emit at completion is unconditional
     * (callers emit it directly, not through here).
     *
     * Phase 2.2: the total is `baseBytes + settledBytes + liveTotal()`
     * (research Decision 8) — `baseBytes` is DONE bytes from previous
     * runs, `settledBytes` is bytes moved from "live" to "settled" when a
     * worker's outcome is processed (added BEFORE its handle is removed,
     * under [mutex], so the total never dips at a steal and is never
     * double-counted), and `liveTotal()` sums the live handles.
     * `segmentCount` / `segmentRanges` carry the supervisor's Room
     * snapshot at emit time (FR-012).
     */
    private class DownloadProgress(
        val intervalMs: Long,
        @Volatile var lastEmitMs: Long,
        @Volatile var lastBytes: Long,
        val baseBytes: Long,
        val liveTotal: () -> Long,
        /**
         * Spec 025 G2 (§26): the live per-part percents (1DM's
         * `DownloadInfo.percents`). Supplied by the supervisor from
         * its segment table + live handles; the default is empty
         * (single-stream emitters have no segment table). Read at
         * emit time, so a split/relaunch is reflected on the next tick.
         * Suspend: the supplier re-reads the durable segment table
         * (one indexed query per tick) and merges the live handle
         * bytes, so the percents are never a stale snapshot.
         */
        val perPartPercents: suspend () -> Map<Int, Float> = { emptyMap() },
        @Volatile var settledBytes: Long = 0,
        @Volatile var segmentCount: Int = 0,
        @Volatile var segmentRanges: List<Pair<Long, Long>> = emptyList(),
        val mutex: Mutex = Mutex(),
    ) {
        /** Supervisor-side snapshot refresh (FR-012): called whenever the Room table changes. */
        fun updateSegments(segments: List<SegmentEntity>) {
            segmentCount = segments.size
            segmentRanges = segments.sortedBy { it.startByte }
                .map { it.startByte to (it.endByte?.plus(1) ?: Long.MAX_VALUE) }
        }
    }

    /** Conflated emit: skips when inside the interval or another worker is emitting. */
    private suspend fun DownloadProgress.maybeEmit(
        id: Long,
        totalBytes: Long?,
        now: Long,
    ) {
        if (now - lastEmitMs < intervalMs) return
        if (!mutex.tryLock()) return
        try {
            if (now - lastEmitMs < intervalMs) return
            val totalDownloaded = baseBytes + settledBytes + liveTotal()
            val elapsed = (now - lastEmitMs).coerceAtLeast(1)
            val bps = (totalDownloaded - lastBytes) * 1_000 / elapsed
            lastEmitMs = now
            lastBytes = totalDownloaded
            emit(id, DownloadEvent.Progress(totalDownloaded, totalBytes, bps, segmentCount, segmentRanges, perPartPercents()))
        } finally {
            mutex.unlock()
        }
    }

    private val workers = ConcurrentHashMap<Long, WorkerHandle>()
    /**
     * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1 — the SW drain):
     * pending service-worker drains, one per download id. Set at
     * enqueue when the request carries a [SwPreparedDrain]; taken
     * (removed) once by the worker that drains it — the drain is
     * single-use, so a second run (a resume after a pause, an
     * engine restart) finds nothing here and falls back to the
     * plain HTTP path. [cancel] removes + closes a drain whose
     * download never started, so a cancelled SW download never
     * leaks the page-side stream. In-memory only, never persisted:
     * a drain cannot survive a process death, and the HTTP fallback
     * is the honest outcome then.
     */
    private val swDrains = ConcurrentHashMap<Long, SwPreparedDrain>()
    /** Live segment handles, keyed per download+segment (pause/cancel reach them here). */
    private val segmentHandles = ConcurrentHashMap<SegmentKey, SegmentHandle>()
    /**
     * Phase 2.4 (FR-013, contract §5): per-host `Retry-After` not-before
     * map, shared by every download. In-memory only, never persisted.
     */
    private val hostWaitRegistry = HostWaitRegistry(nowMs)
    /**
     * Phase 2.4 (T027, research Decision 6): engine-scope refresh
     * awaits, one per download parked in `REFRESHING_LINK`. Gives
     * [cancel] a handle on a wait that has no worker; a cancelled await
     * discards any fresh link that arrives afterwards.
     */
    private val refreshJobs = ConcurrentHashMap<Long, Job>()
    /**
     * Phase 2.4 (FR-010): downloads whose link was just refreshed. A
     * 403/410 on first use of the fresh URL is a failed refresh
     * (FAILED `LINK_EXPIRED`), never a second refresh loop. Consumed on
     * first use — a later expiry is a new expiry.
     */
    private val refreshedIds = ConcurrentHashMap.newKeySet<Long>()
    /**
     * Build-13 phone verdict (2026-12-11): rows whose Referer is poison
     * for their host — the probe got a 403 with the Referer and a
     * 200/206 without it (video.twimg.com rejects a foreign Referer as
     * anti-hotlink). The transfer must send the same working set as the
     * successful probe retry, so [headersFor] strips Referer + Cookie
     * for these ids. In-memory only: a restart re-probes before any
     * transfer and re-derives the record. Never cleared per row — the
     * entry is needed for the row's whole transfer life (including a
     * pause/resume), and the set holds one Long per affected row.
     */
    private val refererStrippedRowIds = ConcurrentHashMap.newKeySet<Long>()
    /**
     * Phase 2.4 (T021, FR-005): per-run host-limit caps, one per live
     * download run. Set when host-limit evidence is emitted (the count
     * of live transferring workers at that moment); the supervisor launch
     * gate becomes `liveWorkers >= min(plannedCap, observedHostLimit)`.
     * Dies with the run, never persisted, never shared across downloads.
     */
    private val observedHostLimits = ConcurrentHashMap<Long, Int>()
    /**
     * Phase 2.2 (T022b, contract §2.5): peak live-worker count per
     * download, updated on every segment-handle register — the SC-004
     * measurement. Entries are tiny (one Int per download id) and are
     * read by tests after the run, so they are kept for the engine's
     * lifetime rather than reaped at fan-out end.
     */
    private val peakLiveWorkers = ConcurrentHashMap<Long, Int>()
    /**
     * Spec 025 gap-fix (2026-12-03, P0): the event bus must NEVER stall
     * a download worker. It used to be a plain SUSPEND-overflow flow:
     * a RUNNING download with a slow live consumer (detail screen open,
     * or a notifier collecting the row) filled the 256 buffer and the
     * next `emit` suspended indefinitely — inside
     * `DownloadProgress.maybeEmit` WHILE HOLDING its mutex (segment
     * path: that worker's segment never advanced, every other worker's
     * `maybeEmit` failed `tryLock()`, live rate + 8-segment bar froze,
     * the download could never complete) and inside the read loop
     * (single-stream path: the whole transfer stalled; playlist shares
     * it via `host.emit`). `DROP_OLDEST` makes `emit` never suspend:
     * the stalest event is dropped instead. Progress is lossy by nature
     * (the worker-handle fields are updated before the emit, and Room
     * checkpoints keep the aggregate % moving), so dropping a Progress
     * event is always the right trade; state events are rare and the
     * detail screen re-syncs from Room on subscribe. (Note: with NO
     * collector at all a replay=0 SharedFlow drops values anyway, so
     * the stall needs a live slow consumer — verified by standalone
     * probes on kotlinx-coroutines 1.11.0, the project's version.)
     */
    private val events = MutableSharedFlow<Pair<Long, DownloadEvent>>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Phase 2.5 (contracts §1.9): live read of the full-speed-when-away
     * toggle, kept in step with `EngineSettings.fullSpeedWhenAway` by
     * the observer in `ready`. Read by the limiter's bypass lambda.
     */
    @Volatile
    private var fullSpeedWhenAwayEnabled: Boolean = false

    /**
     * Phase 2.5 (contracts §1.1): the speed limiter — one global bucket
     * + one per-download bucket per running download. Tests pass a
     * prebuilt limiter via the constructor; otherwise one is built from
     * the (optional) presence provider, defaulting to always-present.
     */
    private val limiter: SpeedLimiter = speedLimiter ?: SpeedLimiter(
        presenceProvider ?: DefaultPresenceProvider(),
    ) { fullSpeedWhenAwayEnabled }

    /**
     * Phase 2.13 (T101, contracts §9.2): the shared read-buffer pool.
     * One pool for the whole engine (read loops + publish copy share
     * it through the publisher wiring) — a per-download pool would
     * defeat the reuse the pool exists for. Built from the tier knob
     * when the constructor did not pass one.
     */
    internal val pool: BufferPool = bufferPool ?: BufferPool(
        bufferSizeBytes = deviceProfile.bufferSizeBytes,
        maxPooled = deviceProfile.maxConcurrentWorkers + 2,
    )

    /**
     * Phase 2.13 (T104, contracts §9.5): the reaction policy. Built
     * from the pool + signals when signals are present; null when no
     * signals are wired — the reactions no-op exactly as before 2.13.
     */
    private val reactor: PressureReactor? = pressureReactor
        ?: deviceSignals?.let { PressureReactor(pool, it) }

    /**
     * Phase 2.13 (T104): live read of the charging-only option, kept
     * in step with `EngineSettings.chargingOnlyDownloads` by the
     * observer in `ready` (same pattern as `fullSpeedWhenAwayEnabled`).
     */
    @Volatile
    private var chargingOnlyEnabled: Boolean = false

    /**
     * Phase 2.13 (T104): downloads refused a start by the pressure
     * gate (thermal ≥ moderate, or charging-only with no charger).
     * A refused start is a deferral, never a drop: when the signals
     * allow starts again, exactly these ids are resumed — nothing
     * else is ever auto-started by a signal change (the T048
     * boot/recovery rule: recovery never auto-starts).
     */
    private val pressureDeferredIds = ConcurrentHashMap.newKeySet<Long>()

    /**
     * Phase 2.13 (T104): whether a NEW transfer may start right now.
     * Thermal ≥ moderate refuses; charging-only refuses while the
     * device is not charging. With no signals wired everything is
     * allowed (the pre-2.13 behaviour — a signal we cannot read must
     * not block a download).
     *
     * CI-fix-35: the thermal decision reads the LIVE signal value,
     * never the reactor's cached `newStartsAllowed` flag. That flag
     * is updated by the reactor's own thermal collector, which
     * subscribes AFTER the `ready` thermal collector that calls
     * [resumePressureDeferred] — so on a MODERATE → NONE transition
     * the resume check could read the still-false flag, skip the
     * deferred resume, and strand the row (the signal never
     * re-emits, so nothing re-triggers it; the reactor collector
     * then flips the flag with no resume). The signal value IS the
     * flag's source of truth (`PressureReactor.onThermal` derives
     * the flag from exactly this value), so reading it directly is
     * the same decision with no cross-collector race. The reactor
     * still owns the connection-cap factors ([pressureCap]); only
     * the start decision moved to the live read.
     */
    private fun canStartNewDownloads(): Boolean {
        if (deviceSignals?.thermalStatus?.value?.let { it >= ThermalStatus.MODERATE } == true) return false
        if (chargingOnlyEnabled && deviceSignals?.isCharging?.value == false) return false
        return true
    }

    /**
     * Phone-verdict-3 fix (B-2): which pressure rule refused the
     * start, in the NetworkWaitReason names the list already shows.
     * Charging first, matching [evaluateNetworkPolicy]'s precedence
     * (charging, battery, thermal). Only called when
     * [canStartNewDownloads] is false, so one of the two holds.
     */
    private fun pressureRefusalReason(): String =
        if (chargingOnlyEnabled && deviceSignals?.isCharging?.value == false) {
            "CHARGING_REQUIRED"
        } else {
            "THERMAL_LIMIT"
        }

    /**
     * Phase 2.13 (T104): resumes exactly the pressure-deferred ids that are still held.
     *
     * CI-fix-38 (Fix 2): remove-after-confirm — the id leaves the
     * deferred set only once a worker is confirmed registered (or
     * the row is no longer in a held status). The old code removed
     * the id BEFORE attempting the start, so a start dropped by
     * `startWorker`'s `putIfAbsent` (a stale handle still
     * registered — e.g. the manual resume's worker unwinding from
     * its gate refusal, or a pause zombie) never re-added it:
     * `runWorker` never ran, so its re-deferral never happened, and
     * no future signal emission re-fired (thermal already NONE) —
     * the row stranded in PAUSED until a manual tap. A dropped
     * start now keeps the id deferred and schedules ONE bounded
     * re-drive ([redrivePressureDeferred]) after the stale handle
     * clears.
     */
    private suspend fun resumePressureDeferred() {
        val ids = pressureDeferredIds.toList()
        for (id in ids) {
            val row = repository.get(id) ?: run {
                pressureDeferredIds.remove(id)
                continue
            }
            // Phase 3.4 (T034): a deferred row re-enters its queue's
            // promotion — it competes for a slot like any QUEUED row.
            if (row.status == DownloadStatus.QUEUED) {
                promoteQueue(row.queueId)
                val current = repository.get(id)
                if (workers.containsKey(id) || current?.status != DownloadStatus.QUEUED) {
                    pressureDeferredIds.remove(id)
                } else {
                    redrivePressureDeferred(id)
                }
            } else if (row.status == DownloadStatus.PAUSED ||
                row.status == DownloadStatus.RETRY_WAIT ||
                row.status == DownloadStatus.WAITING_NETWORK ||
                row.status == DownloadStatus.WAITING_LIMIT
            ) {
                // Phone-verdict-3 fix (B-2): a held row deferred by the
                // pressure gate is a resume the heat refused — a manual
                // resume tap, a scheduled resume, or a retry restart
                // that hit the gate. It must re-start when the phone
                // cools, not strand: promotion has no edge for held
                // rows, so it starts directly, exactly like resume()
                // starts held work (PAUSED → RUNNING is legal, as are
                // RETRY_WAIT / WAITING_* → RUNNING). The worker's own
                // gates re-check on start, so a still-hot phone or a
                // still-disallowed network re-defers / re-parks instead
                // of transferring. RUNNING / PROBING / terminal rows
                // moved on by another path and need no deferred retry.
                if (startWorker(id)) {
                    pressureDeferredIds.remove(id)
                } else {
                    redrivePressureDeferred(id)
                }
            } else {
                pressureDeferredIds.remove(id)
            }
        }
    }

    /**
     * CI-fix-38 (Fix 2): one bounded re-drive of a deferred resume
     * whose start was dropped against a stale handle. Waits for the
     * stale handle to clear (a winding-down worker clears in
     * milliseconds; a stuck one is force-removed after 5 s), then
     * tries the start once. If the start still drops, or the gate
     * still refuses, the id stays deferred for the next signal
     * emission or manual resume — the re-drive never loops.
     */
    private fun redrivePressureDeferred(id: Long) {
        scope.launch {
            clearStaleWorkerHandle(id)
            val row = runCatching { repository.get(id) }.getOrNull() ?: run {
                pressureDeferredIds.remove(id)
                return@launch
            }
            when (row.status) {
                DownloadStatus.PAUSED, DownloadStatus.RETRY_WAIT,
                DownloadStatus.WAITING_NETWORK, DownloadStatus.WAITING_LIMIT,
                -> {
                    if (!canStartNewDownloads()) return@launch
                    if (startWorker(id)) pressureDeferredIds.remove(id)
                }
                DownloadStatus.QUEUED -> {
                    promoteQueue(row.queueId)
                    val current = runCatching { repository.get(id) }.getOrNull()
                    if (workers.containsKey(id) || current?.status != DownloadStatus.QUEUED) {
                        pressureDeferredIds.remove(id)
                    }
                }
                else -> pressureDeferredIds.remove(id)
            }
        }
    }

    /**
     * Phase 2.13 (T104): the supervisor's fan-out cap under the live
     * pressure factors (thermal/battery). The factors only ever shrink
     * the cap — a cool device with the saver off returns the base cap
     * unchanged — and in-flight workers are never killed by a cap
     * change (the cap only bounds future launches/steals).
     */
    private fun pressureCap(baseCap: Int): Int = reactor?.connectionCap(baseCap) ?: baseCap

    /** Test-visible peak live-worker count for one download (0 when never run). */
    internal fun peakLiveWorkers(downloadId: Long): Int = peakLiveWorkers[downloadId] ?: 0

    /**
     * CI-fix-36 probe: whether this id is currently held for a
     * pressure-deferred resume. Test-visible only — no behaviour.
     */
    internal fun isPressureDeferred(id: Long): Boolean = pressureDeferredIds.contains(id)

    /**
     * CI-fix-36 probe: whether a worker handle is currently
     * registered for this id. Test-visible only — no behaviour.
     */
    internal fun hasLiveWorker(id: Long): Boolean = workers.containsKey(id)

    /**
     * Stall-ladder coalescing probe (phone verdict 2026-12-08): the
     * run-local heal connection cap for a live download, or null when
     * no worker is registered / no reduction was applied this run.
     * Test-visible only — no behaviour.
     */
    internal fun healConnectionCapFor(downloadId: Long): Int? = workers[downloadId]?.healConnectionCap

    /** Records a register: peak = max(peak, live handle count for this download). */
    private fun noteWorkerRegistered(downloadId: Long) {
        val live = segmentHandles.keys.count { it.downloadId == downloadId }
        peakLiveWorkers.compute(downloadId) { _, current -> maxOf(current ?: 0, live) }
    }

    /**
     * Startup reconcile (Recovery) + health report; every public call
     * awaits it. Phase 2.3 (contract §7–§8): the database health gate
     * runs BEFORE `reconcile()` — on anything but Healthy, reconcile is
     * skipped entirely, HealthBus reports FAILED with `DB_CORRUPT` /
     * `DB_CHECK_TIMEOUT`, and the engine enters fail-safe mode
     * ([databaseHealthy] = false); no `.part` file is touched on that
     * path and no rebuild is attempted. Otherwise the `RecoveryReport`
     * is emitted as a [DownloadEvent.RecoveryReport] event, one redacted
     * HealLog entry per finding, and a HealthBus report (OK when clean,
     * DEGRADED `RECOVERY_PARTIAL` when any finding needs the user to
     * know); crashed RUNNING rows rest at PAUSED (research Decision 8,
     * option B — no auto-start is built in this phase).
     *
     * CI-fix-40 Lane B-A (root cause, 2026-12-05): this was
     * `scope.async(ioDispatcher) { ... }` started EAGERLY in the
     * property initializer — i.e. DURING construction, before the
     * fields declared below it were initialized (Kotlin runs property
     * initializers in declaration order). Under load the async chain
     * (reconcile → resume → promote → startWorker → runWorker) could
     * reach `runWorker` while the constructing thread was still
     * initializing `networkWaitReasons` (:1625), `resumeAttempts`
     * (:1622) and the policy flags — those fields still held their JVM
     * default (null), so `row.errorReason in networkWaitReasons`
     * (:3113) threw `NullPointerException: ... CollectionsKt.contains,
     * parameter <this>` and the worker failed the row `WORKER_FAILED`
     * within ~30 ms of the restart (CI run 47499495974, probe only).
     * Moving one field above `ready` would only move the crash to the
     * next post-`ready` read (`resumeAttempts.remove(id)`, :3117) —
     * the race is the bug, not the field. Lane B-A fixed it by making
     * `ready` lazy, but that broke the eager-startup contract
     * (RecoveryTest + EngineHarnessTest rely on `ready` running at
     * construction; the parent gate failed 3 startup tests with
     * timeouts), so round 2 reverted the lazy form: the async is now
     * created in the `init` block at the END of the class body.
     * Kotlin runs property initializers and `init` blocks in
     * declaration order, so by then every field is initialized and no
     * async work can read a field that still holds its JVM default —
     * same whole-class coverage as the lazy form, with eager startup
     * preserved. Every public entry point still awaits it first
     * (`enqueue`, `pause`, `resume`, `cancel`, `restartModule`,
     * `awaitReady`).
     */
    private val ready: Deferred<Unit>

    /** Fail-safe rejection (contract §7.3): mutating entry points refuse when the database is unhealthy. */
    private fun requireDatabaseHealthy() {
        if (!databaseHealthy) throw IllegalStateException("DB_CORRUPT")
    }

    // ---- Phase 2.11 network policy (contracts §7, FR-1101–FR-1109) ----

    /**
     * Phase 2.11 (T063/T065/T069): live read of the global Wi-Fi-only
     * rule, kept in step with `EngineSettings.wifiOnlyGlobal` by the
     * observer in `ready`. Read by [currentPolicyDecision].
     */
    @Volatile
    private var wifiOnlyGlobal: Boolean = false

    /**
     * Phase 2.11 (T063/T065/T069): live read of the global metered
     * permission, kept in step with `EngineSettings.allowMeteredGlobal`
     * by the observer in `ready`. Read by [currentPolicyDecision].
     */
    @Volatile
    private var allowMeteredGlobal: Boolean = true

    /**
     * Beta (roaming policy, Settings-lane follow-up): live read of the
     * stop-on-roaming rule, kept in step with
     * `EngineSettings.stopOnRoaming` by the observer in `ready`. Read
     * by [currentPolicyDecision]. Default true (the setting default) —
     * a missing `stop_on_roaming` key reads as ON. This is the
     * engine-level enforcement the app-layer start gate + watcher
     * (NeoState / NeoViewModel) cannot give: the policy parks a
     * RUNNING download the instant the network turns roaming and
     * resumes it when roaming clears, race-free, through the same
     * re-evaluation loop as every other network rule.
     */
    @Volatile
    private var stopOnRoaming: Boolean = true

    /**
     * Phase 2.11 (T063, FR-1101): engine-scope resume jobs, one per
     * download parked in `WAITING_NETWORK`. Gives [pause]/[cancel] and
     * [parkForNetwork] a handle on a wait that has no worker; a
     * cancelled job never restarts its download. A flapping network
     * never stacks resumes: [scheduleResume] cancels the previous job
     * for the id before scheduling a new one.
     */
    private val resumeJobs = ConcurrentHashMap<Long, Job>()

    /**
     * B-8 (2026-12-08): engine-scope cap-rollover re-check jobs, one
     * per queue with a WAITING_LIMIT row. [scheduleLimitRecheck] keeps
     * at most one pending job per queue; the job removes itself when
     * it fires, so a re-park always schedules a fresh one. A
     * cancelled job never restarts anything (it only re-checks).
     */
    private val limitRecheckJobs = ConcurrentHashMap<Long, Job>()

    /**
     * Phase 2.11 (T063, FR-1101): per-download resume-attempt counts
     * for the staggered backoff. Grows only when a resume actually
     * fires (see [scheduleResume]) — a flap that cancels the job
     * before it fires never inflates the delay. Reset when a transfer
     * starts (the runWorker gate), on pause, and on cancel.
     */
    private val resumeAttempts = ConcurrentHashMap<Long, Int>()

    /** The wait reasons the policy stores (a stale `errorReason` is cleared from this set on a gate-pass). */
    private val networkWaitReasons = setOf(
        "WIFI_ONLY", "METERED_NOT_ALLOWED", "CAPTIVE_PORTAL",
        // Beta (roaming policy).
        "ROAMING",
        // Phase 3.14 (T103): the power + VPN wait reasons.
        "CHARGING_REQUIRED", "BATTERY_LOW", "THERMAL_LIMIT", "VPN_REQUIRED",
    )

    /**
     * The pure policy decision for [row] on the current snapshot.
     * A null policy (engines built before 2.11, tests without one)
     * allows everything — the engine behaves exactly as before.
     */
    /**
     * Phase 3.14 (T103): the snapshot the policy actually evaluates —
     * the connectivity snapshot overlaid with the live device signals
     * (charging, battery, thermal). The network policy owns the
     * network half; DeviceSignals owns the power half; the engine is
     * the only place that sees both. Without signals the base snapshot
     * stands (its power defaults are permissive).
     */
    private fun mergedSnapshot(): ConnectivitySnapshot {
        val base = networkPolicy?.snapshot?.value ?: ConnectivitySnapshot.NO_NETWORK
        val signals = deviceSignals ?: return base
        return base.copy(
            isCharging = signals.isCharging.value,
            batteryPct = signals.batteryPct.value,
            thermalStatus = signals.thermalStatus.value,
        )
    }

    private fun currentPolicyDecision(row: DownloadEntity): NetworkDecision {
        val policy = networkPolicy ?: return NetworkDecision.Allowed
        return evaluateNetworkPolicy(row, wifiOnlyGlobal, allowMeteredGlobal, mergedSnapshot(), stopOnRoaming)
    }

    /**
     * Build-13 phone verdict (2026-12-11): repairs rows whose `wifiOnly`
     * flag is a stale snapshot of the old global rule (see the
     * `wifiOnlyGlobal` collector above). Only WAITING_NETWORK rows
     * parked with WIFI_ONLY are touched — a PAUSED row's flag is the
     * user's own state and is left alone (its manual resume re-checks
     * the policy fresh, and the flip's re-evaluate does not touch
     * PAUSED rows by design). RUNNING rows cannot be WIFI_ONLY-parked
     * by definition. The flag clear is durable (a Room write), so the
     * next snapshot cannot re-park the row on the stale flag.
     */
    private suspend fun clearSnapshottedWifiOnlyFlags() {
        for (row in repository.getByStatus(DownloadStatus.WAITING_NETWORK)) {
            if (row.wifiOnly && row.errorReason == "WIFI_ONLY") {
                repository.update(row.copy(wifiOnly = false, updatedAt = nowMs()))
            }
        }
    }

    /**
     * Re-evaluates every download against one connectivity snapshot
     * (contracts §7.1–§7.3, FR-1105/FR-1107). Called on every snapshot
     * emission and every global-rule change.
     *
     * - A RUNNING download that may no longer transfer parks at once
     *   ([requestNetworkPark]); an allowed one keeps transferring.
     * - A WAITING_NETWORK row that became eligible schedules its
     *   staggered resume; one still waiting under a different reason
     *   updates the reason (same wait, new name); the same reason is
     *   a no-op.
     * - QUEUED / PROBING / RETRY_WAIT / PAUSED rows are deliberately
     *   untouched here: a QUEUED row never reaches this loop waiting
     *   (the pre-RUNNING gate parks a refused start straight to
     *   WAITING_NETWORK, which the loop above drives), PROBING has no
     *   park edge, PAUSED is a user decision the network must never
     *   override, and a RETRY_WAIT row parks when its delay elapses
     *   ([waitForRetry]'s post-delay check) — a refused RETRY_WAIT
     *   start parks pre-RUNNING instead (the gate calls
     *   [parkForNetwork] before any transition).
     */
    private suspend fun reevaluateNetworkPolicy(snapshot: ConnectivitySnapshot) {
        for (row in repository.getByStatus(DownloadStatus.RUNNING)) {
            when (val decision = evaluateNetworkPolicy(row, wifiOnlyGlobal, allowMeteredGlobal, snapshot, stopOnRoaming)) {
                is NetworkDecision.Wait -> requestNetworkPark(row.id, decision.reason)
                NetworkDecision.Allowed -> Unit
            }
        }
        for (row in repository.getByStatus(DownloadStatus.WAITING_NETWORK)) {
            when (val decision = evaluateNetworkPolicy(row, wifiOnlyGlobal, allowMeteredGlobal, snapshot, stopOnRoaming)) {
                NetworkDecision.Allowed -> scheduleResume(row.id)
                is NetworkDecision.Wait -> {
                    val reasonName = decision.reason?.name
                    if (row.errorReason != reasonName) {
                        repository.update(row.copy(errorReason = reasonName, updatedAt = nowMs()))
                        emit(row.id, DownloadEvent.StateChanged(DownloadStatus.WAITING_NETWORK, reasonName))
                    }
                }
            }
        }
    }

    /**
     * Asks a running download to park (contracts §7.1–§7.3): sets the
     * in-flight flag + reason on its handle, cancels its live calls,
     * and cancels its job — the same wake-up pattern as [pause].
     * The worker's read loops and the `runWorker`
     * `CancellationException` catch converge on
     * [finalizeNetworkWait], which writes the park. The supervisor job
     * itself is NOT cancelled by the portal path (see the
     * `SegmentOutcome.NetworkWait` handling in [runSegmentWorkers]):
     * that path sets the flag and cancels the segment calls directly,
     * and the supervisor awaits every live worker before returning
     * the park.
     */
    private fun requestNetworkPark(id: Long, reason: NetworkWaitReason?) {
        val handle = workers[id] ?: return
        handle.networkWaitReason = reason
        handle.networkWaitRequested = true
        handle.currentCall.get()?.cancel()
        cancelSegmentCalls(id)
        handle.job?.cancel()
    }

    /**
     * The single durable writer for the network wait (contracts
     * §7.1–§7.3). RUNNING → WAITING_NETWORK with the reason in
     * `errorReason` (null for plain loss); an already-waiting row only
     * updates its reason. B-3 (2026-12-08): the gate runs BEFORE the
     * RUNNING transition, so QUEUED / PAUSED / RETRY_WAIT are legal
     * park sources too — a start the network forbids parks
     * pre-RUNNING instead of flashing RUNNING first (the table
     * carries those edges). The episode counters are discarded (a resume
     * starts a fresh episode — the wait is not a failure), the
     * next-retry instant is cleared, and a stale resume job is
     * cancelled so a flapping network cannot stack resumes. The resume
     * backoff is NOT bumped here — it grows only when a resume
     * actually fires (see [scheduleResume]). Invalid sources (PROBING
     * / terminal) are logged, never silently accepted — the table has
     * no edge into WAITING_NETWORK from them.
     */
    private suspend fun parkForNetwork(row: DownloadEntity, reason: NetworkWaitReason?) {
        val current = repository.get(row.id) ?: return
        val reasonName = reason?.name
        if (current.status == DownloadStatus.WAITING_NETWORK) {
            if (current.errorReason != reasonName) {
                repository.update(current.copy(errorReason = reasonName, updatedAt = nowMs()))
                emit(row.id, DownloadEvent.StateChanged(DownloadStatus.WAITING_NETWORK, reasonName))
            }
            return
        }
        if (current.status != DownloadStatus.RUNNING &&
            current.status != DownloadStatus.QUEUED &&
            current.status != DownloadStatus.PAUSED &&
            current.status != DownloadStatus.RETRY_WAIT
        ) {
            healLog.log("core-engine", "INVALID_TRANSITION", "REPORTED", "APP_ALIVE")
            return
        }
        resumeJobs[row.id]?.cancel()
        repository.update(
            current.copy(
                status = DownloadStatus.WAITING_NETWORK,
                errorReason = reasonName,
                retryCount = 0,
                nextRetryAt = null,
                updatedAt = nowMs(),
            ),
        )
        emit(row.id, DownloadEvent.StateChanged(DownloadStatus.WAITING_NETWORK, reasonName))
        // Gate fix 2026-11-28 (Phase 3+4 verification — the
        // portal-transfer resume stall, proven by the NetworkPolicy
        // diagnostic run): a park that lands while the current snapshot
        // ALREADY allows the row is immediately stale, and the row
        // strands — the snapshot collector only fires on snapshot
        // CHANGES, so no later emission will ever resume it. The case
        // that proved it: the resume's transfer got the harness's
        // one-shot portal page and re-parked AFTER the test had cleared
        // the portal; the single scheduleResume from the clear had
        // already fired, and nothing else could fire again. Schedule
        // the normal staggered resume here instead; the worker's gate
        // re-checks the policy at fire time and re-parks if the portal
        // is still intercepting, and the backoff grows per attempt
        // (resumeAttempts is bumped only when a resume fires), so a
        // persistently-intercepting portal backs off instead of
        // spinning. Guarded on a non-null policy: without one there is
        // no snapshot to disagree with, and the pre-existing behaviour
        // (park sticks until an external resume) is preserved.
        val parked = repository.get(row.id) ?: return
        if (networkPolicy != null &&
            currentPolicyDecision(parked) is NetworkDecision.Allowed
        ) {
            scheduleResume(row.id)
        }
    }

    /**
     * The worker-end finalizer for a network park — the twin of
     * [finalizePause]. Writes the wait (via [parkForNetwork]; a row
     * [waitForRetry] already parked is a no-op there), then releases
     * the worker slot. Runs under NonCancellable: the worker job was
     * cancelled to wake it ([requestNetworkPark]), so the write must
     * complete anyway — exactly like the pause path. [reason] defaults
     * to the handle's requested reason; outcome paths pass their own.
     *
     * The handle is released BEFORE the park, not after: parkForNetwork
     * can schedule a resume (the gate-fix self-resume when the snapshot
     * already allows), and that resume must be able to start a new
     * worker. The old order (park, then remove) let the resume fire
     * while the stale handle was still registered, so startWorker's
     * putIfAbsent silently dropped it and the row stranded in
     * WAITING_NETWORK with no worker and no further trigger — the
     * portal-transfer resume stall, reproduced by PortalResumeProbeTest
     * (worker starts, one portal request, vanishes, no retry for 120 s).
     * The withContext(NonCancellable) around the park suspends this
     * worker, giving the dispatched resume job a window to run first;
     * releasing the handle first closes that window.
     */
    private suspend fun finalizeNetworkWait(
        row: DownloadEntity,
        handle: WorkerHandle,
        reason: NetworkWaitReason? = handle.networkWaitReason,
    ) {
        workers.remove(row.id, handle)
        withContext(NonCancellable) {
            parkForNetwork(row, reason)
        }
        maybeStopHost()
    }

    // ---- Phase 3.5 data cap (T044, contracts §5.4) ----

    /**
     * Checks the queue cap after a committed checkpoint and asks this
     * run to park when it is spent. A store read failure is treated as
     * "not spent" — the accounting already committed in the checkpoint
     * transaction, so a failed read must never park a download or crash
     * the worker; the next checkpoint re-checks.
     */
    private suspend fun maybeParkForLimit(row: DownloadEntity) {
        val store = queueCapStore ?: return
        val queueId = row.queueId ?: return
        val spent = runCatching { store.isCapSpent(queueId, nowMs()) }.getOrDefault(false)
        if (spent) requestLimitPark(row.id)
    }

    /**
     * Asks a running download to park for a spent cap (mirrors
     * [requestNetworkPark]): sets the in-flight flag, cancels its live
     * calls, and cancels its job — the worker's `CancellationException`
     * catch converges on [finalizeLimitPark], which writes the park.
     */
    private fun requestLimitPark(id: Long) {
        val handle = workers[id] ?: return
        handle.limitParkRequested = true
        handle.currentCall.get()?.cancel()
        cancelSegmentCalls(id)
        handle.job?.cancel()
    }

    /**
     * The single durable writer for the limit park (contracts §5.4):
     * RUNNING → WAITING_LIMIT with reason `CAP_SPENT` in `errorReason`.
     * An already-waiting row is a no-op. Invalid sources (QUEUED /
     * PROBING / RETRY_WAIT / PAUSED / terminal) are logged, never
     * silently accepted — the table has no edge into WAITING_LIMIT
     * from them.
     */
    private suspend fun parkForLimit(row: DownloadEntity) {
        val current = repository.get(row.id) ?: return
        if (current.status == DownloadStatus.WAITING_LIMIT) return
        if (current.status != DownloadStatus.RUNNING) {
            healLog.log("core-engine", "INVALID_TRANSITION", "REPORTED", "APP_ALIVE")
            return
        }
        repository.update(
            current.copy(
                status = DownloadStatus.WAITING_LIMIT,
                errorReason = "CAP_SPENT",
                updatedAt = nowMs(),
            ),
        )
        emit(row.id, DownloadEvent.StateChanged(DownloadStatus.WAITING_LIMIT, "CAP_SPENT"))
        healLog.log("core-engine", "CAP_SPENT", "PARKED", "APP_ALIVE")
        // B-8 (2026-12-08): the park is not the end of the story — a
        // lone parked download must resume at the cap rollover without
        // a tap or a restart, so arm the re-check now (a no-op without
        // a cap store, and a no-op when the period has no end).
        current.queueId?.let { scheduleLimitRecheck(it) }
    }

    /** Finalizes a limit park requested mid-run (mirrors [finalizeNetworkWait]). */
    private suspend fun finalizeLimitPark(row: DownloadEntity, handle: WorkerHandle) {
        withContext(NonCancellable) {
            parkForLimit(row)
        }
        workers.remove(row.id, handle)
        maybeStopHost()
    }

    /**
     * Auto-resumes WAITING_LIMIT rows whose queue cap is no longer
     * spent (contracts §5.4): the cap paused them, not a crash, so the
     * next period restarts them without a user tap — WAITING_LIMIT →
     * QUEUED, then the worker starts (the manual-resume path). A row
     * whose cap is still spent stays parked. No store wired → no-op.
     * Called on engine start and on every worker start (any engine
     * activity re-checks the parked rows).
     */
    private suspend fun resumeLimitParked() {
        val store = queueCapStore ?: return
        for (row in repository.getByStatus(DownloadStatus.WAITING_LIMIT)) {
            val queueId = row.queueId ?: continue
            val spent = runCatching { store.isCapSpent(queueId, nowMs()) }.getOrDefault(true)
            if (!spent) {
                val current = repository.get(row.id) ?: continue
                if (current.status != DownloadStatus.WAITING_LIMIT) continue
                repository.update(
                    current.copy(
                        status = DownloadStatus.QUEUED,
                        errorReason = null,
                        updatedAt = nowMs(),
                    ),
                )
                emit(row.id, DownloadEvent.StateChanged(DownloadStatus.QUEUED))
                healLog.log("core-engine", "CAP_RESET", "RESUMED", "APP_ALIVE")
                startWorker(row.id)
            } else {
                // B-8 (2026-12-08): still spent — make sure a re-check
                // is armed for the rollover instant (a no-op when one
                // already is, e.g. armed by the park itself).
                scheduleLimitRecheck(queueId)
            }
        }
    }

    /**
     * B-8 (2026-12-08): arms the cap-rollover re-check for one queue.
     * The job waits until the queue's current cap period ends
     * ([QueueCap.periodEndMs]) and then runs [resumeLimitParked] —
     * the same re-check engine start and worker starts already run —
     * so a lone WAITING_LIMIT row resumes after the cap reset with
     * the app alive, no tap and no restart. At most one pending job
     * per queue: a second arm while one is pending is a no-op (the
     * pending job covers the same period end). No period end (or an
     * end already past) re-checks at once — the store is the
     * authority, not the clock. The wait uses the injected [delayMs]
     * (the same seam the resume backoff uses), so tests observe the
     * scheduled instant from the recorded delays instead of sleeping
     * for it. The job is created LAZY and registered before it
     * starts, so a concurrent arm can never launch a duplicate.
     *
     * Re-arming: a re-check that still finds the cap spent does NOT
     * arm a fresh job for the same period end (in tests the injected
     * delay returns at once, so that would spin; in production the
     * end is already past). It arms one only when the period end has
     * MOVED while this job waited (cap edited mid-wait) and rows are
     * still parked — the fresh job then waits for the new end.
     */
    private fun scheduleLimitRecheck(queueId: Long) {
        if (queueCapStore == null) return
        if (limitRecheckJobs[queueId]?.isActive == true) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var waitedEnd: Long? = null
            try {
                val store = queueCapStore
                waitedEnd = runCatching { store.capFor(queueId) }.getOrNull()?.periodEndMs()
                if (waitedEnd != null) {
                    val waitMs = waitedEnd - nowMs()
                    if (waitMs > 0) delayMs(waitMs)
                }
                resumeLimitParked()
            } finally {
                limitRecheckJobs.remove(queueId, coroutineContext[Job])
            }
            // The re-check ran: arm a fresh job only when the period
            // end moved while this job waited and rows are still
            // parked (see the KDoc — same-end re-arming would spin).
            val currentEnd =
                runCatching { queueCapStore.capFor(queueId) }.getOrNull()?.periodEndMs()
            if (waitedEnd != null && currentEnd != null && currentEnd > waitedEnd) {
                val stillParked = runCatching {
                    repository.getByStatus(DownloadStatus.WAITING_LIMIT)
                }.getOrNull().orEmpty().any { it.queueId == queueId }
                if (stillParked) scheduleLimitRecheck(queueId)
            }
        }
        limitRecheckJobs[queueId] = job
        job.start()
    }

    /**
     * Schedules one staggered resume for a parked download (FR-1101):
     * the delay is the 2.4 backoff number
     * ([ErrorClassifier.backoffMs] — 2 s doubling, 60 s cap, ±25%
     * jitter) at the download's resume-attempt count, so resumes
     * spread instead of thundering-herding the network. A previous
     * pending resume for the id is cancelled first (exactly one
     * pending resume per download). The attempt count grows only when
     * the resume actually fires — a flap that cancels the job before
     * it fires never inflates the delay. After the delay the row is
     * re-read and restarted only if it is still WAITING_NETWORK (the
     * runWorker gate re-checks the policy, so a stale resume can never
     * start a transfer on a disallowed network).
     */
    private fun scheduleResume(id: Long) {
        resumeJobs[id]?.cancel()
        val job = scope.launch {
            try {
                delayMs(resumeDelayMs(resumeAttempts[id] ?: 0, random))
                val current = repository.get(id) ?: return@launch
                if (current.status != DownloadStatus.WAITING_NETWORK) return@launch
                resumeAttempts[id] = (resumeAttempts[id] ?: 0) + 1
                startWorker(id)
            } finally {
                resumeJobs.remove(id, coroutineContext[Job])
            }
        }
        resumeJobs[id] = job
    }

    /**
     * Phase 2.11 (T067, contracts §7.5): true when a 2xx response
     * carries a `text/html` body for a file that is not HTML — a
     * captive-portal answer, never the file. FTP transports return
     * null for `Content-Type`, so the check is HTTP-only by
     * construction. The `text/html` prefix match tolerates parameters
     * (`text/html; charset=utf-8`).
     */
    private fun isPortalAnswer(conn: TransportConnection, row: DownloadEntity): Boolean {
        val contentType = conn.header("Content-Type") ?: return false
        if (!contentType.lowercase().startsWith("text/html")) return false
        return !isHtmlExpected(row)
    }

    // ---- DownloadEngine ----

    /**
     * CI-36: awaits startup (health check + startup reconcile) without
     * any other effect. Tests that seed rows and then run an explicit
     * `Recovery.reconcile()` need the startup reconcile finished first,
     * or the startup reconcile can clamp the seeded row first and the
     * explicit reconcile sees already-clamped state (a race that made
     * ChaosTest's deleted-part leg return VALIDATOR_MISMATCH_PENDING
     * instead of PART_MISSING on CI). Every public method awaits this
     * already; this exposes the wait on its own.
     */
    override suspend fun awaitReady() {
        ready.await()
    }

    override suspend fun enqueue(request: EnqueueRequest): Long {
        ready.await()
        requireDatabaseHealthy()
        // Follow-up fix 2026-11-27: parse with java.net.URI, not
        // java.net.URL — URL rejects the `ftps` scheme (unknown
        // protocol) the engine itself supports (FR-901–FR-908), so
        // every FTPS enqueue threw "malformed URL". URI accepts any
        // scheme; the scheme allow-list lives in transportForScheme.
        // A missing scheme is still malformed (URL rejected it too).
        val parsedUrl = try {
            java.net.URI(request.url)
        } catch (_: Exception) {
            throw IllegalArgumentException("malformed URL: ${request.url}")
        }
        val scheme = parsedUrl.scheme?.lowercase()
            ?: throw IllegalArgumentException("malformed URL: ${request.url}")
        val url = parsedUrl.toString()
        // Phase 2.9 (FR-906): a password embedded in an FTP(S) URL
        // would land in Room (the row stores the URL) — reject it.
        // Credentials come only from a CredentialRef, never from the URL.
        if (scheme == "ftp" || scheme == "ftps") {
            val userInfo = parsedUrl.userInfo
            require(userInfo == null || ':' !in userInfo) {
                "FTP URL must not embed a password; use a credential reference"
            }
        }
        request.expectedHash?.let {
            // Phase 2.7 (FR-703): 32/40/64-char lowercase hex
            // (MD5/SHA-1/SHA-256) — one rule, shared with the repository
            // write path (DownloadValidation), so a hash accepted here is
            // accepted at insert and a malformed one never reaches
            // verification.
            require(com.dreamsofts.neodm.data.DownloadValidation.isValidExpectedHash(it)) {
                "expectedHash must be 32/40/64-char lowercase hex (MD5/SHA-1/SHA-256)"
            }
        }
        // Phase 2.10 (FR-1003): the per-download proxy override is
        // all-or-nothing — host without port (or port without host) is
        // a caller error, not a half-configured proxy (same rule as
        // the row write-time check in DownloadValidation).
        require((request.proxyHost == null) == (request.proxyPort == null)) {
            "proxyHost and proxyPort must both be set or both null"
        }
        val now = nowMs()
        // Spec 025 §9.1 (gap fix 2026-12-03, Gap 2 — session
        // cookies): the hand-off's session cookie value travels on
        // the request as a CharArray, never a String (a data class's
        // toString would print a String into logs). It is moved into
        // the credential store HERE, under a random alias, and only
        // the alias lands on the row — the value never reaches Room,
        // a log, or an IPC extra. The array is wiped immediately
        // after the store (the store copies the value — see
        // KeystoreTinkCredentialStore / InMemoryCredentialStore).
        // A caller-supplied cookieRef wins; no store wired, or a
        // store failure, means the cookie is dropped, never faked.
        val sessionCookieAlias: String? = request.sessionCookie?.let { cookie ->
            try {
                val store = credentialStore
                if (cookie.isEmpty() || store == null) {
                    null
                } else {
                    val alias = "browser-cookie-" + java.util.UUID.randomUUID().toString()
                    val stored = runCatching { store.store(CredentialRef(alias), cookie) }.isSuccess
                    if (stored) alias else null
                }
            } finally {
                cookie.fill('\u0000')
            }
        }
        val effectiveCookieRef = request.cookieRef
            ?: sessionCookieAlias?.let { CredentialRef(it) }
        // Spec 025 §9.1 (gap fix 2026-12-03, Gap 2 — page headers):
        // the page's request headers for this URL, stored on the row
        // as `additionalHeadersJson` (the column existed since v6
        // and was never written). Credential-bearing names are
        // stripped here (the hand-off strips them too — defence in
        // depth); the session cookie above is the only cookie the
        // row ever carries.
        val additionalHeadersJson = HeaderProfiles.encodeAdditionalHeaders(
            request.additionalHeaders.filterKeys { it.lowercase() !in HeaderProfiles.SENSITIVE_HEADER_NAMES },
        )
        // Phase 3.4 (T034): a null queueId means Main, but it must not
        // stay null on the row — the v3→v4 migration backfills old rows'
        // NULL to Main's id, so a new row left NULL would split Main into
        // two promotion groups (null-rows and Main-id rows), each with
        // its own cap. Resolve null to Main's id here: enqueue is the
        // single choke point (every row is created through it). When the
        // database is absent (unit tests over InMemoryRepository, no
        // queues table) the row stays null and promotion treats null as
        // Main with the default cap.
        val queueId = request.queueId ?: resolveMainQueueId()
        // Phase 5.3 (FR-511/512, T114): a playlist never probes and
        // never plans byte ranges — its own enqueue path below.
        if (request.transferKind == TransferKind.PLAYLIST) {
            return enqueuePlaylist(
                request, url, queueId,
                playlistCookieRef = effectiveCookieRef?.alias,
                playlistAdditionalHeadersJson = additionalHeadersJson,
            )
        }
        val id = repository.insert(
            DownloadEntity(
                url = url,
                fileName = request.fileNameOverride ?: "download",
                partPath = "",
                expectedHash = request.expectedHash,
                // Phase 3.11 (FR-3.11-05, T079): sequential mode.
                sequential = request.sequential,
                // Phase 3.14 (T095): the row carries the effective
                // conflict policy — the per-download override, else the
                // global setting at enqueue time — so publishStep
                // never re-reads a setting that may since have changed.
                conflictPolicy = request.conflictPolicy
                    ?: engineSettings?.conflictPolicy?.first() ?: "RENAME",
                // Phase 2.9 (T048/T053): the transport for this URL's
                // scheme, and the credential reference (never the
                // value) the transfer will resolve at connect time.
                transport = transportForScheme(url),
                ftpCredentialRef = request.ftpCredentialRef?.alias,
                // Phase 2.10 (FR-1003): the per-download proxy
                // override (host/port/ref, all nullable — null/null
                // means "use the global proxy").
                proxyHost = request.proxyHost,
                proxyPort = request.proxyPort,
                proxyCredentialRef = request.proxyCredentialRef?.alias,
                // Spec 025 G2 (§26, A/V split): the audio leg's URL —
                // the engine downloads it after the video leg (null =
                // no split; the extractor sets it when it splits).
                audioUri = request.audioUri,
                // Spec 025 Batch F (UX-24): the per-download speed
                // cap from the multi-link dialog (null = unlimited;
                // the limiter reads it at start).
                speedLimitBytesPerSec = request.speedLimitBytesPerSec,
                // Phase 2.11 (FR-1103/FR-1104): the per-download
                // network rules — evaluated by the network policy on
                // every network change.
                wifiOnly = request.wifiOnly,
                allowMetered = request.allowMetered,
                // Phase 4.2 (FR-411): the browser handoff fields — the
                // row columns already exist; the request carries them.
                // cookieRef is the alias only, never a cookie value.
                // (Gap 2, 2026-12-03: the alias is the hand-off's
                // session cookie moved into the credential store above,
                // when one was carried; a caller-supplied ref wins.)
                referrer = request.referrer,
                cookieRef = effectiveCookieRef?.alias,
                userAgent = request.userAgent,
                // Spec 025 §9.1 (gap fix 2026-12-03, Gap 2): the
                // page's request headers, stored as JSON (see above).
                additionalHeadersJson = additionalHeadersJson,
                sourceType = request.sourceType,
                // Spec 022 (S-4 / A-02): the incognito bit — the row
                // column exists since schema v4 (FR-3.13-09); enqueue
                // is the single choke point, so this is where it lands.
                incognito = request.incognito,
                // Spec 025 Batch G1 (§9): the editor's hidden toggle
                // + system-downloader checkbox — the row columns exist
                // (G2 §26); enqueue is the single choke point.
                hidden = request.hidden,
                systemDownload = request.systemDownload,
                // Phase 3.1 (FR-3.1-01/02, FR-3.2-02): the queue,
                // category, and explicit destination the add sheet
                // carries; nulls mean Main / extension-resolved /
                // category folder (T024). The queue null is resolved to
                // Main's id above (T034), so the row never stores it.
                queueId = queueId,
                categoryId = request.categoryId,
                destination = request.destination,
                status = DownloadStatus.QUEUED,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(partDir, "$id.part")
        var row = repository.get(id)!!
            .copy(partPath = partFile.absolutePath, status = DownloadStatus.PROBING, updatedAt = nowMs())
        repository.update(row)
        emit(id, DownloadEvent.StateChanged(DownloadStatus.PROBING))

        // Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1 — the SW drain):
        // a prepared service-worker stream means the bytes only exist
        // behind the page's worker — there is NO probe (a probe would
        // fetch the URL over plain HTTP and 404, or fetch the wrong
        // body). The row carries the drain's expected length as its
        // total (when known) and its source as SERVICE_WORKER, and
        // the drain waits in [swDrains] for the worker. A "Later"
        // add rests PAUSED with the drain still held (a resume
        // drains it then — or falls back to HTTP when it is gone).
        if (request.swPrepared != null) {
            val drain = request.swPrepared
            swDrains[id] = drain
            row = row.copy(
                totalBytes = drain.expectedLength.takeIf { it > 0 },
                finalUrl = url,
                sourceType = SourceType.SERVICE_WORKER,
                status = DownloadStatus.QUEUED,
                updatedAt = nowMs(),
            )
            repository.update(row)
            if (!request.startNow) {
                transition(row, DownloadStatus.PAUSED)
                noteStateChange()
                return id
            }
            emit(id, DownloadEvent.StateChanged(DownloadStatus.QUEUED))
            promoteQueue(row.queueId)
            noteStateChange()
            return id
        }

        val probe = probeWithRetry(url, request.ftpCredentialRef, proxyConfigFor(row), row)
        // E2E run 3 (F09-P0): the probe is a NeoDM-only choke point —
        // 1DM has no pre-transfer probe gate (its engine starts the
        // transfer with length -1 when unknown; FEATURE_MAP §9.2/§11).
        // A transport-only probe failure therefore falls through to a
        // transfer attempt with unknown size (stream mode) instead of
        // FAILED; definitive failures keep their paths below (404 →
        // failRow, 403 → refresh, trap → park).
        val effectiveProbe: ProbeResult
        if (probe == null || probe.failureReason != null) {
            val reason = probe?.failureReason ?: "NETWORK_ERROR"
            // Phase 2.4 (T020/FR-006): a 410 on the very first request
            // (probe) is AUTH_EXPIRED by definition — refresh flow, no
            // retry episode, never a retry loop. A 403 is NOT expired
            // (build-13 phone verdict, 2026-12-11 — see
            // [isAuthExpiredReason]): it falls through below to the
            // honest FAILED write with reason FORBIDDEN.
            if (probe != null && isAuthExpiredReason(reason)) {
                val running = transition(row, DownloadStatus.RUNNING) ?: return id
                enterRefreshingLink(running)
                return id
            }
            // Gate fix 2026-11-28: a 404 on the probe is the same "file
            // gone from this host" as a 404 on the transfer — route it
            // through failRow, which tries the next mirror before
            // failing (PROBING → FAILED is a legal transition; failRow
            // owns the outcome — mirror switch, or FAILED + event).
            if (reason == "NOT_FOUND") {
                failRow(row, reason)
                return id
            }
            if (probe == null || reason == "NETWORK_ERROR") {
                healLog.log(
                    "core-engine", "PROBE_TRANSPORT_FAILED", "FALLTHROUGH_STREAM",
                    "host=${HostWaitRegistry.hostOf(url)} reason=$reason",
                )
                effectiveProbe = ProbeResult(
                    finalUrl = url,
                    redirectTrail = emptyList(),
                    totalBytes = null,
                    rangeSupported = false,
                    etag = null,
                    etagWeak = null,
                    lastModified = null,
                    fileName = row.fileName,
                    mimeType = null,
                    isTrap = false,
                    failureReason = null,
                )
            } else {
                row = row.copy(status = DownloadStatus.FAILED, errorReason = reason, updatedAt = nowMs())
                repository.update(row)
                emit(id, DownloadEvent.Failed(reason))
                return id
            }
        } else {
            effectiveProbe = probe
        }
        if (effectiveProbe.isTrap) {
            // Phase 2.11 (T067, contracts §7.5): the probe answered
            // HTML where a non-HTML file was expected — a captive
            // portal, not a trap file. The download parks in
            // WAITING_NETWORK with CAPTIVE_PORTAL (the state event is
            // the notifier's trigger) and resumes when the portal
            // clears; it never fails fast, and no portal byte is ever
            // written. The row passes through RUNNING first: the table
            // has no PROBING → WAITING_NETWORK row (same pattern as
            // enterRefreshingLink). A genuine HTML download is NOT a
            // trap at all: the row is fresh here (applyProbeAndPlan
            // has not run), so isHtmlExpected(row) sees only the
            // URL-derived name — but the probe's own filename (from
            // Content-Disposition, e.g. page.html) is the evidence.
            // The portal page carries no filename; the genuine file
            // does. Follow-up fix 2026-11-27 (SC-11.3): consult the
            // probe's filename too, and let a genuine .html download
            // fall through to applyProbeAndPlan. The old HTML_TRAP
            // failure for expected-HTML rows is removed — it
            // contradicted T066, which requires a genuine .html
            // download to complete, not fail.
            val genuineHtml = isHtmlExpected(row) || isHtmlFileName(effectiveProbe.fileName)
            if (!genuineHtml) {
                val running = transition(row, DownloadStatus.RUNNING) ?: return id
                if (!request.startNow) {
                    // Phase 3.1 (FR-3.1-02): a "Later" add behind a
                    // portal rests held (PAUSED), never parked — a
                    // parked row would auto-resume when the portal
                    // clears, which breaks the Later promise.
                    transition(running, DownloadStatus.PAUSED)
                    noteStateChange()
                    return id
                }
                parkForNetwork(running, NetworkWaitReason.CAPTIVE_PORTAL)
                return id
            }
        }
        row = applyProbeAndPlan(row, effectiveProbe, request.fileNameOverride, request.requestedConnections, request.contentDisposition)
        if (!request.startNow) {
            // Phase 3.1 (FR-3.1-02): "Later" — the row rests PAUSED
            // via the QUEUED → PAUSED hold (see DownloadStateMachine)
            // and is never auto-promoted until the user starts it.
            // No StateChanged(QUEUED) is emitted: the row was never
            // offered to promotion.
            transition(row, DownloadStatus.PAUSED)
            noteStateChange()
            return id
        }
        emit(id, DownloadEvent.StateChanged(DownloadStatus.QUEUED))
        // Phase 3.4 (T034, FR-3.4-02): the queue dispatcher decides whether
        // this row starts now — a full queue leaves it QUEUED until a slot
        // frees (a completion, a cancel, or a cap change promotes it).
        promoteQueue(row.queueId)
        // Phase 2.12 (T087): an enqueue is a snapshot moment.
        noteStateChange()
        return id
    }

    /**
     * Phase 5.3 (FR-511/512, contracts §10.2, T114): the playlist
     * enqueue path — one enqueue path, no probe, no byte-range planner.
     * The manifest URL is not the file: the row's `totalBytes` stays
     * null (honest unknown — the UI shows segments done/total, never a
     * faked byte total), the file name is the picker's title (or the
     * `download` fallback for a direct engine call), and the segment
     * rows are written to `playlist_segments` before the row is offered
     * to promotion. The preflight here is the estimate rule (G-8):
     * max(512 MiB, 3 × estimate) when the picker knows an estimate,
     * else the 512 MiB floor — a shortfall pauses the row with
     * `OUT_OF_SPACE` before any segment is fetched (B7, CP-ENG-6:
     * resumable, never terminal — the 2.12 auto-resume re-drives it
     * when space returns). The run-time floor re-check lives in the
     * downloader.
     */
    private suspend fun enqueuePlaylist(
        request: EnqueueRequest,
        url: String,
        queueId: Long?,
        // Spec 025 §9.1 (gap fix 2026-12-03, Gap 2): the session
        // cookie alias + page headers, computed by [enqueue] before
        // the branch (the playlist path shares the caller).
        playlistCookieRef: String? = null,
        playlistAdditionalHeadersJson: String? = null,
    ): Long {
        val segments = request.segments
        require(!segments.isNullOrEmpty()) {
            "PLAYLIST enqueue requires a non-empty segment list"
        }
        val dao = playlistSegmentDao ?: database?.playlistSegmentDao()
            ?: throw IllegalStateException("PLAYLIST_UNSUPPORTED: no playlist DAO wired")
        // A key URI without an IV is a malformed input — the parsers
        // always derive one (explicit IV, else the media-sequence IV),
        // so a null here means the caller built the request by hand
        // and missed a field. Reject before any row exists. The
        // audio legs carry the same rule (B8).
        (segments + request.audioSegments.orEmpty()).forEach { segment ->
            require(segment.keyUri == null || segment.keyIvHex != null) {
                "playlist segment with a key URI requires its IV hex"
            }
        }
        val now = nowMs()
        val id = repository.insert(
            DownloadEntity(
                url = url,
                fileName = request.fileNameOverride ?: "download",
                partPath = "",
                expectedHash = request.expectedHash,
                sequential = request.sequential,
                conflictPolicy = request.conflictPolicy
                    ?: engineSettings?.conflictPolicy?.first() ?: "RENAME",
                transport = transportForScheme(url),
                ftpCredentialRef = request.ftpCredentialRef?.alias,
                proxyHost = request.proxyHost,
                proxyPort = request.proxyPort,
                proxyCredentialRef = request.proxyCredentialRef?.alias,
                // Spec 025 Batch F (UX-24): the per-download speed cap
                // (same as the file path — a playlist batch caps too).
                speedLimitBytesPerSec = request.speedLimitBytesPerSec,
                wifiOnly = request.wifiOnly,
                allowMetered = request.allowMetered,
                referrer = request.referrer,
                // Spec 025 §9.1 (gap fix 2026-12-03, Gap 2): the
                // session-cookie alias + page headers, same as the
                // file path (passed in — the playlist enqueue shares
                // the caller). A caller-supplied cookieRef wins.
                cookieRef = playlistCookieRef ?: request.cookieRef?.alias,
                additionalHeadersJson = playlistAdditionalHeadersJson,
                userAgent = request.userAgent,
                sourceType = request.sourceType,
                // Spec 022 (S-4 / A-02): the incognito bit (same choke
                // point as the file path — the playlist row carries it
                // too, so a playlist started from an incognito tab
                // never enters history either).
                incognito = request.incognito,
                queueId = queueId,
                categoryId = request.categoryId,
                destination = request.destination,
                transferKind = TransferKind.PLAYLIST,
                liveRecording = request.liveRecording,
                status = DownloadStatus.QUEUED,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(partDir, "$id.part")
        val row = repository.get(id)!!
            .copy(partPath = partFile.absolutePath, updatedAt = nowMs())
        repository.update(row)
        dao.insertAll(
            segments.mapIndexed { index, segment ->
                PlaylistSegmentEntity(
                    downloadId = id,
                    segmentIndex = index,
                    url = segment.url,
                    byteRange = segment.byteRange?.let {
                        PlaylistSegmentCodec.encodeByteRange(it)
                    },
                    keyRef = segment.keyUri?.let {
                        PlaylistSegmentCodec.encodeKey(it, segment.keyIvHex!!)
                    },
                    initSegmentRef = segment.initSegmentRef?.let {
                        PlaylistSegmentCodec.encodeInit(it, segment.initSegmentByteRange)
                    },
                    tempFile = File(partDir, "$id.seg$index.tmp").absolutePath,
                    state = SegmentState.PENDING,
                    durationMs = segment.durationMs,
                )
            } +
            // B8 (CP-AUDIO, P0-ENG-3): the companion audio legs —
            // stored at the audio index base, so the downloader
            // joins them into the `<part>.audio` leg instead of
            // concatenating them into the video `.part` (the old
            // flat list: two `moov` boxes, audio silently lost).
            // The temp names carry the leg too (`segA`), so a temp
            // listing tells the legs apart at a glance.
            request.audioSegments.orEmpty().mapIndexed { index, segment ->
                PlaylistSegmentEntity(
                    downloadId = id,
                    segmentIndex = PlaylistSegmentCodec.audioSegmentIndex(index),
                    url = segment.url,
                    byteRange = segment.byteRange?.let {
                        PlaylistSegmentCodec.encodeByteRange(it)
                    },
                    keyRef = segment.keyUri?.let {
                        PlaylistSegmentCodec.encodeKey(it, segment.keyIvHex!!)
                    },
                    initSegmentRef = segment.initSegmentRef?.let {
                        PlaylistSegmentCodec.encodeInit(it, segment.initSegmentByteRange)
                    },
                    tempFile = File(partDir, "$id.segA$index.tmp").absolutePath,
                    state = SegmentState.PENDING,
                    durationMs = segment.durationMs,
                )
            },
        )
        // Preflight (G-8): the estimate rule, at enqueue — the only
        // moment the estimate exists.
        val required = request.estimatedTotalBytes?.let {
            maxOf(PlaylistDownloader.PREFLIGHT_FLOOR_BYTES, it * 3)
        } ?: PlaylistDownloader.PREFLIGHT_FLOOR_BYTES
        if (spacePreflight.availableBytes(partDir) < required) {
            // B7 (CP-ENG-6): pause, never fail — a full disk at
            // enqueue is transient; the row keeps its segment list
            // and the 2.12 auto-resume re-drives it when space
            // returns. The max(512 MiB, 3 × estimate) requirement
            // itself is unchanged.
            pauseForSpace(row)
            return id
        }
        if (!request.startNow) {
            // Phase 3.1 (FR-3.1-02): "Later" — the same QUEUED →
            // PAUSED hold as a byte-range row.
            transition(row, DownloadStatus.PAUSED)
            noteStateChange()
            return id
        }
        emit(id, DownloadEvent.StateChanged(DownloadStatus.QUEUED))
        promoteQueue(row.queueId)
        noteStateChange()
        return id
    }

    override suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride?,
        ftpCredentialRef: CredentialRef?,
    ): ProbeResult {
        // Same URL validation as enqueue: a malformed URL is a caller
        // error, never a ProbeResult (the add sheet validates first
        // via DownloadValidation.isValidUrl and never calls this with
        // one — this is the belt-and-braces guard).
        val parsedUrl = try {
            java.net.URI(url)
        } catch (_: Exception) {
            throw IllegalArgumentException("malformed URL: $url")
        }
        parsedUrl.scheme?.lowercase()
            ?: throw IllegalArgumentException("malformed URL: $url")
        // The probe never creates a row, never touches Room, and never
        // starts a worker — it only runs the engine's probe path with
        // the caller's proxy override (or the global proxy when null).
        val config = if (proxyOverride != null) {
            val kind = when (engineSettings?.proxyType?.first()?.lowercase()) {
                "socks" -> ProxyKind.SOCKS
                else -> ProxyKind.HTTP
            }
            ProxyConfig(
                proxyOverride.host,
                proxyOverride.port,
                kind,
                proxyOverride.credentialRef,
            )
        } else {
            proxyConfigFor(null, null, null)
        }
        // probeWithRetry returns null only when the probe itself threw
        // (transport error outside the ProbeResult contract) — the
        // caller still gets a result with a failure reason, never null.
        return probeWithRetry(url, ftpCredentialRef, config)
            ?: failedProbe(url, "NETWORK_ERROR")
    }

    override suspend fun pause(id: Long) {
        ready.await()
        requireDatabaseHealthy()
        val row = repository.get(id) ?: return
        // Phase 2.11 (T062): a download parked in WAITING_NETWORK has
        // no worker handle — pausing it is a direct row transition (the
        // user decision wins over the network wait). The pending resume
        // job is cancelled so the network returning cannot revive it,
        // and the resume backoff is reset (a later resume starts a
        // fresh episode). The wait reason is kept on the row, like
        // finalizePause keeps a pause reason.
        if (row.status == DownloadStatus.WAITING_NETWORK) {
            resumeJobs[id]?.cancel()
            resumeAttempts.remove(id)
            repository.update(
                row.copy(
                    status = DownloadStatus.PAUSED,
                    retryCount = 0,
                    nextRetryAt = null,
                    updatedAt = nowMs(),
                ),
            )
            emit(id, DownloadEvent.StateChanged(DownloadStatus.PAUSED))
            // Phase 2.12 (T087): a user pause is a snapshot moment.
            noteStateChange()
            return
        }
        val handle = workers[id]
        if (handle == null) {
            // Phone verdict 2026-12-08 (Beta.6 build 9): a parallel pause
            // whose worker finalization was dropped left the row RUNNING
            // with no worker registered — every later tap vanished in the
            // old silent return here, and resume was unreachable because
            // the UI only ever saw Running. 1DM cold_cancel parity: with
            // no live worker, persist the user decision directly when the
            // row is in a live state, instead of dropping it. The
            // WAITING_NETWORK row above already takes this direct path
            // (with its resume-job cleanup); RUNNING / RETRY_WAIT /
            // WAITING_LIMIT join it here.
            if (row.status == DownloadStatus.RUNNING ||
                row.status == DownloadStatus.RETRY_WAIT ||
                row.status == DownloadStatus.WAITING_LIMIT
            ) {
                resumeJobs[id]?.cancel()
                resumeAttempts.remove(id)
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Pause persisted without worker id=$id status=${row.status}",
                )
                repository.update(
                    row.copy(
                        status = DownloadStatus.PAUSED,
                        retryCount = 0,
                        nextRetryAt = null,
                        updatedAt = nowMs(),
                    ),
                )
                emit(id, DownloadEvent.StateChanged(DownloadStatus.PAUSED))
                runCatching { snapshotResumeRecord(id, nowMs()) }
                noteStateChange()
            } else {
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Pause ignored id=$id no worker status=${row.status}",
                )
            }
            return
        }
        if (row.status != DownloadStatus.RUNNING && row.status != DownloadStatus.RETRY_WAIT) {
            healLog.logDiagnostic(
                "NeoDM/download",
                "Pause ignored id=$id status=${row.status}",
            )
            return
        }
        val segments = runCatching { repository.getSegments(id) }.getOrNull().orEmpty()
        // CI-fix-38 (A1): the pause request, with the durable state a
        // resume must trust — ids + byte counts, host-only, no URLs.
        val partFile = File(row.partPath)
        healLog.logDiagnostic(
            "NeoDM/download",
            "Pause requested id=$id status=${row.status} durableBytes=${row.downloadedBytes} partLen=${if (partFile.exists()) partFile.length() else 0} segBytes=${segments.sumOf { it.downloadedBytes }} workersPresent=true",
        )
        handle.pauseRequested = true
        handle.currentCall.get()?.cancel()
        // Sim run 5 (S01/S02/S03): cancel the in-flight *attempts*
        // too — a segment worker stalled inside a blocking open has
        // no live connection yet, so currentCall alone cannot wake
        // it (its handle is registered pre-open by the transport).
        handle.pendingCall.get()?.cancel()
        cancelSegmentCalls(id)
        // B10 (CP-ENG-2, P1-ENG-3): cancel EVERY in-flight playlist
        // transfer — `pendingCall` above holds only the latest of up
        // to 8 parallel segment opens, and `cancelSegmentCalls`
        // iterates RANGE `segmentHandles` only, so neither reaches
        // a playlist run. The downloader registers each open attempt
        // and each open body on the handle's set (see
        // [EnginePlaylistHost.playlistCancels]); cancelling a
        // finished transfer is a no-op.
        handle.playlistCancels.toList().forEach { runCatching { it() } }
        // If the worker is parked in a retry delay, cancelling the job
        // wakes it; the worker finalizes the pause (fsync + checkpoint)
        // before the job ends. Joining the job is what makes pause()
        // return only after the checkpoint is committed (FR-024).
        // RANGE mode: a segment may be parked in a per-segment retry
        // delay (up to 60 s) — cancelling the supervisor job wakes it,
        // and its CancellationException path checkpoints the durable
        // offset first. STREAM keeps the exact Phase 1 behaviour.
        // B10 (CP-ENG-2, P1-ENG-3): a PLAYLIST row is parallel in
        // the same sense — its segments run concurrently behind a
        // semaphore and park in the same retry backoffs (up to 300 s
        // Retry-After) and host-gate waits (B9 left
        // pause-during-gate-wait to this batch). The old test
        // (`transferKind == RANGE && segments.size > 1`) never
        // matched a playlist row (its RANGE table is empty), so its
        // job was never cancelled and pause() relied on the 10 s
        // force-finalize, leaving a zombie asleep in backoff.
        val isParallel = row.transferKind == TransferKind.RANGE && segments.size > 1
        val isPlaylist = row.transferKind == TransferKind.PLAYLIST
        if (row.status == DownloadStatus.RETRY_WAIT || isParallel || isPlaylist) handle.job?.cancel()
        // Sim run 5 (S01/S02/S03): the join-start line — a future
        // hang is timestamped in logcat even when nothing else ever
        // logs again (in run 5 the last line was "Pause requested"
        // and then total silence).
        healLog.logDiagnostic("NeoDM/download", "Pause joining worker id=$id")
        try {
            // Sim run 5 (S01/S02/S03): the join used to be unbounded
            // — a segment worker blocked in a header stall never
            // returned, so pause() never returned, finalizePause never
            // ran, and the row stayed RUNNING forever. A pause must
            // never hang the UI call chain: past the bound the pause
            // force-finalizes (1DM does the same unconditionally — it
            // flips the row to PAUSED and releases the work without
            // joining its worker at all). finalizePause is idempotent
            // (it re-reads the row and only transitions RUNNING /
            // RETRY_WAIT), so a worker that unwinds late and finalizes
            // again is a no-op; the job is also cancelled here so a
            // zombie worker unwinds at its next suspension point
            // instead of transferring into a paused row.
            val joined = withTimeoutOrNull(PAUSE_JOIN_TIMEOUT_MS) {
                handle.job?.join()
                true
            } ?: false
            if (!joined) {
                healLog.logDiagnostic("NeoDM/download", "Pause join timed out id=$id")
                handle.job?.cancel()
                finalizePause(row, handle)
            }
            // CI-fix-38 (A2): the pause outcome — whether the worker
            // joined before the bound, and the durable state the
            // resume will trust. A timed-out join leaves the worker
            // alive as a zombie: its handle stays registered
            // (finalizePause no longer removes it), so the resume
            // path can see it and wait it out.
            val after = repository.get(id)
            val afterPart = after?.let { File(it.partPath) }
            healLog.logDiagnostic(
                "NeoDM/download",
                "Pause finalized id=$id joined=$joined timedOut=${!joined} durableBytes=${after?.downloadedBytes} partLen=${if (afterPart?.exists() == true) afterPart.length() else 0} workerAlive=${handle.job?.isActive}",
            )
        } catch (_: CancellationException) {
            // pause() itself was cancelled; the worker still finalizes.
        }
    }

    /**
     * B21 (build-16 phone verdict): prepares a FAILED (or stranded
     * ERROR) row for a MANUAL retry on the same row. The old contract
     * — resume() no-ops on FAILED and the UI fresh-enqueues from
     * `row.url` — duplicated the row and, for a playlist row,
     * downloaded the `.m3u8` manifest itself as a plain file while
     * 430 DONE segments sat orphaned on disk.
     *
     * The row rests at PAUSED (the state machine's sole FAILED
     * outgoing edge) with the failure state cleared, so the normal
     * resume path below starts it by kind: PLAYLIST reuses the
     * segment table (pending = non-DONE), STREAM/RANGE resumes from
     * the part with its stored validators. Fields reset for a fresh
     * episode: `errorReason`, `retryCount`, `queueRetryCount`,
     * `nextRetryAt`, `retriedInSession`, `retryRequested`,
     * `forceStopped`. Everything that names the download's identity
     * or durable progress is untouched: URL/finalUrl, headers and
     * credential refs, validators, `downloadedBytes`, part path,
     * segment tables, and the `maxRetries` cap (configuration, not
     * episode state). Automatic flows never call this — recovery,
     * promotion, and auto-resume still treat FAILED as terminal.
     *
     * Returns the prepared row, the current row when a race already
     * moved it out of FAILED/ERROR, or null when the row is gone.
     */
    private suspend fun prepareManualRetry(row: DownloadEntity): DownloadEntity? {
        val current = repository.get(row.id) ?: return null
        if (current.status != DownloadStatus.FAILED &&
            current.status != DownloadStatus.ERROR
        ) {
            return current
        }
        val prepared = current.copy(
            status = DownloadStatus.PAUSED,
            errorReason = null,
            retryCount = 0,
            queueRetryCount = 0,
            nextRetryAt = null,
            retriedInSession = false,
            retryRequested = false,
            forceStopped = false,
            updatedAt = nowMs(),
        )
        repository.update(prepared)
        emit(row.id, DownloadEvent.StateChanged(DownloadStatus.PAUSED))
        healLog.logDiagnostic(
            "NeoDM/download",
            "Manual retry prepared id=${row.id} was=${current.status} " +
                "reason=${current.errorReason} kind=${current.transferKind} " +
                "durableBytes=${current.downloadedBytes}",
        )
        return prepared
    }

    override suspend fun resume(id: Long) {
        ready.await()
        requireDatabaseHealthy()
        var row = repository.get(id) ?: return
        if (row.status == DownloadStatus.COMPLETED ||
            row.status == DownloadStatus.CANCELLED
        ) {
            return // No-op on completed/cancelled rows.
        }
        if (row.status == DownloadStatus.RUNNING || row.status == DownloadStatus.PROBING) return
        // CI-fix-38 (A3): the resume request, with the durable state
        // it will resume from — ids + byte counts, host-only.
        val resumePart = File(row.partPath)
        healLog.logDiagnostic(
            "NeoDM/download",
            "Resume requested id=$id status=${row.status} durableBytes=${row.downloadedBytes} partLen=${if (resumePart.exists()) resumePart.length() else 0} workersPresent=${workers.containsKey(id)}",
        )
        // B21: a manual resume of a FAILED row retries the SAME row
        // (see prepareManualRetry). The failing worker may still be
        // winding down with its handle registered — clear the stale
        // handle first, exactly like the PAUSED zombie below, or
        // startWorker's putIfAbsent would drop the retry. A stranded
        // ERROR row (no worker) takes the same hold; an ERROR row
        // WITH a worker is mid-episode and the workers check below
        // leaves it to that worker.
        if (row.status == DownloadStatus.FAILED) {
            if (workers.containsKey(id)) clearStaleWorkerHandle(id)
            row = prepareManualRetry(row) ?: return
            if (row.status == DownloadStatus.COMPLETED ||
                row.status == DownloadStatus.CANCELLED ||
                row.status == DownloadStatus.RUNNING ||
                row.status == DownloadStatus.PROBING
            ) {
                return
            }
        } else if (row.status == DownloadStatus.ERROR && !workers.containsKey(id)) {
            row = prepareManualRetry(row) ?: return
        }
        // B-1 (phone verdict #3, 2026-12-04) as amended by the build-13
        // phone verdict (2026-12-11): a resume tap while the refresh
        // await is already running must NOT cancel it and re-drive a
        // fresh refresh. The old re-drive opened a NEW visible referer
        // tab on every tap (the log's tabs 5, 7, 9 — one tab per tap, on
        // top of the tabs the refresh-enters opened), and the user saw
        // nothing happen. The await is already doing the work, and it is
        // bounded by refreshTimeoutMs — a stuck refresher fails the row
        // honestly on timeout instead of stranding it. The tap only
        // tells the user so: the UI toasts "Refreshing link — please
        // wait" from the row state (see NeoViewModel.resume). When no
        // await is running (orphaned REFRESHING_LINK row) this is a
        // no-op and startWorker below launches one fresh.
        if (row.status == DownloadStatus.REFRESHING_LINK) {
            if (refreshJobs.containsKey(id)) {
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Resume during refresh id=$id await already running, not re-driving",
                )
                return
            }
            clearStaleWorkerHandle(id)
        }
        // CI-fix-38 (Fix 1b): a PAUSED row with a still-registered
        // handle is a pause zombie — pause() force-finalized while
        // the worker was stuck (its join timed out), so the handle
        // stays registered and the worker is still alive. A bare
        // `workers.containsKey` early-return would no-op the resume
        // forever (the zombie never clears a latched open). Wait
        // briefly for it to unwind, then force-remove the stale
        // handle so startWorker can register the fresh worker; the
        // zombie's finally removes by (key, value), so it cannot
        // disturb the fresh handle. The zombie itself stays harmless:
        // its pause checks keep answering true until it unwinds.
        if (row.status == DownloadStatus.PAUSED && workers.containsKey(id)) {
            clearStaleWorkerHandle(id)
        }
        if (workers.containsKey(id)) return
        // Phase 3.1 (T006/Q2): a QUEUED row resumes through promotion,
        // never straight to a worker — a direct start would bypass the
        // queue cap (the promotion re-reads the snapshot and starts
        // only up to the cap; rows beyond it stay QUEUED and promote
        // when a slot frees, exactly like an enqueue). Held rows
        // (PAUSED / RETRY_WAIT / WAITING_*) keep the direct start: a
        // manual resume of held work bypasses promotion by design
        // (see promoteQueue's KDoc).
        //
        // Gate fix 2026-11-28 (Phase 3+4 verification): promotion
        // skips rows whose nextRetryAt is in the future (QueuePromotion
        // .nextToStart + promoteQueue's own check — the 2.4 ready()
        // rule). Routing resume() through promotion WITHOUT clearing
        // the wait therefore made a manual resume of a retry-parked
        // row a no-op: RetryHarnessTest's queue-bound leg and
        // RecoveryTest's resume-QUEUED leg both timed out on it (the
        // row stayed QUEUED past the wait, and nothing re-promoted it
        // afterwards — ready()'s auto-start is one-shot at startup).
        // A manual resume IS the bypass: clear the wait (targeted
        // write, same pattern as setStatus) before promoting. The
        // queueRetryCount is untouched — the bound survives the
        // resume, only the wait is waived; a fresh failure re-parks
        // the row with a new nextRetryAt.
        if (row.status == DownloadStatus.QUEUED) {
            if (row.nextRetryAt != null) {
                repository.setNextRetryAt(id, null, nowMs())
            }
            promoteQueue(row.queueId)
            noteStateChange()
            return
        }
        // B-3 (2026-12-08): a manual resume of a WAITING_NETWORK row
        // checks the policy FIRST — when the network still forbids
        // the download, no worker starts (one would instantly
        // re-park); the reason is refreshed on the row and the UI
        // toasts it from the list state instead. A pending scheduled
        // resume is left alone (the auto-redrive still owns it) and
        // the backoff is untouched — the tap changed nothing.
        if (row.status == DownloadStatus.WAITING_NETWORK) {
            val current = repository.get(id) ?: return
            if (current.status == DownloadStatus.WAITING_NETWORK) {
                when (val decision = currentPolicyDecision(current)) {
                    is NetworkDecision.Wait -> {
                        val reasonName = decision.reason?.name
                        if (current.errorReason != reasonName) {
                            repository.update(
                                current.copy(errorReason = reasonName, updatedAt = nowMs()),
                            )
                        }
                        emit(id, DownloadEvent.StateChanged(DownloadStatus.WAITING_NETWORK, reasonName))
                        healLog.logDiagnostic(
                            "NeoDM/download",
                            "Resume refused id=$id status=WAITING_NETWORK reason=$reasonName",
                        )
                        noteStateChange()
                        return
                    }
                    NetworkDecision.Allowed -> Unit
                }
            }
        }
        // Phase 2.11 (T063): a manual resume cancels any pending
        // scheduled resume for this download (the stale job's later
        // startWorker would be a no-op via putIfAbsent, but it must
        // never revive a download the user has since paused or
        // cancelled) and resets the resume backoff — a manual resume
        // starts a fresh episode.
        resumeJobs[id]?.cancel()
        resumeAttempts.remove(id)
        startWorker(id)
        // Phase 2.12 (T087): a resume is a snapshot moment.
        noteStateChange()
    }

    override suspend fun forceStart(id: Long) {
        ready.await()
        requireDatabaseHealthy()
        var row = repository.get(id) ?: return
        if (row.status == DownloadStatus.COMPLETED ||
            row.status == DownloadStatus.CANCELLED
        ) {
            return // No-op on completed/cancelled rows.
        }
        if (row.status == DownloadStatus.RUNNING || row.status == DownloadStatus.PROBING) return
        // B21: a force start on a FAILED row is the same user intent
        // as a manual retry — prepare the same row (see resume())
        // instead of no-oping. A stranded ERROR row likewise.
        if (row.status == DownloadStatus.FAILED) {
            if (workers.containsKey(id)) clearStaleWorkerHandle(id)
            row = prepareManualRetry(row) ?: return
            if (row.status == DownloadStatus.COMPLETED ||
                row.status == DownloadStatus.CANCELLED ||
                row.status == DownloadStatus.RUNNING ||
                row.status == DownloadStatus.PROBING
            ) {
                return
            }
        } else if (row.status == DownloadStatus.ERROR && !workers.containsKey(id)) {
            row = prepareManualRetry(row) ?: return
        }
        // CI-fix-35 (forceStart follow-up to B-1), as amended by the
        // build-13 phone verdict (2026-12-11): same as resume() — a
        // force start while the refresh await is already running must
        // NOT cancel it and re-drive a fresh refresh (the old re-drive
        // opened a new visible referer tab per tap). The await is
        // already doing the work and is bounded by refreshTimeoutMs.
        // When no await is running (orphaned REFRESHING_LINK row) this
        // is a no-op and startWorker launches one fresh.
        if (row.status == DownloadStatus.REFRESHING_LINK) {
            if (refreshJobs.containsKey(id)) {
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Force start during refresh id=$id await already running, not re-driving",
                )
                return
            }
            clearStaleWorkerHandle(id)
        }
        // CI-fix-38 (Fix 1b): same zombie handling as resume() — a
        // PAUSED row with a still-registered handle must not no-op
        // the force start against the stale handle.
        if (row.status == DownloadStatus.PAUSED && workers.containsKey(id)) {
            clearStaleWorkerHandle(id)
        }
        if (workers.containsKey(id)) return
        // Spec 025 G1 (UX-14): a force start is the user's explicit
        // override of the queue cap — the worker starts NOW, for a
        // QUEUED row as well as a held one. The retry wait is
        // cleared, like a manual resume; the queueRetryCount bound
        // survives (a fresh failure re-parks the row).
        if (row.nextRetryAt != null) {
            repository.setNextRetryAt(id, null, nowMs())
        }
        resumeJobs[id]?.cancel()
        resumeAttempts.remove(id)
        startWorker(id)
        noteStateChange()
    }

    override suspend fun removeLeftoverParts(): Int {
        ready.await()
        // Spec 025 G1 (UX-13): orphaned `.part` files — the part dir
        // holds one `<id>.part` per live row; anything else is a
        // killed download's leftover. Live rows' `.part` files are
        // never touched (their path is in the repository's set).
        val live = repository.getPartPaths()
        var removed = 0
        val files = runCatching { partDir.listFiles() }.getOrNull() ?: return 0
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".part")) continue
            if (file.absolutePath in live) continue
            if (runCatching { file.delete() }.getOrDefault(false)) removed++
        }
        return removed
    }

    /**
     * Spec 025 §10 (final re-audit F-1, 2026-12-03): holds a
     * service-worker drain for a manual refresh confirm — the
     * next worker start takes it from [swDrains] instead of
     * fetching over HTTP. Called by the refresh confirm only
     * after the row was read, so a drain is never stored for a
     * row that no longer exists.
     */
    override fun attachSwDrain(id: Long, drain: SwPreparedDrain) {
        swDrains[id] = drain
    }

    override suspend fun cancel(id: Long) {
        ready.await()
        // Phase 2.4 (T027/T030): cancelling a download parked in
        // REFRESHING_LINK cancels its engine-scope refresh await; any
        // fresh link arriving afterwards is discarded.
        refreshJobs[id]?.cancel()
        // Phase 2.11 (T063): cancelling a download parked in
        // WAITING_NETWORK cancels its pending scheduled resume the same
        // way, and resets the resume backoff.
        resumeJobs[id]?.cancel()
        resumeAttempts.remove(id)
        // Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1): a pending
        // service-worker drain whose download never started is
        // released here — a cancelled SW download must never leak
        // the page-side stream (a running drain closes itself in
        // its finally; only the never-started one needs this).
        swDrains.remove(id)?.let { drain -> runCatching { drain.close() } }
        val handle = workers[id]
        val row = repository.get(id) ?: return
        if (DownloadStateMachine.isTerminal(row.status)) return
        if (handle != null) {
            handle.cancelRequested = true
            handle.currentCall.get()?.cancel()
            cancelSegmentCalls(id)
            // B10 (CP-ENG-2): the same hole as pause() — a cancel
            // during parallel playlist opens must wake every segment,
            // not just the latest open in `pendingCall`.
            handle.playlistCancels.toList().forEach { runCatching { it() } }
            handle.job?.cancel()
            try {
                handle.job?.join()
            } catch (_: CancellationException) {
                // Join rethrows if the job was cancelled; finalize below anyway.
            }
        }
        val current = repository.get(id) ?: return
        if (current.status != DownloadStatus.CANCELLED) {
            deletePartAndPending(current)
            repository.update(
                current.copy(
                    status = DownloadStatus.CANCELLED,
                    errorReason = null,
                    updatedAt = nowMs(),
                ),
            )
            emit(id, DownloadEvent.StateChanged(DownloadStatus.CANCELLED))
        }
        // Remove only if this handle is still the registered one: a
        // finished worker must never drop a newer worker's handle.
        if (handle != null) workers.remove(id, handle)
        maybeStopHost()
    }

    override suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?) {
        ready.await()
        requireDatabaseHealthy()
        // Contracts §1.8 / FR-507: the floor is 1 KiB/s — the same clamp
        // DataStoreEngineSettings applies to the global cap, so a stored
        // cap always equals the enforced cap. Null/0 = unlimited.
        val clamped = when {
            bytesPerSec == null || bytesPerSec == 0L -> null
            bytesPerSec < DataStoreEngineSettings.MIN_SPEED_LIMIT_BPS ->
                DataStoreEngineSettings.MIN_SPEED_LIMIT_BPS
            else -> bytesPerSec
        }
        // Targeted single-column write (not a whole-row update): this API
        // is called while the download is RUNNING, and a whole-row write
        // could clobber a concurrent status transition by the worker.
        repository.setSpeedLimitBytesPerSec(id, clamped, nowMs())
        // Swap the live bucket only for a running download: a queued
        // download's cap is applied when its worker starts (runWorker),
        // and swapping here would leak a bucket until its first run.
        if (workers.containsKey(id)) limiter.setDownloadRate(id, clamped)
    }

    override fun observe(id: Long): Flow<DownloadEvent> = flow {
        val row = repository.get(id)
        if (row != null) emit(DownloadEvent.StateChanged(row.status, row.errorReason))
        events.filter { it.first == id }.map { it.second }.collect { emit(it) }
    }

    override fun observeAll(): Flow<List<DownloadSummary>> =
        combine(
            repository.observeAll(),
            repository.observeSegmentProgress(),
            repository.observePlaylistSegmentCounts(),
        ) { rows, segmentRows, playlistCounts ->
            // B24: one grouped segment flow + one SQL tally flow feed
            // every card. Grouping here (once per emission) keeps the
            // list free of per-row queries; playlist rows never load
            // their hundreds of segment entities just for a count.
            val partsByDownload = segmentRows.groupBy { it.downloadId }
            val countsByDownload = playlistCounts.associateBy { it.downloadId }
            val queuePositions = summaryQueuePositions(rows)
            rows.map {
                DownloadSummary(
                    id = it.id,
                    fileName = it.fileName,
                    status = it.status,
                    downloadedBytes = it.downloadedBytes,
                    totalBytes = it.totalBytes,
                    // Phase 3.2 (T006/Q4): the live rate from the
                    // worker handle (0 when no worker is running);
                    // the queue/category ride from the row itself.
                    bytesPerSecond = workers[it.id]?.lastBytesPerSecond ?: 0,
                    categoryId = it.categoryId,
                    queueId = it.queueId,
                    incognito = it.incognito,
                    // Beta Bug 3: the row's failure / wait reason rides
                    // to the UI so a stuck row can say why (never a
                    // guessed stage).
                    errorReason = it.errorReason,
                    // Spec 025 G2 (§26): the live per-part percents
                    // from the worker handle (empty when idle), the
                    // aggregate percent (null when the total is
                    // unknown — a stream), and the row's §26 flags.
                    perPartPercents = workers[it.id]?.lastPerPartPercents ?: emptyMap(),
                    // Build 14 phone verdict, Bug 1 (2026-12-11):
                    // the live skip position, from the worker handle
                    // (0 / 0 when idle or not skipping).
                    skippedBytes = workers[it.id]?.lastSkippedBytes ?: 0,
                    skipTotalBytes = workers[it.id]?.lastSkipTotalBytes ?: 0,
                    // Build 14 phone verdict, improvements 1+2
                    // (2026-12-11): resume support is the row's
                    // probe-time `acceptRanges`; parallelism is the
                    // stored kind (RANGE = split, >= 2 segments).
                    resumeSupported = it.acceptRanges,
                    isParallel = it.transferKind == TransferKind.RANGE,
                    percent = it.totalBytes?.takeIf { total -> total > 0 }?.let { total ->
                        (it.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    },
                    url = it.url,
                    isStream = it.isStream,
                    hidden = it.hidden,
                    fileMissing = it.fileMissing,
                    // B24 card data: kind chooses the progress shape;
                    // durable parts survive pause/failure; playlist
                    // tallies drive the tick strip + exact count;
                    // conversion/host/queue position/date complete
                    // the approved card without another read path.
                    transferKind = it.transferKind,
                    partProgress = summaryPartProgress(
                        partsByDownload[it.id].orEmpty(),
                        it.totalBytes,
                    ),
                    playlistSegmentsDone = countsByDownload[it.id]?.doneCount ?: 0,
                    playlistSegmentsTotal = countsByDownload[it.id]?.totalCount ?: 0,
                    conversionNeeded = it.conversionNeeded,
                    host = HostWaitRegistry.hostOf(it.finalUrl ?: it.url).orEmpty(),
                    queuePosition = queuePositions[it.id],
                    updatedAt = it.updatedAt,
                )
            }
        }

    // ---- Worker ----

    /**
     * CI-fix-38 (Fix 1b / Fix 2): waits briefly for a stale worker
     * handle to clear, then force-removes it if it is still stuck.
     * A handle is stale when its worker already finalized the row
     * (a pause zombie: [finalizePause] keeps it registered so the
     * worker stays visible) or is winding down (a gate refusal
     * returning, a refresh await ending). The old worker's finally
     * removes by (key, value), so it cannot remove a fresh handle
     * registered after this force-remove. Returns true when no
     * handle remains registered.
     */
    private suspend fun clearStaleWorkerHandle(id: Long): Boolean {
        withTimeoutOrNull(5_000) {
            while (workers[id] != null) delay(10)
        }
        workers[id]?.let { stale -> workers.remove(id, stale) }
        return workers[id] == null
    }

    private fun startWorker(id: Long): Boolean {
        // Fail-safe mode (contract §7.3): no worker starts on an
        // unhealthy database — the public entry points already reject,
        // this is the belt-and-braces guard for the ready republish loop.
        if (!databaseHealthy) return false
        // Register the handle BEFORE launching: the old launch-then-put
        // order let the worker coroutine run first, see no handle in the
        // map and return silently, stranding the row in QUEUED forever
        // (proven by a timeout diagnostic: QUEUED row, probe only, no
        // download request, no retries). putIfAbsent is the atomic guard
        // against two concurrent starts for the same id.
        val handle = WorkerHandle()
        val existing = workers.putIfAbsent(id, handle)
        if (existing != null) {
            // CI-fix-38 (Fix 2 / A8): a dropped start is never
            // silent — the caller decides whether to re-drive it
            // (resumePressureDeferred keeps the id deferred), and
            // the drop is visible in the phone Debug export.
            healLog.logDiagnostic(
                "NeoDM/download",
                "Start dropped id=$id staleHandlePresent=true jobActive=${existing.job?.isActive} pauseRequested=${existing.pauseRequested}",
            )
            return false
        }
        // Phase 3.5 (T044): any engine activity re-checks the parked
        // rows — a WAITING_LIMIT row whose cap period rolled over
        // resumes without a user tap. Async and store-guarded (no-op
        // without a cap store), so it never blocks the start.
        scope.launch { resumeLimitParked() }
        handle.job = scope.launch(ioDispatcher) { runWorker(id, handle) }
        return true
    }

    /** Main's row id, or null when the database/queue is absent (tests). */
    private suspend fun resolveMainQueueId(): Long? =
        runCatching { database?.queueDao()?.getByName(QueueEntity.MAIN_NAME)?.id }.getOrNull()

    /**
     * Phase 3.4 (T034, FR-3.4-02/03, contracts §4.2): queue promotion —
     * the only place concurrency is enforced. Starts QUEUED rows for one
     * queue, in `priority DESC, createdAt ASC` order, up to the queue's
     * effective cap. The decision (which ids) comes from one Room
     * transaction ([DownloadRepository.getPromotionSnapshot]); the
     * `startWorker` calls happen after, idempotent via `putIfAbsent`.
     *
     * The running count unions the Room RUNNING rows with the live worker
     * handles in a transfer state (RUNNING/PROBING): a worker registers
     * its handle synchronously in [startWorker], before its row reaches
     * RUNNING, so the row count alone lags a burst of enqueues and would
     * over-promote (the SC-3.4.1 "never exceed 4 RUNNING" leg enqueues 10
     * items at once). A handle for a VERIFYING/PUBLISHING row holds no
     * transfer slot and is not counted.
     *
     * Each picked id is re-read fresh before starting: the snapshot is
     * stale the moment it is read, and a user pause/cancel in between
     * must win over promotion. Rows with a future `nextRetryAt` are never
     * promotable (the 2.4 `ready()` rule, replicated in
     * [QueuePromotion.nextToStart]).
     *
     * Deliberately NOT gated here (documented edges, see the chunk log):
     * manual `resume()` of a PAUSED row, `scheduleResume` of a
     * WAITING_NETWORK row, and `resumeAfterRefresh` of a REFRESHING_LINK
     * row start their worker directly — they resume held work, and the
     * state table has no PAUSED → QUEUED row for a resume to go through.
     * The 2.4 delayed restart also stays a direct `startWorker` (T039):
     * the 30 s delay IS the due-ness, and routing it through promotion
     * would strand the item when the delay elapses early.
     */
    private suspend fun promoteQueue(queueId: Long?) {
        if (!databaseHealthy) return
        val snapshot = runCatching { repository.getPromotionSnapshot(queueId) }.getOrNull() ?: return
        val effectiveCap = QueuePromotion.effectiveCap(
            queueMaxConcurrent?.invoke(queueId),
            deviceProfile.parallelFiles,
        )
        // Live transfer handles for this queue (see the KDoc above).
        val liveTransfer = workers.keys.count { id ->
            val row = runCatching { repository.get(id) }.getOrNull() ?: return@count false
            row.queueId == queueId &&
                (row.status == DownloadStatus.RUNNING || row.status == DownloadStatus.PROBING)
        }
        val runningCount = maxOf(snapshot.runningCount, liveTransfer)
        val toStart = QueuePromotion.nextToStart(snapshot.queued, runningCount, effectiveCap, nowMs())
        for (id in toStart) {
            val current = runCatching { repository.get(id) }.getOrNull() ?: continue
            if (current.status != DownloadStatus.QUEUED) continue
            if (current.queueId != queueId) continue
            if ((current.nextRetryAt ?: 0L) > nowMs()) continue
            startWorker(id)
        }
    }

    /**
     * Phase 3.4 (T034): promote every queue that has QUEUED rows (the
     * null key is Main). Used at engine start and wherever the affected
     * queue is not known; single-queue triggers call [promoteQueue].
     */
    private suspend fun promoteAllQueues() {
        val queued = runCatching { repository.getByStatus(DownloadStatus.QUEUED) }.getOrNull() ?: return
        for (queueId in queued.map { it.queueId }.distinct()) {
            promoteQueue(queueId)
        }
    }

    /** Saturating ×2 (B-7: the 2× free-space reserve must never overflow). */
    private fun Long.timesTwoSaturating(): Long =
        if (this > Long.MAX_VALUE / 2) Long.MAX_VALUE else this * 2

    private suspend fun runWorker(id: Long, handle: WorkerHandle) {
        try {
            if (faultHooks?.failDbOpen == true) {
                throw IOException("injected: db open failed")
            }
            var row = repository.get(id) ?: return
            if (DownloadStateMachine.isTerminal(row.status)) return

            // Publish-recovery rows go straight to publish (T033).
            if (row.status == DownloadStatus.VERIFYING) {
                publishStep(row, handle)
                return
            }

            // Phase 2.4 (T032): a REFRESHING_LINK row re-enters the refresh
            // wait — it must not start transferring, only resume waiting.
            // A wait already running (started by `ready`) is not doubled.
            if (row.status == DownloadStatus.REFRESHING_LINK) {
                if (!refreshJobs.containsKey(id)) {
                    emit(id, DownloadEvent.LinkExpired(row.referrer, row.fileName, row.totalBytes, row.etag))
                    if (linkRefresher == null) {
                        failRow(row, "LINK_EXPIRED")
                    } else {
                        launchRefreshAwait(row)
                    }
                }
                return
            }

            // Free-space preflight (FR-018): insufficient → do not start.
            // Phase 2.13 (T104): the pressure gate runs before the
            // preflight — thermal ≥ moderate or charging-only without a
            // charger refuses the start. The row stays PAUSED/QUEUED and
            // the id is deferred until the signals allow starts again
            // (the VERIFYING / REFRESHING_LINK paths above are not gated:
            // finishing a verified publish costs no transfer).
            // Phone-verdict-3 fix (B-2): the refusal used to be silent
            // — no event, no HealLog, no toast — so a hot-phone resume
            // looked exactly like a stuck resume. It now logs, names
            // the reason on the row (the list shows it, Beta Bug 3
            // pattern; the worker clears it on the next gate pass,
            // see the networkWaitReasons clear below), and emits the
            // refusal so the UI can toast on it.
            if (!canStartNewDownloads()) {
                pressureDeferredIds.add(id)
                val refusalReason = pressureRefusalReason()
                healLog.log("core-engine", "PRESSURE_DEFERRED", "DEFERRED", refusalReason)
                // CI-fix-38 (A7): the refusal on the diagnostic sink
                // too, so the phone Debug export shows why the start
                // was refused and that the id is deferred.
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Gate refused id=$id reason=$refusalReason deferredSet=${pressureDeferredIds.contains(id)}",
                )
                repository.update(row.copy(errorReason = refusalReason, updatedAt = nowMs()))
                emit(id, DownloadEvent.PressureDeferred(refusalReason))
                return
            }
            val totalBytes = row.totalBytes
            if (totalBytes != null) {
                when (val pre = spacePreflight.check(partDir, totalBytes)) {
                    is PreflightResult.Insufficient -> {
                        // B7 (CP-ENG-6): pause, never fail — the 2×
                        // requirement itself is unchanged, but a
                        // transiently full phone no longer kills a
                        // download that already holds durable bytes.
                        // The row is re-driven by the 2.12
                        // auto-resume (or a manual resume); promotion
                        // only ever starts QUEUED rows, so a paused
                        // row cannot spin the promotion loop.
                        pauseForSpace(row)
                        return
                    }
                    else -> Unit
                }
                // Build 14 phone verdict, Bug 2 (2026-12-11): the
                // B-7 (2026-12-08) 2× reservation is GONE from the
                // `.part` file — `reserve()` grew the part to
                // `2 × totalBytes` on the first worker start, so
                // `partFile.length()` read 2× the file size from the
                // first pause on (build 14 log: partLen=2494465980
                // for a 1247232990-byte file) and really allocated
                // 2.5 GB for a 1.2 GB download. The final file was
                // never corrupt (the writer is positional and publish
                // truncates to totalBytes), but the length invariant
                // — part length == downloaded bytes — was broken for
                // every diagnostic and recovery path that reads it.
                // The 2× free-space START check above stays, and the
                // publish-time re-check (publishStep) stays: a
                // nearly-full phone now pauses with OUT_OF_SPACE at
                // publish instead of failing at 100% (the pinned
                // fallback — a resume retries the publish), rather
                // than holding 2× disk for the whole transfer.
            }

            // Phase 2.11 (T063, contracts §7.1–§7.3): the network gate
            // — the single place a worker decides whether this run may
            // transfer. B-3 (2026-12-08): it runs BEFORE the RUNNING
            // transition (and before the execution host starts), so a
            // start the network forbids parks pre-RUNNING — the row
            // never flashes Running → Waiting on a flapping snapshot.
            // A download that cannot start on the current network parks
            // in WAITING_NETWORK (QUEUED / PAUSED / RETRY_WAIT are
            // legal park sources now) instead of opening a connection
            // it must not use, with the wait reason on the row (the
            // list shows it). The gate is re-checked on every worker
            // start (resume, refresh, scheduled resume), so a stale
            // park can never start a transfer.
            // Invariant: every row reaching a worker was probed at
            // enqueue (the probe runs synchronously before the first
            // startWorker), so finalUrl is always set here — there is
            // no unprobed resume path to handle.
            when (val decision = currentPolicyDecision(row)) {
                is NetworkDecision.Wait -> {
                    parkForNetwork(row, decision.reason)
                    return
                }
                NetworkDecision.Allowed -> Unit
            }

            executionHost?.start()
            reportHealth(Health.OK, null)
            // The table's path is QUEUED → PROBING → RUNNING (data-model.md):
            // a fresh download is QUEUED after its probe, so it must pass
            // through PROBING — QUEUED → RUNNING is not a legal transition
            // and would silently strand the row in QUEUED forever. A resume
            // (PAUSED → RUNNING) is legal directly. A refresh-resumed row
            // is ALREADY RUNNING (contract §3: REFRESHING_LINK → RUNNING
            // is persisted by applyRefreshedLink before the worker starts)
            // — the table has no RUNNING → RUNNING self-loop, so the
            // transition must be skipped, not attempted: attempting it
            // returns null and the worker returns silently, stranding the
            // resumed download in RUNNING with no worker.
            if (row.status == DownloadStatus.QUEUED) {
                row = transition(row, DownloadStatus.PROBING) ?: return
            }
            if (row.status != DownloadStatus.RUNNING) {
                row = transition(row, DownloadStatus.RUNNING) ?: return
            }
            // Phase 2.4 (FR-014): a re-try restart leaves RETRY_WAIT /
            // queue-end behind — its nextRetryAt must not linger on a
            // RUNNING row.
            if (row.nextRetryAt != null) {
                row = row.copy(nextRetryAt = null, updatedAt = nowMs())
                repository.update(row)
            }

            // B-3: the gate already ran (pre-RUNNING, above) and passed
            // — this run earned a transfer. A gate-pass clears a stale
            // wait reason left by an earlier park (until a transfer
            // starts, the row's errorReason is the last wait's reason)
            // and resets the resume backoff. No bucket is created for
            // a parked download (the limiter setup below never runs
            // for it — the gate returned before it).
            if (row.errorReason in networkWaitReasons) {
                row = row.copy(errorReason = null, updatedAt = nowMs())
                repository.update(row)
            }
            resumeAttempts.remove(id)

            // Phase 2.12 (T095): chaos `.part` damage — once per run,
            // the file is deleted or truncated before the transfer
            // starts (simulates external damage while the app was
            // dead, discovered mid-run). The worker writes at absolute
            // offsets from the durable offset, so the damaged range is
            // a hole: the next start's reconcile clamps it and
            // re-downloads only the affected part, and a hole that
            // survives to publish fails the hash check honestly
            // (nothing is published from a damaged file).
            if (faultHooks?.deletePart == true && !handle.partDamagedInjected) {
                handle.partDamagedInjected = true
                runCatching { File(row.partPath).delete() }
            } else if (faultHooks?.truncatePart == true && !handle.partDamagedInjected) {
                handle.partDamagedInjected = true
                runCatching {
                    val partFile = File(row.partPath)
                    if (partFile.exists()) {
                        RandomAccessFile(partFile, "rw").use { it.setLength(it.length() / 2) }
                    }
                }
            }

            // Phase 2.5 (T019): the per-download bucket is created when
            // the download enters RUNNING, from the row's stored cap
            // (null = no bucket). A resume re-applies the stored cap; a
            // mid-download change swaps it live via
            // [setDownloadSpeedLimit]. The bucket is pruned in the
            // finally below when the download leaves RUNNING, so no
            // bucket leaks past its download (FR-511).
            // Gate fix 2026-11-27: re-read the row here — the `row`
            // above was read before the probe, so a cap set by
            // setDownloadSpeedLimit while the worker was probing would
            // be read as null and the live-swapped bucket silently
            // removed, leaving the download uncapped (proven by the
            // presence test: the harness served all 64 MiB in ~1 s at
            // a 2 MiB/s cap, then the test's Progress window never saw
            // a sample). The DB is the source of truth for the cap at
            // RUNNING entry; a later setDownloadSpeedLimit still swaps
            // it live (workers.containsKey is true by then).
            limiter.setDownloadRate(id, repository.get(id)?.speedLimitBytesPerSec)

            // Phase 2.6 (T035/FR-605): the transfer clock starts here —
            // the completion consumer derives the throughput sample from
            // this timestamp and the final byte count.
            handle.transferStartedAtMs = nowMs()

            // Phase 5.3 (FR-511/512, T115): a PLAYLIST row runs the
            // segment coordinator — the pressure gate, network gate,
            // and limiter setup above apply unchanged; the totalBytes
            // preflight above is skipped (a playlist's byte total is
            // unknown until it completes).
            if (row.transferKind == TransferKind.PLAYLIST) {
                // CI-fix-38 (C1): the playlist dispatch carries the
                // same line as the byte-range dispatch below.
                val playlistSegments = runCatching {
                    (playlistSegmentDao ?: database?.playlistSegmentDao())
                        ?.getSegments(id)?.size ?: -1
                }.getOrNull() ?: -1
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Worker dispatch id=$id kind=PLAYLIST segments=$playlistSegments isParallel=false swDrainTaken=false",
                )
                runPlaylist(row, handle)
                return
            }

            // Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1 — the SW
            // drain): a pending service-worker drain serves this
            // download instead of HTTP — the worker already agreed
            // to serve the bytes, and a plain fetch would 404. The
            // pressure gate, network gate, and limiter setup above
            // apply unchanged; the drain runs instead of the
            // parallel/single-stream dispatch. A drain that fails
            // (the page navigated away, the worker dropped it)
            // falls back to the normal HTTP path below — the SW
            // stream is an optimisation, never a dead end. A drain
            // that is gone (a resume, an engine restart) skips
            // straight to the normal path. NOTE: the drain bypasses
            // the per-download rate limiter (the worker pulls
            // chunks; the limiter only throttles HTTP reads) — the
            // row's speed cap does not apply to a drained download.
            val swDrain = swDrains.remove(id)
            var swDrainTaken = false
            var swDrainFallback = false
            if (swDrain != null) {
                swDrainTaken = true
                if (runServiceWorker(row, handle, swDrain)) return
                swDrainFallback = true
                row = repository.get(id) ?: return
                if (DownloadStateMachine.isTerminal(row.status)) return
            }
            // CI-fix-38 round 2 (failure 4): the SW enqueue path never
            // probed or planned — a failed drain's HTTP fallback has no
            // segment plan at all, so the dispatch below would
            // single-stream it forever. runSingleStream at offset 0
            // never re-probes, and the round-1 upgrade
            // (tryUpgradeStreamToParallel) only fires on a resume with
            // durable bytes — neither ever runs on this fresh fallback.
            // Plan the fallback like a normal HTTP start (probe → plan
            // → split when ranges are proven) when nothing was ever
            // planned. A row that already carries segments (e.g. a
            // refresh-resume drain on a download with durable segments)
            // keeps its plan; the resume re-probe + upgrade path owns
            // that case (sibling test 6b, which passes).
            if (swDrainFallback && repository.getSegments(id).isEmpty()) {
                val fallbackProbe = probeWithRetry(
                    row.finalUrl ?: row.url,
                    credentialFor(row),
                    proxyConfigFor(row),
                    row = row,
                )
                if (fallbackProbe != null && fallbackProbe.failureReason == null) {
                    if (fallbackProbe.isTrap && !isHtmlExpected(row)) {
                        // A portal answer is a park, never a transfer
                        // (same as the enqueue trap path and the
                        // single-stream re-probe trap path).
                        parkForNetwork(row, NetworkWaitReason.CAPTIVE_PORTAL)
                        return
                    }
                    // The file keeps the name the enqueue chose (the
                    // drain's file identity comes from the page, not
                    // the probe); the probe still supplies the total,
                    // validators, and the segment plan. The planner's
                    // enqueue shape writes QUEUED — this worker is
                    // already RUNNING, so the status is overridden.
                    row = applyProbeAndPlan(
                        row, fallbackProbe, row.fileName, null,
                        statusOverride = DownloadStatus.RUNNING,
                    )
                }
                // Probe failure (null, or a failureReason): fall through
                // to the unplanned single-stream attempt below —
                // downloadAttempt owns the retry/terminal call there,
                // exactly as before this fix.
            }
            // CI-fix-38 (C2): whether the drain was taken, and whether
            // it failed back to HTTP — the drain path bypasses the
            // segment plan, so a no-split download that took a drain
            // is explained by this line, not by the probe.
            healLog.logDiagnostic(
                "NeoDM/download",
                "SW drain id=$id taken=$swDrainTaken fallbackHttp=$swDrainFallback drainFailed=$swDrainFallback",
            )

            // Parallel fan-out (T030): RANGE with >1 planned segments runs
            // the supervisor + segment workers; anything else keeps the
            // exact Phase 1 single-stream path.
            val segments = repository.getSegments(id)
            // Spec 025 G2 (§26): resume from the DB record — when the
            // segment table is empty but a valid resume record exists
            // (the table was lost/damaged while the app was dead), the
            // plan is rebuilt from the record instead of re-planning
            // from zero. A stale record (URL or validators changed) or
            // a malformed one is ignored: the download keeps its normal
            // path (single-stream / fresh plan). A fresh download has
            // no record, so this never fires for it.
            val restoredSegments = if (segments.isEmpty() && row.useDBResume) {
                runCatching {
                    val record = repository.getResumeRecord(id)
                    if (record != null && ResumeStore.isValidFor(record, row)) {
                        ResumeStore.restoreSegments(record, id)?.also { restored ->
                            repository.replaceSegments(id, restored, nowMs())
                        }
                    } else {
                        null
                    }
                }.getOrNull()
            } else {
                null
            }
            val effectiveSegments = restoredSegments ?: segments
            val isParallel = row.transferKind == TransferKind.RANGE && effectiveSegments.size > 1
            // CI-fix-38 (C1): the dispatch decision — kind, plan size,
            // and whether a SW drain was taken instead of HTTP.
            healLog.logDiagnostic(
                "NeoDM/download",
                "Worker dispatch id=$id kind=${if (isParallel) "RANGE" else "STREAM"} segments=${effectiveSegments.size} isParallel=$isParallel swDrainTaken=$swDrainTaken",
            )
            if (isParallel) {
                runParallel(row, handle)
            } else {
                runSingleStream(row, handle)
            }
        } catch (e: CancellationException) {
            // pause()/cancel() woke the worker: finalize, then end quietly.
            // Phase 2.11 (T063): a network park wakes it the same way
            // (requestNetworkPark cancels the job) — cancel wins, then
            // pause, then the network wait.
            //
            // Phone verdict 2026-12-08 (Beta.6 build 9): this whole body
            // MUST run under NonCancellable. The row read below is a Room
            // suspend DAO call, and Room 2.8.5 runs it through
            // `withContext`, which throws CancellationException at once in
            // an already-cancelled coroutine — before the query runs. The
            // old `runCatching` swallowed that, the row read null, and
            // `finalizePause` never ran: a parallel pause stranded the row
            // in RUNNING with no worker and no log. Under NonCancellable
            // the read completes and the finalizer writes PAUSED as
            // designed. `runCatching` stays for genuine DB failures (row
            // genuinely missing → skip, as before).
            withContext(NonCancellable) {
                val row = runCatching { repository.get(id) }.getOrNull()
                if (row != null) {
                    if (handle.cancelRequested) finalizeCancel(row, handle)
                    else if (handle.pauseRequested) finalizePause(row, handle)
                    else if (handle.networkWaitRequested) finalizeNetworkWait(row, handle)
                    else if (handle.limitParkRequested) finalizeLimitPark(row, handle)
                }
                workers.remove(id, handle)
                maybeStopHost()
            }
        } catch (e: Exception) {
            reportHealth(Health.FAILED, "WORKER_FAILED")
            // E2E run 3 (F09-P0): the worker failure logged a fixed
            // "APP_ALIVE" outcome with no cause — the same silent
            // pattern as the probe. Record the exception (truncated;
            // the HealLog redacts URLs) so a transfer-side failure is
            // diagnosable from the heal log / Diagnostics export.
            healLog.log(
                "core-engine", "WORKER_FAILED", "REPORTED",
                "${e::class.simpleName}: ${e.message}".take(200),
            )
            // CI-fix-32 (F09 P0): the HealLog entry above never reaches
            // logcat — run 6 proved a worker can die before any
            // transfer log with nothing in logcat at all (the StatFs
            // throw on the never-created parts/ dir). Mirror the cause
            // to logcat so the failure is diagnosable live.
            healLog.logDiagnostic(
                "NeoDM/worker",
                "reason=WORKER_FAILED exception=${e::class.simpleName}: ${e.message}".take(200),
            )
            // Phone verdict 2026-12-08: the same NonCancellable hole as
            // the CancellationException catch above — a worker failure
            // raised while the coroutine is already cancelled makes this
            // Room read throw CancellationException, which `runCatching`
            // would swallow, so `failRow` never runs and the row strands
            // in RUNNING. The failure is recorded above; the row write
            // below must still land.
            withContext(NonCancellable) {
                val row = runCatching { repository.get(id) }.getOrNull()
                if (row != null && !DownloadStateMachine.isTerminal(row.status)) {
                    val reason = if (e is IOException && e.message?.contains("injected: db open") == true) {
                        "DB_OPEN_FAILED"
                    } else {
                        "WORKER_FAILED"
                    }
                    failRow(row, reason)
                }
            }
        } finally {
            // Phase 2.5 (T019): the download leaves RUNNING here — terminal,
            // pause, cancel, queue-end, refresh — so its per-download bucket
            // is dropped. Restarts never reach this finally, so bucket state
            // survives a retry/refresh (FR-511).
            limiter.prune(id)
            workers.remove(id, handle)
            // Phase 3.4 (T034, FR-3.4-02): the worker freed a run slot —
            // promote the next queued item in this download's queue.
            // NonCancellable: the worker may be ending because it was
            // cancelled (pause/cancel), and the promotion reads must still
            // complete. Best-effort: a failed promotion leaves the slot
            // for the next trigger (enqueue, resume, engine start).
            // The queue id is read fresh — the row may have been deleted
            // (remove) or re-pointed (queue delete) while it ran; a null
            // read promotes Main, which is harmless (its own cap check
            // applies, and no slot is taken without one being free).
            withContext(NonCancellable) {
                runCatching {
                    val queueId = repository.get(id)?.queueId
                    promoteQueue(queueId)
                }
            }
            maybeStopHost()
        }
    }

    /**
     * Phase 5.3 (FR-511/512, T115/T116/T118/T119/T120): the playlist
     * run — maps the coordinator's outcome onto the engine's
     * finalizers, exactly as `runSingleStream` maps its outcomes.
     * The segment temps + DAO rows are deleted only on COMPLETED
     * (after a successful publish) or CANCELLED; on FAILED / PAUSED /
     * queue-end / refresh they stay, so a resume reuses the DONE
     * segments and re-fetches only the unfinished ones.
     */
    private suspend fun runPlaylist(row: DownloadEntity, handle: WorkerHandle) {
        val downloader = playlistDownloader(handle)
        if (downloader == null) {
            failRow(row, "PLAYLIST_UNSUPPORTED")
            return
        }
        when (val outcome = downloader.run(row)) {
            is PlaylistOutcome.AllDone -> {
                // CI-fix-38 (Fix 1c): a zombie worker's join can land
                // after pause() force-finalized the row — the ROW is
                // the truth here, and the pause flag is read off THIS
                // run's own handle, never the `workers` map (the map
                // may already hold a fresh resume worker's handle
                // whose pauseRequested is false — round 2, failure 1:
                // reading the map blinded the zombie and let it
                // publish concurrently with the fresh worker). A
                // PAUSED row must never publish: take the Paused
                // outcome instead, so the zombie finalizes harmlessly
                // and the fresh worker owns the completion.
                val currentRow = repository.get(row.id)
                if (currentRow?.status == DownloadStatus.PAUSED ||
                    handle.pauseRequested
                ) {
                    if (currentRow != null) finalizePause(currentRow, handle)
                    return
                }
                // B8 (CP-AUDIO) + B23 (2026-12-12): ANY kept
                // original — pair refusal, single-file refusal, or
                // no remux step wired — publishes as-is and the row
                // carries the conversion marker, exactly like
                // publishStep's direct-path refusal branch below.
                // Before B23 only the audio-leg-pending case was
                // marked, so a failed TS→MP4 conversion published a
                // raw TS join named `.mp4` with no record anywhere
                // (the build-17 verdict). The published name is
                // made honest from the sniffed container, the
                // reason persists in `extraMessage`, and the flags
                // are set BEFORE the publish, so the row the
                // observer sees at COMPLETED already carries them.
                // A successful remux clears any marker an earlier
                // attempt left.
                repository.get(row.id)?.let { latest ->
                    if (!outcome.remuxed) {
                        val honestName = outcome.keptExtension?.let { ext ->
                            RemuxContainerSniff.honestFileName(latest.fileName, ext)
                        } ?: latest.fileName
                        val honestMime = when (outcome.keptExtension) {
                            ".ts" -> "video/mp2t"
                            ".mp4" -> "video/mp4"
                            else -> latest.mimeType
                        }
                        repository.update(
                            latest.copy(
                                conversionNeeded = true,
                                ffmpegConcatRequired = true,
                                extraMessage = "Conversion pending: " +
                                    (outcome.remuxReason ?: "REMUX_KEPT_ORIGINAL"),
                                fileName = honestName,
                                mimeType = honestMime,
                                updatedAt = nowMs(),
                            ),
                        )
                        healLog.logDiagnostic(
                            "NeoDM/remux",
                            "Playlist conversion kept-original id=${row.id}" +
                                " reason=${outcome.remuxReason}" +
                                " keptExtension=${outcome.keptExtension ?: "unknown"}" +
                                " publishName=$honestName",
                        )
                    } else if (latest.conversionNeeded) {
                        repository.update(
                            latest.copy(
                                conversionNeeded = false,
                                ffmpegConcatRequired = false,
                                extraMessage = null,
                                updatedAt = nowMs(),
                            ),
                        )
                    }
                }
                // Phase 5.4 (T126/T127): the remux outcome is the
                // observable record — emitted before the publish, so
                // the "remuxing…" state resolves to its result.
                emit(row.id, DownloadEvent.RemuxFinished(outcome.remuxed, outcome.remuxReason))
                // CI-fix-34: the segment cleanup runs inside
                // publishStep, before the COMPLETED commit (see the
                // hook there) — a post-commit deleteAll raced the
                // observer's status poll (CI 47286540017).
                publishStep(row, handle, onPublished = { downloader.deleteAll(row.id) })
            }
            is PlaylistOutcome.Paused -> {
                if (outcome.reason != null) pauseWithReason(row.id, outcome.reason, handle)
                val current = repository.get(row.id) ?: return
                finalizePause(current, handle)
            }
            is PlaylistOutcome.Cancelled -> {
                downloader.deleteAll(row.id)
                val current = repository.get(row.id) ?: return
                finalizeCancel(current, handle)
            }
            is PlaylistOutcome.NetworkWait -> {
                val current = repository.get(row.id) ?: return
                finalizeNetworkWait(current, handle, outcome.reason)
            }
            is PlaylistOutcome.Failed -> failRow(row, outcome.reason)
            is PlaylistOutcome.EpisodeExhausted -> handleEpisodeExhausted(row, outcome.reason)
            is PlaylistOutcome.LinkExpired -> enterRefreshingLink(row)
        }
    }

    /**
     * Builds the playlist coordinator, or null when no DAO is wired.
     * CI-fix-38 round 2 (failure 1): the coordinator is built for
     * one worker run, so it gets that run's own [handle] — the host
     * reads pause/cancel/network-wait off it, never off the `workers`
     * map (see [EnginePlaylistHost]).
     */
    private fun playlistDownloader(handle: WorkerHandle): PlaylistDownloader? {
        val dao = playlistSegmentDao ?: database?.playlistSegmentDao() ?: return null
        return PlaylistDownloader(
            playlistDao = dao,
            partDir = partDir,
            deviceProfile = deviceProfile,
            spacePreflight = spacePreflight,
            bufferPool = pool,
            source = EnginePlaylistSegmentSource(),
            host = EnginePlaylistHost(handle),
            // Phase 5.4 (T124–T127): the remux step — the free-space
            // function is the preflight's, so the step's re-check
            // reads the same source as the enqueue preflight.
            // B16 (CP-ENG-3, P2-ENG-3): the remux pause/cancel hooks
            // — the step reads them before every sample, so a pause
            // tapped during a long playlist remux lands mid-remux
            // instead of after it finishes.
            remuxStep = RemuxStep(
                availableBytes = { dir -> spacePreflight.availableBytes(dir) },
                isPaused = { handle.pauseRequested },
                isCancelled = { handle.cancelRequested },
                // B23: remux start/finish lines reach the NeoLog export.
                logDiagnostic = healLog::logDiagnostic,
            ),
            nowMs = nowMs,
            delayMs = delayMs,
            random = random,
            // Build-15 phone verdict (Bug A): the playlist path gets
            // the same 20 s stall rule the RANGE / single-stream
            // paths already have, plus the transfer log lines.
            stallWatchdogThresholdMs = stallWatchdogThresholdMs,
            logDiagnostic = healLog::logDiagnostic,
        )
    }

    /**
     * Phase 5.3 (T114): the engine side of the playlist host seam —
     * the downloader's only way to reach the engine's private state.
     *
     * CI-fix-38 round 2 (failure 1): the host is built for ONE worker
     * run and holds that run's own [handle]. Every pause/cancel/
     * network-wait/attempt read goes through it — NEVER through the
     * `workers` map. The map is a registry for outsiders (pause(),
     * resume(), hasLiveWorker); a worker that reads its own pause
     * flag off the map goes blind the moment resume() force-removes
     * its handle and registers a fresh one (pauseRequested=false):
     * the zombie then finished the download and published
     * concurrently with the fresh worker, and the row stranded
     * (the loser's join `partFile.delete()` unlinked the file under
     * the winner's in-flight publish → PUBLISH_FAILED → FAILED).
     * The byte-range/single-stream paths already read their own
     * handle ([throttledSource], [streamIntoSegment]); the playlist
     * path was the outlier. [WorkerHandle] / [throttledSource] /
     * [emit] stay private behind this seam.
     */
    private inner class EnginePlaylistHost(
        private val handle: WorkerHandle,
    ) : PlaylistHost {

        override fun throttled(source: Source, downloadId: Long): BufferedSource {
            return throttledSource(source, downloadId, handle, null)
        }

        override suspend fun headersFor(row: DownloadEntity): Map<String, String> =
            this@EngineImpl.headersFor(row)

        override fun isPaused(downloadId: Long): Boolean =
            handle.pauseRequested

        override fun isCancelled(downloadId: Long): Boolean =
            handle.cancelRequested

        override fun isNetworkWait(downloadId: Long): Boolean =
            handle.networkWaitRequested

        override fun networkWaitReason(downloadId: Long): NetworkWaitReason? =
            handle.networkWaitReason

        override fun noteBytes(downloadId: Long) {
            handle.lastByteAtMs = nowMs()
        }

        override fun registerOpenAttempt(downloadId: Long, attempt: OpenAttemptHandle?) {
            // CI-fix-38 (Fix 1c): the playlist path's run-5
            // pendingCall — a segment stalled in its blocking open
            // is cancelled by pause() through the worker handle,
            // like the byte-range and single-stream attempts. It is
            // registered on THIS run's handle, so a pause still
            // reaches a zombie's in-flight open even after resume()
            // force-removed its handle from the map.
            handle.pendingCall.set(attempt)
        }

        override fun playlistCancels(): MutableSet<() -> Unit> = handle.playlistCancels

        override suspend fun persistPlaylistProgress(downloadId: Long, downloadedBytes: Long) {
            // B10 (CP-ENG-2): the targeted single-column write —
            // never a whole-row update (see DownloadRepository.
            // setDownloadedBytes: a whole-row write from the running
            // worker would race finalizePause's status transition).
            repository.setDownloadedBytes(downloadId, downloadedBytes, nowMs())
        }

        override suspend fun emit(downloadId: Long, event: DownloadEvent) {
            this@EngineImpl.emit(downloadId, event)
        }

        override fun emitProgressNow(downloadId: Long, event: DownloadEvent.Progress) {
            this@EngineImpl.emitProgressNow(downloadId, event)
        }

        override suspend fun noteHostLimitEvidence(
            downloadId: Long,
            host: String,
            signal: String,
        ) {
            // Phase 2.6 (T033/FR-603): the same one-evidence-costs-one-
            // connection rule as the byte-range path — recorded on the
            // host row, and the run is marked so the completion
            // consumer suppresses its +1 raise (SC-6.1).
            if (host.isNotEmpty()) {
                hostHistory?.recordEvidence(host, nowMs())
                handle.hostLimitEvidenceSeen = true
                // B9 (CP-ENG-1): the RANGE parity for the 5 s
                // headerless bind (runSegmentWorkers' HostLimit
                // consumer) — a 429 with no Retry-After binds the
                // host for 5 s in the host gate, but ONLY when no
                // wait is already recorded: a Retry-After bind (made
                // first, by recordRetryAfterHeader) must never
                // shrink. A 403 never binds (CI-24: a connection
                // limit clears when a connection frees).
                if (hostWaitRegistry.waitMs(host) == null && signal != "FORBIDDEN_403") {
                    hostWaitRegistry.record(host, RATE_LIMIT_BACKOFF_MS)
                }
            }
            emit(downloadId, DownloadEvent.HostLimitEvidence(host, signal, nowMs()))
        }

        override suspend fun recordRetryAfterHeader(url: String, header: String?) {
            // B9 (CP-ENG-1): the RANGE recordRetryAfterHeader, keyed
            // on the segment/init URL's host (the row URL names the
            // master playlist, not the CDN the segments come from).
            val waitMs = ErrorClassifier.parseRetryAfter(header, nowMs()) ?: return
            val host = HostWaitRegistry.hostOf(url) ?: return
            hostWaitRegistry.record(host, waitMs)
        }

        override suspend fun awaitHostGate(url: String) {
            // B9 (CP-ENG-1): the RANGE host gate (FR-013/T043).
            this@EngineImpl.awaitHostGate(url)
        }

        override fun noteRefererStripped(downloadId: Long) {
            // B4 (CP-403, P0-ENG-1): the playlist strip retry proved
            // this row's Referer poison — every later segment open
            // (and key fetch) sends the stripped set, via
            // [headersFor] consulting this record.
            refererStrippedRowIds.add(downloadId)
        }
    }

    /**
     * Phase 5.3 (T114): the engine side of the segment source seam —
     * segments and keys go through [transportFor] (the same HTTP/FTP
     * transports, proxy factory, and header rules as a byte range),
     * never a second downloader.
     */
    private inner class EnginePlaylistSegmentSource : PlaylistSegmentSource {

        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
            val transport = transportFor(row, url)
            val credential = credentialFor(row)
            return if (range != null) {
                transport.openRange(
                    url,
                    TransportRange(range.first, range.last),
                    credential,
                    null,
                    headers,
                    onAttemptStarted = onAttemptStarted,
                )
            } else {
                transport.openStream(
                    url,
                    credential,
                    headers,
                    onAttemptStarted = onAttemptStarted,
                )
            }
        }

        override suspend fun fetchKey(
            keyUri: String,
            row: DownloadEntity,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): ByteArray? {
            // Spec 025 Batch F (UX-28): a stored key wins over the
            // network fetch — the key URI may be unfetchable (the key
            // was handed out of band). A stored key is 16 bytes by
            // the store's own validation; anything else falls through
            // to the network.
            val stored = runCatching { hlsAesKeyStore?.keyFor(keyUri) }.getOrNull()
            if (stored != null) {
                val bytes = runCatching {
                    java.util.Base64.getDecoder().decode(stored.keyBase64.trim())
                }.getOrNull()
                if (bytes != null && bytes.size == 16) return bytes
            }
            return try {
                transportFor(row, keyUri)
                    .openStream(keyUri, credentialFor(row), headersFor(row), onAttemptStarted = onAttemptStarted)
                    .use { conn ->
                        if (conn.status != 200) return null
                        // A key is exactly 16 bytes — read bounded: any
                        // longer body is not a key.
                        // Gate-fix 2026-12-11 (B8 gate): hold the body
                        // stream ONCE — same defect as fetchInitBytes
                        // (TransportConnection.body re-opens per
                        // access; re-reading it in the loop re-read
                        // the first bytes, so a valid 16-byte key
                        // read 17 and was rejected as the wrong
                        // length).
                        val body = conn.body
                        val buf = ByteArray(17)
                        var read = 0
                        while (read < 17) {
                            val n = body.read(buf, read, 17 - read)
                            if (n == -1) break
                            read += n
                        }
                        if (read != 16) null else buf.copyOf(16)
                    }
            } catch (_: Exception) {
                null
            }
        }

        override suspend fun fetchKeyIv(keyUri: String, row: DownloadEntity): ByteArray? {
            // Spec 025 Batch F (UX-28): the stored IV, for a segment
            // whose manifest states no IV (the sequence IV is the
            // fallback the manifest would have given).
            val stored = runCatching { hlsAesKeyStore?.keyFor(keyUri) }.getOrNull() ?: return null
            val ivBase64 = stored.ivBase64 ?: return null
            val bytes = runCatching {
                java.util.Base64.getDecoder().decode(ivBase64.trim())
            }.getOrNull()
            return if (bytes != null && bytes.size == 16) bytes else null
        }
    }

    /**
     * The Phase 1 single-stream loop, unchanged (T030): one connection,
     * resume-from-offset with re-probe, bounded restarts and retries.
     * Used for `STREAM` downloads and for a single planned segment.
     */
    private suspend fun runSingleStream(row: DownloadEntity, handle: WorkerHandle) {
        val id = row.id
        var currentRow = row
        var attempt = 0
        var restarts = 0
        while (true) {
            if (handle.cancelRequested) return finalizeCancel(currentRow, handle)
            if (handle.pauseRequested) return finalizePause(currentRow, handle)
            // Phase 2.11 (T063): the network asked this run to park
            // (requestNetworkPark set the flag) — cancel wins, then
            // pause, then the network wait.
            if (handle.networkWaitRequested) return finalizeNetworkWait(currentRow, handle)
            // Phase 3.5 (T044): the cap asked this run to park
            // (requestLimitPark set the flag) — after the network wait.
            if (handle.limitParkRequested) return finalizeLimitPark(currentRow, handle)
            currentRow = repository.get(id) ?: return
            if (DownloadStateMachine.isTerminal(currentRow.status)) return

            var offset = trustedOffset(currentRow)
            // B-10 (2026-12-08): the `.part` is already complete — a
            // publish stranded by the illegal PAUSED → VERIFYING
            // transition (or a crash between the transfer and the
            // publish) left the row PAUSED at 100% with an intact
            // file. A retry must publish from that file, never
            // re-request a range past the end: the server would answer
            // 416 and the restart path would delete the complete
            // `.part` and re-download it from zero. Skip the transfer
            // entirely; publishStep owns the VERIFYING transition
            // from RUNNING. trustedOffset clamps to the bytes actually
            // on disk, so a truncated `.part` never takes this path.
            // (Local capture: totalBytes is a cross-module public
            // property, so the compiler cannot smart-cast it.)
            //
            // CI-fix-41 (2026-12-08): the gate above fired for EVERY
            // row at 100%, including plain PAUSED rows the engine
            // never proved stranded — and those rows carry a
            // long-standing contract: the resume re-probes, requests
            // bytes=size-, observes the 416, and restarts cleanly
            // (ResumeTest / ResumeHarnessTest / EngineHarnessTest
            // 416 legs; CI run 47984243647). The same over-broad
            // gate skipped the transfer bookkeeping, so a segment
            // left RUNNING at its last checkpoint was never marked
            // DONE (kill-at-segment-completion leg). The
            // short-circuit now applies only to a PROVEN stranded
            // publish — either publishStep itself recorded the strand
            // (errorReason == "PUBLISH_BLOCKED"), or the segment
            // table records the transfer finished (every planned
            // segment DONE, e.g. a crash between the completion
            // commit and the publish). Anything else takes the normal
            // resume path below: re-probe → ranged request → 416 →
            // restart from zero → complete with a verified hash.
            val total = currentRow.totalBytes
            if (total != null && total > 0 && offset >= total) {
                val strandedByMarker = currentRow.errorReason == "PUBLISH_BLOCKED"
                val segments = if (strandedByMarker) emptyList() else repository.getSegments(id)
                val strandedByTable = segments.isNotEmpty() &&
                    segments.all { it.state == SegmentState.DONE }
                if (strandedByMarker || strandedByTable) {
                    publishStep(currentRow, handle)
                    return
                }
            }
            var restartReason: String? = null
            // Engine-power (2026-12-05): resume-by-skip — set below
            // when the re-probe proves identity but the server
            // answers 200 to a ranged request (no ranges). The
            // transfer then discards the durable prefix instead of
            // restarting from zero.
            var resumeBySkipping = false
            if (offset > 0) {
                // Safe resume: re-probe and compare validators before any byte is written.
                val reprobe = probeFor(currentRow.finalUrl ?: currentRow.url, credentialFor(currentRow), proxyConfigFor(currentRow), row = currentRow)
                if (reprobe.failureReason != null) {
                    // Phase 2.4 (T020): a 410 on the resume re-probe is
                    // AUTH_EXPIRED — refresh flow, unless the link was just
                    // refreshed (FR-010: a fresh URL dead on first use fails).
                    // A 403 is NOT expired (build-13 phone verdict,
                    // 2026-12-11 — see [isAuthExpiredReason]).
                    if (isAuthExpiredReason(reprobe.failureReason)) {
                        if (refreshedIds.contains(id)) {
                            failRow(currentRow, "LINK_EXPIRED")
                            return
                        }
                        enterRefreshingLink(
                            currentRow,
                            trigger = if (reprobe.failureReason == "LINK_EXPIRED") "410" else "403",
                        )
                        return
                    }
                    val outcome = handleProbeFailure(currentRow, reprobe, attempt)
                    if (outcome is AttemptOutcome.Terminal) {
                        failRow(currentRow, outcome.reason)
                        return
                    }
                    attempt++
                    if (!waitForRetry(currentRow, outcome as AttemptOutcome.Retryable, attempt)) {
                        // Phase 2.11 (T063): the wait ended in a network
                        // park, not a pause/cancel — park, never hand an
                        // in-flight download to the queue end.
                        if (handle.networkWaitRequested) return finalizeNetworkWait(currentRow, handle)
                        if (handle.limitParkRequested) return finalizeLimitPark(currentRow, handle)
                        if (handle.pauseRequested) return finalizePause(currentRow, handle)
                        if (handle.cancelRequested) return finalizeCancel(currentRow, handle)
                        // Phase 2.4 (T038): the resume re-probe's episode is
                        // exhausted — the download is in flight, so it goes
                        // to the queue end (FR-011 carve-out does not apply).
                        handleEpisodeExhausted(currentRow, outcome.reason)
                        return
                    }
                    currentRow = repository.get(id) ?: return
                    continue
                }
                // Phase 2.11 (T067, contracts §7.5): the re-probe
                // answered a portal page — park, never restart or fail
                // on a portal answer.
                if (reprobe.isTrap && !isHtmlExpected(currentRow)) {
                    return finalizeNetworkWait(currentRow, handle, NetworkWaitReason.CAPTIVE_PORTAL)
                }
                // CI-fix-38 (A4): the stored validators BEFORE any
                // adoption below — the log must show what the row
                // carried into the decision, not the adopted values.
                val rowEtagBefore = currentRow.etag
                val rowLastModBefore = currentRow.lastModified
                val rowWeakEtagBefore = currentRow.etagWeak
                val rowHashBefore = currentRow.contentHash
                when {
                    // Engine-power (2026-12-05): the ETag comparison
                    // is the identity model — strong or weak, either
                    // side. A weak-only host previously fell through
                    // to the no-validator arm and restarted every
                    // resume.
                    etagMismatch(currentRow.etag, currentRow.etagWeak, reprobe.etag, reprobe.etagWeak) ->
                        restartReason = "FILE_CHANGED"
                    currentRow.lastModified != null &&
                        reprobe.lastModified != currentRow.lastModified -> restartReason = "FILE_CHANGED"
                    // Engine-power (2026-12-05): the content-hash
                    // comparison — the only validator Google Drive
                    // video-download links send. A hash both sides
                    // present that differs proves the file changed.
                    contentHashMismatch(currentRow.contentHash, reprobe.contentHash) ->
                        restartReason = "FILE_CHANGED"
                    // B-4 (2026-12-08): the mirror of the both-null
                    // guard below — the row HAS validators but the
                    // re-probe returned NONE of them. The three
                    // comparison arms above all need both sides
                    // present, so without this the resume would
                    // proceed with zero identity proof and splice the
                    // new bytes onto the old file. Restart, never
                    // splice blindly.
                    validatorsVanished(
                        currentRow.etag, currentRow.etagWeak, currentRow.lastModified, currentRow.contentHash,
                        reprobe.etag, reprobe.etagWeak, reprobe.lastModified, reprobe.contentHash,
                    ) -> restartReason = "RESUME_UNSAFE_NO_VALIDATOR"
                    // B-4 (2026-12-08): the total-size comparison the
                    // parallel path already has
                    // (reProbeForResumeInner) — validators matching
                    // but the total changed still means a different
                    // file. The no-validator and FTP arms below keep
                    // their own size checks; this arm covers the
                    // rows that carry validators.
                    reprobe.totalBytes != null && currentRow.totalBytes != null &&
                        reprobe.totalBytes != currentRow.totalBytes -> restartReason = "FILE_CHANGED"
                    // Follow-up fix 2026-11-27 (SC-9.1): FTP(S) has no
                    // ETag/Last-Modified by design — resume safety rests
                    // on the probe's SIZE (FtpTransport doc, FR-903). A
                    // matching SIZE is the validator; a changed SIZE is
                    // FILE_CHANGED; a missing SIZE cannot validate the
                    // resume. (The data Transport class shares its simple
                    // name with the engine's Transport interface, so it
                    // is referenced fully qualified here.)
                    currentRow.transport == com.dreamsofts.neodm.data.Transport.FTP ||
                        currentRow.transport == com.dreamsofts.neodm.data.Transport.FTPS -> {
                        if (reprobe.totalBytes == null) {
                            restartReason = "RESUME_UNSAFE_NO_VALIDATOR"
                        } else if (reprobe.totalBytes != currentRow.totalBytes) {
                            restartReason = "FILE_CHANGED"
                        }
                    }
                    // CI-fix-38 (Fix 3): no stored validators — the
                    // parallel path was already fixed for exactly this
                    // case on 2026-11-27 (reProbeForResume, SC-12.2):
                    // adopt the server's fresh validators and resume
                    // from the durable offset instead of restarting
                    // from zero. The single-stream inline re-probe was
                    // never updated, so the same condition had opposite
                    // outcomes on the two paths — a resume that
                    // restarted every file without validators (phone
                    // verdict #3, Bug B, on EVERY file). A re-probe
                    // size that disagrees with the row is still a
                    // genuine FILE_CHANGED restart.
                    // CI-fix-38 round 2: adoption applies ONLY when
                    // the re-probe PROVIDES at least one validator.
                    // When the re-probe ALSO carries none, there is
                    // nothing to adopt and nothing to compare against
                    // — resuming from the offset would splice blindly,
                    // so the restart stands (RESUME_UNSAFE_NO_VALIDATOR).
                    // That is the "never splice blindly" guard, kept
                    // as an explicit test (ResumeTest, both-null leg).
                    // Engine-power (2026-12-05): the guard now covers
                    // all four validators — weak ETag and content hash
                    // included — and adoption stores all four.
                    !hasValidators(currentRow.etag, currentRow.etagWeak, currentRow.lastModified, currentRow.contentHash) -> {
                        if (reprobe.totalBytes != null && currentRow.totalBytes != null &&
                            reprobe.totalBytes != currentRow.totalBytes
                        ) {
                            restartReason = "FILE_CHANGED"
                        } else if (!hasValidators(reprobe.etag, reprobe.etagWeak, reprobe.lastModified, reprobe.contentHash)) {
                            restartReason = "RESUME_UNSAFE_NO_VALIDATOR"
                        } else {
                            val adopted = currentRow.copy(
                                etag = reprobe.etag,
                                etagWeak = reprobe.etagWeak,
                                lastModified = reprobe.lastModified,
                                contentHash = reprobe.contentHash,
                                updatedAt = nowMs(),
                            )
                            repository.update(adopted)
                            currentRow = adopted
                        }
                    }
                }
                // Engine-power (2026-12-05): identity proven but the
                // server honours no ranges — the transfer skips the
                // durable prefix of the 200 body instead of
                // restarting. Decided here so the A4 line below
                // names it; applied in downloadAttempt.
                // B13 (CP-ENG-4, P1-ENG-7): the parallel fan-out fell
                // back in this run because the host answers 200 to
                // segment GETs although it probes range-capable —
                // the re-probe above says the same, so skip on the
                // fallback flag too. Without it the ranged request's
                // 200 would restart from zero instead of skipping.
                resumeBySkipping = restartReason == null &&
                    (!reprobe.rangeSupported || handle.rangeIgnoredFallback)
                // CI-fix-38 (A4): the resume re-probe decision — the
                // validators on both sides and whether the resume
                // proceeds from the durable offset or restarts.
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Resume re-probe id=$id offset=$offset rowEtag=${if (rowEtagBefore != null) "present" else "absent"} rowWeakEtag=${if (rowWeakEtagBefore != null) "present" else "absent"} rowLastMod=${if (rowLastModBefore != null) "present" else "absent"} rowHash=${if (rowHashBefore != null) "present" else "absent"} reprobeEtag=${if (reprobe.etag != null) "present" else "absent"} reprobeWeakEtag=${if (reprobe.etagWeak != null) "present" else "absent"} reprobeLastMod=${if (reprobe.lastModified != null) "present" else "absent"} reprobeHash=${if (reprobe.contentHash != null) "present" else "absent"} reprobeTotal=${reprobe.totalBytes} rangeSupported=${reprobe.rangeSupported} decision=${restartReason?.let { "RESTART:$it" } ?: if (resumeBySkipping) "RESUME_BY_SKIP" else "RESUME"}",
                )
                if (restartReason != null) {
                    // Engine-power (2026-12-05): pass the re-probe —
                    // the restart refreshes the stored validators
                    // (etagWeak/contentHash included) from it. Without
                    // the probe the row kept its STALE validators, so
                    // the next resume compared the old hash against
                    // the server's new one and restarted from zero
                    // AGAIN, forever. The parallel path already passes
                    // its probe (runParallel, :4055/:4153); the inline
                    // path must match. The returned row MUST be kept:
                    // downloadAttempt's commitRow/checkpoint writes
                    // the in-memory row back, so a discarded return
                    // would clobber the fresh validators with the
                    // stale ones (parent gate: the hash-change leg
                    // kept the old hash until this assignment landed).
                    currentRow = restartDownload(currentRow, probe = reprobe, reason = restartReason)
                    offset = 0
                } else if (!handle.rangeIgnoredFallback) {
                    // CI-fix-38 (Fix 4a): the re-probe proved ranges
                    // for a row the enqueue probe left single-stream
                    // (its ranged GET answered 200) — upgrade to RANGE
                    // and re-plan segments from the durable offset
                    // instead of streaming the rest. The upgrade is
                    // the "later ranged transfer" half of the probe
                    // robustness fix; a file below the split floor, a
                    // range-less server, or an FTP transport stays
                    // single-stream, exactly as before.
                    // B13 (CP-ENG-4, P1-ENG-7): skipped when this run
                    // already fell back from parallel — the host
                    // probes range-capable, so an unguarded upgrade
                    // would re-plan the same fan-out, hit the same
                    // 200s, fall back again, and ping-pong forever.
                    val upgraded = tryUpgradeStreamToParallel(currentRow, offset, reprobe)
                    if (upgraded != null) {
                        runParallel(upgraded, handle)
                        return
                    }
                }
            }

            // Phase 2.13 (T101, FR-1302): the pooled buffer is borrowed
            // here and released in the finally — every outcome below
            // releases it.
            val buffer = pool.acquire()
            val outcome = try {
                downloadAttempt(currentRow, offset, handle, buffer, resumeBySkipping)
            } finally {
                pool.release(buffer)
            }
            when (outcome) {
                is AttemptOutcome.Downloaded -> {
                    publishStep(repository.get(id) ?: return, handle)
                    return
                }
                is AttemptOutcome.Paused -> {
                    if (outcome.reason == "OUT_OF_SPACE" || outcome.reason == "CHECKPOINT_FAILED") {
                        pauseWithReason(id, outcome.reason, handle)
                    }
                    return finalizePause(currentRow, handle)
                }
                is AttemptOutcome.Cancelled -> return finalizeCancel(currentRow, handle)
                is AttemptOutcome.RestartFromZero -> {
                    restarts++
                    if (restarts > 2) {
                        failRow(currentRow, "OFFSET_REJECTED")
                        return
                    }
                    // CI-fix-38 (B6): the restart carries its reason
                    // (RANGE_IGNORED / OFFSET_MISMATCH / REST_UNSUPPORTED),
                    // like the parallel path's FILE_CHANGED restarts.
                    restartDownload(currentRow, reason = outcome.reason)
                }
                is AttemptOutcome.Retryable -> {
                    // Phase 2.12 (T083, contracts §8.2): the single-stream
                    // twin of the segment ladder hook — a watchdog-
                    // detected stall runs the heal ladder once per stall
                    // episode before the normal retry backoff.
                    if (handle.stallDetected && stallLadderDue(handle.stallLadderRunAtMs, handle.lastByteAtMs)) {
                        // CI-fix-37: stamp the run episode timestamp
                        // before running the ladder (single-stream has
                        // one connection, so the run handle IS that
                        // connection's episode state).
                        handle.stallLadderRunAtMs = nowMs()
                        when (val healed = runStallLadderShared(currentRow, handle, handle.lastByteAtMs)) {
                            is StallLadderResult.Recovered -> {
                                handle.stallDetected = false
                                // CI-36: a stall-ladder recovery IS a retry —
                                // the download re-requests from the durable
                                // offset after a failure (e.g. a truncated
                                // body whose read stalled until the watchdog
                                // fired, surfacing as NETWORK_ERROR rather
                                // than TRUNCATED_BODY). Record it in the
                                // row's retryCount so the retry is visible
                                // (ErrorHarnessTest truncated-body). The
                                // episode attempt counter is NOT consumed
                                // here — the parallel path documents a
                                // recovered ladder as "no backoff consumed,
                                // no attempt consumed" (T083), so only the
                                // observable retryCount moves, by +1.
                                val recovered = repository.get(id)
                                if (recovered != null) {
                                    repository.update(
                                        recovered.copy(
                                            retryCount = recovered.retryCount + 1,
                                            // Spec 025 G2 (§26): this
                                            // session already retried
                                            // the row.
                                            retriedInSession = true,
                                            errorReason = outcome.reason,
                                            updatedAt = nowMs(),
                                        ),
                                    )
                                }
                                currentRow = repository.get(id) ?: return
                                continue
                            }
                            is StallLadderResult.Failed -> {
                                failRow(currentRow, healed.reason)
                                return
                            }
                        }
                    }
                    attempt++
                    val delay = outcome.retryAfterMs ?: ErrorClassifier.retryDelayMs(
                        outcome.status, outcome.retryAfter, attempt - 1, nowMs(), random,
                        maxAttempts = currentRow.maxRetries,
                    )
                    if (delay == null) {
                        // Phase 2.4 (T038): the episode is exhausted — queue
                        // end, not FAILED (FR-011).
                        handleEpisodeExhausted(currentRow, outcome.reason)
                        return
                    }
                    if (!waitForRetry(currentRow, outcome, attempt, delay)) {
                        // Phase 2.11 (T063): the wait ended in a network
                        // park, not a pause/cancel — park, never hand an
                        // in-flight download to the queue end.
                        if (handle.networkWaitRequested) return finalizeNetworkWait(currentRow, handle)
                        if (handle.limitParkRequested) return finalizeLimitPark(currentRow, handle)
                        if (handle.pauseRequested) return finalizePause(currentRow, handle)
                        if (handle.cancelRequested) return finalizeCancel(currentRow, handle)
                        handleEpisodeExhausted(currentRow, outcome.reason)
                        return
                    }
                    currentRow = repository.get(id) ?: return
                }
                is AttemptOutcome.Terminal -> {
                    failRow(currentRow, outcome.reason)
                    return
                }
                // Phase 2.11 (T063/T067): the attempt parked for the
                // network (lost/disallowed network, or a portal answer)
                // — park the row, never fail it.
                is AttemptOutcome.NetworkWait -> {
                    return finalizeNetworkWait(currentRow, handle, outcome.reason)
                }
                // Phase 2.4 (T026/T038): the supervisor-level refresh flow
                // owns the link now; the episode handler owns exhaustion.
                is AttemptOutcome.LinkExpired -> {
                    enterRefreshingLink(currentRow)
                    return
                }
                is AttemptOutcome.EpisodeExhausted -> {
                    handleEpisodeExhausted(currentRow, outcome.reason)
                    return
                }
            }
        }
    }

    /**
     * The parallel supervisor (T030–T032): re-probes once per run when
     * durable bytes exist, fans out over the segment table, and owns the
     * whole-download restart decisions (file changed, link expired).
     * Whole-download restarts are bounded to 2; a third means the file
     * keeps changing under us and the download FAILS with FILE_CHANGED.
     */
    private suspend fun runParallel(row: DownloadEntity, handle: WorkerHandle) {
        val id = row.id
        var currentRow = row
        var wholeRestarts = 0
        var probeAttempts = 0
        while (true) {
            if (handle.cancelRequested) return finalizeCancel(currentRow, handle)
            if (handle.pauseRequested) return finalizePause(currentRow, handle)
            // Phase 2.11 (T063): the network asked this run to park —
            // cancel wins, then pause, then the network wait.
            if (handle.networkWaitRequested) return finalizeNetworkWait(currentRow, handle)
            currentRow = repository.get(id) ?: return
            if (DownloadStateMachine.isTerminal(currentRow.status)) return
            var segments = repository.getSegments(id)
            // Resume re-probe once per run when durable bytes exist (FR-026).
            val durable = segments.sumOf { it.downloadedBytes }
            if (durable > 0) {
                val decision = reProbeForResume(currentRow)
                // CI-fix-38 (C4): the parallel re-probe decision with
                // the durable bytes it was taken over.
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Parallel re-probe id=$id durable=$durable decision=${reprobeDecisionLabel(decision)}",
                )
                when (decision) {
                    is ReprobeDecision.Restart -> {
                        wholeRestarts++
                        if (wholeRestarts > 2) {
                            failRow(currentRow, decision.reason)
                            return
                        }
                        // Validator mismatch: the whole download restarts
                        // from zero with a clear file-changed reason (T042,
                        // FR-026) — never splice, no segment keeps durable
                        // bytes from the old file. The same restart applies
                        // when neither side has a validator (round 2,
                        // RESUME_UNSAFE_NO_VALIDATOR) — the reason carried
                        // on the decision names which case fired.
                        currentRow = restartDownload(currentRow, decision.probe, decision.reason)
                        continue
                    }
                    is ReprobeDecision.Retryable -> {
                        probeAttempts++
                        if (!waitForRetry(currentRow, decision.outcome, probeAttempts)) {
                            // Phase 2.11 (T063): the wait ended in a
                            // network park, not a pause/cancel — park,
                            // never hand an in-flight download to the
                            // queue end.
                            if (handle.networkWaitRequested) return finalizeNetworkWait(currentRow, handle)
                            if (handle.pauseRequested) return finalizePause(currentRow, handle)
                            if (handle.cancelRequested) return finalizeCancel(currentRow, handle)
                            // Phase 2.4 (T038): a resume re-probe's episode
                            // is exhausted — the download is in flight, so
                            // it goes to the queue end (FR-011).
                            handleEpisodeExhausted(currentRow, decision.outcome.reason)
                            return
                        }
                        currentRow = repository.get(id) ?: return
                        continue
                    }
                    is ReprobeDecision.Terminal -> {
                        failRow(currentRow, decision.reason)
                        return
                    }
                    // Phase 2.11 (T067, contracts §7.5): the resume
                    // re-probe answered a portal page — park, never
                    // restart or fail on a portal answer.
                    is ReprobeDecision.Portal -> {
                        return finalizeNetworkWait(currentRow, handle, NetworkWaitReason.CAPTIVE_PORTAL)
                    }
                    // Phase 2.4 (T020/FR-006): the resume re-probe answered
                    // 410 — auth/expired, refresh flow (unless the link
                    // was just refreshed: fresh URL dead on first use is
                    // a failed refresh, FR-010). A 403 never reaches here
                    // as AuthExpired (build-13 phone verdict, 2026-12-11).
                    is ReprobeDecision.AuthExpired -> {
                        enterRefreshingLink(currentRow)
                        return
                    }
                    is ReprobeDecision.Ok -> Unit
                }
                segments = repository.getSegments(id)
            }
            when (val outcome = runSegmentWorkers(currentRow, handle, segments)) {
                is ParallelOutcome.Completed -> {
                    val total = currentRow.totalBytes
                    if (total != null) {
                        // Final emit carries the finished table (FR-012).
                        val finalSegments = repository.getSegments(id)
                        emit(
                            id,
                            DownloadEvent.Progress(
                                total, total, 0,
                                segmentCount = finalSegments.size,
                                segmentRanges = finalSegments.sortedBy { it.startByte }
                                    .map { it.startByte to (it.endByte?.plus(1) ?: total) },
                            ),
                        )
                    }
                    publishStep(repository.get(id) ?: return, handle)
                    return
                }
                is ParallelOutcome.Paused -> {
                    if (outcome.reason == "OUT_OF_SPACE" || outcome.reason == "CHECKPOINT_FAILED") {
                        pauseWithReason(id, outcome.reason, handle)
                    }
                    return finalizePause(currentRow, handle)
                }
                is ParallelOutcome.Cancelled -> return finalizeCancel(currentRow, handle)
                // Phase 2.11 (T063/T067): the segment fan-out parked for
                // the network — park the row, never fail it.
                is ParallelOutcome.NetworkWait -> {
                    return finalizeNetworkWait(currentRow, handle, outcome.reason)
                }
                is ParallelOutcome.Failed -> {
                    failRow(currentRow, outcome.reason)
                    return
                }
                is ParallelOutcome.FileChanged -> {
                    // The segment table is planned for the row's size; a
                    // size change makes it stale — fail clearly instead
                    // of downloading stale ranges (FR-026).
                    val probeTotalBytes = outcome.probe.totalBytes
                    val rowTotalBytes = currentRow.totalBytes
                    if (probeTotalBytes != null && rowTotalBytes != null &&
                        probeTotalBytes != rowTotalBytes
                    ) {
                        failRow(currentRow, "FILE_CHANGED")
                        return
                    }
                    wholeRestarts++
                    if (wholeRestarts > 2) {
                        failRow(currentRow, "FILE_CHANGED")
                        return
                    }
                    // Segment-level validator mismatch with matching size:
                    // same whole-download restart with a clear reason.
                    currentRow = restartDownload(currentRow, outcome.probe, "FILE_CHANGED")
                }
                is ParallelOutcome.LinkExpired -> {
                    // Phase 2.4 (T026/T031): the supervisor-level refresh
                    // flow is the exactly-one refresh call site — the old
                    // inline call in the attempt loop is gone.
                    enterRefreshingLink(currentRow)
                    return
                }
                // Phase 2.4 (T038): an episode is exhausted — queue end,
                // not FAILED (FR-011).
                is ParallelOutcome.EpisodeExhausted -> {
                    handleEpisodeExhausted(currentRow, outcome.reason)
                    return
                }
                // B13 (CP-ENG-4, P1-ENG-7): a second segment in this
                // run also got 200 — the host probes range-capable
                // but answers 200 to segment GETs, so slicing per
                // segment would transfer ~N× the file. Fall back the
                // whole download to single-stream resume-by-skip:
                // ONE plain GET, the durable prefix discarded once.
                // The first slice's bytes stay durable; the
                // supervisor already awaited every live worker
                // (FR-024) before returning this outcome. The
                // fallback flag on the handle keeps runSingleStream
                // from upgrading back to parallel (see there).
                is ParallelOutcome.FallbackSingleStream -> {
                    healLog.logDiagnostic(
                        "NeoDM/transfer",
                        "Range-ignored fallback id=$id action=FALLBACK_SINGLE_STREAM",
                    )
                    // B13 gate fix (2026-12-12): the durable offset
                    // is a PREFIX, not a sum. The first slice's bytes
                    // stay durable only when they start at byte 0 —
                    // whichever segment won the slice claim, its bytes
                    // sit at its own range, and `downloadedBytes`
                    // (the sum of DONE segments) is NOT a contiguous
                    // prefix when the winner is a middle segment:
                    // the skip then re-downloads that range through
                    // the first segment while the winner's bytes stay
                    // counted, the row total overshoots totalBytes,
                    // and every later `update()` — including failRow
                    // — throws in DownloadValidation (downloaded >
                    // total), stranding the row VERIFYING forever
                    // (gate: 9,437,184 vs 8,388,608, publish never
                    // returned). So reconcile BEFORE the skip: the
                    // prefix is the contiguous DONE run from byte 0,
                    // every segment past it is reset to PENDING/0
                    // (its bytes are re-downloaded by the skip and
                    // overwritten with identical bytes), and the row
                    // total is set to the prefix. The table is
                    // stable here — the supervisor already awaited
                    // every live worker (FR-024).
                    val freshRow = repository.get(id)
                    val table = repository.getSegments(id)
                    var prefixEnd = 0L
                    for (seg in table.sortedBy { it.startByte }) {
                        if (seg.startByte != prefixEnd || seg.state != SegmentState.DONE) break
                        prefixEnd = (seg.endByte ?: break) + 1
                    }
                    for (seg in table) {
                        if (seg.startByte >= prefixEnd &&
                            (seg.state != SegmentState.PENDING || seg.downloadedBytes != 0L)
                        ) {
                            repository.updateSegment(
                                seg.copy(downloadedBytes = 0L, state = SegmentState.PENDING),
                            )
                        }
                    }
                    if (freshRow != null && freshRow.downloadedBytes != prefixEnd) {
                        repository.update(
                            freshRow.copy(downloadedBytes = prefixEnd, updatedAt = nowMs()),
                        )
                    }
                    runSingleStream(repository.get(id) ?: currentRow, handle)
                    // The single-stream skip wrote the whole tail
                    // contiguously from the durable offset, so every
                    // planned range is present in the published
                    // `.part` — close the segment table to match.
                    // Only on COMPLETED: a pause/failure leaves the
                    // ranges honestly PENDING for the next resume.
                    // (downloadAttempt completes the FIRST segment
                    // with the whole-file total, not its range, so
                    // the table is normalised range by range here
                    // instead of trusting that over-count — the row
                    // total is then set back to exactly totalBytes.)
                    val doneRow = repository.get(id)
                    if (doneRow?.status == DownloadStatus.COMPLETED && doneRow.totalBytes != null) {
                        val total = doneRow.totalBytes!!
                        val table = repository.getSegments(id)
                        for (seg in table) {
                            val rangeLen = (seg.endByte ?: (total - 1)) - seg.startByte + 1
                            if (seg.state != SegmentState.DONE || seg.downloadedBytes != rangeLen) {
                                repository.updateSegment(
                                    seg.copy(downloadedBytes = rangeLen, state = SegmentState.DONE),
                                )
                            }
                        }
                        repository.update(
                            (repository.get(id) ?: doneRow).copy(
                                downloadedBytes = total,
                                updatedAt = nowMs(),
                            ),
                        )
                    }
                    return
                }
            }
        }
    }

    /**
     * The parallel supervisor (Phase 2.2): a completion-driven loop over
     * an outcome [Channel] (contract §2.4, research Decision 7). Each
     * segment worker sends exactly one outcome on completion and then
     * returns; the supervisor owns all launch/record/steal decisions.
     * On a Done or Split outcome it attempts one steal ([trySteal]): the
     * largest remaining live segment is clipped at its midpoint and, once
     * the victim reports Split, the split is recorded in one Room
     * transaction and the thief launched. The loop ends when no worker is
     * running AND no PENDING/RUNNING segment remains in Room; then the
     * existing completion gate runs unchanged (all DONE + total ==
     * totalBytes, else `SEGMENT_INCOMPLETE`). LinkExpired / Paused /
     * Cancelled outcomes keep their 2.1 handling: no fail-fast
     * sibling cancellation (the supervisor awaits all live workers
     * before failing, FR-024) and no steal is attempted after a
     * terminal outcome. B19 (CP-ENG-5, P2-ENG-5): Terminal /
     * FileChanged are the exception — the first such outcome records
     * first-wins and then stops the siblings at once (checkpoint,
     * cancel calls, cancel jobs), so a 404 on segment 0 does not
     * wait out a 500 MB sibling transfer; the woken siblings report
     * [SegmentOutcome.Aborted] and the supervisor still awaits
     * every live worker before returning the failure, with the
     * return-when precedence unchanged.
     *
     * Progress accounting (research Decision 8): when an outcome is
     * processed, the finishing handle's final `downloadedBytes` is added
     * to `progress.settledBytes` BEFORE the handle is removed, under the
     * progress mutex, so the reported total never dips at a steal.
     * Replaces the fixed `awaitAll` fan-out (T030/T031), which cannot
     * host steals — the worker set is dynamic.
     */
    private suspend fun runSegmentWorkers(
        row: DownloadEntity,
        handle: WorkerHandle,
        segments: List<SegmentEntity>,
    ): ParallelOutcome {
        val id = row.id
        val partFile = File(row.partPath)
        val writer = writerFactory(partFile)
        try {
            if (faultHooks?.failPartOpen == true) throw IOException("injected: part open failed")
            writer.open()
        } catch (e: IOException) {
            reportHealth(Health.FAILED, "PART_OPEN_FAILED")
            healLog.log("core-engine", "PART_OPEN_FAILED", "REPORTED", "APP_ALIVE")
            return ParallelOutcome.Failed("PART_OPEN_FAILED")
        }
        // Phase 8.1 (FR-804–FR-806): one checkpoint coordinator per
        // download (per `.part` file). Segment workers report their
        // offset at their tick; the coordinator turns the per-segment
        // ticks into one force() + one Room transaction per download
        // tick, carrying every active segment's offset. The durability
        // order (bytes → force → commit) is unchanged.
        val checkpointCoordinator = CheckpointCoordinator(
            downloadId = id,
            intervalMs = deviceProfile.checkpointIntervalMs,
            bytesThreshold = checkpointBytesThreshold,
            tuning = checkpointTuning,
            force = { writer.force() },
            commitSegments = ::commitCheckpointSegments,
            afterCommit = { maybeParkForLimit(row) },
        )
        // Bytes already DONE in a previous run have no worker this run;
        // they still count toward the progress total.
        val doneBytes = segments.filter { it.state == SegmentState.DONE }
            .sumOf { it.endByte?.let { end -> end - it.startByte + 1 } ?: 0L }
        val progress = DownloadProgress(
            // Phase 2.13 (FR-1304, contracts §9.4): the conflated emit
            // interval is the tier progress tick, not the checkpoint
            // cadence — LOW 1 Hz / MID 2 Hz / HIGH 4 Hz.
            deviceProfile.progressTickIntervalMs, nowMs(), doneBytes,
            baseBytes = doneBytes, liveTotal = { segmentHandlesTotal(id) },
            // Spec 025 G2 (§26): per-part percents for the 8-segment
            // bar — durable segment bytes merged with the live handle
            // bytes (a running segment's handle is ahead of its last
            // checkpoint). A segment whose handle is gone reads its
            // durable bytes.
            perPartPercents = {
                PartPercents.compute(
                    repository.getSegments(id).map { seg ->
                        val live = segmentHandles[SegmentKey(id, seg.segmentIndex)]?.downloadedBytes
                        PartPercents.PartInput(
                            index = seg.segmentIndex,
                            startByte = seg.startByte,
                            endByte = seg.endByte,
                            downloadedBytes = maxOf(seg.downloadedBytes, live ?: 0),
                            done = seg.state == SegmentState.DONE,
                        )
                    },
                    row.totalBytes,
                )
            },
        )
        progress.updateSegments(segments)
        val todo = segments.filter { it.state != SegmentState.DONE }
        // Per-file cap for this run (FR-006): live workers never exceed
        // the initial fan-out — one worker per freed slot, never more.
        // Phase 2.6 (T032/FR-606): the supervisor launch gate — a
        // download to a host opens at most the learned limit's
        // concurrent connections. Only a KNOWN host is capped
        // ([HostHistory.knownLimit] returns null for an unknown host):
        // the planner already applies the tier default for unknown
        // hosts, and capping one at 8 would break the 128-connection
        // advanced path (2.1 SC-003). The 2.4 per-run cap still governs
        // within the run; the running download is never re-planned
        // mid-flight — the gate only bounds the initial fan-out and
        // every relaunch/steal after it.
        val learnedLimit = hostHistory?.knownLimit(
            HostWaitRegistry.hostOf(row.finalUrl ?: row.url) ?: "",
        ) ?: todo.size
        // Spec 025 strip: the adaptive controller (Phase 6.1) is
        // removed — the per-run cap is the fixed learned limit, no
        // adaptive growth. See the strip record for the re-addition.
        // Phase 2.13 (T104): the initial fan-out also honours the live
        // pressure factors — a hot device starts fewer workers.
        val cap = pressureCap(minOf(todo.size, learnedLimit))
        // The LIVE cap — the same fixed min as `cap`, recomputed so
        // steals/relaunches share one bound. (Was CI-13: the
        // controller's CURRENT count; with the controller stripped
        // the live cap is the fixed cap.)
        fun liveCap(): Int = pressureCap(minOf(todo.size, learnedLimit, cap))
        val results = Channel<SegmentResult>(Channel.UNLIMITED)
        val launched = mutableListOf<Pair<SegmentEntity, SegmentHandle>>()
        var terminalReason: String? = null
        var fileChangedProbe: ProbeResult? = null
        var linkExpired = false
        var episodeExhaustedReason: String? = null
        var pausedReason: String? = null
        var cancelled = false
        // B13 (CP-ENG-4, P1-ENG-7): a second segment in this run
        // also got 200 — the host probes range-capable but answers
        // 200 to segment GETs. Set by the FallbackSingleStream
        // outcome arm below; stops steals and relaunches (like the
        // other ending outcomes) and selects the
        // ParallelOutcome.FallbackSingleStream return below.
        var fallbackSingleStream = false
        // Phase 2.11 (T063/T067): the network-wait reason, once any
        // segment parks for the network. Stops steals and relaunches
        // (like the other ending outcomes) and selects the
        // ParallelOutcome.NetworkWait return below.
        var networkWaitReason: NetworkWaitReason? = null
        try {
            coroutineScope {
                var liveWorkers = 0
                // The supervisor's Room snapshot (FR-012): refreshed after
                // every recorded split; steal candidates are built from it.
                var table = repository.getSegments(id)

                /** Register-before-launch (Phase 1 rule, per segment) + launch. */
                suspend fun launchWorker(
                    segment: SegmentEntity,
                    inheritAttempts: Int = 0,
                    /**
                     * CI-13: true for a replacement (split thief /
                     * stranded relaunch), false for the initial
                     * fan-out. A replacement opens its request the
                     * instant a sibling completed, while the host
                     * still counts the sibling's closing request —
                     * see [REPLACEMENT_SETTLE_MS].
                     */
                    isReplacement: Boolean = false,
                ) {
                    if (isReplacement) delay(REPLACEMENT_SETTLE_MS)
                    // Gate fix (FR-004): seed the attempt-start byte
                    // count with the durable offset (refreshed per
                    // attempt in segmentAttempt) — a fresh handle must
                    // not look like it already received a byte.
                    val startBytes = trustedSegmentBytes(partFile, segment)
                    val segHandle = SegmentHandle(
                        downloadedBytes = startBytes,
                        attemptStartBytes = startBytes,
                        // Phase 2.4 (T014/FR-018, research Decision 13): a
                        // split thief inherits the victim's attempt count
                        // (a split never resets a retry budget); every
                        // worker seeds from the row's persisted retryCount,
                        // so an episode survives a restart instead of
                        // resetting. Seeding from the max is conservative:
                        // it can only shorten an episode, never extend it.
                        attempts = maxOf(inheritAttempts, row.retryCount),
                    )
                    val key = SegmentKey(id, segment.segmentIndex)
                    val existing = segmentHandles.putIfAbsent(key, segHandle)
                    val handleToUse = existing ?: segHandle
                    launched.add(segment to handleToUse)
                    noteWorkerRegistered(id)
                    liveWorkers++
                    handleToUse.job = async(workerDispatcher) {
                        val outcome = try {
                            runSegment(
                                segment, handleToUse, handle, writer, progress, row, doneBytes,
                                checkpointCoordinator = checkpointCoordinator,
                            )
                        } catch (e: CancellationException) {
                            // Follow-up fix 2026-11-27 (SC-11.3): the
                            // supervisor awaits exactly one outcome per
                            // launched worker, and the NonCancellable
                            // send below only runs when runSegment
                            // returns normally. A sibling cancelled
                            // mid-read throws CancellationException out
                            // of the IOException catch's checkpoint (a
                            // suspend Room write in a cancelled
                            // coroutine) before the flag check can
                            // return NetworkWait — so no outcome was
                            // ever sent, the supervisor waited on
                            // receive() forever, runWorker never
                            // returned, the handle stayed registered,
                            // and the later resume's startWorker was a
                            // putIfAbsent no-op: the row stranded in
                            // WAITING_NETWORK with no worker and no
                            // further resume trigger. Report the outcome
                            // the flags ask for; only rethrow when no
                            // flag is set (a genuine shutdown).
                            if (handle.cancelRequested) SegmentOutcome.Cancelled
                            else if (handle.pauseRequested) SegmentOutcome.Paused()
                            else if (handle.networkWaitRequested) {
                                SegmentOutcome.NetworkWait(handle.networkWaitReason)
                            } else if (handle.terminalStopRequested) {
                                // B19 (CP-ENG-5, P2-ENG-5): the supervisor
                                // woke this worker to stop the run (a
                                // sibling failed terminally) and the cancel
                                // landed where no flag check could return
                                // Aborted (e.g. a suspend Room write in the
                                // IOException catch's checkpoint) — report
                                // the stop the flags ask for, never rethrow.
                                SegmentOutcome.Aborted
                            } else if (handleToUse.clippedEndExclusive != null) {
                                // B19 (CP-ENG-5, P2-ENG-6): the supervisor
                                // clipped this segment for a thief and
                                // cancelled its backoff job, and the cancel
                                // landed after the delay returned (the
                                // delay catch never ran) — the exception
                                // escaped runSegment, so this is the
                                // backstop that still delivers Split from
                                // the clip instead of losing the outcome
                                // and hanging the supervisor. Cancel /
                                // pause / network / terminal-stop above
                                // still win over the clip.
                                SegmentOutcome.Split
                            } else throw e
                        }
                        // Phase 2.11 (T063): the outcome delivery is
                        // NonCancellable — when the supervisor wakes a
                        // sibling by cancelling its segment job (network
                        // park), the outcome must still reach the
                        // supervisor, or the supervisor would wait on
                        // `results.receive()` forever for a worker that
                        // already settled. The channel is UNLIMITED, so
                        // the send never suspends; this only guards the
                        // delivery against the cancel.
                        withContext(NonCancellable) {
                            results.send(SegmentResult(segment, handleToUse, outcome))
                        }
                    }
                }

                /**
                 * Phase 2.2 steal (contract §2.2, T019): called only from
                 * the supervisor's outcome-processing loop, on a Done or
                 * Split outcome. Picks the largest remaining LIVE segment
                 * (PENDING segments with no live handle are never
                 * candidates, FR-001 as amended), computes the midpoint
                 * of its remaining range, and sets the victim's clip —
                 * fire-and-forget; the record happens on the victim's
                 * Split outcome. Serialized by construction: only this
                 * single supervisor coroutine calls it, one completion at
                 * a time (research Decision 4, FR-017).
                 */
                fun trySteal() {
                    if (!resplittingEnabled) return
                    if (terminalReason != null) return
                    // B13 (CP-ENG-4, P1-ENG-7): the fan-out is falling
                    // back to single-stream — no new worker starts
                    // into the fallback, and no segment is ever
                    // clipped for a thief (the single-stream transfer
                    // writes the whole tail contiguously).
                    if (fallbackSingleStream) return
                    // Phase 2.4 (T021): the per-run host-limit cap — never
                    // more live workers than the observed host limit.
                    // Phase 2.12 (T083): the ladder's run-local reduction
                    // joins the same bound — a heal-driven cap on
                    // relaunches/steals for the rest of the run. Never a
                    // learned-limit change, never host-limit evidence
                    // (T036). In-flight workers are not killed by a heal.
                    // Phase 2.13 (T104): the live pressure factors join
                    // too — a thermal rise mid-run stops further steals
                    // (in-flight workers are not killed by a cap change).
                    val effectiveCap = minOf(
                        liveCap(),
                        observedHostLimits[id] ?: liveCap(),
                        handle.healConnectionCap ?: liveCap(),
                    )
                    if (liveWorkers >= effectiveCap) return
                    // Phase 2.11 (T063): a run parking for the network
                    // never steals — no new worker starts into the park.
                    if (handle.pauseRequested || handle.cancelRequested || handle.networkWaitRequested) return
                    val candidates = table
                        .filter { it.state == SegmentState.RUNNING }
                        .mapNotNull { seg ->
                            val segHandle = segmentHandles[SegmentKey(id, seg.segmentIndex)]
                                ?: return@mapNotNull null
                            // Already clipped: its Split is already in
                            // flight — never clip the same segment twice.
                            if (segHandle.clippedEndExclusive != null) return@mapNotNull null
                            // B19 (CP-ENG-5, P2-ENG-6): a segment parked
                            // in retry backoff IS a steal candidate now —
                            // the old T014/FR-018 rule ("only segments
                            // with a live RUNNING worker are") let a
                            // parked segment hold its whole remainder
                            // while finished siblings idled, the exact
                            // situation stealing exists to fix. The clip
                            // is applied when the backoff ends (the delay
                            // catch / post-delay checks return Split from
                            // the clip it holds) or the backoff is
                            // cancelled with the clip recorded (see the
                            // job cancel below) — either way the
                            // returning worker stops at the clip and never
                            // overwrites the thief's bytes.
                            val endExclusive = seg.endByte?.plus(1) ?: return@mapNotNull null
                            val length = endExclusive - seg.startByte
                            val live = segHandle.downloadedBytes.coerceIn(0, length)
                            SplitCandidate(seg.id, seg.segmentIndex, seg.startByte, endExclusive, live)
                        }
                    val victim = SegmentPlanner.pickVictim(
                        candidates,
                        // Phase 3.11 (FR-3.11-05, T079): sequential mode
                        // never steals — the segments fill in order.
                        sequential = row.sequential,
                    ) ?: return
                    val firstHalf = SegmentPlanner.splitFirstHalfBytes(victim.remainingBytes)
                        ?: return
                    val splitPoint = victim.startByte + victim.liveDownloadedBytes + firstHalf
                    val victimHandle = segmentHandles[SegmentKey(id, victim.segmentIndex)]
                        ?: return
                    victimHandle.clippedEndExclusive = splitPoint
                    // B19 (CP-ENG-5, P2-ENG-6): a victim parked in retry
                    // backoff is cancelled at once instead of waiting out
                    // the delay — its delay catch returns Split from the
                    // clip it already holds, so the split is recorded and
                    // the thief launched promptly. A streaming victim
                    // needs no cancel: its read loop stops at the clip on
                    // its own. (The cancel is flag-less — the first in
                    // the tree — so launchWorker's catch has a clip
                    // backstop: a cancel landing after the delay returned
                    // still delivers Split instead of escaping with no
                    // outcome and hanging the supervisor.)
                    if (victimHandle.inBackoff) victimHandle.job?.cancel()
                }

                /**
                 * Relaunch the ORIGINAL segment from its durable offset.
                 * Used when the split record failed (the transaction is
                 * atomic, so the original row is intact) and when a
                 * successful split leaves the victim RUNNING (T020a). The
                 * victim's bytes were settled at its Split outcome; the
                 * relaunch moves them back to "live" (the relaunched
                 * handle starts at the durable offset and grows to the
                 * clip length), so no byte is counted twice. The only
                 * transient dip is the clip-to-durable gap, inside the
                 * FR-015 checkpoint bound, and only on this fault path.
                 */
                suspend fun relaunchOriginal(segment: SegmentEntity, settledBytes: Long, inheritAttempts: Int = 0) {
                    progress.mutex.withLock {
                        progress.settledBytes -= settledBytes
                    }
                    launchWorker(segment, inheritAttempts, isReplacement = true)
                }

                /**
                 * Phase 2.2 split recording (contract §2.3, T020/T020a):
                 * on `SegmentOutcome.Split`, read the split point back
                 * from the victim handle's `clippedEndExclusive` (never
                 * recompute it), record the split in one Room transaction,
                 * and launch the thief. Victim-completed-first (null)
                 * re-picks once; a thrown transaction relaunches the
                 * original segment; a victim left RUNNING gets its
                 * original (shortened) segment relaunched as well as the
                 * thief. If pause/cancel lands between the clip and the
                 * record, the split is abandoned cleanly: the victim's
                 * checkpoint at the clip stands and resume continues the
                 * original segment from its durable offset (FR-011).
                 */
                suspend fun handleSplit(result: SegmentResult) {
                    // Phase 2.11 (T063): if a park is in progress, the
                    // split is abandoned cleanly like the pause/cancel
                    // case below — the victim's checkpoint at the clip
                    // stands and resume continues the original segment
                    // from its durable offset (FR-011); no thief is ever
                    // launched into a park.
                    // B13 (CP-ENG-4, P1-ENG-7): same for a
                    // range-ignored fallback — the split is abandoned
                    // and no thief is launched into the fallback; the
                    // single-stream skip overwrites every range anyway.
                    // B19 (CP-ENG-5, P2-ENG-5): same for a terminal
                    // stop — a Split arriving after a sibling failed
                    // terminally must not record a split or launch a
                    // thief into a failing run; the victim's checkpoint
                    // at the clip stands and the run fails with the
                    // recorded reason.
                    if (handle.pauseRequested || handle.cancelRequested || handle.networkWaitRequested || handle.terminalStopRequested || fallbackSingleStream) return
                    val splitPoint = result.handle.clippedEndExclusive ?: return
                    val victimRow = table.firstOrNull {
                        it.segmentIndex == result.segment.segmentIndex
                    } ?: return
                    val newIndex = (table.maxOfOrNull { it.segmentIndex } ?: -1) + 1
                    val newId = try {
                        repository.splitSegment(id, victimRow.id, splitPoint, newIndex, nowMs())
                    } catch (_: Exception) {
                        relaunchOriginal(victimRow, result.handle.downloadedBytes, result.handle.attempts)
                        return
                    }
                    table = repository.getSegments(id)
                    progress.updateSegments(table)
                    if (newId == null) {
                        // Victim completed first (Room re-check): the
                        // victim's durable bytes may exceed what was
                        // settled at its Split outcome — settle the
                        // difference, then re-pick once.
                        val victimAfter = table.firstOrNull { it.id == victimRow.id }
                        if (victimAfter != null) {
                            val extra = victimAfter.downloadedBytes - result.handle.downloadedBytes
                            if (extra > 0) {
                                progress.mutex.withLock { progress.settledBytes += extra }
                            }
                        }
                        trySteal()
                        return
                    }
                    val victimAfter = table.firstOrNull { it.id == victimRow.id }
                    if (victimAfter?.state == SegmentState.RUNNING) {
                        relaunchOriginal(victimAfter, result.handle.downloadedBytes, result.handle.attempts)
                    }
                    val thiefRow = table.firstOrNull { it.id == newId } ?: return
                    // Phase 2.4 (T014/FR-018): the thief inherits the
                    // victim's attempt count — a split never resets a
                    // retry budget.
                    launchWorker(thiefRow, result.handle.attempts, isReplacement = true)
                }

                for (segment in todo.take(cap)) launchWorker(segment)
                // CI-fix-38 (C3): the fan-out — segments to run, live
                // workers after the initial launch, and the DONE bytes
                // carried into this run.
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Fan-out id=$id segments=${todo.size} liveWorkers=$liveWorkers doneBytes=$doneBytes",
                )
                while (true) {
                    if (liveWorkers == 0) {
                        // An ending outcome was already recorded: the run
                        // is failing/pausing/cancelling — never relaunch a
                        // stranded segment into it. Without this guard a
                        // terminally failed segment is relaunched forever
                        // (its row stays RUNNING in Room): a persistent
                        // failure (h2-only TLS, never-retry thief) loops
                        // until the test times out, and a one-shot fault
                        // (404/507) is silently "repaired" by a second
                        // request instead of failing the download at once.
                        if (terminalReason != null || pausedReason != null || cancelled ||
                            fileChangedProbe != null || linkExpired || episodeExhaustedReason != null ||
                            networkWaitReason != null || fallbackSingleStream
                        ) break
                        // No worker running: a PENDING/RUNNING segment
                        // with no worker would strand its range — relaunch
                        // it (defensive; the steal paths always launch).
                        val fresh = repository.getSegments(id)
                        val stranded = fresh.filter {
                            it.state == SegmentState.PENDING || it.state == SegmentState.RUNNING
                        }
                        if (stranded.isEmpty()) break
                        // Phase 2.4 (T021): relaunch within the per-run
                        // host-limit cap — a host-limited segment is never
                        // relaunched past the observed limit.
                        val effectiveCap = minOf(
                            liveCap(),
                            observedHostLimits[id] ?: liveCap(),
                        )
                        for (segment in stranded) {
                            if (liveWorkers >= effectiveCap) break
                            launchWorker(segment, isReplacement = true)
                        }
                        continue
                    }
                    val result = results.receive()
                    liveWorkers--
                    // Settle the finishing handle's bytes BEFORE removing
                    // it, under the progress mutex (Decision 8).
                    progress.mutex.withLock {
                        progress.settledBytes += result.handle.downloadedBytes
                        segmentHandles.remove(
                            SegmentKey(id, result.segment.segmentIndex), result.handle,
                        )
                    }
                    // Refresh the supervisor's Room snapshot after every
                    // received outcome: the snapshot taken before launch
                    // holds every row as PENDING (workers mark rows
                    // RUNNING only after they start), so trySteal built
                    // from the stale snapshot never finds a RUNNING
                    // victim and no steal ever happens. Candidates,
                    // victimRow and newIndex all read this fresh table.
                    table = repository.getSegments(id)
                    when (val outcome = result.outcome) {
                        is SegmentOutcome.Done -> trySteal()
                        is SegmentOutcome.Split -> {
                            handleSplit(result)
                            trySteal()
                        }
                        // B13 (CP-ENG-4, P1-ENG-7): a second 200 in
                        // this run — record the fallback once (first
                        // wins, like the other ending outcomes) and
                        // stop launching. Live workers are NOT
                        // cancelled: the first slice must finish its
                        // GET, and sibling 206 transfers complete and
                        // their bytes stay durable. The loop breaks
                        // once they settle (see the liveWorkers == 0
                        // guard above), then the return-when below
                        // yields FallbackSingleStream.
                        SegmentOutcome.FallbackSingleStream -> {
                            if (!fallbackSingleStream) {
                                fallbackSingleStream = true
                                handle.rangeIgnoredFallback = true
                            }
                        }
                        is SegmentOutcome.Terminal -> {
                            if (terminalReason == null) {
                                terminalReason = outcome.reason
                                // B19 (CP-ENG-5, P2-ENG-5): fail fast —
                                // stop the siblings at once instead of
                                // awaiting the slowest transfer. Checkpoint
                                // first (the woken workers checkpoint on
                                // their stop path, like the NetworkWait
                                // arm below), then cancel the calls and
                                // the jobs; the woken siblings report
                                // Aborted and the supervisor still awaits
                                // every live worker before returning the
                                // failure. First terminal outcome only —
                                // later ones are already recorded.
                                handle.terminalStopRequested = true
                                cancelSegmentCalls(id)
                                for ((key, segHandle) in segmentHandles) {
                                    if (key.downloadId == id) segHandle.job?.cancel()
                                }
                            }
                        }
                        is SegmentOutcome.FileChanged -> {
                            if (fileChangedProbe == null) {
                                fileChangedProbe = outcome.probe
                                // B19 (CP-ENG-5, P2-ENG-5): same fail-fast
                                // as Terminal above — a changed file
                                // restarts the whole download, so the
                                // siblings' remaining transfer is wasted.
                                handle.terminalStopRequested = true
                                cancelSegmentCalls(id)
                                for ((key, segHandle) in segmentHandles) {
                                    if (key.downloadId == id) segHandle.job?.cancel()
                                }
                            }
                        }
                        SegmentOutcome.LinkExpired -> linkExpired = true
                        is SegmentOutcome.EpisodeExhausted ->
                            if (episodeExhaustedReason == null) episodeExhaustedReason = outcome.reason
                        is SegmentOutcome.HostLimit -> {
                            // Phase 2.4 (T021/FR-004): the segment returns
                            // to the planner at its durable offset, no
                            // retry attempt consumed. Record the evidence
                            // and the per-run cap (live transferring
                            // workers at this moment, at least 1); the
                            // segment is relaunched by the stranded guard
                            // within the cap once its siblings finish.
                            val segRow = table.firstOrNull {
                                it.segmentIndex == result.segment.segmentIndex
                            }
                            if (segRow != null && segRow.state != SegmentState.DONE) {
                                repository.updateSegment(segRow.copy(state = SegmentState.PENDING))
                            }
                            // The failed handle was already removed from
                            // segmentHandles above, so the map holds only
                            // the other live workers; count the ones
                            // actually transferring (not in backoff) — that
                            // is the host's observed limit at this moment.
                            val live = segmentHandles.count { (key, handle) ->
                                key.downloadId == id && !handle.inBackoff
                            }
                            observedHostLimits[id] = maxOf(1, live)
                            // Phase 2.6 (T033/FR-603): one evidence event
                            // costs exactly one connection (floor 1) —
                            // recorded on the host row. No other event
                            // writes the limit: not stalls, pauses, heals,
                            // or non-limit failures. The flag marks this
                            // run as an evidence run so the completion
                            // consumer suppresses its +1 raise (SC-6.1).
                            if (outcome.host.isNotEmpty()) {
                                hostHistory?.recordEvidence(outcome.host, nowMs())
                                handle.hostLimitEvidenceSeen = true
                            }
                            emit(id, DownloadEvent.HostLimitEvidence(outcome.host, outcome.signal, nowMs()))
                            // Spec 025 strip (Phase 6.1 removed): the
                            // 429 no longer feeds an adaptive
                            // controller. The fixed default stands: a
                            // headerless 429 binds the host for 5 s in
                            // the host gate (the 2.4 evidence rule),
                            // the same way a Retry-After does.
                            // CI-24: a 403 is a CONNECTION limit, not a
                            // rate limit — it clears when a connection
                            // frees (the stranded guard relaunches once
                            // the siblings finish), so it must not bind
                            // the host for 5 s: the relaunch would await
                            // the remainder of the bind (~2.4 s on a fast
                            // runner, where the trickle finishes in
                            // ~2.56 s) and the connection-limit leg's
                            // "no re-queue wait" assertion fails — while
                            // on a slow runner the trickle outlasts the
                            // bind and the same test passes. The 429 /
                            // reset bind is unchanged.
                            val waitMs = hostWaitRegistry.waitMs(outcome.host)
                            if (waitMs == null && outcome.host.isNotEmpty() &&
                                outcome.signal != "FORBIDDEN_403"
                            ) {
                                hostWaitRegistry.record(outcome.host, RATE_LIMIT_BACKOFF_MS)
                            }
                        }
                        is SegmentOutcome.Paused ->
                            if (pausedReason == null) pausedReason = outcome.reason
                        SegmentOutcome.Cancelled -> cancelled = true
                        is SegmentOutcome.NetworkWait -> {
                            if (networkWaitReason == null) {
                                networkWaitReason = outcome.reason
                                // Park the run: no new workers, no
                                // steals. The siblings' in-flight reads
                                // end at once (their calls are cancelled
                                // — the read loops checkpoint and return
                                // NetworkWait) and any sibling parked in
                                // retry backoff is woken by cancelling its
                                // segment job (its delay catch returns
                                // NetworkWait the same way). The supervisor
                                // job itself is NOT cancelled — it awaits
                                // every live worker before returning the
                                // park, the FR-024 pattern (cancelling it
                                // here would abort the supervisor loop
                                // mid-await). The outcome send is
                                // NonCancellable (see launchWorker), so a
                                // woken sibling's outcome is never lost
                                // to the cancel.
                                handle.networkWaitReason = outcome.reason
                                handle.networkWaitRequested = true
                                cancelSegmentCalls(id)
                                for ((key, segHandle) in segmentHandles) {
                                    if (key.downloadId == id) segHandle.job?.cancel()
                                }
                            }
                        }
                        // B19 (CP-ENG-5, P2-ENG-5): a sibling stopped by
                        // the terminal-stop — neutral, nothing to record,
                        // nothing to relaunch. The first terminal reason
                        // / probe already decides the run; the supervisor
                        // keeps receiving until every live worker has
                        // settled, then the return-when below yields the
                        // recorded failure.
                        SegmentOutcome.Aborted -> {
                        }
                    }
                }
            }
            return when {
                cancelled -> ParallelOutcome.Cancelled
                pausedReason != null -> ParallelOutcome.Paused(pausedReason)
                // Phase 2.11 (T063/T067): the fan-out parked for the
                // network. Pause wins over the park (the user decision
                // outranks the network, as in the runWorker catch);
                // the park wins over a terminal failure (a portal or a
                // lost network is a wait, never a failure).
                networkWaitReason != null -> ParallelOutcome.NetworkWait(networkWaitReason)
                terminalReason != null -> ParallelOutcome.Failed(terminalReason)
                fileChangedProbe != null -> ParallelOutcome.FileChanged(fileChangedProbe)
                linkExpired -> ParallelOutcome.LinkExpired
                episodeExhaustedReason != null -> ParallelOutcome.EpisodeExhausted(episodeExhaustedReason)
                // B13 (CP-ENG-4, P1-ENG-7): after the failure
                // outcomes (a cancelled / paused / terminal /
                // file-changed / expired / exhausted run never falls
                // back) but BEFORE the else completion gate — PENDING
                // segments never launched would otherwise make it
                // Failed("SEGMENT_INCOMPLETE").
                fallbackSingleStream -> ParallelOutcome.FallbackSingleStream
                else -> {
                    // All workers Done: verify the Room state (all DONE +
                    // total == totalBytes) before completing (FR-019).
                    val freshSegments = repository.getSegments(id)
                    val total = freshSegments.sumOf { it.downloadedBytes }
                    val complete = freshSegments.all { it.state == SegmentState.DONE } &&
                        (row.totalBytes == null || total == row.totalBytes)
                    if (complete) ParallelOutcome.Completed
                    else ParallelOutcome.Failed("SEGMENT_INCOMPLETE")
                }
            }
        } finally {
            try {
                writer.close()
            } catch (_: Exception) {
                // Close failures are non-fatal; bytes were fsynced at the checkpoint.
            }
            for ((segment, segHandle) in launched) {
                segmentHandles.remove(SegmentKey(id, segment.segmentIndex), segHandle)
            }
        }
    }

    /** One worker's outcome, with the segment + handle it belongs to. */
    private data class SegmentResult(
        val segment: SegmentEntity,
        val handle: SegmentHandle,
        val outcome: SegmentOutcome,
    )

    /**
     * One segment worker (T031): loops attempts for its segment until
     * Done / Terminal / Paused / Cancelled / FileChanged / LinkExpired.
     * Retries are per segment (max 5 per episode, FR-024) with the
     * shared backoff; a segment retry never touches other segments.
     * Segment workers never throw except [CancellationException] — every
     * other failure becomes an outcome the supervisor decides on.
     */
    private suspend fun runSegment(
        segment: SegmentEntity,
        segHandle: SegmentHandle,
        supervisorHandle: WorkerHandle,
        writer: SegmentWriter,
        progress: DownloadProgress,
        row: DownloadEntity,
        doneBytes: Long,
        // Phase 8.1: the download's checkpoint coordinator (one per
        // `.part` file) — threaded to the attempt's tick checkpoints.
        checkpointCoordinator: CheckpointCoordinator,
    ): SegmentOutcome {
        val id = row.id
        var restarts = 0
        while (true) {
            if (supervisorHandle.cancelRequested) return SegmentOutcome.Cancelled
            if (supervisorHandle.pauseRequested) return SegmentOutcome.Paused()
            // Phase 2.11 (T063): the network asked this run to park —
            // cancel wins, then pause, then the network wait.
            if (supervisorHandle.networkWaitRequested) {
                return SegmentOutcome.NetworkWait(supervisorHandle.networkWaitReason)
            }
            // B19 (CP-ENG-5, P2-ENG-5): a sibling failed terminally
            // (or the file changed) — stop neutrally, never start a
            // new attempt into a failing run.
            if (supervisorHandle.terminalStopRequested) return SegmentOutcome.Aborted
            // B19 (CP-ENG-5, P2-ENG-6): the supervisor clipped this
            // segment for a thief while it was between attempts (its
            // backoff elapsed, or the stall ladder looped) — report
            // Split so the split is recorded from the clip it holds.
            if (segHandle.clippedEndExclusive != null) return SegmentOutcome.Split
            val current = repository.getSegments(id)
                .firstOrNull { it.segmentIndex == segment.segmentIndex }
                ?: return SegmentOutcome.Terminal("SEGMENT_MISSING")
            if (current.state == SegmentState.DONE) return SegmentOutcome.Done
            when (val outcome = segmentAttempt(current, segHandle, supervisorHandle, writer, progress, row, doneBytes, checkpointCoordinator)) {
                is SegmentAttemptOutcome.Done -> return SegmentOutcome.Done
                is SegmentAttemptOutcome.Split -> return SegmentOutcome.Split
                // B19 (CP-ENG-5, P2-ENG-5): the attempt stopped on the
                // terminal-stop — straight to the supervisor with no
                // retry loop, exactly like Split.
                is SegmentAttemptOutcome.Aborted -> return SegmentOutcome.Aborted
                // B13 (CP-ENG-4, P1-ENG-7): a second 200 in this run —
                // the slice fetch is already claimed. Straight to the
                // supervisor with no retry loop, exactly like Split.
                is SegmentAttemptOutcome.FallbackSingleStream -> return SegmentOutcome.FallbackSingleStream
                is SegmentAttemptOutcome.Paused -> return SegmentOutcome.Paused(outcome.reason)
                is SegmentAttemptOutcome.Cancelled -> return SegmentOutcome.Cancelled
                // Phase 2.11 (T063/T067): the attempt parked for the
                // network — no retry loop, straight to the supervisor.
                is SegmentAttemptOutcome.NetworkWait -> return SegmentOutcome.NetworkWait(outcome.reason)
                is SegmentAttemptOutcome.Terminal -> return SegmentOutcome.Terminal(outcome.reason)
                is SegmentAttemptOutcome.FileChanged -> return SegmentOutcome.FileChanged(outcome.probe)
                is SegmentAttemptOutcome.LinkExpired -> return SegmentOutcome.LinkExpired
                is SegmentAttemptOutcome.HostLimit -> return SegmentOutcome.HostLimit(
                    outcome.signal,
                    HostWaitRegistry.hostOf(row.finalUrl ?: row.url) ?: "",
                )
                is SegmentAttemptOutcome.RestartSegment -> {
                    restarts++
                    if (restarts > 2) return SegmentOutcome.Terminal("OFFSET_REJECTED")
                    resetSegment(current, checkpointCoordinator)
                }
                is SegmentAttemptOutcome.Retryable -> {
                    // Phase 2.12 (T083, contracts §8.2): a watchdog-
                    // detected stall runs the heal ladder once per stall
                    // episode, before the normal retry backoff. A
                    // recovered ladder retries immediately (no backoff
                    // consumed, no attempt consumed); an unrecovered
                    // ladder fails the download with the recorded reason.
                    // CI-36: the episode attempt is not consumed, but
                    // the recovery IS a retry — record it in the row's
                    // retryCount (+1) so a retried completion does not
                    // report retryCount 0 (same reason as the
                    // single-stream ladder hook above).
                    if (segHandle.stallDetected && stallLadderDue(segHandle.stallLadderRunAtMs, segHandle.lastByteAtMs)) {
                        // CI-fix-37: stamp THIS segment's own episode
                        // timestamp before running the ladder — the
                        // episode is per connection, so a sibling
                        // stalling at the same time keeps its own
                        // episode (the old shared run timestamp let the
                        // first segment's run consume the sibling's,
                        // and the sibling paid a retry backoff instead
                        // of healing for free).
                        segHandle.stallLadderRunAtMs = nowMs()
                        when (val healed = runStallLadderShared(row, supervisorHandle, segHandle.lastByteAtMs)) {
                            is StallLadderResult.Recovered -> {
                                segHandle.stallDetected = false
                                // CI-13: do NOT increment the row's
                                // retryCount here. The spec (T083,
                                // SC-12.1) is explicit — a recovered
                                // ladder retries immediately with "no
                                // backoff consumed, no attempt
                                // consumed", and RetryHarnessTest's
                                // stall test asserts the row's
                                // retryCount stays 0. CI-36 added a +1
                                // here (mirroring the single-stream
                                // branch) to satisfy ErrorHarnessTest's
                                // truncated-body, but that case is
                                // single-stream — it goes through the
                                // single-stream ladder hook, not this
                                // parallel branch. A parallel stall is
                                // a worker replacement (the segment
                                // re-queues from its durable offset),
                                // not a retry attempt. The errorReason
                                // is still recorded (why the ladder
                                // ran); only the count is untouched.
                                val recoveredRow = repository.get(row.id)
                                if (recoveredRow != null) {
                                    repository.update(
                                        recoveredRow.copy(
                                            errorReason = outcome.reason,
                                            updatedAt = nowMs(),
                                        ),
                                    )
                                }
                                continue
                            }
                            is StallLadderResult.Failed -> return SegmentOutcome.Terminal(healed.reason)
                        }
                    }
                    segHandle.attempts++
                    // Spec 025 G2 (§26): the episode cap is the row's
                    // `maxRetries` (default 5 = the old constant), not
                    // a hardcoded 5 — a download can raise/lower its
                    // own cap.
                    if (segHandle.attempts > row.maxRetries) {
                        // Phase 2.4 (T038): the episode is exhausted —
                        // queue end, not a terminal failure (FR-011).
                        return SegmentOutcome.EpisodeExhausted(outcome.reason)
                    }
                    val delay = ErrorClassifier.retryDelayMs(
                        outcome.status, outcome.retryAfter, segHandle.attempts - 1, nowMs(), random,
                        maxAttempts = row.maxRetries,
                    ) ?: return SegmentOutcome.EpisodeExhausted(outcome.reason)
                    updateRetryCount(id, segHandle.attempts)
                    // Phase 2.4 (T047/FR-014): every scheduled retry is
                    // emitted with its reason, attempt, and next retry time.
                    emit(id, DownloadEvent.RetryScheduled(outcome.reason, segHandle.attempts, nowMs() + delay))
                    segHandle.inBackoff = true
                    try {
                        delayMs(delay)
                    } catch (e: CancellationException) {
                        segHandle.inBackoff = false
                        if (supervisorHandle.pauseRequested) return SegmentOutcome.Paused()
                        if (supervisorHandle.cancelRequested) return SegmentOutcome.Cancelled
                        // Phase 2.11 (T063): the supervisor woke this
                        // segment from its backoff to park the run (its
                        // job was cancelled) — park, never rethrow into
                        // the supervisor (the outcome must reach it).
                        if (supervisorHandle.networkWaitRequested) {
                            return SegmentOutcome.NetworkWait(supervisorHandle.networkWaitReason)
                        }
                        // B19 (CP-ENG-5, P2-ENG-5): the supervisor woke
                        // this segment from its backoff to stop the run
                        // (a sibling failed terminally) — stop neutrally,
                        // never rethrow into the supervisor.
                        if (supervisorHandle.terminalStopRequested) return SegmentOutcome.Aborted
                        // B19 (CP-ENG-5, P2-ENG-6): the supervisor
                        // clipped this segment for a thief and cancelled
                        // its job to end the backoff at once — report
                        // Split from the clip it already holds, so the
                        // split is recorded and the thief launched.
                        if (segHandle.clippedEndExclusive != null) return SegmentOutcome.Split
                        throw e
                    }
                    segHandle.inBackoff = false
                    if (supervisorHandle.pauseRequested) return SegmentOutcome.Paused()
                    if (supervisorHandle.cancelRequested) return SegmentOutcome.Cancelled
                    // Phase 2.11 (T063): the network asked for a park
                    // while this segment was in backoff.
                    if (supervisorHandle.networkWaitRequested) {
                        return SegmentOutcome.NetworkWait(supervisorHandle.networkWaitReason)
                    }
                    // B19 (CP-ENG-5, P2-ENG-5): the terminal-stop landed
                    // while this segment was in backoff and the backoff
                    // elapsed before the job cancel — stop neutrally
                    // instead of opening a new attempt into a failing run.
                    if (supervisorHandle.terminalStopRequested) return SegmentOutcome.Aborted
                    // B19 (CP-ENG-5, P2-ENG-6): the clip landed while
                    // this segment was in backoff and the backoff elapsed
                    // before the job cancel — report Split from the clip.
                    if (segHandle.clippedEndExclusive != null) return SegmentOutcome.Split
                }
            }
        }
    }

    /**
     * One segment HTTP attempt (T031): a ranged GET with
     * `Range: bytes=<start>-<stored endByte>` and `If-Range` from the
     * stored strong ETag (else Last-Modified), from the segment's
     * durable offset. 206 → stream into the segment's range; 200 →
     * [handleRangeIgnored]; 416 → reset the segment and re-request.
     */
    private suspend fun segmentAttempt(
        segment: SegmentEntity,
        segHandle: SegmentHandle,
        supervisorHandle: WorkerHandle,
        writer: SegmentWriter,
        progress: DownloadProgress,
        row: DownloadEntity,
        doneBytes: Long,
        // Phase 8.1: the download's checkpoint coordinator (one per
        // `.part` file) — the tick and stop checkpoints go through it.
        checkpointCoordinator: CheckpointCoordinator,
    ): SegmentAttemptOutcome {
        // Debug fault hook (mirrors downloadAttempt): the parallel worker
        // must honour it too — without this, the hook only fires on the
        // single-stream path and the fault suite cannot go green on a
        // parallel download (proven by EngineFaultTest on the real harness).
        if (faultHooks?.throwInWorker == true) {
            throw RuntimeException("injected: worker fault")
        }
        val id = row.id
        // Stall-ladder follow-up (phone verdict 2026-12-08): a ladder
        // LINK_REFRESH updates the row's URL in Room, but the segments
        // retry with the snapshot `row` captured at fan-out — the
        // refresh never takes effect until a new worker starts, so a
        // stalled download keeps hammering the dead URL. Re-read the
        // live row once per attempt (one cheap read; attempts are
        // infrequent) and run this attempt against it — URL,
        // validators, and totalBytes all track the refresh. The
        // single-stream path already re-reads per attempt; this is the
        // parallel twin. Falls back to the snapshot when the row is
        // gone mid-run.
        val attemptRow = repository.get(id) ?: row
        val partFile = File(attemptRow.partPath)
        val startByte = segment.startByte
        val endByteExclusive = segment.endByte?.plus(1) ?: attemptRow.totalBytes
            ?: return SegmentAttemptOutcome.Terminal("NO_LENGTH")
        val length = endByteExclusive - startByte
        if (length <= 0) return SegmentAttemptOutcome.Terminal("BAD_SEGMENT")
        val offset = startByte + trustedSegmentBytes(partFile, segment)
        segHandle.downloadedBytes = offset - startByte
        // Gate fix (FR-004): snapshot the starting byte count — the
        // evidence rule compares against it (see siblingTransferring).
        segHandle.attemptStartBytes = segHandle.downloadedBytes
        repository.updateSegment(segment.copy(state = SegmentState.RUNNING))
        // Phase 2.4 (T043/FR-013): the host gate — no new request to a
        // host under a Retry-After wait starts before it elapses.
        awaitHostGate(attemptRow.finalUrl ?: attemptRow.url)
        segHandle.lastByteAtMs = nowMs()
        // Phase 2.4 (T018): the attempt's start instant — the FR-004
        // evidence rule judges siblings against it.
        segHandle.attemptBeganMs = nowMs()
        // Phase 2.9 (T047): the transport opens the connection; the
        // watchdog cancels whatever connection is live at the time.
        // Sim run 5 (S01/S02/S03): the watchdog also cancels the
        // pre-open attempt handle — while the open has not returned
        // there is no connection yet, and the old "bounded by the
        // transport's own connect timeout" note was wrong for the
        // header wait (connect timeout bounds TCP/TLS only;
        // readTimeout is 0, so the header wait was unbounded).
        var connection: TransportConnection? = null
        // Phase 2.5 (T027, contracts §1.7): liveness is max(last byte,
        // last throttle-wait slice) — a throttled worker never trips the
        // watchdog for throttling.
        val watchdog = StallWatchdog(stallWatchdogThresholdMs).watch(scope, lastByteAtMs = { maxOf(segHandle.lastByteAtMs, segHandle.throttleWaitAtMs) }) {
            // Phase 2.12 (T083): the stall flag is the ladder's trigger —
            // the retry loop reads it to run the heal ladder.
            segHandle.stallDetected = true
            segHandle.pendingCall.get()?.cancel()
            connection?.cancel()
        }
        try {
            val opened = try {
                // Phase 2.12 (T095): chaos network flap — once per run,
                // the open fails with a transient IOException. The
                // IOException catch below turns it into a retryable
                // failure; the ladder does not run (no stall was
                // detected — a flap is not a stall). Follow-up fix
                // 2026-11-27: the flap must throw INSIDE this try —
                // thrown before it, it escaped segmentAttempt (the
                // outer try catches only CancellationException) and
                // failed the download with WORKER_FAILED instead of
                // retrying (proven by the diagnostic run: flap-caught
                // then failRow WORKER_FAILED, no outcome, no retry).
                if (faultHooks?.flapNetwork == true && !supervisorHandle.flapInjected) {
                    supervisorHandle.flapInjected = true
                    throw IOException("injected: network flap")
                }
                // Phase 2.9: the ranged request is built by the
                // transport (Range + If-Range for HTTP, REST for FTP);
                // the end is the stored inclusive endByte, else the
                // file's last byte, else open-ended.
                val rangeEnd = segment.endByte ?: attemptRow.totalBytes?.minus(1)
                // B4 (CP-403, P1-ENG-6): the transfer-time strip retry
                // — a 403 on the poison Referer is re-opened once
                // without it (the probe rule); the 403 branch below
                // still classifies a retry that 403s again.
                openWithRefererStripRetry(attemptRow, headersFor(attemptRow)) { sentHeaders ->
                    transportFor(attemptRow, attemptRow.finalUrl ?: attemptRow.url).openRange(
                        attemptRow.finalUrl ?: attemptRow.url,
                        TransportRange(offset, rangeEnd),
                        credentialFor(attemptRow),
                        TransportValidators(attemptRow.etag, attemptRow.lastModified),
                        sentHeaders,
                        // Sim run 5 (S01/S02/S03): register the attempt
                        // before the blocking open, so pause() and the
                        // watchdog above can interrupt a header stall.
                        onAttemptStarted = { segHandle.pendingCall.set(it) },
                    )
                }
            } catch (e: RestUnsupportedException) {
                // Phase 2.9 (FR-903): the server does not support REST
                // — fall back to single-stream for this segment (never
                // pretend to resume). Recorded in the HealLog; the
                // fallback re-probes and slice-consumes.
                healLog.log("core-engine", "REST_UNSUPPORTED", "FALLBACK_SINGLE_STREAM", "APP_ALIVE")
                return handleRangeIgnored(segment, segHandle, supervisorHandle, writer, progress, attemptRow, doneBytes, checkpointCoordinator)
            } catch (e: IOException) {
                // B-2: a failed stop checkpoint retries the segment
                // (or pauses with OUT_OF_SPACE on a full disk) instead
                // of pausing with CHECKPOINT_FAILED.
                checkpointFailureSegment(checkpointCoordinator, segment.id, offset - startByte, nowMs(), flushNow = true)?.let { return it }
                return ioFailureSegment(e, supervisorHandle, id, segment.segmentIndex, segHandle.attemptBeganMs, applyEvidence = true)
            }
            connection = opened
            segHandle.currentCall.set(opened)
            // Sim run 5 (S01/S02/S03): the attempt produced its
            // connection — the connection owns the transfer now, so
            // the pre-open handle is cleared (the finally below
            // clears it again on every exit path).
            segHandle.pendingCall.set(null)
            opened.use { conn ->
                val status = conn.status
                // CI-fix-38 (B3): the segment open — the requested
                // range, the status, and the Content-Range the server
                // answered with. (rangeEnd lives in the try above, so
                // the same expression is recomputed here.)
                healLog.logDiagnostic(
                    "NeoDM/transfer",
                    "Segment open id=$id seg=${segment.segmentIndex} range=bytes=$offset-${segment.endByte ?: attemptRow.totalBytes?.minus(1) ?: ""} status=$status contentRange=${conn.header("Content-Range") ?: "absent"}",
                )
                // CI-fix-31 (F09-P0): the run-6 error evidence, read
                // ONCE — the 403 branch's `connection_limit` signal
                // shares this prefix (a second read would see an
                // empty stream). Non-2xx only: a 2xx body belongs to
                // the segment writer.
                val errorBodyPrefix = if (status !in 200..299) readErrorBodyPrefix(conn) else null
                if (errorBodyPrefix != null) {
                    logErrorResponse(attemptRow.finalUrl ?: attemptRow.url, status, conn, errorBodyPrefix)
                }
                // Phase 2.11 (T067, contracts §7.5): a 2xx answer with
                // a text/html body where a non-HTML file was expected
                // is a captive portal — park before the status branches
                // (a portal answers 200, and its bytes must never reach
                // the segment writer).
                if (status in 200..299 && isPortalAnswer(conn, attemptRow)) {
                    return SegmentAttemptOutcome.NetworkWait(NetworkWaitReason.CAPTIVE_PORTAL)
                }
                when {
                    status == 416 -> {
                        // Out-of-range offset: reset the segment and
                        // re-request from zero, no retry loop (FR-027).
                        return SegmentAttemptOutcome.RestartSegment("OFFSET_REJECTED")
                    }
                    status == 410 -> {
                        // Phase 2.4 (T022): a 410 is always AUTH_EXPIRED
                        // (link expired), never HOST_LIMIT — unless the
                        // link was just refreshed (FR-010: a fresh URL
                        // dead on first use fails).
                        return if (refreshedIds.contains(id)) {
                            SegmentAttemptOutcome.Terminal("LINK_EXPIRED")
                        } else {
                            SegmentAttemptOutcome.LinkExpired
                        }
                    }
                    status == 403 -> {
                        // Phase 2.4 (T019/FR-004/FR-006): the evidence
                        // rule decides — host limit or expired link.
                        // Gate fix: the body is read for the explicit
                        // `connection_limit` signal — a launch-time 403
                        // otherwise always misclassifies as expired.
                        // The prefix was read once above (shared with
                        // the run-6 diagnostic); a second read would
                        // see an empty stream.
                        return when (
                            classifyFailure(
                                403, null, id, segment.segmentIndex,
                                segHandle.attemptBeganMs, isFirstRequest = false,
                                bodyNamesConnectionLimit = errorBodyPrefix?.contains("connection_limit") == true,
                            )
                        ) {
                            EvidenceOutcome.HOST_LIMIT ->
                                SegmentAttemptOutcome.HostLimit("FORBIDDEN_403")
                            EvidenceOutcome.AUTH_EXPIRED ->
                                if (refreshedIds.contains(id)) {
                                    SegmentAttemptOutcome.Terminal("LINK_EXPIRED")
                                } else {
                                    SegmentAttemptOutcome.LinkExpired
                                }
                            else -> SegmentAttemptOutcome.Terminal("FORBIDDEN")
                        }
                    }
                    status == 429 || status == 503 || ErrorClassifier.classifyStatus(status) == FailureClass.RETRYABLE -> {
                        // Phase 2.4 (T044/FR-013): a Retry-After on 429/503
                        // binds the whole host, not just this worker.
                        recordRetryAfterHeader(row, conn.header("Retry-After"))
                        // Phase 2.4 (T019/FR-004): a 429 while a sibling
                        // transfers is host-limit evidence, not a retry.
                        return when (
                            classifyFailure(
                                status, null, id, segment.segmentIndex,
                                segHandle.attemptBeganMs, isFirstRequest = false,
                            )
                        ) {
                            EvidenceOutcome.HOST_LIMIT ->
                                SegmentAttemptOutcome.HostLimit(signalFor(status, null))
                            else -> SegmentAttemptOutcome.Retryable(
                                ErrorClassifier.reasonForStatus(status),
                                status,
                                conn.header("Retry-After"),
                            )
                        }
                    }
                    status !in 200..299 -> {
                        return SegmentAttemptOutcome.Terminal(ErrorClassifier.reasonForStatus(status))
                    }
                    status == 200 -> {
                        // Range ignored: verify the file didn't change,
                        // then fetch this segment's slice from a plain GET.
                        conn.close()
                        return handleRangeIgnored(segment, segHandle, supervisorHandle, writer, progress, attemptRow, doneBytes, checkpointCoordinator)
                    }
                    status == 206 -> {
                        val start = parseRangeStart(conn.header("Content-Range"))
                        // B13 (CP-ENG-4, P1-ENG-9): a missing
                        // Content-Range on a resumed 206 is an offset
                        // mismatch, exactly like a present-but-wrong
                        // start (RFC 9110 §14: a 206 MUST include
                        // Content-Range; a missing header is a
                        // malformed response). The old non-null-only
                        // check let a body served from byte 0 land at
                        // the requested offset, length-correct — the
                        // downstream length check cannot catch it
                        // (a byte-0 body has the same length as the
                        // requested range). Fresh requests (offset
                        // == 0) are unchanged: Content-Range is
                        // irrelevant there, the body starts at 0 by
                        // definition.
                        if (offset > 0 && (start == null || start != offset)) {
                            return SegmentAttemptOutcome.RestartSegment("OFFSET_MISMATCH")
                        }
                    }
                }
                // Phase 2.13 (T101, FR-1302): the pooled buffer is
                // borrowed here and released in the finally — every
                // return path below releases it, including pauses,
                // cancels, and failures.
                val buffer = pool.acquire()
                try {
                    return streamIntoSegment(
                        conn.body.source(), segment, segHandle, supervisorHandle, writer, progress, attemptRow, doneBytes,
                        bodyStartOffset = offset, initialDownloaded = offset - startByte,
                        buffer = buffer,
                        checkpointCoordinator = checkpointCoordinator,
                    )
                } finally {
                    pool.release(buffer)
                }
            }
        } finally {
            watchdog.cancel()
            segHandle.currentCall.set(null)
            segHandle.pendingCall.set(null)
        }
    }

    /**
     * Streams one response body into its segment's range (T031/T032):
     * tier-sized pooled chunks, positional writes at absolute file offsets, only
     * the overlap with `[startByte, endByte)` is written (a plain GET
     * body is slice-consumed the same way). Checkpoints happen on tier
     * cadence (or every 4 MiB), fsync-before-commit, never per buffer
     * write. EOF before the segment is complete → TRUNCATED_BODY retry.
     */
    /**
     * Phase 2.5 (T018, contracts §1.2–§1.3/§1.5/§1.7): wraps a response
     * body source in a [ThrottledSource] — post-acquire charging through
     * the per-download + global buckets, one wrap per attempt (never per
     * read). The probe never reaches this helper, and the verify+publish
     * pass reads from disk, so neither is throttled.
     *
     * The liveness predicate is flag-based (`pauseRequested` /
     * `cancelRequested` on the supervisor handle): a throttle wait ends
     * within one slice on pause/cancel, and the read sites convert that
     * [CancellationException] into Paused/Cancelled outcomes. Every wait
     * slice advances the throttle heartbeat on both handles (the
     * watchdog reads max(last byte, throttle wait)) and marks the
     * download throttled (FR-514, for 2.6's `avgThroughput` exclusion).
     */
    private fun throttledSource(
        delegate: Source,
        downloadId: Long,
        supervisorHandle: WorkerHandle,
        segmentHandle: SegmentHandle?,
    ): okio.BufferedSource = ThrottledSource(
        delegate = delegate,
        limiter = limiter,
        downloadId = downloadId,
        isActive = { !supervisorHandle.pauseRequested && !supervisorHandle.cancelRequested },
        onWaitSlice = {
            val now = nowMs()
            supervisorHandle.throttleWaitAtMs = now
            segmentHandle?.throttleWaitAtMs = now
            supervisorHandle.wasThrottled = true
        },
    ).buffer()

    private suspend fun streamIntoSegment(
        bodySource: Source,
        segment: SegmentEntity,
        segHandle: SegmentHandle,
        supervisorHandle: WorkerHandle,
        writer: SegmentWriter,
        progress: DownloadProgress,
        row: DownloadEntity,
        doneBytes: Long,
        bodyStartOffset: Long,
        initialDownloaded: Long,
        /**
         * Phase 2.13 (T101, FR-1302): the read buffer, borrowed from the
         * engine's pool by the caller and released there — the pool is
         * the only source of read buffers, so this function never
         * allocates one itself.
         */
        buffer: ByteArray,
        // Phase 8.1: the download's checkpoint coordinator (one per
        // `.part` file) — the tick and stop checkpoints go through it.
        checkpointCoordinator: CheckpointCoordinator,
    ): SegmentAttemptOutcome {
        val id = row.id
        val segStart = segment.startByte
        val segEnd = segment.endByte?.plus(1) ?: row.totalBytes
            ?: return SegmentAttemptOutcome.Terminal("NO_LENGTH")
        val segLength = segEnd - segStart
        var downloaded = initialDownloaded
        var filePos = bodyStartOffset
        var lastCheckpointMs = nowMs()
        var lastCheckpointBytes = downloaded
        // Phase 2.5 (T018, contracts §1.2): the response source is wrapped
        // once per attempt — the probe never reaches this function.
        val source = throttledSource(bodySource, id, supervisorHandle, segHandle)
        while (true) {
            if (supervisorHandle.cancelRequested) return SegmentAttemptOutcome.Cancelled
            if (supervisorHandle.pauseRequested) {
                val flushOk = checkpointCoordinator.checkpointDetailed(segment.id, downloaded, nowMs(), flushNow = true) is CheckpointOutcome.Ok
                // CI-fix-38 (A6): the segment pause checkpoint — the
                // segment index, the committed bytes, and whether the
                // flush held.
                healLog.logDiagnostic(
                    "NeoDM/download",
                    "Pause checkpoint id=$id seg=${segment.segmentIndex} committedBytes=$downloaded flushOk=$flushOk",
                )
                // B-2: the pause is user-requested, so a failed
                // checkpoint changes nothing about it — the durable
                // offset simply stays at the last good commit. No
                // CHECKPOINT_FAILED reason is recorded for a pause
                // the user asked for.
                return SegmentAttemptOutcome.Paused()
            }
            // Phase 2.11 (T063): the network asked this run to park —
            // checkpoint first, exactly like the loop-top pause path
            // (a failed checkpoint is a pause with a reason, never a
            // wait — the offsets must stay at the last good commit).
            if (supervisorHandle.networkWaitRequested) {
                // B-2: best effort — a failed checkpoint leaves the
                // durable offset at the last good commit; the park
                // proceeds regardless, never a pause.
                checkpointCoordinator.checkpoint(segment.id, downloaded, nowMs(), flushNow = true)
                return SegmentAttemptOutcome.NetworkWait(supervisorHandle.networkWaitReason)
            }
            // B19 (CP-ENG-5, P2-ENG-5): a sibling failed terminally
            // (or the file changed) — checkpoint first, exactly like
            // the pause/network paths above, then stop neutrally.
            // A failed checkpoint leaves the durable offset at the
            // last good commit; the stop proceeds regardless.
            if (supervisorHandle.terminalStopRequested) {
                checkpointCoordinator.checkpoint(segment.id, downloaded, nowMs(), flushNow = true)
                return SegmentAttemptOutcome.Aborted
            }
            // Phase 2.2 clip (contract §2.1, research Decision 3): the
            // effective end is min(segEnd, clip). The write is clipped in
            // the same iteration the bound is computed, so no byte is ever
            // written past the split point.
            val effectiveEnd = minOf(segEnd, segHandle.clippedEndExclusive ?: segEnd)
            // Segment complete (or clipped): stop reading even if the server sends more.
            if (downloaded >= effectiveEnd - segStart) break
            val read = try {
                // Phase 2.12 (T095): chaos fault injection — each flag
                // fires at most once per download run (the per-run
                // guards on the supervisor handle), so a chaos test is
                // deterministic. The IOException is caught by the
                // handler below, exactly like a real failure:
                // - stall: no bytes arrive; the watchdog fires, cancels
                //   the connection, and this loop exits with an
                //   IOException, so the stall surfaces as a retryable
                //   failure with stall evidence — exactly like a real
                //   stalled server.
                // - worker kill: the attempt fails and the supervisor
                //   re-attempts the segment from its durable offset.
                // - disk-full: ENOSPC → the handler pauses with
                //   OUT_OF_SPACE (see the catch below).
                if (faultHooks?.stallReads == true && !supervisorHandle.stallInjected) {
                    supervisorHandle.stallInjected = true
                    while (!segHandle.stallDetected) {
                        delay(100)
                    }
                    throw IOException("injected: stalled read")
                }
                if (faultHooks?.killWorker == true && !supervisorHandle.workerKilled) {
                    supervisorHandle.workerKilled = true
                    throw IOException("injected: worker killed")
                }
                if (faultHooks?.diskFull == true && !supervisorHandle.diskFullInjected) {
                    supervisorHandle.diskFullInjected = true
                    throw IOException("injected: disk full (ENOSPC)")
                }
                source.read(buffer)
            } catch (e: CancellationException) {
                // Phase 2.5: the throttle wait ended on pause/cancel (the
                // flag predicate went false) — checkpoint first, exactly
                // like the loop-top pause path. A genuine job cancellation
                // (no flag set) rethrows so the supervisor cancels cleanly.
                if (supervisorHandle.cancelRequested) {
                    return SegmentAttemptOutcome.Cancelled
                }
                if (supervisorHandle.pauseRequested) {
                    // B-2: best effort — the pause is user-requested;
                    // a failed checkpoint leaves the durable offset
                    // at the last good commit.
                    checkpointCoordinator.checkpoint(segment.id, downloaded, nowMs(), flushNow = true)
                    return SegmentAttemptOutcome.Paused()
                }
                // Phase 2.11 (T063): the throttle wait ended on a network
                // park (the flag predicate went false) — checkpoint
                // first, exactly like the pause path.
                if (supervisorHandle.networkWaitRequested) {
                    // B-2: best effort — a failed checkpoint leaves
                    // the durable offset at the last good commit; the
                    // park proceeds regardless, never a pause.
                    checkpointCoordinator.checkpoint(segment.id, downloaded, nowMs(), flushNow = true)
                    return SegmentAttemptOutcome.NetworkWait(supervisorHandle.networkWaitReason)
                }
                // B19 (CP-ENG-5, P2-ENG-5): the throttle wait / read
                // ended on the terminal-stop (the supervisor cancelled
                // this segment's job) — checkpoint first, exactly like
                // the pause path, then stop neutrally.
                if (supervisorHandle.terminalStopRequested) {
                    checkpointCoordinator.checkpoint(segment.id, downloaded, nowMs(), flushNow = true)
                    return SegmentAttemptOutcome.Aborted
                }
                throw e
            } catch (e: IOException) {
                if (isOutOfSpace(e)) {
                    // FR-015/FR-010: the failing read itself is the
                    // disk-full signal (ENOSPC surfaces here when the
                    // body throws, not at the write). Checkpoint the
                    // bytes that landed first — best effort, so if the
                    // checkpoint throws the durable offset simply stays
                    // at its previous value — then stop cleanly with
                    // OUT_OF_SPACE, never CHECKPOINT_FAILED.
                    checkpointCoordinator.checkpoint(segment.id, downloaded, nowMs(), flushNow = true)
                    return SegmentAttemptOutcome.Paused("OUT_OF_SPACE")
                }
                // Commit the durable offset before retrying: the next
                // attempt resumes from these bytes by range instead of
                // re-fetching them from zero (FR-035).
                checkpointFailureSegment(checkpointCoordinator, segment.id, downloaded, nowMs(), flushNow = true)?.let { return it }
                // Mid-body drop: an ordinary retryable failure, never host-
                // limit evidence — the FR-004 rule is about a *new*
                // connection failing, and this connection was transferring.
                return ioFailureSegment(e, supervisorHandle, id, segment.segmentIndex, segHandle.attemptBeganMs, applyEvidence = false)
            }
            if (read == -1) break
            segHandle.lastByteAtMs = nowMs()
            val chunkStart = filePos
            val chunkEnd = filePos + read
            val writeStart = maxOf(chunkStart, segStart)
            val writeEnd = minOf(chunkEnd, effectiveEnd)
            if (writeEnd > writeStart) {
                // Phase 2.13 (FR-1302): the slice is written straight
                // from the pooled buffer — no per-chunk copyOfRange.
                try {
                    writer.write(
                        buffer,
                        (writeStart - chunkStart).toInt(),
                        (writeEnd - writeStart).toInt(),
                        writeStart,
                    )
                } catch (e: IOException) {
                    if (isOutOfSpace(e)) {
                        // FR-015: checkpoint the bytes that landed before
                        // the failing write first, then stop cleanly.
                        checkpointCoordinator.checkpoint(segment.id, downloaded, nowMs(), flushNow = true)
                        return SegmentAttemptOutcome.Paused("OUT_OF_SPACE")
                    }
                    return SegmentAttemptOutcome.Retryable(
                        ErrorClassifier.reasonForException(e), null, null,
                    )
                }
                downloaded = writeEnd - segStart
                segHandle.downloadedBytes = downloaded
            }
            filePos = chunkEnd
            val now = nowMs()
            if (now - lastCheckpointMs >= deviceProfile.checkpointIntervalMs ||
                downloaded - lastCheckpointBytes >= checkpointBytesThreshold
            ) {
                // Phase 8.1: the tick goes through the download's
                // coordinator — it records this segment's offset and
                // flushes (one force + one transaction, every active
                // segment) only when the download's tick is due.
                checkpointFailureSegment(checkpointCoordinator, segment.id, downloaded, now)?.let { return it }
                lastCheckpointMs = now
                lastCheckpointBytes = downloaded
            }
            progress.maybeEmit(id, row.totalBytes, now)
        }
        // Phase 2.2 Split check — BEFORE the EOF short-read check
        // (contract §2.1): if a clip was reached, checkpoint at the clip
        // length and report Split. Without this ordering a victim stopping
        // exactly at the clip would be misread as a truncated body and
        // retried. The handle is pinned to the clip length first: a chunk
        // written before the clip was set may have carried `downloaded`
        // up to one 8 KiB chunk past the clip, and the supervisor settles
        // exactly the clip length (the thief overwrites those identical
        // bytes). If the checkpoint at the clip fails (DB error), the
        // victim STILL returns Split — the clip is a fact about the bytes
        // already in the `.part` file, not about the DB commit — and the
        // split transaction's RUNNING outcome triggers the T020a relaunch,
        // which resumes the shortened original from its durable offset
        // and re-downloads at most the clip-to-durable gap (inside the
        // FR-015 checkpoint bound). The checkpoint failure must never be
        // reported as a retryable/terminal outcome instead of Split, or
        // the steal would be silently lost.
        val clip = segHandle.clippedEndExclusive
        if (clip != null && downloaded >= clip - segStart) {
            val clipLength = clip - segStart
            segHandle.downloadedBytes = clipLength
            try {
                if (faultHooks?.failCheckpointAtClip == true) {
                    throw IOException("injected: checkpoint at clip failed")
                }
                checkpointSegment(writer, row, segment.id, clipLength, checkpointCoordinator)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The clip stands; the T020a relaunch covers the gap.
                // Widened from IOException (2.3, contract §4): a Room
                // throw is not an IOException.
            }
            return SegmentAttemptOutcome.Split
        }
        // EOF: a short read never completes (FR-019 size check).
        if (downloaded != segLength) {
            checkpointFailureSegment(checkpointCoordinator, segment.id, downloaded, nowMs(), flushNow = true)?.let { return it }
            return SegmentAttemptOutcome.Retryable("TRUNCATED_BODY", null, null)
        }
        // FR-006: completion is atomic — fsync, then one transaction
        // setting DONE with the final bytes (completeSegment). The old
        // checkpoint-then-updateSegment two-write path must not survive.
        try {
            writer.force()
            // CI-13: invalidate the coordinator's pending entry BEFORE
            // the completion lands, so no later flush can move this
            // DONE segment's bytes backward (see noteCommitted).
            checkpointCoordinator.noteCommitted(segment.id, downloaded)
            repository.completeSegment(row.id, segment.id, downloaded, nowMs())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // B-2: a failed final fsync/commit retries the segment
            // from its durable offset instead of pausing; a full
            // disk pauses with OUT_OF_SPACE.
            return if (isCheckpointOutOfSpace(e)) {
                SegmentAttemptOutcome.Paused("OUT_OF_SPACE")
            } else {
                SegmentAttemptOutcome.Retryable("CHECKPOINT_FAILED", null, null)
            }
        }
        return SegmentAttemptOutcome.Done
    }

    /**
     * A 200 to a segment's ranged request (T031/FR-026): discard only
     * this segment's partial bytes, re-probe, and — when the validators
     * match — slice-consume a plain GET into the segment's range. A
     * validator mismatch restarts the WHOLE download (never splice);
     * without validators a mid-download change is undetectable either
     * way, so the 200 body is no less safe than a 206.
     */
    private suspend fun handleRangeIgnored(
        segment: SegmentEntity,
        segHandle: SegmentHandle,
        supervisorHandle: WorkerHandle,
        writer: SegmentWriter,
        progress: DownloadProgress,
        row: DownloadEntity,
        doneBytes: Long,
        // Phase 8.1: the download's checkpoint coordinator (one per
        // `.part` file) — threaded to the slice fetch.
        checkpointCoordinator: CheckpointCoordinator,
    ): SegmentAttemptOutcome {
        // B19 (CP-ENG-5, P2-ENG-5): a sibling failed terminally (or
        // the file changed) while this attempt was opening — stop
        // neutrally BEFORE the slice-fetch claim below, so the stop
        // consumes nothing (no re-probe, no slice fetch) and the claim
        // stays free for a later run.
        if (supervisorHandle.terminalStopRequested) return SegmentAttemptOutcome.Aborted
        // B13 (CP-ENG-4, P1-ENG-7): the slice-fetch claim — the
        // FIRST segment in this run whose ranged GET answered 200
        // owns the one whole-file slice below. A second 200 finds
        // the claim taken and falls back the whole download to
        // single-stream resume-by-skip instead of slicing again:
        // each segment slicing independently transfers ~N× the file
        // size (plus one re-probe per segment), while the fallback
        // transfers ~2× (one slice + one skip GET). The check runs
        // BEFORE resetSegment, so this segment keeps its durable
        // bytes for the skip — the single-stream transfer overwrites
        // its range with the same bytes. The supervisor stops
        // launching new workers once the fallback is recorded, and
        // awaits the live ones (FR-024) before returning it.
        if (!supervisorHandle.sliceFetchClaimed.compareAndSet(false, true)) {
            healLog.logDiagnostic(
                "NeoDM/transfer",
                "Range-ignored fallback id=${row.id} segment=${segment.segmentIndex} action=FALLBACK_SINGLE_STREAM",
            )
            return SegmentAttemptOutcome.FallbackSingleStream
        }
        resetSegment(segment, checkpointCoordinator)
        segHandle.downloadedBytes = 0
        val probe = try {
            probeFor(row.finalUrl ?: row.url, credentialFor(row), proxyConfigFor(row), row = row)
        } catch (_: Exception) {
            null
        }
        if (probe == null || probe.failureReason != null) {
            return SegmentAttemptOutcome.Retryable(probe?.failureReason ?: "NETWORK_ERROR", null, null)
        }
        // Phase 2.11 (T067, contracts §7.5): the re-probe answered a
        // portal page — park, never fetch a slice of portal HTML.
        if (probe.isTrap && !isHtmlExpected(row)) {
            return SegmentAttemptOutcome.NetworkWait(NetworkWaitReason.CAPTIVE_PORTAL)
        }
        if (row.etag != null && probe.etag != row.etag) return SegmentAttemptOutcome.FileChanged(probe)
        if (row.etag == null && row.lastModified != null &&
            probe.lastModified != row.lastModified
        ) {
            return SegmentAttemptOutcome.FileChanged(probe)
        }
        // Engine-power (2026-12-05): the identity model extended —
        // weak ETag and content hash, the same validators the resume
        // re-probes use. The two checks above stay (a vanished strong
        // validator is still a change on this path); these add the
        // comparisons the old subset missed, so a segment's 200
        // answers the same "same file?" question as a single-stream
        // 200.
        if (etagMismatch(row.etag, row.etagWeak, probe.etag, probe.etagWeak)) {
            return SegmentAttemptOutcome.FileChanged(probe)
        }
        if (contentHashMismatch(row.contentHash, probe.contentHash)) {
            return SegmentAttemptOutcome.FileChanged(probe)
        }
        // B-4 (2026-12-08): a vanished content hash counts the same
        // as a vanished strong ETag (P2-2) — the row proved its
        // identity with the hash and the re-probe offers no hash to
        // compare against, so the file is unproven. And the symmetric
        // "never splice blindly" guard: a row that carries validators
        // whose re-probe returns NONE of them is unproven in the same
        // way (covers a vanished weak-only ETag too). Both restart the
        // whole download instead of slice-consuming an unproven 200.
        if (row.contentHash != null && probe.contentHash == null) {
            return SegmentAttemptOutcome.FileChanged(probe)
        }
        if (validatorsVanished(
                row.etag, row.etagWeak, row.lastModified, row.contentHash,
                probe.etag, probe.etagWeak, probe.lastModified, probe.contentHash,
            )
        ) {
            return SegmentAttemptOutcome.FileChanged(probe)
        }
        return fetchSegmentSlice(segment, segHandle, supervisorHandle, writer, progress, row, doneBytes, checkpointCoordinator)
    }

    /** Plain GET + slice-consume into one segment's range (the 200 path of [handleRangeIgnored]). */
    private suspend fun fetchSegmentSlice(
        segment: SegmentEntity,
        segHandle: SegmentHandle,
        supervisorHandle: WorkerHandle,
        writer: SegmentWriter,
        progress: DownloadProgress,
        row: DownloadEntity,
        doneBytes: Long,
        // Phase 8.1: the download's checkpoint coordinator (one per
        // `.part` file) — threaded to the slice's stream.
        checkpointCoordinator: CheckpointCoordinator,
    ): SegmentAttemptOutcome {
        // Phase 2.4 (T043/FR-013): the host gate, as in segmentAttempt.
        awaitHostGate(row.finalUrl ?: row.url)
        segHandle.lastByteAtMs = nowMs()
        segHandle.attemptBeganMs = nowMs()
        // Phase 2.9 (T047): the plain-GET connection comes from the
        // transport (no REST here — this IS the single-stream fallback).
        var connection: TransportConnection? = null
        // Phase 2.5 (T027, contracts §1.7): liveness is max(last byte,
        // last throttle-wait slice) — a throttled worker never trips the
        // watchdog for throttling.
        val watchdog = StallWatchdog(stallWatchdogThresholdMs).watch(scope, lastByteAtMs = { maxOf(segHandle.lastByteAtMs, segHandle.throttleWaitAtMs) }) {
            // Phase 2.12 (T083): the stall flag is the ladder's trigger —
            // the retry loop reads it to run the heal ladder.
            segHandle.stallDetected = true
            // Sim run 5 (S01/S02/S03): cancel the pre-open attempt
            // handle too — same header-stall gap as segmentAttempt.
            segHandle.pendingCall.get()?.cancel()
            connection?.cancel()
        }
        try {
            val opened = try {
                transportFor(row, row.finalUrl ?: row.url).openStream(
                    row.finalUrl ?: row.url,
                    credentialFor(row),
                    headersFor(row),
                    // Sim run 5 (S01/S02/S03): register the attempt
                    // before the blocking open (see segmentAttempt).
                    onAttemptStarted = { segHandle.pendingCall.set(it) },
                )
            } catch (e: IOException) {
                return ioFailureSegment(e, supervisorHandle, row.id, segment.segmentIndex, segHandle.attemptBeganMs, applyEvidence = true)
            }
            connection = opened
            segHandle.currentCall.set(opened)
            segHandle.pendingCall.set(null)
            opened.use { conn ->
                val status = conn.status
                // CI-fix-31 (F09-P0): the run-6 error evidence, read
                // ONCE — the 403 branch's `connection_limit` signal
                // shares this prefix (a second read would see an
                // empty stream). Non-2xx only: a 2xx body belongs to
                // the slice consumer.
                val errorBodyPrefix = if (status !in 200..299) readErrorBodyPrefix(conn) else null
                if (errorBodyPrefix != null) {
                    logErrorResponse(row.finalUrl ?: row.url, status, conn, errorBodyPrefix)
                }
                // Phase 2.11 (T067, contracts §7.5): a 2xx answer with
                // a text/html body where a non-HTML file was expected
                // is a captive portal — park before the status branches
                // (a portal answers 200, and its bytes must never be
                // slice-consumed into the segment).
                if (status in 200..299 && isPortalAnswer(conn, row)) {
                    return SegmentAttemptOutcome.NetworkWait(NetworkWaitReason.CAPTIVE_PORTAL)
                }
                when {
                    status == 410 -> {
                        // Phase 2.4 (T022): always AUTH_EXPIRED.
                        return if (refreshedIds.contains(row.id)) {
                            SegmentAttemptOutcome.Terminal("LINK_EXPIRED")
                        } else {
                            SegmentAttemptOutcome.LinkExpired
                        }
                    }
                    status == 403 -> {
                        return when (
                            classifyFailure(
                                403, null, row.id, segment.segmentIndex,
                                segHandle.attemptBeganMs, isFirstRequest = false,
                                bodyNamesConnectionLimit = errorBodyPrefix?.contains("connection_limit") == true,
                            )
                        ) {
                            EvidenceOutcome.HOST_LIMIT ->
                                SegmentAttemptOutcome.HostLimit("FORBIDDEN_403")
                            EvidenceOutcome.AUTH_EXPIRED ->
                                if (refreshedIds.contains(row.id)) {
                                    SegmentAttemptOutcome.Terminal("LINK_EXPIRED")
                                } else {
                                    SegmentAttemptOutcome.LinkExpired
                                }
                            else -> SegmentAttemptOutcome.Terminal("FORBIDDEN")
                        }
                    }
                    status == 429 || status == 503 || ErrorClassifier.classifyStatus(status) == FailureClass.RETRYABLE -> {
                        recordRetryAfterHeader(row, conn.header("Retry-After"))
                        return when (
                            classifyFailure(
                                status, null, row.id, segment.segmentIndex,
                                segHandle.attemptBeganMs, isFirstRequest = false,
                            )
                        ) {
                            EvidenceOutcome.HOST_LIMIT ->
                                SegmentAttemptOutcome.HostLimit(signalFor(status, null))
                            else -> SegmentAttemptOutcome.Retryable(
                                ErrorClassifier.reasonForStatus(status),
                                status,
                                conn.header("Retry-After"),
                            )
                        }
                    }
                    status !in 200..299 -> {
                        return SegmentAttemptOutcome.Terminal(ErrorClassifier.reasonForStatus(status))
                    }
                }
                // A 206 to a plain GET is malformed; honour its
                // Content-Range start if present, else treat the body
                // as starting at 0.
                val bodyStart = if (status == 206) {
                    parseRangeStart(conn.header("Content-Range")) ?: 0
                } else {
                    0
                }
                // Phase 2.13 (T101, FR-1302): the pooled buffer is
                // borrowed here and released in the finally — every
                // return path below releases it.
                val buffer = pool.acquire()
                try {
                    return streamIntoSegment(
                        conn.body.source(), segment, segHandle, supervisorHandle, writer, progress, row, doneBytes,
                        bodyStartOffset = bodyStart, initialDownloaded = 0,
                        buffer = buffer,
                        checkpointCoordinator = checkpointCoordinator,
                    )
                } finally {
                    pool.release(buffer)
                }
            }
        } finally {
            watchdog.cancel()
            segHandle.currentCall.set(null)
            segHandle.pendingCall.set(null)
        }
    }

    private fun ioFailureSegment(
        e: IOException,
        supervisorHandle: WorkerHandle,
        downloadId: Long,
        segmentIndex: Int?,
        attemptBeganMs: Long,
        /** True only for failures establishing the connection (`call.execute()`): the FR-004 evidence rule is about a *new* connection failing, not a mid-body drop. */
        applyEvidence: Boolean,
    ): SegmentAttemptOutcome {
        if (supervisorHandle.cancelRequested) return SegmentAttemptOutcome.Cancelled
        if (supervisorHandle.pauseRequested) return SegmentAttemptOutcome.Paused()
        // Phase 2.11 (T063): the network asked this run to park — cancel
        // wins, then pause, then the network wait.
        if (supervisorHandle.networkWaitRequested) {
            return SegmentAttemptOutcome.NetworkWait(supervisorHandle.networkWaitReason)
        }
        // B19 (CP-ENG-5, P2-ENG-5): a sibling failed terminally (or
        // the file changed) while this attempt was failing — the
        // failure is already recorded, so this attempt stops neutrally
        // instead of consuming a retry or reporting a second failure.
        // Cancel/pause/network above still win, as everywhere else.
        if (supervisorHandle.terminalStopRequested) return SegmentAttemptOutcome.Aborted
        if (isOutOfSpace(e)) return SegmentAttemptOutcome.Paused("OUT_OF_SPACE")
        // Never-retry transport failures (e.g. TLS errors — FR-024) fail at
        // once instead of burning all 5 attempts; classifyException is the
        // contract for this (ErrorClassifierTest), it was previously unused.
        if (ErrorClassifier.classifyException(e) == FailureClass.NEVER_RETRY) {
            return SegmentAttemptOutcome.Terminal(ErrorClassifier.reasonForException(e))
        }
        // Phase 2.4 (T019/FR-004): a reset on a new connection while a
        // sibling transfers is host-limit evidence, not a retry.
        if (applyEvidence && ErrorClassifier.isReset(e)) {
            val evidence = classifyFailure(null, e, downloadId, segmentIndex, attemptBeganMs, isFirstRequest = false)
            if (evidence == EvidenceOutcome.HOST_LIMIT) {
                return SegmentAttemptOutcome.HostLimit("CONNECTION_RESET")
            }
        }
        return SegmentAttemptOutcome.Retryable(ErrorClassifier.reasonForException(e), null, null)
    }

    /** fsync first, then the Room batched checkpoint commit — never the reverse (FR-035). */
    /**
     * Phase 8.1: the coordinator's batched commit — one Room transaction
     * carrying every pending segment offset for a download. A named
     * method (not a lambda) so the write-audit stack frame keeps the
     * site name `commitCheckpointSegments` (the sc007 audit counts it).
     */
    private suspend fun commitCheckpointSegments(
        downloadId: Long,
        checkpoints: Map<Long, Long>,
        now: Long,
    ) {
        repository.checkpointSegments(downloadId, checkpoints, now)
        // Spec 025 G2 (§26): the resume snapshot follows every
        // checkpoint — the record is the atomic resume state (URL,
        // ranges, validators, temp paths), so a resume after a kill
        // reads one consistent record. Best-effort: a record failure
        // must never break a checkpoint.
        runCatching { snapshotResumeRecord(downloadId, now) }
    }

    /**
     * Spec 025 G2 (§26): writes the resume snapshot for [downloadId]
     * from the row + its current segment table. Skipped when the row
     * has `useDBResume` off or the segment table is empty (a
     * single-stream download has no ranges to snapshot).
     */
    private suspend fun snapshotResumeRecord(downloadId: Long, nowMs: Long) {
        val row = repository.get(downloadId) ?: return
        if (!row.useDBResume) return
        val segments = repository.getSegments(downloadId)
        if (segments.isEmpty()) return
        repository.upsertResumeRecord(ResumeStore.snapshot(row, segments, nowMs))
    }

    private suspend fun checkpointSegment(
        writer: SegmentWriter,
        row: DownloadEntity,
        segmentId: Long,
        downloaded: Long,
        // CI-13: the coordinator that owns this download's tick
        // bookkeeping — the direct Room write below bypasses it, so the
        // pending entry for this segment is invalidated FIRST (see
        // [CheckpointCoordinator.noteCommitted]); otherwise a stale
        // pending offset flushes later over the value committed here.
        coordinator: CheckpointCoordinator,
    ) {
        // CI-13: invalidate the coordinator's pending entry BEFORE the
        // Room write lands, so the Room write is the last writer and no
        // later flush can move this segment backward (or past the clip).
        coordinator.noteCommitted(segmentId, downloaded)
        writer.force()
        repository.checkpointSegments(row.id, mapOf(segmentId to downloaded), nowMs())
        // Phase 3.5 (T044, contracts §5.4): the checkpoint just
        // committed the bytes (the cap accounting ran in the same
        // transaction) — if the queue's cap is now spent, this run
        // parks in WAITING_LIMIT instead of writing another byte.
        maybeParkForLimit(row)
    }

    /**
     * Records a pause with a machine-readable reason on the row and the
     * event channel (`OUT_OF_SPACE`, `CHECKPOINT_FAILED`). Plain pauses
     * carry no reason. `finalizePause` (called after) preserves the
     * reason — it re-reads the row and only flips the status.
     *
     * B-1 (2026-12-08): the ownership guard, the same as
     * [finalizePause] — only the currently-registered worker may
     * write PAUSED over the row. A zombie (pause-timeout) worker whose
     * handle resume() force-removed must NOT flip a fresh worker's
     * RUNNING row to PAUSED: the write lands BEFORE finalizePause's
     * guard runs, so without this check the zombie strands the fresh
     * worker's publish on the illegal PAUSED → VERIFYING transition.
     * The guard is checked FIRST, before any suspending work, so a
     * refused zombie never suspends (its job may already be
     * cancelled) and never emits.
     */
    private suspend fun pauseWithReason(id: Long, reason: String, handle: WorkerHandle) {
        if (workers[id] !== handle) {
            healLog.logDiagnostic(
                "NeoDM/download",
                "pauseWithReason refused id=$id reason=$reason zombie=true",
            )
            return
        }
        val current = repository.get(id) ?: return
        repository.update(
            current.copy(
                status = DownloadStatus.PAUSED,
                errorReason = reason,
                updatedAt = nowMs(),
            ),
        )
        emit(id, DownloadEvent.StateChanged(DownloadStatus.PAUSED, reason))
        if (reason == "CHECKPOINT_FAILED") {
            healLog.log("core-engine", "CHECKPOINT_FAILED", "REPORTED", "APP_ALIVE")
        }
    }

    // ---- Phase 2.12 self-heal core (contracts §8) ----

    /**
     * Phase 2.12 (T083, contracts §8.2): the episode rule — the stall
     * ladder runs at most once per stall detection. A second run needs
     * bytes to have flowed since the last run (`lastByteAtMs` past the
     * ladder's run instant): a stall that never recovers does not
     * re-run the ladder forever; the normal retry episode ends it.
     * CI-fix-37: the rule is per connection — [lastRunMs] is the
     * timestamp of the last ladder run for the SAME connection (the
     * segment's own timestamp, or the run handle's for the
     * single-stream path, which has one connection). A shared per-run
     * timestamp is wrong for parallel workers: one segment's ladder
     * run would consume the episode for a sibling stalling
     * concurrently, and the sibling would pay a retry backoff for a
     * watchdog stall the ladder exists to heal for free.
     */
    private fun stallLadderDue(lastRunMs: Long, lastByteAtMs: Long): Boolean {
        if (lastRunMs == 0L) return true
        return lastByteAtMs > lastRunMs
    }

    /**
     * Phase 2.12 (T083): runs the stall ladder for [row] — recycle →
     * reduce → refresh → mirror → FAILED. The reduce step applies the
     * run-local connection cap (never a learned-limit change, never
     * host-limit evidence — T036). The refresh step applies a fresh
     * link through [applyRefreshedLink] and re-probes it. The refresh
     * step is bounded by [refreshTimeoutMs] — the same bound as the
     * refresh await ([launchRefreshAwait]) — so a refresh that never
     * resolves fails the step instead of suspending the worker
     * forever (sim run 4 fix, mirrors B-1).
     * CI-fix-37: the caller stamps the episode timestamp on the
     * connection that stalled (the segment's own timestamp, or the run
     * handle's for single-stream) before calling — the ladder itself
     * no longer writes a shared timestamp, so concurrent stalls on
     * sibling segments each keep their own episode.
     */
    private suspend fun runStallLadder(row: DownloadEntity, handle: WorkerHandle): StallLadderResult {
        // Ladder-coalescing follow-up (same stale-snapshot defect as
        // the segment attempt, D4): the ladder probed the snapshot
        // row's URL, so a second stall after a refresh re-probed the
        // DEAD url, failed, and opened a second refresh tab for a link
        // that was already fresh. Run the ladder against the live row.
        val liveRow = repository.get(row.id) ?: row
        val ladder = StallLadder(
            healLog = healLog,
            recycleProbe = { download ->
                probeFor(
                    download.finalUrl ?: download.url,
                    credentialFor(download),
                    proxyConfigFor(download),
                    row = download,
                ).failureReason == null
            },
            reduceConnections = { download -> applyHealConnectionCap(handle, download) },
            linkRefresher = linkRefresher,
            mirrorProvider = mirrorProvider,
            applyMirror = { download, alternate ->
                val current = repository.get(download.id) ?: return@StallLadder false
                runCatching {
                    repository.update(current.copy(finalUrl = alternate, updatedAt = nowMs()))
                }.isSuccess
            },
            applyRefreshedLink = { _, fresh ->
                val current = repository.get(liveRow.id) ?: return@StallLadder false
                applyRefreshedLink(current, fresh)
                probeFor(fresh.url, credentialFor(current), proxyConfigFor(current), row = current).failureReason == null
            },
            // Sim run 4 fix: the ladder's LINK_REFRESH bound is the
            // engine's refreshTimeoutMs — the same value B-1 uses —
            // so production has ONE bound for both refresh paths.
            linkRefreshTimeoutMs = refreshTimeoutMs,
        )
        return ladder.run(liveRow)
    }

    /**
     * Stall-ladder episode coalescing (phone verdict 2026-12-08): the
     * shared entry point every stalled connection uses instead of
     * calling [runStallLadder] directly.
     *
     * One network stall silences every live segment at once (the
     * phone log: 8 watchdogs fired in the same second), and each
     * segment used to run its own full ladder — 8 recycle probes + 8
     * reduce probes in <1 s, 8 link-refresh tabs, and the shared
     * [WorkerHandle.healConnectionCap] halved 8 times down to 1. The
     * episode ([WorkerHandle.ladderEpisode]) runs the ladder once per
     * stall event; every other segment stalling on the same event
     * joins it and takes the same [StallLadderResult].
     *
     * Join rule: an in-flight episode is always joined. A completed
     * episode is reused only when this connection received no byte
     * after it started ([lastByteAtMs] <= episode start) — the same
     * stall event. Bytes after the episode started mean a new stall
     * episode, so the caller starts a fresh one. The per-connection
     * episode rule ([stallLadderDue]) still runs first in the callers
     * — this only dedupes the execution, it never decides whether a
     * connection is due a heal (CI-fix-37 behaviour preserved: a
     * joined segment heals with no backoff and no attempt consumed).
     *
     * Cancellation: joining suspends on the episode's deferred. A
     * joiner cancelled by its own pause/cancel/park rethrows (the
     * launchWorker catch converts it by the handle flags, as before).
     * An episode that died without the run ending (its starter was
     * cancelled while this segment was not) is cleared and the caller
     * starts a fresh episode instead of failing a stall that is
     * still real.
     */
    private suspend fun runStallLadderShared(
        row: DownloadEntity,
        handle: WorkerHandle,
        lastByteAtMs: Long,
    ): StallLadderResult {
        while (true) {
            val now = nowMs()
            val current = handle.ladderEpisode.get()
            val join = current != null &&
                (!current.result.isCompleted || lastByteAtMs <= current.startedAtMs)
            if (join) {
                try {
                    return current!!.result.await()
                } catch (e: CancellationException) {
                    if (handle.pauseRequested || handle.cancelRequested || handle.networkWaitRequested) throw e
                    handle.ladderEpisode.compareAndSet(current, null)
                    continue
                }
            }
            val fresh = LadderEpisode(now, CompletableDeferred())
            if (handle.ladderEpisode.compareAndSet(current, fresh)) {
                return runLadderEpisode(row, handle, fresh)
            }
            // Lost the claim/replace race; re-read and re-decide.
        }
    }

    /**
     * Runs one ladder episode as its starter and completes the
     * episode for every joiner. A cancellation cancels the episode
     * (joiners rethrow or start fresh, see [runStallLadderShared]);
     * any other failure is recorded as a failed ladder so joiners are
     * never stranded on an uncompleted deferred — the ladder's own
     * steps never throw ([StallLadder.runStep] swallows), so this is
     * defensive only.
     */
    private suspend fun runLadderEpisode(
        row: DownloadEntity,
        handle: WorkerHandle,
        episode: LadderEpisode,
    ): StallLadderResult {
        val result = try {
            runStallLadder(row, handle)
        } catch (e: CancellationException) {
            episode.result.cancel()
            throw e
        } catch (e: Exception) {
            val failed = StallLadderResult.Failed(e.message ?: e.javaClass.simpleName)
            episode.result.complete(failed)
            return failed
        }
        episode.result.complete(result)
        return result
    }

    /**
     * Phase 2.12 (T083): the ladder's reduce step — halves this run's
     * fan-out cap for the download's host (floor 1), starting from the
     * learned limit (or the tier default for an unknown host). The cap
     * is run-local only: it bounds relaunches/steals in
     * [runSegmentWorkers] and is never written to `host_history` and
     * never emits `HostLimitEvidence` (FR-603 — evidence comes only
     * from the 2.4 rule; the T036 chaos leg pins this).
     */
    private suspend fun applyHealConnectionCap(handle: WorkerHandle, row: DownloadEntity) {
        val host = HostWaitRegistry.hostOf(row.finalUrl ?: row.url) ?: ""
        val current = handle.healConnectionCap
            ?: hostHistory?.knownLimit(host)
            ?: deviceProfile.connectionsDefault
        handle.healConnectionCap = maxOf(1, current / 2)
        // No HealLog entry here: the ladder's runStep logs the step's
        // outcome (RECOVERED/FAILED) after the re-probe — logging here
        // would claim a recovery before the probe proves it.
    }

    /**
     * Phase 2.12 (T091, contracts §8.7, FR-1208, SC-12.4): disk-full
     * auto-resume. For every row paused with `OUT_OF_SPACE`: resume
     * it when free space covers the remaining bytes + max(64 MiB, 10%
     * of remaining) — and the startup preflight agrees (a resume that
     * would fail the preflight stays paused instead of flipping to
     * FAILED). Playlist rows use their run-time floor as the margin
     * (B7 — the same floor the downloader applies at run start). A row
     * that still lacks space stays paused with the same reason.
     * Checked on engine start (from [ready]) and on this
     * explicit call from app start; never a background poll.
     */
    override suspend fun resumeIfSpaceAvailable() {
        ready.await()
        resumeIfSpaceAvailableInternal()
    }

    /** The check itself (no `ready.await()` — [ready] calls this directly; awaiting itself would deadlock). */
    private suspend fun resumeIfSpaceAvailableInternal() {
        if (!databaseHealthy) return
        for (row in repository.getByStatus(DownloadStatus.PAUSED)) {
            if (row.errorReason != "OUT_OF_SPACE") continue
            // B7 (CP-ENG-6): the margin is the space the resume is
            // about to be gated on. RANGE rows keep the remaining +
            // margin rule and the 2× startup preflight below (a
            // resume the preflight would refuse stays paused).
            // Playlist rows have no totalBytes, so the old flat
            // 64 MiB margin would have resumed them into the
            // run-time floor check and paused them again at once
            // (free ≥ 64 MiB but < 512 MiB floor). Their margin IS
            // the run-time floor — the same function the downloader
            // applies — so an auto-resumed playlist always passes
            // the floor it is about to meet.
            val needed = if (row.transferKind == TransferKind.PLAYLIST) {
                playlistRunTimeFloorBytes(row.id)
            } else {
                val remaining = row.totalBytes?.let { (it - row.downloadedBytes).coerceAtLeast(0L) }
                val margin = if (remaining != null) {
                    maxOf(DISK_FULL_RESUME_MARGIN_MIN_BYTES, remaining / 10)
                } else {
                    DISK_FULL_RESUME_MARGIN_MIN_BYTES
                }
                (remaining ?: 0L) + margin
            }
            if (spacePreflight.availableBytes(partDir) < needed) continue
            // The startup preflight is the second gate: resuming into a
            // download the preflight would refuse flips the row to
            // FAILED instead of resuming it — stay paused instead.
            val totalBytes = row.totalBytes
            if (totalBytes != null &&
                spacePreflight.check(partDir, totalBytes) is PreflightResult.Insufficient
            ) {
                continue
            }
            healLog.log("core-engine", "DISK_FULL", "AUTO_RESUME", "RECOVERED")
            resume(row.id)
        }
    }

    /**
     * B7 (CP-ENG-6): the run-time preflight floor for one playlist
     * row — the same function the downloader applies at run start,
     * so the auto-resume margin and the floor can never disagree.
     * Falls back to the flat 512 MiB floor when the segment table
     * is unavailable (no DAO wired, or the read fails).
     */
    private suspend fun playlistRunTimeFloorBytes(downloadId: Long): Long {
        val dao = playlistSegmentDao ?: database?.playlistSegmentDao()
            ?: return PlaylistDownloader.PREFLIGHT_FLOOR_BYTES
        val segments = runCatching { dao.getSegments(downloadId) }.getOrNull()
            ?: return PlaylistDownloader.PREFLIGHT_FLOOR_BYTES
        return PlaylistDownloader.runTimeFloorBytes(segments)
    }

    /**
     * Spec 025 G2 (§11): "smart download" (1DM's
     * `idm_pref_smart_download`, default ON) — resume the downloads
     * killed mid-flight. [killedRunningIds] are the ids reconcile
     * rested at PAUSED with a `KILLED_RUNNING` finding. With the pref
     * on, each row goes back to QUEUED — the same row ID, the same
     * byte count, only the status moves — so the normal promotion
     * below starts it (the network policy still parks any row the
     * live network does not allow). With the pref off (or no settings
     * wired — tests without a settings store), nothing moves: the
     * rows rest PAUSED until the user resumes them (the old
     * behaviour). Returns the re-queued ids.
     *
     * This is deliberately NOT part of [Recovery.reconcile] itself:
     * reconcile never starts a download (Phase 2.8, FR-810, pinned
     * by RecoveryTest T078). The resume is a separate, opt-in step
     * after reconcile, in the startup path only.
     */
    private suspend fun resumeInterruptedAfterKill(killedRunningIds: List<Long>): List<Long> {
        if (killedRunningIds.isEmpty() || !databaseHealthy) return emptyList()
        val smart = try {
            engineSettings?.smartDownload?.first() ?: false
        } catch (_: Exception) {
            false
        }
        if (!smart) return emptyList()
        val resumed = mutableListOf<Long>()
        for (downloadId in killedRunningIds) {
            val row = repository.get(downloadId) ?: continue
            if (row.status != DownloadStatus.PAUSED) continue
            repository.update(row.copy(status = DownloadStatus.QUEUED, updatedAt = nowMs()))
            resumed += row.id
        }
        return resumed
    }

    /**
     * Phase 2.12 (T096): the Supervisor's restart for the
     * `core-engine` module — re-runs startup recovery. Idempotent: a
     * second reconcile returns all-`UNCHANGED` and changes no row.
     * Awaits the first `ready()` so a restart never races startup.
     */
    override suspend fun restartModule() {
        ready.await()
        if (!databaseHealthy) return
        runRecoveryStep()
    }

    // ---- Phase 2.12 Doctor wiring (T086/T087, contracts §8.4–§8.5) ----

    /**
     * Builds the Doctor from this engine's pieces (the reconcile step
     * must close over this engine's `recovery` + event emission, which
     * do not exist yet at construction time — hence the Doctor is
     * built here, not injected whole). A test that passes an explicit
     * [doctor] uses that one instead.
     */
    private fun buildDoctor(): Doctor = Doctor(
        healthCheck = {
            // Phase 2.12 (T095): the DB-corrupt chaos hook — forces
            // the Doctor down the corrupt path (rebuild from the
            // snapshot) without faking the health gate itself.
            if (faultHooks?.corruptDb == true) {
                DoctorHealth.CORRUPT
            } else when (val health = healthCheck?.invoke()) {
                null, DatabaseHealth.Healthy -> DoctorHealth.HEALTHY
                is DatabaseHealth.Corrupt -> DoctorHealth.CORRUPT
                DatabaseHealth.CheckTimedOut -> DoctorHealth.CHECK_TIMED_OUT
            }
        },
        reconcile = {
            val report = runRecoveryStep()
            DoctorReconcileOutcome(
                report.downloadsChecked,
                report.downloadsRepaired,
                report.republishIds,
                // Spec 025 G2 (§11): the killed-mid-flight ids ride the
                // outcome so the smart-download step can re-queue them
                // (the outcome otherwise carries no per-download detail).
                killedRunningIds = report.perDownload
                    .filter { it.finding == RecoveryFindingKind.KILLED_RUNNING }
                    .map { it.downloadId },
            )
        },
        rebuildFromSnapshot = { rebuildDatabaseFromSnapshot() },
        healLog = healLog,
        backgroundScope = scope,
    )

    /**
     * The startup reconcile, shared by [ready], [restartModule], and
     * the Doctor's reconcile step: runs `Recovery.reconcile()`, emits
     * the report event, logs one HealLog entry per non-trivial
     * finding, and reports OK / DEGRADED `RECOVERY_PARTIAL` on the
     * HealthBus. Returns the report (its `republishIds` drive the
     * republish starts in [ready]).
     *
     * CI-fix-33: the live worker ids ride along — `restartModule()`
     * re-runs this step after `ready()` already promoted a resumed
     * download, and a reconcile that rests that RUNNING row at PAUSED
     * strands it (its publish then hits the illegal `PAUSED →
     * VERIFYING` transition and returns silently; CI run 47256931873,
     * the run's only failure). A worker registers its handle in
     * [workers] synchronously in `startWorker`, before its row
     * reaches RUNNING, so the snapshot covers every live row.
     */
    private suspend fun runRecoveryStep(): RecoveryReport {
        val report = recovery.reconcile(workers.keys.toSet())
        emit(RECOVERY_REPORT_ID, DownloadEvent.RecoveryReport(report))
        for (finding in report.perDownload) {
            if (finding.finding == RecoveryFindingKind.UNCHANGED) continue
            healLog.log(
                "core-engine",
                "RECOVERY_${finding.finding}",
                "REPORTED",
                "APP_ALIVE",
            )
        }
        if (report.perDownload.any { it.finding.needsUserNotice() }) {
            reportHealth(Health.DEGRADED, "RECOVERY_PARTIAL")
        } else {
            reportHealth(Health.OK, null)
        }
        return report
    }

    /**
     * Phase 2.12 (T087, contracts §8.5): rebuilds a corrupt database
     * from the journal snapshot + `.part` scan. Steps: close Room,
     * quarantine the corrupt files (never delete — the `.corrupt-<ts>`
     * siblings are kept for forensics), reopen (Room recreates a
     * fresh database), re-insert the snapshot's rows + segment table.
     * The Doctor's reconcile runs right after and does the `.part`
     * scan/clamp + orphan resolution + stuck-state repair; the
     * validator check is deferred to the resume-time re-probe, exactly
     * like `Recovery`'s `VALIDATOR_MISMATCH_PENDING`.
     *
     * Restored rows: only non-terminal downloads (a COMPLETED row's
     * `.part` is gone and its publish cannot be restored from the
     * snapshot, which carries no publish fields; FAILED/CANCELLED rows
     * were ended by a decision). RUNNING/VERIFYING/PUBLISHING rows
     * rest at PAUSED — crash leftovers, same rule as `Recovery`.
     * A rebuild that cannot be completed returns [FailedSafe]: nothing
     * was deleted, the caller stays in fail-safe mode, and the next
     * start sees the same corrupt database and the same outcome — no
     * restart loop.
     */
    private suspend fun rebuildDatabaseFromSnapshot(): DoctorRebuildOutcome {
        val db = database ?: return DoctorRebuildOutcome.FailedSafe("no database handle")
        val file = databaseFile ?: return DoctorRebuildOutcome.FailedSafe("no database file")
        val snapshot = journalSnapshot?.read()
            ?: return DoctorRebuildOutcome.NothingToRebuild
        return withContext(ioDispatcher) {
            try {
                runCatching { db.close() }
                val stamp = nowMs()
                for (suffix in listOf("", "-wal", "-shm")) {
                    val corrupt = File(file.path + suffix)
                    if (corrupt.exists()) {
                        corrupt.renameTo(File(file.path + ".corrupt-$stamp$suffix"))
                    }
                }
                // Touch the fresh database so Room creates it now (any
                // later access would do the same); the handle stays open
                // for the engine's subsequent Room calls.
                db.openHelper.writableDatabase
                var restored = 0
                for (snap in snapshot.downloads) {
                    if (restoreSnapshotDownload(snap)) restored++
                }
                DoctorRebuildOutcome.Rebuilt(restored)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DoctorRebuildOutcome.FailedSafe(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /**
     * Re-inserts one snapshot download (row + segment table) with its
     * snapshot id — Room honours an explicitly set id even with
     * `autoGenerate`, and the `.part` file is named by that id, so the
     * restored row points at the same file. Returns false when the row
     * is terminal (not restored — see [rebuildDatabaseFromSnapshot])
     * or unparseable.
     */
    private suspend fun restoreSnapshotDownload(snap: SnapshotDownload): Boolean {
        val status = try {
            DownloadStatus.valueOf(snap.status)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (DownloadStateMachine.isTerminal(status)) return false
        val restoredStatus = when (status) {
            DownloadStatus.RUNNING, DownloadStatus.VERIFYING, DownloadStatus.PUBLISHING ->
                DownloadStatus.PAUSED
            else -> status
        }
        val now = nowMs()
        val row = DownloadEntity(
            id = snap.id,
            url = snap.url,
            finalUrl = snap.finalUrl,
            fileName = snap.fileName,
            totalBytes = snap.totalBytes,
            etag = snap.etag,
            lastModified = snap.lastModified,
            status = restoredStatus,
            downloadedBytes = snap.downloadedBytes,
            partPath = File(partDir, "${snap.id}.part").absolutePath,
            createdAt = now,
            updatedAt = now,
        )
        repository.insert(row)
        for (segment in snap.segments) {
            val state = try {
                SegmentState.valueOf(segment.state)
            } catch (_: IllegalArgumentException) {
                SegmentState.PENDING
            }
            repository.insertSegment(
                SegmentEntity(
                    downloadId = snap.id,
                    segmentIndex = segment.segmentIndex,
                    startByte = segment.startByte,
                    endByte = segment.endByte,
                    downloadedBytes = segment.downloadedBytes,
                    state = state,
                ),
            )
        }
        return true
    }

    /**
     * Phase 2.12 (T087): records the active downloads in the journal
     * snapshot on state change, throttled to at most every 5 minutes
     * by [JournalSnapshot] itself. The cheap [JournalSnapshot.dueForWrite]
     * pre-check keeps the repository reads out of the hot path: when
     * no write is due, nothing is read. Never throws — a missing
     * snapshot only means the Doctor falls back to fail-safe.
     */
    private suspend fun noteStateChange(force: Boolean = false) {
        val snapshot = journalSnapshot ?: return
        try {
            if (!force && !snapshot.dueForWrite()) return
            val rows = repository.getByStatuses(
                listOf(
                    DownloadStatus.QUEUED,
                    DownloadStatus.PAUSED,
                    DownloadStatus.RUNNING,
                    DownloadStatus.VERIFYING,
                    DownloadStatus.PUBLISHING,
                    DownloadStatus.RETRY_WAIT,
                    DownloadStatus.REFRESHING_LINK,
                    DownloadStatus.WAITING_NETWORK,
                ),
            )
            val downloads = rows.map { row ->
                val segments = runCatching { repository.getSegments(row.id) }.getOrDefault(emptyList())
                SnapshotDownload(
                    id = row.id,
                    url = row.url,
                    finalUrl = row.finalUrl,
                    fileName = row.fileName,
                    totalBytes = row.totalBytes,
                    etag = row.etag,
                    lastModified = row.lastModified,
                    status = row.status.name,
                    downloadedBytes = row.downloadedBytes,
                    segments = segments.map { segment ->
                        SnapshotSegment(
                            segmentIndex = segment.segmentIndex,
                            startByte = segment.startByte,
                            endByte = segment.endByte,
                            downloadedBytes = segment.downloadedBytes,
                            state = segment.state.name,
                        )
                    },
                )
            }
            snapshot.write(downloads, force = force)
        } catch (_: Exception) {
        }
    }

    /** Discard a segment's partial bytes: durable offset 0, state PENDING. */
    private suspend fun resetSegment(
        segment: SegmentEntity,
        // CI-13: the coordinator that owns this download's tick
        // bookkeeping — the reset below bypasses it, so the pending
        // entry for this segment is invalidated FIRST (see
        // [CheckpointCoordinator.noteCommitted]).
        coordinator: CheckpointCoordinator,
    ) {
        // CI-13: invalidate before the Room write lands (see noteCommitted).
        coordinator.noteCommitted(segment.id, 0L)
        repository.checkpointSegments(segment.downloadId, mapOf(segment.id to 0L), nowMs())
        val current = repository.getSegments(segment.downloadId)
            .firstOrNull { it.id == segment.id }
        if (current != null && current.state != SegmentState.PENDING) {
            repository.updateSegment(current.copy(state = SegmentState.PENDING))
        }
    }

    /** The supervisor's resume re-probe (FR-026): validator mismatch → restart, size change → fail. */
    /**
     * CI-fix-38 (B4): the resume re-probe decision, with whether the
     * server's fresh validators were adopted (the no-validator
     * resume). The wrapper logs once per re-probe, whatever the
     * inner decision; the vocabulary matches C4's parallel log.
     */
    private suspend fun reProbeForResume(row: DownloadEntity): ReprobeDecision {
        val hadValidators = hasValidators(row.etag, row.etagWeak, row.lastModified, row.contentHash)
        val decision = reProbeForResumeInner(row)
        val after = runCatching { repository.get(row.id) }.getOrNull()
        val adopted = !hadValidators && after != null &&
            hasValidators(after.etag, after.etagWeak, after.lastModified, after.contentHash)
        healLog.logDiagnostic(
            "NeoDM/download",
            "Resume re-probe id=${row.id} decision=${reprobeDecisionLabel(decision)} adoptedValidators=$adopted",
        )
        return decision
    }

    /** CI-fix-38 (B4/C4): the shared re-probe decision vocabulary. */
    private fun reprobeDecisionLabel(decision: ReprobeDecision): String = when (decision) {
        is ReprobeDecision.Ok -> "OK"
        is ReprobeDecision.Restart -> "RESTART:${decision.reason}"
        is ReprobeDecision.Retryable -> "RETRYABLE"
        is ReprobeDecision.Terminal -> "TERMINAL"
        is ReprobeDecision.Portal -> "PORTAL"
        is ReprobeDecision.AuthExpired -> "AUTH_EXPIRED"
    }

    private suspend fun reProbeForResumeInner(row: DownloadEntity): ReprobeDecision {
        // Phase 2.4 (T043/FR-013): the host gate, as before every new request.
        awaitHostGate(row.finalUrl ?: row.url)
        val reprobe = probeFor(row.finalUrl ?: row.url, credentialFor(row), proxyConfigFor(row), row = row)
        if (reprobe.failureReason != null) {
            // Phase 2.4 (T020/FR-006): a 410 on the re-probe is
            // AUTH_EXPIRED — refresh flow, unless the link was just
            // refreshed (FR-010: a fresh URL dead on first use fails).
            // A 403 is NOT expired (build-13 phone verdict, 2026-12-11
            // — see [isAuthExpiredReason]) and falls through to the
            // honest failure below.
            if (isAuthExpiredReason(reprobe.failureReason)) {
                return if (refreshedIds.contains(row.id)) {
                    ReprobeDecision.Terminal("LINK_EXPIRED")
                } else {
                    ReprobeDecision.AuthExpired
                }
            }
            val outcome = handleProbeFailure(row, reprobe, 0)
            return when (outcome) {
                is AttemptOutcome.Terminal -> ReprobeDecision.Terminal(outcome.reason)
                is AttemptOutcome.Retryable -> ReprobeDecision.Retryable(outcome)
                else -> ReprobeDecision.Terminal("PROBE_FAILED")
            }
        }
        // Phase 2.11 (T067, contracts §7.5): the re-probe answered a
        // portal page — park, never restart or fail on a portal answer.
        if (reprobe.isTrap && !isHtmlExpected(row)) return ReprobeDecision.Portal
        when {
            // Engine-power (2026-12-05): the ETag comparison is the
            // identity model — strong or weak, either side.
            etagMismatch(row.etag, row.etagWeak, reprobe.etag, reprobe.etagWeak) ->
                return ReprobeDecision.Restart(reprobe)
            row.lastModified != null &&
                reprobe.lastModified != row.lastModified -> return ReprobeDecision.Restart(reprobe)
            // Engine-power (2026-12-05): the content-hash comparison
            // — the only validator Google Drive video-download links
            // send. A hash both sides present that differs proves the
            // file changed.
            contentHashMismatch(row.contentHash, reprobe.contentHash) ->
                return ReprobeDecision.Restart(reprobe)
            // B-4 (2026-12-08): the mirror of the both-null guard
            // below — the row HAS validators but the re-probe
            // returned NONE of them. The three comparison arms above
            // all need both sides present, so without this the resume
            // would proceed with zero identity proof and splice the
            // new bytes onto the old file. Restart, never splice
            // blindly — mirroring the single-stream inline re-probe.
            validatorsVanished(
                row.etag, row.etagWeak, row.lastModified, row.contentHash,
                reprobe.etag, reprobe.etagWeak, reprobe.lastModified, reprobe.contentHash,
            ) -> return ReprobeDecision.Restart(reprobe, "RESUME_UNSAFE_NO_VALIDATOR")
            // Follow-up fix 2026-11-27 (SC-12.2): a recovery-seeded row
            // has no validators to compare — restarting the whole
            // download would re-fetch bytes already on disk (the
            // truncated-part leg re-requested all 64 MiB for a 32 MiB
            // tail). Adopt the server's fresh validators (T085) and
            // resume from the durable offsets; the adopted validators
            // are persisted so later resumes compare against them.
            // CI-fix-38 round 2: adoption applies ONLY when the
            // re-probe PROVIDES at least one validator. When it ALSO
            // carries none, there is nothing to adopt and nothing to
            // compare against — resuming would splice blindly, so the
            // download restarts from zero (RESUME_UNSAFE_NO_VALIDATOR),
            // mirroring the single-stream inline re-probe. The two
            // paths must never disagree on this guard again.
            // Engine-power (2026-12-05): the guard now covers all
            // four validators — weak ETag and content hash included
            // — and adoption stores all four.
            !hasValidators(row.etag, row.etagWeak, row.lastModified, row.contentHash) -> {
                if (!hasValidators(reprobe.etag, reprobe.etagWeak, reprobe.lastModified, reprobe.contentHash)) {
                    return ReprobeDecision.Restart(reprobe, "RESUME_UNSAFE_NO_VALIDATOR")
                }
                repository.update(
                    row.copy(
                        etag = reprobe.etag,
                        etagWeak = reprobe.etagWeak,
                        lastModified = reprobe.lastModified,
                        contentHash = reprobe.contentHash,
                        updatedAt = nowMs(),
                    ),
                )
                return ReprobeDecision.Ok
            }
        }
        val reprobeTotalBytes = reprobe.totalBytes
        val rowTotalBytes = row.totalBytes
        if (reprobeTotalBytes != null && rowTotalBytes != null &&
            reprobeTotalBytes != rowTotalBytes
        ) {
            return ReprobeDecision.Terminal("FILE_CHANGED")
        }
        return ReprobeDecision.Ok
    }

    /** Cancel every in-flight segment call for a download (pause/cancel fast-path). */
    private fun cancelSegmentCalls(downloadId: Long) {
        for ((key, segHandle) in segmentHandles) {
            if (key.downloadId == downloadId) {
                segHandle.currentCall.get()?.cancel()
                // Sim run 5 (S01/S02/S03): a segment stalled inside
                // its blocking open has no connection yet — cancel
                // the pre-open attempt handle instead.
                segHandle.pendingCall.get()?.cancel()
            }
        }
    }

    /** Sum of the live segment handles' in-memory progress for one download. */
    private fun segmentHandlesTotal(downloadId: Long): Long {
        var total = 0L
        for ((key, segHandle) in segmentHandles) {
            if (key.downloadId == downloadId) total += segHandle.downloadedBytes
        }
        return total
    }

    /**
     * A segment's durable offset: the Room value clamped to the bytes
     * actually on disk (T040). Delegates to [Recovery]'s trust rule so
     * the resume path and the startup reconcile can never diverge.
     */
    private fun trustedSegmentBytes(partFile: File, segment: SegmentEntity): Long {
        return recovery.trustedBytes(segment, if (partFile.exists()) partFile.length() else null)
    }

    /** Record the worst per-segment attempt count on the row (diagnostics; the max across segments). */
    private suspend fun updateRetryCount(downloadId: Long, attempts: Int) {
        val current = repository.get(downloadId) ?: return
        if (attempts > current.retryCount) {
            // Spec 025 G2 (§26): a retry in this session marks the
            // row `retriedInSession` (reset on engine start — a new
            // session retries fresh). The flag is what distinguishes
            // "retried in-session" from "retried across sessions".
            repository.update(
                current.copy(
                    retryCount = attempts,
                    retriedInSession = true,
                    updatedAt = nowMs(),
                ),
            )
        }
    }

    // ---- Phase 2.4 helpers (FR-004/FR-006/FR-011/FR-013, contract §2–§5) ----

    /**
     * FR-004: a sibling worker counts as actively transferring iff it
     * received at least one byte since the failing attempt began
     * (`lastByteAtMs > attemptBeganMs`). [excludeSegmentIndex] is the
     * failing segment itself (null for the single-stream worker, whose
     * own handle can never count — its `lastByteAtMs` is set at attempt
     * start, so `>` is false). A sibling in backoff or stalled has a
     * stale timestamp and fails the check automatically.
     */
    private fun siblingTransferring(
        downloadId: Long,
        excludeSegmentIndex: Int?,
        attemptBeganMs: Long,
    ): Boolean {
        for ((key, segHandle) in segmentHandles) {
            if (key.downloadId != downloadId) continue
            if (excludeSegmentIndex != null && key.segmentIndex == excludeSegmentIndex) continue
            // Gate fix (FR-004): a byte must actually have arrived in
            // this attempt (`downloadedBytes` past its starting count).
            // `lastByteAtMs` is also set at attempt start (for the
            // stall watchdog), so on its own it proves only that the
            // sibling started — a sibling that merely started after
            // the failing attempt would otherwise count as
            // transferring, and a 403 on every connection would
            // misclassify as host-limit evidence (gate round 3:
            // forbidden-all emitted HostLimitEvidence).
            if (segHandle.downloadedBytes > segHandle.attemptStartBytes &&
                segHandle.lastByteAtMs > attemptBeganMs
            ) return true
        }
        val workerHandle = workers[downloadId]
        if (workerHandle != null && workerHandle.lastByteAtMs > attemptBeganMs) return true
        return false
    }

    /** The `HostLimitEvidence` signal name for a failure (contract §2). */
    private fun signalFor(status: Int?, exception: Throwable?): String = when {
        status == 403 -> "FORBIDDEN_403"
        status == 429 -> "RATE_LIMITED_429"
        exception != null && ErrorClassifier.isReset(exception) -> "CONNECTION_RESET"
        status == 503 -> "RATE_LIMITED_429"
        else -> "CONNECTION_RESET"
    }

    /**
     * CI-fix-31 (F09-P0): the run-6 diagnostic for an error
     * response. Run 5's transfer 403 could not be explained
     * statically: the transfer client is already HTTP/1.1-only
     * (like the probe — the HTTP/2 hypothesis is dead), and curl
     * from this VM gets 200 with the exact transfer header set
     * (no Accept, `Accept-Encoding: identity`, Chrome UA, with and
     * without `Range`), so the header hypothesis does not reproduce
     * off the emulator either. What is left is the emulator-egress
     * bot-guard hypothesis — provable only from the response the
     * emulator actually gets. Reads at most 512 bytes of the error
     * body (the attempt ends here, so consuming it is safe) and
     * sanitizes it to printable text: a bot-guard page names itself
     * ("Attention Required", a ray id, `connection_limit`), a plain
     * 403 names nothing. Only a safe header allowlist is logged
     * (never Set-Cookie / Authorization / WWW-Authenticate — a
     * realm or token must never reach the diagnostics export).
     * Callers that already consumed the body (the segment 403
     * paths, which read the prefix for the `connection_limit`
     * signal) pass the prefix they read instead of reading twice.
     */
    /**
     * Reads at most 512 bytes of an error body (FR-004 gate fix: the
     * harness `connection-limit` scenario — and any real host that
     * reports its limit this way — names the refusal in the body, so
     * the literal `connection_limit` code in this prefix is host-limit
     * evidence for the 403 branches). Any read failure means "no
     * signal" — never a failure of its own. The body stream is
     * consumed by this call: error attempts end here, so the bytes
     * are never read again — except the 403 branches, which share
     * this one prefix for both the signal and the diagnostic.
     * Delegates to [readErrorBodyPrefixFrom] (CI-fix-33: the old
     * `readNBytes` body crashed run 7 on API 29 — see its KDoc).
     */
    private fun readErrorBodyPrefix(conn: TransportConnection): String =
        readErrorBodyPrefixFrom(conn.body)

    private fun logErrorResponse(
        url: String,
        status: Int,
        conn: TransportConnection,
        bodyPrefix: String? = null,
    ) {
        // CI-fix-33: a diagnostic logger must never throw — every
        // step here (header reads, the body-prefix read, the
        // logcat write) is guarded, including Errors: run 7 died
        // inside this call (NoSuchMethodError from readNBytes),
        // which killed the worker and lost the 403 evidence itself.
        try {
            val host = HostWaitRegistry.hostOf(url) ?: "unknown-host"
            val server = conn.header("Server") ?: "-"
            val contentType = conn.header("Content-Type") ?: "-"
            val contentLength = conn.header("Content-Length") ?: "-"
            val retryAfter = conn.header("Retry-After") ?: "-"
            val prefix = bodyPrefix ?: readErrorBodyPrefix(conn)
            healLog.logDiagnostic(
                "NeoDM/transfer",
                "host=$host status=$status server=$server content-type=$contentType " +
                    "content-length=$contentLength retry-after=$retryAfter body=$prefix",
            )
        } catch (_: Throwable) {
            // Diagnostic evidence is best-effort by definition.
        }
    }

    /**
     * Classifies one failure at the moment it happens (T019): the three
     * failure sites ([segmentAttempt], [fetchSegmentSlice],
     * [downloadAttempt]) and the probe path all funnel through here.
     */
    private fun classifyFailure(
        status: Int?,
        exception: Throwable?,
        downloadId: Long,
        segmentIndex: Int?,
        attemptBeganMs: Long,
        isFirstRequest: Boolean,
        bodyNamesConnectionLimit: Boolean = false,
    ): EvidenceOutcome = ErrorClassifier.classifyWithEvidence(
        status = status,
        exception = exception,
        isFirstRequest = isFirstRequest,
        siblingTransferring = siblingTransferring(downloadId, segmentIndex, attemptBeganMs),
        bodyNamesConnectionLimit = bodyNamesConnectionLimit,
    )

    /** Records a parsed `Retry-After` wait for the row's host (FR-013/T044). */
    private fun recordRetryAfterMs(row: DownloadEntity, waitMs: Long?) {
        if (waitMs == null) return
        val host = HostWaitRegistry.hostOf(row.finalUrl ?: row.url) ?: return
        hostWaitRegistry.record(host, waitMs)
    }

    /** Records a raw `Retry-After` header value for the row's host; unparseable → absent. */
    private fun recordRetryAfterHeader(row: DownloadEntity, header: String?) {
        val waitMs = ErrorClassifier.parseRetryAfter(header, nowMs()) ?: return
        recordRetryAfterMs(row, waitMs)
    }

    /**
     * FR-013 (T043): the host gate — suspends on the injected [delayMs]
     * until the host's not-before passes. In-flight requests are never
     * cancelled; a host with no recorded wait starts at once. The wait
     * is the remaining time until not-before, so a wait already honoured
     * by a retry backoff costs (nearly) nothing extra.
     */
    private suspend fun awaitHostGate(url: String) {
        val host = HostWaitRegistry.hostOf(url) ?: return
        val waitMs = hostWaitRegistry.waitMs(host) ?: return
        if (waitMs > 0) delayMs(waitMs)
    }

    /**
     * Build-13 phone verdict (2026-12-11): ONLY a 410 (LINK_EXPIRED)
     * means an expired link on the probe. A 403 (FORBIDDEN) is NOT
     * expiry — video CDNs reject a foreign Referer as anti-hotlink
     * (the twimg case: the URL is valid for a week, the Referer was
     * the poison), and treating it as expired stranded the row in a
     * 5-minute REFRESHING_LINK that could never fix the headers. A 403
     * now falls through to [handleProbeFailure] → Terminal
     * ("FORBIDDEN") → [failRow] with an honest reason. The
     * segment-level 403 keeps its evidence rule ([classifyFailure]:
     * host-limit vs expired vs forbidden) — this change is the probe
     * path only.
     */
    private fun isAuthExpiredReason(reason: String?): Boolean =
        reason == "LINK_EXPIRED"

    /**
     * T026 (contract §3): the supervisor-level `REFRESHING_LINK`
     * transition. Persists the row with `errorReason = LINK_EXPIRED`,
     * emits `LinkExpired` (referrer, file name, total size, ETag), ends
     * the worker job (the caller returns right after this — the slot is
     * released, FR-012), and either fails at once when no implementor
     * is registered (FR-010) or launches the engine-scope refresh await.
     * A row arriving as PROBING (probe-expired, T020) passes through
     * RUNNING first: the table has no PROBING → REFRESHING_LINK row.
     */
    private suspend fun enterRefreshingLink(row: DownloadEntity, trigger: String = "PROBE") {
        val current = repository.get(row.id) ?: return
        if (DownloadStateMachine.isTerminal(current.status)) return
        var parked = current
        if (parked.status == DownloadStatus.PROBING) {
            parked = transition(parked, DownloadStatus.RUNNING) ?: return
        }
        if (parked.status != DownloadStatus.RUNNING) return
        parked = parked.copy(
            status = DownloadStatus.REFRESHING_LINK,
            errorReason = "LINK_EXPIRED",
            nextRetryAt = null,
            updatedAt = nowMs(),
        )
        repository.update(parked)
        // CI-fix-38 (B5): the refresh entry — what expired the link
        // (403 / 410 / PROBE) and the status it parked in.
        healLog.logDiagnostic(
            "NeoDM/refresh",
            "Refresh enter id=${row.id} trigger=$trigger status=${parked.status}",
        )
        emit(row.id, DownloadEvent.StateChanged(DownloadStatus.REFRESHING_LINK, "LINK_EXPIRED"))
        emit(
            row.id,
            DownloadEvent.LinkExpired(parked.referrer, parked.fileName, parked.totalBytes, parked.etag),
        )
        if (linkRefresher == null) {
            // No implementor exists: fail now, never wait forever for an
            // implementor that does not exist (FR-010).
            failRow(parked, "LINK_EXPIRED")
            return
        }
        launchRefreshAwait(parked)
    }

    /**
     * T027 (research Decision 6): the engine-scope refresh await. Holds
     * no queue run slot, consumes no network, polls nothing, and ends
     * on a fresh link, a failed refresh, or a user cancel. The refresher
     * is called at most once per expiry; a failed refresh is never
     * retried by looping.
     *
     * B-1 (phone verdict #3, 2026-12-04): the wait is BOUNDED by
     * [refreshTimeoutMs] ([DEFAULT_REFRESH_TIMEOUT_MS] in production).
     * Before this fix it had no fixed timeout while the app was alive,
     * so a refresher that never resolved (referer tab dead, capture
     * never arriving) stranded the row in REFRESHING_LINK forever with
     * no worker and no further trigger. On timeout the row fails
     * honestly as FAILED / LINK_EXPIRED — visible as "Failed" with the
     * working Retry affordance — instead of stranding.
     */
    private fun launchRefreshAwait(row: DownloadEntity) {
        val id = row.id
        if (refreshJobs.containsKey(id)) return
        val job = scope.launch {
            try {
                val refresher = linkRefresher
                    ?: run { failRow(row, "LINK_EXPIRED"); return@launch }
                val fresh = try {
                    withTimeout(refreshTimeoutMs) { refresher.refresh(row) }
                } catch (_: TimeoutCancellationException) {
                    // B-1: the refresh never came back — fail honestly
                    // instead of stranding the row in REFRESHING_LINK.
                    // The timeout cancels the refresher's suspend, so a
                    // production coordinator unwinds its session in its
                    // finally; the row is re-read fresh (a cancel that
                    // landed mid-refresh owns the row now).
                    healLog.logDiagnostic(
                        "NeoDM/refresh",
                        "id=$id reason=REFRESH_TIMEOUT timeoutMs=$refreshTimeoutMs",
                    )
                    val current = repository.get(id)
                    if (current != null && current.status == DownloadStatus.REFRESHING_LINK) {
                        failRow(current, "LINK_EXPIRED")
                    }
                    return@launch
                }
                val current = repository.get(id) ?: run {
                    // The row is gone — nobody will consume the
                    // drain the refresh carried, so close it here
                    // instead of leaking the page-side stream.
                    fresh?.swPrepared?.close()
                    return@launch
                }
                // A cancelled download never resumes: a fresh link that
                // arrives for it is discarded (FR-009 edge case) — and
                // its drain with it (the engine never stored it).
                if (current.status != DownloadStatus.REFRESHING_LINK) {
                    fresh?.swPrepared?.close()
                    return@launch
                }
                if (fresh == null) {
                    failRow(current, "LINK_EXPIRED")
                    return@launch
                }
                applyRefreshedLink(current, fresh)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val current = runCatching { repository.get(id) }.getOrNull()
                if (current != null && current.status == DownloadStatus.REFRESHING_LINK) {
                    failRow(current, "LINK_EXPIRED")
                }
            } finally {
                refreshJobs.remove(id)
            }
        }
        refreshJobs[id] = job
    }

    /**
     * T028 (FR-009): validates a refreshed link against the stored
     * validators. Every supplied validator must equal the stored value;
     * a null validator is "not observed" and skipped. All supplied
     * validators match → re-probe the fresh URL and resume from the
     * durable offset (zero bytes re-downloaded). Any supplied validator
     * differs → discard the `.part`, restart from zero with
     * `REFRESHED_FILE_CHANGED`, never splice. The validator-safe resume
     * rules (200-to-ranged discards the partial file; 416 handled, never
     * a loop; no strong validator means resume is unsafe) apply
     * unchanged on the refreshed link, via the normal resume re-probe.
     */
    private suspend fun applyRefreshedLink(current: DownloadEntity, fresh: RefreshedLink) {
        val id = current.id
        // Phase 5.5 (FR-534–FR-538, T133): a playlist refresh is decided
        // at the segment level, not by the file validators — a playlist's
        // totalBytes/etag are null ("not observed"), so the generic check
        // below would always pass and resume with stale segment URLs.
        if (current.transferKind == TransferKind.PLAYLIST) {
            // Spec 025 §10 (final re-audit F-1, 2026-12-03): a
            // playlist row cannot use a drain — runPlaylist runs
            // before the drain take in runWorker, so a stored drain
            // would strand in swDrains until a cancel. Close it;
            // the playlist refresh still completes over HTTP.
            fresh.swPrepared?.close()
            applyPlaylistRefresh(current, fresh)
            return
        }
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): a refreshed
        // link the page's worker served carries its drain — the
        // worker is the only source for the bytes, so the resume
        // drains it instead of re-fetching over HTTP (which 404s
        // for worker-only content). Stored BEFORE the validator
        // decision: both branches resume through runWorker, which
        // takes the drain first. restartDownload does not touch
        // swDrains, so a mismatch restart keeps it; a drain failure
        // falls back to HTTP in runServiceWorker.
        fresh.swPrepared?.let { swDrains[id] = it }
        val mismatch = (fresh.fileName != null && fresh.fileName != current.fileName) ||
            (fresh.totalBytes != null && fresh.totalBytes != current.totalBytes) ||
            (fresh.etag != null && fresh.etag != current.etag)
        // CI-fix-38 (B5): which validators disagreed, for the
        // diagnostic — the field names only, never the values.
        val mismatchFields = buildList {
            if (fresh.fileName != null && fresh.fileName != current.fileName) add("fileName")
            if (fresh.totalBytes != null && fresh.totalBytes != current.totalBytes) add("totalBytes")
            if (fresh.etag != null && fresh.etag != current.etag) add("etag")
        }.joinToString(",").ifEmpty { "none" }
        if (mismatch) {
            val restarted = restartDownload(
                current.copy(url = fresh.url, finalUrl = null),
                reason = "REFRESHED_FILE_CHANGED",
            )
            // Adopt the fresh file's observed validators for the new
            // download; a size change also re-plans the segment table
            // (the old table was planned for the old file's size).
            val adopted = restarted.copy(
                fileName = fresh.fileName ?: restarted.fileName,
                totalBytes = fresh.totalBytes ?: restarted.totalBytes,
                etag = fresh.etag ?: restarted.etag,
                updatedAt = nowMs(),
            )
            repository.update(adopted)
            if (fresh.totalBytes != null && fresh.totalBytes != current.totalBytes) {
                replanSegments(adopted)
            }
            emit(id, DownloadEvent.LinkRefreshed(fresh.url, 0))
            refreshedIds.add(id)
            // CI-fix-38 (B5): the refresh applied as a restart — the
            // fresh link disagreed with the stored validators.
            healLog.logDiagnostic(
                "NeoDM/refresh",
                "Refresh apply id=$id mismatch=true mismatchFields=$mismatchFields resumedFrom=0 restarted=true",
            )
            resumeAfterRefresh(id)
            return
        }
        val resumedFrom = trustedOffset(current)
        repository.update(current.copy(url = fresh.url, finalUrl = null, updatedAt = nowMs()))
        emit(id, DownloadEvent.LinkRefreshed(fresh.url, resumedFrom))
        refreshedIds.add(id)
        // CI-fix-38 (B5): the refresh applied as a resume from the
        // durable offset — zero bytes re-downloaded.
        healLog.logDiagnostic(
            "NeoDM/refresh",
            "Refresh apply id=$id mismatch=false mismatchFields=$mismatchFields resumedFrom=$resumedFrom restarted=false",
        )
        resumeAfterRefresh(id)
    }

    /**
     * Contract §3: a refreshed link resumes as `REFRESHING_LINK →
     * RUNNING` and only then is the worker started. Without the
     * transition the worker's `runWorker` sees `REFRESHING_LINK`,
     * re-enters the refresh wait and returns — the download strands
     * in `REFRESHING_LINK` forever with no worker (the resume never
     * completes). The row is re-read fresh: a user cancel that landed
     * mid-refresh owns the row now, so no worker is started for it.
     */
    private suspend fun resumeAfterRefresh(id: Long) {
        val latest = repository.get(id) ?: return
        if (latest.status != DownloadStatus.REFRESHING_LINK) return
        transition(latest, DownloadStatus.RUNNING) ?: return
        // CI-13: the worker that entered REFRESHING_LINK registers its
        // handle in `workers` and removes it only in runWorker's
        // finally. startWorker's putIfAbsent returns early while the
        // stale handle is still present, so a resume that races the
        // old worker's wind-down strands the row in RUNNING with no
        // worker — the refresh tests timed out awaiting COMPLETED.
        // The old worker is returning (it called enterRefreshingLink),
        // so wait for its handle to clear, then start. If it does not
        // clear within 5 s it is stuck: drop the stale handle so the
        // new worker can register. The old worker's finally removes
        // by (key, value), so it cannot remove the new handle.
        clearStaleWorkerHandle(id)
        startWorker(id)
    }

    /**
     * Phase 5.5 (FR-534–FR-538, contracts §4.3–§4.4, T133): the playlist
     * refresh — the segment-level match rule. The fresh segment list
     * (from the extractor's re-parse of the manifest) is compared
     * against the stored table, per index, by URL path: the query
     * carries the signature, the path carries the content identity.
     *
     * - Same shape (same length) + same paths → the same segments with
     *   fresh signatures: the non-DONE rows get the fresh URLs and
     *   resume from the stopped segment (0 bytes re-downloaded —
     *   contracts §4.4). A path mismatch on an index restarts THAT
     *   segment (PENDING + its temp deleted) and the row carries
     *   `REFRESHED_FILE_CHANGED`, so the user is told why.
     * - Different shape (different length) → the manifest's
     *   segmentation changed and the join is invalid: the whole
     *   playlist restarts from zero (the affected segments are all of
     *   them) with `REFRESHED_FILE_CHANGED`, and the segment table is
     *   rewritten from the fresh list.
     * - No fresh segments (the extractor could not re-resolve) → the
     *   refresh failed: fail with `LINK_EXPIRED` rather than resume
     *   with stale URLs that would 410 again. A key URI without its IV
     *   is the same failure (the segment could not be decrypted).
     */
    private suspend fun applyPlaylistRefresh(current: DownloadEntity, fresh: RefreshedLink) {
        val id = current.id
        val dao = playlistSegmentDao ?: database?.playlistSegmentDao()
        if (dao == null || fresh.segments == null) {
            failRow(current, "LINK_EXPIRED")
            return
        }
        val freshSegments = fresh.segments
        if (freshSegments.any { it.keyUri != null && it.keyIvHex == null }) {
            failRow(current, "LINK_EXPIRED")
            return
        }
        val stored = dao.getSegments(id)
        if (stored.isEmpty()) {
            failRow(current, "LINK_EXPIRED")
            return
        }
        if (freshSegments.size != stored.size) {
            val restarted = restartDownload(
                current.copy(url = fresh.url, finalUrl = null),
                reason = "REFRESHED_FILE_CHANGED",
            )
            rewritePlaylistSegments(restarted.id, freshSegments)
            val adopted = restarted.copy(
                fileName = fresh.fileName ?: restarted.fileName,
                totalBytes = fresh.totalBytes ?: restarted.totalBytes,
                etag = fresh.etag ?: restarted.etag,
                updatedAt = nowMs(),
            )
            repository.update(adopted)
            emit(id, DownloadEvent.LinkRefreshed(fresh.url, 0))
            refreshedIds.add(id)
            resumeAfterRefresh(id)
            return
        }
        var anyRestarted = false
        for ((index, storedSegment) in stored.withIndex()) {
            val freshSegment = freshSegments[index]
            val sameContent = urlPath(storedSegment.url) == urlPath(freshSegment.url)
            val updated = storedSegment.copy(
                url = freshSegment.url,
                byteRange = freshSegment.byteRange?.let {
                    PlaylistSegmentCodec.encodeByteRange(it)
                },
                keyRef = freshSegment.keyUri?.let {
                    PlaylistSegmentCodec.encodeKey(it, freshSegment.keyIvHex!!)
                },
                initSegmentRef = freshSegment.initSegmentRef?.let {
                    PlaylistSegmentCodec.encodeInit(it, freshSegment.initSegmentByteRange)
                },
                durationMs = freshSegment.durationMs,
            )
            if (!sameContent) {
                anyRestarted = true
                runCatching { File(storedSegment.tempFile).delete() }
                dao.update(updated.copy(state = SegmentState.PENDING))
            } else if (storedSegment.state == SegmentState.RUNNING) {
                runCatching { File(storedSegment.tempFile).delete() }
                dao.update(updated.copy(state = SegmentState.PENDING))
            } else {
                dao.update(updated)
            }
        }
        val resumedFrom = trustedOffset(current)
        repository.update(
            current.copy(
                url = fresh.url,
                finalUrl = null,
                errorReason = if (anyRestarted) "REFRESHED_FILE_CHANGED" else current.errorReason,
                updatedAt = nowMs(),
            ),
        )
        emit(id, DownloadEvent.LinkRefreshed(fresh.url, resumedFrom))
        refreshedIds.add(id)
        resumeAfterRefresh(id)
    }

    /** Replaces a playlist's segment table with a fresh list (shape-change restart). */
    private suspend fun rewritePlaylistSegments(downloadId: Long, segments: List<PlaylistSegmentInput>) {
        val dao = playlistSegmentDao ?: database?.playlistSegmentDao() ?: return
        dao.deleteForDownload(downloadId)
        dao.insertAll(
            segments.mapIndexed { index, segment ->
                PlaylistSegmentEntity(
                    downloadId = downloadId,
                    segmentIndex = index,
                    url = segment.url,
                    byteRange = segment.byteRange?.let {
                        PlaylistSegmentCodec.encodeByteRange(it)
                    },
                    keyRef = segment.keyUri?.let {
                        PlaylistSegmentCodec.encodeKey(it, segment.keyIvHex!!)
                    },
                    initSegmentRef = segment.initSegmentRef?.let {
                        PlaylistSegmentCodec.encodeInit(it, segment.initSegmentByteRange)
                    },
                    tempFile = File(partDir, "$downloadId.seg$index.tmp").absolutePath,
                    state = SegmentState.PENDING,
                    durationMs = segment.durationMs,
                )
            },
        )
    }

    /**
     * The content identity of a segment URL: scheme + host + port +
     * path, without the query (the signature) or the fragment. Two
     * URLs with the same path name the same segment content.
     */
    private fun urlPath(url: String): String = try {
        val uri = java.net.URI(url)
        val port = uri.port.takeIf { it != -1 }?.let { ":$it" } ?: ""
        "${uri.scheme}://${uri.host}$port${uri.path}"
    } catch (_: Exception) {
        url.substringBefore('?').substringBefore('#')
    }

    /**
     * Re-plans the segment table for a download whose total size changed
     * (refreshed link with a different size, T028). The old table was
     * planned for the old file's size and would download stale ranges.
     */
    private suspend fun replanSegments(row: DownloadEntity) {
        val totalBytes = row.totalBytes ?: return
        val manyConnections = try {
            engineSettings?.manyConnections?.first() ?: false
        } catch (_: Exception) {
            false
        }
        val effectiveConnections = ConnectionPolicy.effectiveConnections(
            null, manyConnections, deviceProfile,
        )
        val plan = SegmentPlanner.plan(totalBytes, effectiveConnections)
        val segments = if (plan.isEmpty()) {
            listOf(SegmentEntity(downloadId = row.id, segmentIndex = 0, startByte = 0, endByte = totalBytes - 1))
        } else {
            plan.map {
                SegmentEntity(
                    downloadId = row.id,
                    segmentIndex = it.segmentIndex,
                    startByte = it.startByte,
                    endByte = it.endByteExclusive - 1,
                )
            }
        }
        repository.replaceSegments(row.id, segments, nowMs())
        val kind = if (plan.isNotEmpty()) TransferKind.RANGE else TransferKind.STREAM
        if (row.transferKind != kind) {
            repository.update(row.copy(transferKind = kind, updatedAt = nowMs()))
        }
    }

    /**
     * CI-fix-38 (Fix 4a): upgrades a single-stream resume to RANGE
     * when the resume re-probe proves ranges ([ProbeResult.rangeSupported])
     * for a row the enqueue probe left STREAM (its ranged GET answered
     * 200). Returns the fresh RANGE row, or null when the upgrade does
     * not apply — the caller keeps streaming.
     *
     * The re-plan is built from the durable offset: the single-stream
     * `.part` holds a contiguous prefix `[0, offset)`, so a planned
     * segment fully below the offset is DONE, the straddling segment
     * carries `offset - start` durable bytes, and the segments above
     * it start at zero — zero bytes are re-fetched. The caller runs
     * [runParallel] on the returned row; its own resume re-probe
     * re-validates the adopted validators before any segment opens.
     * No upgrade for FTP(S) (no range probe), for an unknown or
     * below-floor total, or when the planner yields one segment.
     */
    private suspend fun tryUpgradeStreamToParallel(
        row: DownloadEntity,
        durableOffset: Long,
        reprobe: ProbeResult,
    ): DownloadEntity? {
        if (!reprobe.rangeSupported) return null
        if (row.transport != com.dreamsofts.neodm.data.Transport.HTTP) return null
        val totalBytes = reprobe.totalBytes ?: row.totalBytes ?: return null
        if (totalBytes < SegmentPlanner.MIN_SPLIT_BYTES) return null
        val manyConnections = try {
            engineSettings?.manyConnections?.first() ?: false
        } catch (_: Exception) {
            false
        }
        val effectiveConnections = ConnectionPolicy.effectiveConnections(
            null, manyConnections, deviceProfile,
        )
        val plan = SegmentPlanner.plan(totalBytes, effectiveConnections)
        if (plan.isEmpty()) return null
        val segments = plan.map { planned ->
            val length = planned.endByteExclusive - planned.startByte
            val durable = (durableOffset - planned.startByte).coerceIn(0L, length)
            SegmentEntity(
                downloadId = row.id,
                segmentIndex = planned.segmentIndex,
                startByte = planned.startByte,
                endByte = planned.endByteExclusive - 1,
                downloadedBytes = durable,
                state = if (durable == length) SegmentState.DONE else SegmentState.PENDING,
            )
        }
        repository.replaceSegments(row.id, segments, nowMs())
        val upgraded = row.copy(transferKind = TransferKind.RANGE, updatedAt = nowMs())
        repository.update(upgraded)
        logSplitDecision(row.id, totalBytes, true, effectiveConnections, segments.size, "RANGE", "SPLIT")
        return upgraded
    }

    /**
     * CI-fix-38 (B2): the split decision, shared by
     * [applyProbeAndPlan] and [tryUpgradeStreamToParallel] so the
     * phone Debug export shows why a download runs single-stream
     * or splits — ids + byte counts, host-only.
     */
    private fun logSplitDecision(
        id: Long,
        totalBytes: Long?,
        rangeSupported: Boolean,
        effectiveConnections: Int,
        segments: Int,
        kind: String,
        reason: String,
    ) {
        healLog.logDiagnostic(
            "NeoDM/download",
            "Split decision id=$id totalBytes=$totalBytes rangeSupported=$rangeSupported effectiveConnections=$effectiveConnections tier=${deviceProfile.tier} segments=$segments kind=$kind reason=$reason",
        )
    }

    /**
     * T039 (FR-011, research Decision 7): the queue-level re-try
     * handler. On episode exhaustion with `queueRetryCount < 3` the
     * download is re-queued (QUEUED + `nextRetryAt = now + 30 s` +
     * `queueRetryCount + 1` + `retryCount` reset for a fresh episode,
     * `errorReason` kept) and a delayed restart is scheduled; on
     * exhaustion with `queueRetryCount == 3` (the 4th episode
     * exhaustion) it goes FAILED with the recorded reason and stops
     * cycling. The row write bypasses the transition table — the table
     * has no RUNNING → QUEUED row (T009 forbids table changes) and
     * data-model §6 defines this transition directly. While it waits
     * the download holds no run slot: the caller ends the worker right
     * after this returns.
     */
    private suspend fun handleEpisodeExhausted(row: DownloadEntity, reason: String) {
        val id = row.id
        val current = repository.get(id) ?: return
        if (DownloadStateMachine.isTerminal(current.status)) return
        if (current.queueRetryCount >= MAX_QUEUE_RETRIES) {
            emit(id, DownloadEvent.EpisodeExhausted(reason, current.queueRetryCount))
            failRow(current, reason)
            return
        }
        val nextRetryAt = nowMs() + QUEUE_RETRY_DELAY_MS
        val requeued = current.copy(
            status = DownloadStatus.QUEUED,
            nextRetryAt = nextRetryAt,
            queueRetryCount = current.queueRetryCount + 1,
            retryCount = 0,
            errorReason = reason,
            updatedAt = nowMs(),
        )
        repository.update(requeued)
        emit(id, DownloadEvent.EpisodeExhausted(reason, requeued.queueRetryCount))
        emit(id, DownloadEvent.StateChanged(DownloadStatus.QUEUED, reason))
        // Delayed restart (engine scope, injected delayMs): only if the
        // row is still QUEUED with this same nextRetryAt — a user
        // pause/cancel in the meantime must win. Joins the winding-down
        // worker first so the restart is never lost to startWorker's
        // putIfAbsent guard (the old handle is still registered while
        // this handler runs inside the worker).
        scope.launch {
            try {
                delayMs(QUEUE_RETRY_DELAY_MS)
                runCatching { workers[id]?.job?.join() }
                val latest = runCatching { repository.get(id) }.getOrNull() ?: return@launch
                if (latest.status == DownloadStatus.QUEUED && latest.nextRetryAt == nextRetryAt) {
                    // CI-fix-38 (Fix 5): the delayed restart is the
                    // completion await's last trigger — a start dropped
                    // against a stale handle must not strand the row
                    // in QUEUED with no further trigger (the SmartResume
                    // family: a worker delayed past QUEUE_RETRY_DELAY_MS
                    // + re-transfer time). Retry once after the stale
                    // handle clears; if that also drops, the row stays
                    // QUEUED for a manual resume instead of failing.
                    if (startWorker(id)) {
                        healLog.logDiagnostic("NeoDM/download", "Delayed restart id=$id started=true")
                    } else {
                        healLog.logDiagnostic(
                            "NeoDM/download",
                            "Delayed restart id=$id started=false redrive=true",
                        )
                        clearStaleWorkerHandle(id)
                        val retry = runCatching { repository.get(id) }.getOrNull()
                        if (retry?.status == DownloadStatus.QUEUED && retry.nextRetryAt == nextRetryAt) {
                            val started = startWorker(id)
                            healLog.logDiagnostic(
                                "NeoDM/download",
                                "Delayed restart redrive id=$id started=$started",
                            )
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Engine scope cancelled: the row stays QUEUED for a later start.
            }
        }
    }

    /**
     * Probe + plan, shared by [enqueue] and the refresh-resume path
     * (T028): the effective connection count, the segment table, and the
     * row's probe-derived fields. Returns the updated row (QUEUED,
     * unless [statusOverride] is given — the drain-fallback plan runs
     * mid-worker on a row that is already RUNNING).
     */
    private suspend fun applyProbeAndPlan(
        row: DownloadEntity,
        probe: ProbeResult,
        fileNameOverride: String?,
        requestedConnections: Int?,
        /**
         * Spec 025 §9 (gap fix 2026-12-03, Gap 17): the
         * Content-Disposition the server sent for this download
         * (from the WebView's `DownloadListener`). The filename
         * fallback when there is no override and the probe yields
         * no filename — the probe's own Content-Disposition still
         * wins when it has one (its filename is the response's
         * truth at probe time).
         */
        contentDisposition: String? = null,
        /**
         * CI-fix-38 round 2 (failure 4): the drain-fallback plan
         * runs mid-worker, after the worker already moved the row
         * QUEUED → PROBING → RUNNING — the planner's enqueue shape
         * (QUEUED) would flip a live row back to QUEUED in the DB
         * and strand its publish (QUEUED → VERIFYING is not a legal
         * edge). Null keeps the enqueue default.
         */
        statusOverride: DownloadStatus? = null,
    ): DownloadEntity {
        val manyConnections = try {
            engineSettings?.manyConnections?.first() ?: false
        } catch (_: Exception) {
            false
        }
        val effectiveConnections = ConnectionPolicy.effectiveConnections(
            requestedConnections,
            manyConnections,
            deviceProfile,
        )
        val probeTotalBytes = probe.totalBytes
        val plan = if (probe.rangeSupported && probeTotalBytes != null && probeTotalBytes > 0) {
            SegmentPlanner.plan(probeTotalBytes, effectiveConnections)
        } else {
            emptyList()
        }
        // CI-fix-38 (B2): the split decision — why this download runs
        // single-stream or splits. The phone Debug export answers
        // "why no multithreading" from this line alone.
        val splitReason = when {
            plan.isNotEmpty() -> "SPLIT"
            probeTotalBytes == null -> "NO_LENGTH"
            !probe.rangeSupported -> "NO_RANGE"
            probeTotalBytes < SegmentPlanner.MIN_SPLIT_BYTES -> "BELOW_MIN_SPLIT"
            else -> "CONNECTIONS_1"
        }
        logSplitDecision(
            row.id, probeTotalBytes, probe.rangeSupported, effectiveConnections,
            plan.size, if (plan.isNotEmpty()) "RANGE" else "STREAM", splitReason,
        )
        val updated = row.copy(
            finalUrl = probe.finalUrl,
            totalBytes = probe.totalBytes,
            etag = probe.etag,
            etagWeak = probe.etagWeak,
            lastModified = probe.lastModified,
            contentHash = probe.contentHash,
            // Engine-power (2026-12-05): `acceptRanges` is the probe's
            // verdict, not a default — it was never written by this
            // path, so the row always read "no ranges" even when the
            // probe had proven them.
            acceptRanges = probe.rangeSupported,
            // Spec 025 §9 (gap fix 2026-12-03, Gap 17): the
            // filename precedence is override → probe → the
            // listener's Content-Disposition → the probe's
            // "download" fallback. The probe already prefers the
            // RESPONSE's Content-Disposition, so its filename wins
            // whenever it derived one (it followed redirects; the
            // listener's header is pre-redirect) — the listener's
            // header only names the file when the probe found
            // nothing better than its "download" fallback.
            fileName = fileNameOverride
                ?: FileNameSanitizer.sanitize(probe.fileName)
                    .takeUnless { it == "download" }
                ?: ContentDisposition.parseFileName(contentDisposition)
                    ?.let { FileNameSanitizer.sanitize(it) }
                ?: FileNameSanitizer.sanitize(probe.fileName),
            mimeType = probe.mimeType,
            // Phase 2.9: the stored transport follows the probed URL
            // (a redirect may change it); the transfer selects on it.
            transport = transportForScheme(probe.finalUrl),
            transferKind = if (plan.isNotEmpty()) TransferKind.RANGE else TransferKind.STREAM,
            status = statusOverride ?: DownloadStatus.QUEUED,
            updatedAt = nowMs(),
        )
        repository.update(updated)
        if (plan.isEmpty()) {
            // STREAM fallback: one segment covering the whole file (Phase 1 shape).
            repository.insertSegment(
                SegmentEntity(
                    downloadId = row.id,
                    segmentIndex = 0,
                    startByte = 0,
                    endByte = probe.totalBytes?.let { it - 1 },
                ),
            )
        } else {
            // RANGE: one row per planned segment. The stored endByte is
            // INCLUSIVE (= planner endByteExclusive - 1); ranged requests
            // use `Range: bytes=<start>-<stored endByte>` (never subtract
            // 1 again — data-model.md §2).
            for (planned in plan) {
                repository.insertSegment(
                    SegmentEntity(
                        downloadId = row.id,
                        segmentIndex = planned.segmentIndex,
                        startByte = planned.startByte,
                        endByte = planned.endByteExclusive - 1,
                    ),
                )
            }
        }
        return updated
    }

    /**
     * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1 — the SW drain):
     * drains a prepared service-worker stream into the `.part`
     * file, then publishes exactly like a finished single-stream
     * download.
     *
     * The drain is blocking I/O (the bridge polls its chunk queue
     * with a 10 s budget per chunk), so it runs on [ioDispatcher]
     * while this coroutine polls its progress and emits it through
     * the same [emit] choke point every other path uses
     * (`DROP_OLDEST` + `tryEmit` for Progress — a slow consumer
     * never stalls the drain). Progress reads the `.part` length,
     * not the callback counter (the bridge's progress callback is
     * an `Int` and saturates past 2 GiB).
     *
     * Returns true when the run is complete (published — or paused
     * / cancelled, via the `CancellationException` the worker's
     * catch finalizes; the drain closed itself in its `finally`).
     * Returns false when the drain failed (timeout, truncation,
     * invalid chunk, the page closed the stream): the caller falls
     * back to the normal HTTP path. The fallback resets the part
     * ([restartDownload]) AND clears `totalBytes` — the drain's
     * expected length is not the HTTP file's length, and the
     * publisher fails a publish whose bytes do not match a known
     * total, so a stale total must not survive the fallback.
     * The drain is NOT retried: it is single-start, and a second
     * drain of the same stream is a protocol error.
     */
    private suspend fun runServiceWorker(
        row: DownloadEntity,
        handle: WorkerHandle,
        drain: SwPreparedDrain,
    ): Boolean {
        val id = row.id
        val partFile = File(row.partPath)
        val totalBytes = drain.expectedLength.takeIf { it > 0 } ?: row.totalBytes
        try {
            val written = coroutineScope {
                val drainJob = async(ioDispatcher) {
                    java.io.FileOutputStream(partFile).use { out ->
                        drain.drain(
                            out,
                            isCancelled = { handle.cancelRequested || handle.pauseRequested },
                            onProgress = { /* progress reads the .part length (see below) */ },
                        )
                    }
                }
                // Poll progress while the drain runs. `coroutineScope`
                // waits for the drain job (and propagates a parent
                // cancellation only after it ends — the drain notices
                // the pause/cancel flags itself and throws within one
                // chunk wait, so the wait is bounded).
                while (drainJob.isActive) {
                    val done = partFile.length()
                    if (done > 0) {
                        val elapsedMs = (nowMs() - handle.transferStartedAtMs).coerceAtLeast(1L)
                        emit(
                            id,
                            DownloadEvent.Progress(
                                done, totalBytes,
                                done * 1_000 / elapsedMs,
                                0, emptyList(), emptyMap(),
                            ),
                        )
                    }
                    delay(200)
                }
                drainJob.await()
            }
            val fresh = repository.get(id) ?: return true
            repository.update(
                fresh.copy(downloadedBytes = written, totalBytes = totalBytes, updatedAt = nowMs()),
            )
            emit(id, DownloadEvent.Progress(written, totalBytes, 0, 0, emptyList(), emptyMap()))
            publishStep(repository.get(id) ?: return true, handle)
            return true
        } catch (e: CancellationException) {
            // Pause / cancel: the worker's catch finalizes (the drain
            // closed itself in its finally). Rethrow, never swallow.
            throw e
        } catch (e: java.io.InterruptedIOException) {
            // The drain noticed a pause/cancel (its isCancelled fired)
            // but the coroutine was not cancelled yet — convert, so
            // the same finalize path runs. Otherwise the page closed
            // the stream mid-drain: fall back to HTTP.
            if (handle.cancelRequested || handle.pauseRequested) {
                throw CancellationException("sw drain interrupted")
            }
            // Spec 025 §4 (re-audit R-7, 2026-12-03): name the drain
            // failure on the row — the HTTP fallback below is the
            // specified behaviour, but a silent fallback hides a dead
            // worker stream from every bug report. The code survives
            // the fallback (it is not a network-wait reason, so the
            // gate-pass does not clear it); a completed fallback
            // clears it at publish, an HTTP failure overwrites it
            // with the HTTP reason.
            runCatching {
                val reset = restartDownload(repository.get(id) ?: row, reason = "SW_DRAIN_FAILED")
                repository.update(reset.copy(totalBytes = null, updatedAt = nowMs()))
            }
            return false
        } catch (e: Exception) {
            // A drain failure (timeout, truncation, invalid chunk):
            // the page is gone or the worker dropped the stream.
            // Reset the part, clear the stale total, fall back.
            // Spec 025 §4 (re-audit R-7, 2026-12-03): record the
            // drain failure on the row (see the
            // InterruptedIOException branch above for the lifecycle).
            runCatching {
                val reset = restartDownload(repository.get(id) ?: row, reason = "SW_DRAIN_FAILED")
                repository.update(reset.copy(totalBytes = null, updatedAt = nowMs()))
            }
            return false
        } finally {
            runCatching { drain.close() }
        }
    }

    /**
     * One download attempt from [offset]. Returns the outcome; the caller
     * owns retry / restart decisions. The response body is streamed in
     * 8 KiB chunks; checkpoints happen on tier cadence (or every 4 MiB),
     * fsync-before-commit, never per buffer write.
     */
    /**
     * Spec 025 G2 (§26, Lane G2): the single-stream path's one part
     * (1DM's `DownloadInfo.percents` with a single entry). A parallel
     * download's parts come from the supervisor's segment table
     * ([DownloadProgress.perPartPercents]); a single stream has
     * exactly one part — segment 0, the whole file — so the Downloads
     * row shows one filling box instead of the aggregate 8-segment
     * look, and single-stream vs parallel is visible at a glance.
     * Unknown total → empty (never a fabricated percent); the UI
     * then keeps the aggregate fallback.
     */
    private fun singleStreamPercents(downloaded: Long, totalBytes: Long?): Map<Int, Float> {
        if (totalBytes == null || totalBytes <= 0) return emptyMap()
        return mapOf(0 to (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
    }

    private suspend fun downloadAttempt(
        row: DownloadEntity,
        offset: Long,
        handle: WorkerHandle,
        /**
         * Phase 2.13 (T101, FR-1302): the read buffer, borrowed from the
         * engine's pool by the caller and released there — the pool is
         * the only source of read buffers, so this function never
         * allocates one itself.
         */
        buffer: ByteArray,
        /**
         * Engine-power (2026-12-05): resume-by-skip — the re-probe
         * proved identity (A4 decision RESUME_BY_SKIP) but the
         * server honours no ranges, so a ranged request answers 200.
         * The read loop then discards the first `offset` bytes of
         * the body and writes the rest, instead of restarting from
         * zero. False by default (fresh downloads, range-proven
         * resumes).
         */
        resumeBySkipping: Boolean = false,
    ): AttemptOutcome {
        if (faultHooks?.throwInWorker == true) {
            throw RuntimeException("injected: worker fault")
        }
        val id = row.id
        val partFile = File(row.partPath)
        val writer = writerFactory(partFile)
        try {
            if (faultHooks?.failPartOpen == true) {
                throw IOException("injected: part open failed")
            }
            writer.open()
        } catch (e: IOException) {
            reportHealth(Health.FAILED, "PART_OPEN_FAILED")
            healLog.log("core-engine", "PART_OPEN_FAILED", "REPORTED", "APP_ALIVE")
            return AttemptOutcome.Terminal("PART_OPEN_FAILED")
        }
        // Phase 8.1 (FR-804–FR-806): one checkpoint coordinator per
        // download attempt (per `.part` file). The single-stream tick
        // and the stop/return checkpoints go through it; the durability
        // order (bytes → force → commit) is unchanged. The row-level
        // commit covers the no-segment-row case (`segmentId == null`).
        // B-8 (2026-12-08): the cap check rides the commit, exactly
        // as in the parallel path — a 1 MiB file plans a single
        // segment and runs single-stream, so without this the cap was
        // never checked mid-transfer and a spent-cap download ran to
        // completion instead of parking.
        val checkpointCoordinator = CheckpointCoordinator(
            downloadId = id,
            intervalMs = deviceProfile.checkpointIntervalMs,
            bytesThreshold = checkpointBytesThreshold,
            tuning = checkpointTuning,
            force = { writer.force() },
            commitSegments = ::commitCheckpointSegments,
            commitRow = { downloadedBytes, now ->
                repository.update(row.copy(downloadedBytes = downloadedBytes, updatedAt = now))
            },
            afterCommit = { maybeParkForLimit(row) },
        )
        // Phase 2.9 (T047): the ranged request is built by the
        // transport. Bounded like the old buildRequest: with a known
        // length the retry asks for [offset, totalBytes - 1], never an
        // open-ended range. Only an unsatisfiable offset (offset >=
        // totalBytes) keeps the open-ended form — the server answers
        // 416 and the restart path handles it.
        val range = if (offset > 0) {
            val end = row.totalBytes?.minus(1)
            if (end != null && offset <= end) TransportRange(offset, end) else TransportRange(offset, null)
        } else {
            null
        }
        handle.lastByteAtMs = nowMs()
        // Phase 2.4 (T018/T043): the attempt's start instant (FR-004) and
        // the host gate (FR-013).
        handle.attemptBeganMs = nowMs()
        awaitHostGate(row.finalUrl ?: row.url)
        // Phase 2.9 (T047): the transport opens the connection; the
        // watchdog cancels whatever connection is live at the time.
        // Sim run 5 (S01/S02/S03): the old "(see segmentAttempt for
        // the during-connect bound)" note pointed at a bound that did
        // not exist for the header wait — the watchdog now cancels
        // the pre-open attempt handle too, as in segmentAttempt.
        var connection: TransportConnection? = null
        // Phase 2.5 (T027, contracts §1.7): liveness is max(last byte,
        // last throttle-wait slice) — a throttled worker never trips the
        // watchdog for throttling.
        val watchdog = StallWatchdog(stallWatchdogThresholdMs).watch(scope, lastByteAtMs = { maxOf(handle.lastByteAtMs, handle.throttleWaitAtMs) }) {
            // Phase 2.12 (T083): the stall flag is the ladder's trigger —
            // the retry loop reads it to run the heal ladder.
            handle.stallDetected = true
            handle.pendingCall.get()?.cancel()
            connection?.cancel()
        }
        val segmentId = repository.getSegments(id).firstOrNull()?.id
        var downloaded = offset
        // Engine-power (2026-12-05): the resume-by-skip remainder —
        // set in the 200 branch below, ONLY when the server actually
        // answered 200 to the ranged request. A 206 body starts AT
        // the offset, so it must never be skipped (discarding it
        // would corrupt the file); the flag stays 0 on that path.
        var skipRemaining = 0L
        var lastCheckpointMs = nowMs()
        var lastCheckpointBytes = offset
        var progressBytes = offset
        var progressAtMs = nowMs()
        // Build 14 phone verdict, Bug 1 (2026-12-11): skip-progress
        // baselines — network bytes CONSUMED this attempt (skipped +
        // written), so the skip phase can report a real throughput
        // instead of silence. `skipProgressBytes` is attempt-relative
        // (0 at the attempt start); `skipStartedAtMs` is set when the
        // 200 branch arms the skip, for the skip-complete diagnostic.
        var skipProgressBytes = 0L
        var skipProgressAtMs = nowMs()
        var skipStartedAtMs = 0L
        try {
            // CI-fix-30 (F09): the headers are built once — the
            // transfer and the diagnostic below read the same map, so
            // the logged UA presence is the sent one. Built inside the
            // connect try on purpose: a failure here keeps the old
            // routing (IOException → ioFailure), exactly as before.
            var headers: Map<String, String> = emptyMap()
            val opened = try {
                // Blocking connect, on the IO dispatcher exactly as the
                // old `call.execute()` was (the single-stream worker
                // does not run on the segment pool).
                withContext(ioDispatcher) {
                    headers = headersFor(row)
                    // B4 (CP-403, P1-ENG-6): the transfer-time strip
                    // retry — a 403 on the poison Referer is re-opened
                    // once without it (the probe rule); the 403 branch
                    // below still returns LinkExpired for a retry that
                    // 403s again, so a genuinely expired link still
                    // reaches the refresh flow.
                    openWithRefererStripRetry(row, headers) { sentHeaders ->
                        val transport = transportFor(row, row.finalUrl ?: row.url)
                        if (range != null) {
                            transport.openRange(
                                row.finalUrl ?: row.url,
                                range,
                                credentialFor(row),
                                TransportValidators(row.etag, row.lastModified),
                                sentHeaders,
                                // Sim run 5 (S01/S02/S03): register the
                                // attempt before the blocking open (see
                                // segmentAttempt) — a STREAM worker stalls
                                // in the same header wait, and pause()
                                // only cancelled handle.currentCall before.
                                onAttemptStarted = { handle.pendingCall.set(it) },
                            )
                        } else {
                            transport.openStream(
                                row.finalUrl ?: row.url,
                                credentialFor(row),
                                sentHeaders,
                                onAttemptStarted = { handle.pendingCall.set(it) },
                            )
                        }
                    }
                }
            } catch (e: RestUnsupportedException) {
                // Phase 2.9 (FR-903): the server does not support REST —
                // restart from zero over a plain stream (never pretend
                // to resume). Recorded in the HealLog.
                healLog.log("core-engine", "REST_UNSUPPORTED", "RESTART_FROM_ZERO", "APP_ALIVE")
                return AttemptOutcome.RestartFromZero("REST_UNSUPPORTED")
            } catch (e: IOException) {
                // CI-fix-30 (F09): the transfer died with no response
                // — log the exception class + UA presence to logcat so
                // run 5 can tell a transport failure from a 403/410.
                val host = HostWaitRegistry.hostOf(row.finalUrl ?: row.url) ?: "unknown-host"
                val ua = if (headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) "present" else "absent"
                healLog.logDiagnostic(
                    "NeoDM/transfer",
                    "host=$host status=none reason=EXCEPTION exception=${e::class.simpleName}: ${e.message} ua=$ua",
                )
                return ioFailure(e, handle)
            }
            connection = opened
            handle.currentCall.set(opened)
            // Sim run 5 (S01/S02/S03): the attempt produced its
            // connection — the connection owns the transfer now.
            handle.pendingCall.set(null)
            opened.use { conn ->
                val status = conn.status
                // CI-fix-30 (F09): the redacted transfer line — the
                // exact status + UA presence, host only, never the URL
                // or cookies. Run 4 inferred 403-vs-410 from the
                // outcome; run 5 reads it from logcat.
                val host = HostWaitRegistry.hostOf(row.finalUrl ?: row.url) ?: "unknown-host"
                val ua = if (headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) "present" else "absent"
                healLog.logDiagnostic("NeoDM/transfer", "host=$host status=$status ua=$ua")
                // CI-fix-38 (A5): the range request outcome — the
                // requested range, the status, and the Content-Range
                // the server answered with. A resume from the durable
                // offset proves itself here (206 + matching start);
                // a 200 here is the range-ignored case below — a
                // restart when identity is unproven, a skip when the
                // re-probe proved it (RESUME_BY_SKIP).
                val contentRangeHeader = conn.header("Content-Range")
                healLog.logDiagnostic(
                    "NeoDM/transfer",
                    "Range request id=$id offset=$offset range=bytes=$offset-${range?.endInclusive ?: ""} status=$status contentRange=${contentRangeHeader ?: "absent"}",
                )
                // CI-fix-31 (F09-P0): a non-2xx answer carries the
                // run-6 evidence (safe headers + error-body prefix)
                // — see logErrorResponse. The body is consumed only
                // on error statuses, where the attempt ends here.
                if (status !in 200..299) {
                    logErrorResponse(row.finalUrl ?: row.url, status, conn)
                }
                // Phase 2.11 (T067, contracts §7.5): a 2xx answer with
                // a text/html body where a non-HTML file was expected
                // is a captive portal — park before the status branches
                // (a portal answers 200, and its bytes must never reach
                // the writer).
                if (status in 200..299 && isPortalAnswer(conn, row)) {
                    return AttemptOutcome.NetworkWait(NetworkWaitReason.CAPTIVE_PORTAL)
                }
                when {
                    status == 416 -> {
                        // Out-of-range offset: re-probe / restart, no retry loop (FR-027).
                        return AttemptOutcome.RestartFromZero("OFFSET_REJECTED")
                    }
                    status == 429 || status == 503 || ErrorClassifier.classifyStatus(status) == FailureClass.RETRYABLE -> {
                        // Phase 2.4 (T044/FR-013): a Retry-After on 429/503
                        // binds the whole host, not just this worker.
                        recordRetryAfterHeader(row, conn.header("Retry-After"))
                        return AttemptOutcome.Retryable(
                            ErrorClassifier.reasonForStatus(status),
                            status,
                            conn.header("Retry-After"),
                        )
                    }
                    status == 410 -> {
                        // Phase 2.4 (T026/T031): the inline refresh call
                        // is deleted — the supervisor-level REFRESHING_LINK
                        // flow owns the link now. A fresh URL dead on first
                        // use is a failed refresh (FR-010).
                        return if (refreshedIds.contains(id)) {
                            AttemptOutcome.Terminal("LINK_EXPIRED")
                        } else {
                            AttemptOutcome.LinkExpired
                        }
                    }
                    status == 403 -> {
                        // Phase 2.4 (T020/FR-006): a single-stream worker
                        // has no siblings, so a 403 is AUTH_EXPIRED by
                        // definition — refresh flow, never a retry loop.
                        return if (refreshedIds.contains(id)) {
                            AttemptOutcome.Terminal("LINK_EXPIRED")
                        } else {
                            AttemptOutcome.LinkExpired
                        }
                    }
                    status !in 200..299 -> {
                        return AttemptOutcome.Terminal(ErrorClassifier.reasonForStatus(status))
                    }
                    status == 200 && offset > 0 -> {
                        if (resumeBySkipping) {
                            // Engine-power (2026-12-05): resume-by-skip
                            // (FR-026 refinement) — the re-probe proved
                            // identity (A4 decision RESUME_BY_SKIP) but
                            // the server ignores the range and answers
                            // 200 with the whole file. The read loop
                            // below discards the first `offset` bytes
                            // of the body and writes the rest — the
                            // durable prefix is kept, not re-fetched.
                            // The declared length still guards the
                            // skip: a 200 body whose Content-Length
                            // disagrees with the row is a changed file,
                            // not the same one (restart, never splice).
                            val declared = conn.header("Content-Length")?.toLongOrNull()
                            if (declared != null && row.totalBytes != null && declared != row.totalBytes) {
                                healLog.logDiagnostic(
                                    "NeoDM/transfer",
                                    "Skip aborted id=$id offset=$offset declaredLength=$declared totalBytes=${row.totalBytes}",
                                )
                                return AttemptOutcome.RestartFromZero("FILE_CHANGED")
                            }
                            skipRemaining = offset
                            skipStartedAtMs = nowMs()
                            // The skip clock starts here, not at the
                            // attempt start (probe + connect took
                            // seconds) — the first skip tick must
                            // measure network throughput, not the
                            // connect wait.
                            skipProgressAtMs = nowMs()
                            healLog.logDiagnostic(
                                "NeoDM/transfer",
                                "Resume by skip id=$id offset=$offset status=200",
                            )
                            // Fall through to the read loop — no return.
                        } else {
                            // 200 to a ranged resume: discard the partial file, restart from zero (FR-026).
                            // CI-fix-38 (A5): the range-ignored restart, named
                            // on the diagnostic sink so a resume-from-zero is
                            // attributable to the server ignoring the range.
                            healLog.logDiagnostic(
                                "NeoDM/transfer",
                                "Range ignored id=$id offset=$offset action=RESTART_FROM_ZERO",
                            )
                            return AttemptOutcome.RestartFromZero("RANGE_IGNORED")
                        }
                    }
                    status == 206 && offset > 0 -> {
                        val start = parseRangeStart(conn.header("Content-Range"))
                        // B13 (CP-ENG-4, P1-ENG-9): the segmentAttempt
                        // twin — a missing Content-Range on a resumed
                        // 206 is an offset mismatch, exactly like a
                        // present-but-wrong start (RFC 9110 §14). A
                        // body served from byte 0 has the same length
                        // as the requested range, so the EOF length
                        // check below cannot catch the splice; the
                        // publish hash catches it only when an
                        // expectedHash is set, which most rows lack.
                        if (start == null || start != offset) {
                            // CI-fix-38 (A5): the offset mismatch, with
                            // the start the server actually served.
                            healLog.logDiagnostic(
                                "NeoDM/transfer",
                                "Offset mismatch id=$id offset=$offset contentRangeStart=$start",
                            )
                            return AttemptOutcome.RestartFromZero("OFFSET_MISMATCH")
                        }
                    }
                }
                // Phase 2.5 (T018, contracts §1.2): the response source is
                // wrapped once per attempt — the probe never reaches this
                // function.
                // B13 (CP-ENG-4, P2-ENG-1): the transfer's own
                // Content-Length, captured before the read loop so the
                // EOF check below can honour a length that arrives
                // late — the probe saw none (chunked / unknown length),
                // so row.totalBytes is null and the known-total check
                // cannot see it. Null when the response carries none.
                // (Accept-Encoding: identity is forced by the
                // transport, so a Content-Length here is a true byte
                // count, never a gzipped length.)
                val lateContentLength = conn.header("Content-Length")?.toLongOrNull()
                val source = throttledSource(conn.body.source(), row.id, handle, null)
                while (true) {
                    if (handle.cancelRequested) return AttemptOutcome.Cancelled
                    if (handle.pauseRequested) {
                        val flushOk = checkpointCoordinator.checkpointDetailed(segmentId, downloaded, nowMs(), flushNow = true) is CheckpointOutcome.Ok
                        // CI-fix-38 (A6): the pause checkpoint — the
                        // committed bytes and whether the flush held.
                        healLog.logDiagnostic(
                            "NeoDM/download",
                            "Pause checkpoint id=$id seg=single committedBytes=$downloaded flushOk=$flushOk",
                        )
                        // B-2: the pause is user-requested, so a failed
                        // checkpoint changes nothing about it — the
                        // durable offset simply stays at the last good
                        // commit. No CHECKPOINT_FAILED reason is
                        // recorded for a pause the user asked for.
                        return AttemptOutcome.Paused()
                    }
                    // Phase 2.11 (T063): the network asked this run to
                    // park — checkpoint first, exactly like the loop-top
                    // pause path (a failed checkpoint is a pause with a
                    // reason, never a wait).
                    if (handle.networkWaitRequested) {
                        // B-2: best effort — a failed checkpoint leaves
                        // the durable offset at the last good commit;
                        // the park proceeds regardless, never a pause.
                        checkpointCoordinator.checkpoint(segmentId, downloaded, nowMs(), flushNow = true)
                        return AttemptOutcome.NetworkWait(handle.networkWaitReason)
                    }
                    val read = try {
                        // Phase 2.12 (T095): chaos fault injection — same
                        // one-shot-per-run rules as the segment path (see
                        // streamIntoSegment). The stall waits for the
                        // watchdog to fire, then throws, so the stall
                        // surfaces as a retryable failure with stall
                        // evidence on the single-stream path too.
                        if (faultHooks?.stallReads == true && !handle.stallInjected) {
                            handle.stallInjected = true
                            while (!handle.stallDetected) {
                                delay(100)
                            }
                            throw IOException("injected: stalled read")
                        }
                        if (faultHooks?.killWorker == true && !handle.workerKilled) {
                            handle.workerKilled = true
                            throw IOException("injected: worker killed")
                        }
                        if (faultHooks?.diskFull == true && !handle.diskFullInjected) {
                            handle.diskFullInjected = true
                            throw IOException("injected: disk full (ENOSPC)")
                        }
                        withContext(ioDispatcher) { source.read(buffer) }
                    } catch (e: CancellationException) {
                        // Phase 2.5: the throttle wait ended on pause/cancel
                        // (the flag predicate went false) — checkpoint
                        // first, exactly like the loop-top pause path. A
                        // genuine job cancellation (no flag set) rethrows
                        // so runWorker's CancellationException catch
                        // finalizes it.
                        if (handle.cancelRequested) return AttemptOutcome.Cancelled
                        if (handle.pauseRequested) {
                            // B-2: best effort — the pause is
                            // user-requested; a failed checkpoint
                            // leaves the durable offset at the last
                            // good commit.
                            checkpointCoordinator.checkpoint(segmentId, downloaded, nowMs(), flushNow = true)
                            return AttemptOutcome.Paused()
                        }
                        // Phase 2.11 (T063): the throttle wait ended on
                        // a network park — checkpoint first, exactly
                        // like the pause path.
                        if (handle.networkWaitRequested) {
                            // B-2: best effort — a failed checkpoint
                            // leaves the durable offset at the last
                            // good commit; the park proceeds regardless,
                            // never a pause.
                            checkpointCoordinator.checkpoint(segmentId, downloaded, nowMs(), flushNow = true)
                            return AttemptOutcome.NetworkWait(handle.networkWaitReason)
                        }
                        throw e
                    } catch (e: IOException) {
                        if (isOutOfSpace(e)) {
                            // FR-015/FR-010: as in the segment loop — the
                            // failing read itself is the disk-full signal.
                            // Checkpoint first (best effort), then stop
                            // cleanly with OUT_OF_SPACE, never
                            // CHECKPOINT_FAILED.
                            checkpointCoordinator.checkpoint(segmentId, downloaded, nowMs(), flushNow = true)
                            return AttemptOutcome.Paused("OUT_OF_SPACE")
                        }
                        // Commit the durable offset before retrying: the
                        // next attempt resumes from these bytes by range
                        // instead of re-fetching them from zero (a server
                        // that drops every full request would otherwise
                        // never complete). fsync-before-commit (FR-035).
                        checkpointFailureAttempt(checkpointCoordinator, segmentId, downloaded, nowMs(), flushNow = true)?.let { return it }
                        return ioFailure(e, handle)
                    }
                    if (read == -1) break
                    handle.lastByteAtMs = nowMs()
                    // Engine-power (2026-12-05): resume-by-skip — the
                    // server answered 200 to a ranged resume, so this
                    // chunk starts at byte 0 of the file, not at the
                    // offset. Discard the chunk's overlap with the
                    // durable prefix and write only the tail past the
                    // offset (4-arg write: the tail starts at
                    // `writeOffset` inside the buffer). A whole chunk
                    // inside the prefix writes nothing — the
                    // checkpoint/progress ticks below run only on
                    // bytes that actually landed.
                    var writeOffset = 0
                    var writeLen = read
                    if (skipRemaining > 0) {
                        val skip = minOf(read.toLong(), skipRemaining)
                        skipRemaining -= skip
                        writeOffset = skip.toInt()
                        writeLen = read - writeOffset
                        // Build 14 phone verdict, Bug 1 (2026-12-11):
                        // the skip just finished on this chunk — reset
                        // the write-progress baselines here, so the
                        // first post-skip tick measures only real write
                        // throughput instead of diluting it across the
                        // whole skip duration (an 80 s skip would
                        // otherwise report ~1 KB/s after it ended).
                        if (skipRemaining == 0L) {
                            progressBytes = downloaded
                            progressAtMs = nowMs()
                            healLog.logDiagnostic(
                                "NeoDM/transfer",
                                "Skip complete id=$id offset=$offset tookMs=${nowMs() - skipStartedAtMs}",
                            )
                        }
                    }
                    if (writeLen > 0) {
                        try {
                            // 4-arg write: bytes[writeOffset..writeOffset+writeLen)
                            // at file offset `downloaded`.
                            writer.write(buffer, writeOffset, writeLen, downloaded)
                        } catch (e: IOException) {
                            if (isOutOfSpace(e)) {
                                // FR-015: checkpoint the bytes that landed
                                // before the failing write first, then stop.
                                checkpointCoordinator.checkpoint(segmentId, downloaded, nowMs(), flushNow = true)
                                return AttemptOutcome.Paused("OUT_OF_SPACE")
                            }
                            return AttemptOutcome.Retryable(ErrorClassifier.reasonForException(e), null, null)
                        }
                        downloaded += writeLen
                        val now = nowMs()
                        if (now - lastCheckpointMs >= deviceProfile.checkpointIntervalMs ||
                            downloaded - lastCheckpointBytes >= checkpointBytesThreshold
                        ) {
                            // Phase 8.1: the tick goes through the download's
                            // coordinator (see the segment path's tick).
                            checkpointFailureAttempt(checkpointCoordinator, segmentId, downloaded, now)?.let { return it }
                            lastCheckpointMs = now
                            lastCheckpointBytes = downloaded
                        }
                        if (now - progressAtMs >= deviceProfile.progressTickIntervalMs) {
                            val elapsed = (now - progressAtMs).coerceAtLeast(1)
                            val bps = (downloaded - progressBytes) * 1_000 / elapsed
                            emit(
                                id,
                                DownloadEvent.Progress(
                                    downloaded, row.totalBytes, bps,
                                    perPartPercents = singleStreamPercents(downloaded, row.totalBytes),
                                ),
                            )
                            progressBytes = downloaded
                            progressAtMs = now
                        }
                    }
                    // Build 14 phone verdict, Bug 1 (2026-12-11): the
                    // skip phase used to emit NOTHING — `downloaded`
                    // never moved while the prefix was re-read, so the
                    // row sat frozen at 0.0 MB/s while data flowed and
                    // the owner kept pausing a healthy download (the
                    // skip treadmill: every pause restarts the skip
                    // from byte 0). While the skip runs, emit on the
                    // same tick interval with the real network
                    // throughput (consumed bytes — skipped + written)
                    // and the skip position, so the row shows
                    // "Resuming…" with live numbers instead of looking
                    // dead. `downloaded` is NOT inflated: the bar
                    // stays at the durable bytes, which are the truth.
                    if (skipRemaining > 0) {
                        val now = nowMs()
                        if (now - skipProgressAtMs >= deviceProfile.progressTickIntervalMs) {
                            val consumed = (offset - skipRemaining) + (downloaded - offset)
                            val elapsed = (now - skipProgressAtMs).coerceAtLeast(1)
                            val bps = (consumed - skipProgressBytes) * 1_000 / elapsed
                            emit(
                                id,
                                DownloadEvent.Progress(
                                    downloaded, row.totalBytes, bps,
                                    perPartPercents = singleStreamPercents(downloaded, row.totalBytes),
                                    skippedBytes = offset - skipRemaining,
                                    skipTotalBytes = offset,
                                ),
                            )
                            skipProgressBytes = consumed
                            skipProgressAtMs = now
                        }
                    }
                }
                // Engine-power (2026-12-05): the 200 body ended before
                // the durable prefix was consumed — the server sent
                // fewer bytes than the offset it was asked to skip.
                // Nothing was written past the offset, so the part is
                // intact; retry (the next attempt re-probes and skips
                // again). Never complete short, never restart.
                if (skipRemaining > 0) {
                    checkpointFailureAttempt(checkpointCoordinator, segmentId, downloaded, nowMs(), flushNow = true)?.let { return it }
                    healLog.logDiagnostic(
                        "NeoDM/transfer",
                        "Skip shortfall id=$id offset=$offset remaining=$skipRemaining",
                    )
                    return AttemptOutcome.Retryable("TRUNCATED_BODY", null, null)
                }
                // EOF: a short read never completes (FR-019 size check).
                // Commit the durable offset first, so the retry resumes
                // from the bytes already on disk by range (see above).
                if (row.totalBytes != null && downloaded != row.totalBytes) {
                    checkpointFailureAttempt(checkpointCoordinator, segmentId, downloaded, nowMs(), flushNow = true)?.let { return it }
                    return AttemptOutcome.Retryable("TRUNCATED_BODY", null, null)
                }
                // B13 (CP-ENG-4, P2-ENG-1): unknown total — honour
                // the Content-Length that arrived late on the transfer
                // itself. A chunked host that closes after half the
                // declared bytes with a clean EOF must not complete
                // as success: the declared length contradicts the
                // EOF, so retry like the known-total short read
                // above (bounded by the episode cap, then queue end).
                // When no length is declared anywhere there is no
                // signal to contradict the EOF, and completion
                // stands — no hash is invented that the server never
                // sent. For a 206 the length is the remaining range,
                // so the expected final is offset + length.
                if (row.totalBytes == null && lateContentLength != null) {
                    val expected = if (status == 206) offset + lateContentLength else lateContentLength
                    if (downloaded != expected) {
                        checkpointFailureAttempt(checkpointCoordinator, segmentId, downloaded, nowMs(), flushNow = true)?.let { return it }
                        healLog.logDiagnostic(
                            "NeoDM/transfer",
                            "Late Content-Length short read id=$id downloaded=$downloaded expected=$expected",
                        )
                        return AttemptOutcome.Retryable("TRUNCATED_BODY", null, null)
                    }
                }
                // Final fsync + atomic completion before verify+publish
                // (FR-006): the segment row, where one exists, is DONE
                // with its final bytes in one transaction
                // (completeSegment), never checkpoint-then-mark.
                try {
                    writer.force()
                    if (segmentId != null) {
                        // CI-13: invalidate the coordinator's pending
                        // entry BEFORE the completion lands, so no later
                        // flush can move this DONE segment's bytes
                        // backward (see noteCommitted).
                        checkpointCoordinator.noteCommitted(segmentId, downloaded)
                        repository.completeSegment(row.id, segmentId, downloaded, nowMs())
                    } else {
                        checkpoint(writer, row, segmentId, downloaded, nowMs())
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // B-2: a failed final fsync/commit retries the
                    // attempt from its durable offset instead of
                    // pausing; a full disk pauses with OUT_OF_SPACE.
                    return if (isCheckpointOutOfSpace(e)) {
                        AttemptOutcome.Paused("OUT_OF_SPACE")
                    } else {
                        AttemptOutcome.Retryable("CHECKPOINT_FAILED", null, null)
                    }
                }
                emit(
                    id,
                    DownloadEvent.Progress(
                        downloaded, row.totalBytes, 0,
                        perPartPercents = singleStreamPercents(downloaded, row.totalBytes),
                    ),
                )
                return AttemptOutcome.Downloaded(downloaded)
            }
        } finally {
            watchdog.cancel()
            handle.currentCall.set(null)
            handle.pendingCall.set(null)
            try {
                writer.close()
            } catch (_: Exception) {
                // Close failures are non-fatal; bytes were fsynced at the checkpoint.
            }
        }
    }

    private fun ioFailure(e: IOException, handle: WorkerHandle): AttemptOutcome {
        if (handle.cancelRequested) return AttemptOutcome.Cancelled
        if (handle.pauseRequested) return AttemptOutcome.Paused()
        // Phase 2.11 (T063): the network asked this run to park — cancel
        // wins, then pause, then the network wait.
        if (handle.networkWaitRequested) return AttemptOutcome.NetworkWait(handle.networkWaitReason)
        if (isOutOfSpace(e)) return AttemptOutcome.Paused("OUT_OF_SPACE")
        // Never-retry transport failures (e.g. TLS errors — FR-024) fail at
        // once instead of burning all 5 attempts; classifyException is the
        // contract for this (ErrorClassifierTest), it was previously unused.
        if (ErrorClassifier.classifyException(e) == FailureClass.NEVER_RETRY) {
            return AttemptOutcome.Terminal(ErrorClassifier.reasonForException(e))
        }
        return AttemptOutcome.Retryable(ErrorClassifier.reasonForException(e), null, null)
    }

    private fun isOutOfSpace(e: IOException): Boolean {
        val message = e.message ?: ""
        return message.contains("ENOSPC", ignoreCase = true) ||
            message.contains("No space left on device", ignoreCase = true)
    }

    /**
     * B-2 (2026-12-08): a failed checkpoint is classified, never
     * flattened to a pause. The coordinator already preserves the last
     * good commit (FR-010); only the caller's mapping was wrong. A
     * transient failure (Room lock, WAL contention, transient IO) is
     * retryable — the segment/attempt retries from the last good
     * commit instead of pausing a healthy download mid-transfer. A
     * full disk (ENOSPC) pauses with OUT_OF_SPACE, the reason the
     * user can act on. Returns null when the checkpoint held. The
     * segment twin is [checkpointFailureSegment].
     */
    private suspend fun checkpointFailureAttempt(
        coordinator: CheckpointCoordinator,
        segmentId: Long?,
        downloaded: Long,
        now: Long,
        flushNow: Boolean = false,
    ): AttemptOutcome? {
        return when (val outcome = coordinator.checkpointDetailed(segmentId, downloaded, now, flushNow)) {
            CheckpointOutcome.Ok -> null
            is CheckpointOutcome.Failed -> if (outcome.outOfSpace) {
                AttemptOutcome.Paused("OUT_OF_SPACE")
            } else {
                AttemptOutcome.Retryable("CHECKPOINT_FAILED", null, null)
            }
        }
    }

    /** B-2: the segment twin of [checkpointFailureAttempt]. */
    private suspend fun checkpointFailureSegment(
        coordinator: CheckpointCoordinator,
        segmentId: Long?,
        downloaded: Long,
        now: Long,
        flushNow: Boolean = false,
    ): SegmentAttemptOutcome? {
        return when (val outcome = coordinator.checkpointDetailed(segmentId, downloaded, now, flushNow)) {
            CheckpointOutcome.Ok -> null
            is CheckpointOutcome.Failed -> if (outcome.outOfSpace) {
                SegmentAttemptOutcome.Paused("OUT_OF_SPACE")
            } else {
                SegmentAttemptOutcome.Retryable("CHECKPOINT_FAILED", null, null)
            }
        }
    }

    /** fsync first, then the Room checkpoint commit — never the reverse (FR-035). */
    private suspend fun checkpoint(
        writer: SegmentWriter,
        row: DownloadEntity,
        segmentId: Long?,
        downloaded: Long,
        now: Long,
    ) {
        writer.force()
        if (segmentId != null) {
            repository.checkpoint(row.id, segmentId, downloaded, now)
        } else {
            repository.update(row.copy(downloadedBytes = downloaded, updatedAt = now))
        }
    }

    /** `Content-Range: bytes START-END/TOTAL` → START. */
    private fun parseRangeStart(header: String?): Long? {
        if (header == null) return null
        return Regex("""bytes\s+(\d+)-\d+/\d+""").find(header.trim())
            ?.groupValues?.get(1)?.toLongOrNull()
    }

    /**
     * Deletes the `.part` and resets the record to a fresh download:
     * every segment to zero/PENDING, the row's totals cleared. When
     * [probe] is given (a resume re-probe or a file-change restart),
     * the row's validators/metadata are refreshed from it. Returns the
     * updated row (offset 0). The single-segment (Phase 1) behaviour is
     * identical: one segment reset to zero. The segment table itself is
     * never re-planned here — it was planned for the row's size, and a
     * size change is a failure (FILE_CHANGED), not a restart.
     */
    private suspend fun restartDownload(
        row: DownloadEntity,
        probe: ProbeResult? = null,
        /**
         * Clear reason recorded on the row while it re-downloads (T042:
         * a validator-mismatch restart carries "FILE_CHANGED"). Null
         * keeps the previous behaviour (reason cleared).
         */
        reason: String? = null,
    ): DownloadEntity {
        // CI-fix-38 (B6): the restart from zero — the reason, the
        // durable bytes discarded, and whether the .part existed.
        // Ids + byte counts only; no URLs or filenames.
        val partToDelete = File(row.partPath)
        val partExisted = partToDelete.exists()
        healLog.logDiagnostic(
            "NeoDM/download",
            "Restart from zero id=${row.id} reason=${reason ?: "UNSPECIFIED"} discardedBytes=${row.downloadedBytes} partDeleted=$partExisted",
        )
        try {
            partToDelete.delete()
        } catch (_: Exception) {
        }
        val segments = repository.getSegments(row.id)
        if (segments.isNotEmpty()) {
            repository.checkpointSegments(row.id, segments.associate { it.id to 0L }, nowMs())
            for (segment in segments) {
                if (segment.state != SegmentState.PENDING) {
                    // The copy MUST zero the bytes too: these `segment`
                    // objects were read before the checkpoint, so a
                    // state-only copy writes the stale downloadedBytes
                    // back over the checkpoint — the next run then
                    // re-probes on phantom durable bytes (gate: a
                    // refreshed download re-probed, mismatched, and
                    // restarted onto the old URL).
                    repository.updateSegment(
                        segment.copy(state = SegmentState.PENDING, downloadedBytes = 0L),
                    )
                }
            }
        }
        var updated = row.copy(
            downloadedBytes = 0, errorReason = reason, retryCount = 0, updatedAt = nowMs(),
        )
        if (probe != null) {
            updated = updated.copy(
                finalUrl = probe.finalUrl,
                totalBytes = probe.totalBytes,
                etag = probe.etag,
                etagWeak = probe.etagWeak,
                lastModified = probe.lastModified,
                contentHash = probe.contentHash,
                mimeType = probe.mimeType,
            )
        }
        repository.update(updated)
        return updated
    }

    /** Probe failure during a resume re-probe: retryable → Retryable (carrying the parsed Retry-After wait), else Terminal. */
    private fun handleProbeFailure(
        row: DownloadEntity,
        probe: ProbeResult,
        attempt: Int,
    ): AttemptOutcome {
        val reason = probe.failureReason ?: "NETWORK_ERROR"
        // Phase 2.4 (T044/FR-013): a Retry-After on the probe binds the host.
        recordRetryAfterMs(row, probe.retryAfterMs)
        val retryable = when (reason) {
            "NETWORK_ERROR", "RATE_LIMITED", "SERVICE_UNAVAILABLE" -> true
            else -> reason.startsWith("HTTP_5")
        }
        if (!retryable) return AttemptOutcome.Terminal(reason)
        return AttemptOutcome.Retryable(reason, null, null, probe.retryAfterMs)
    }

    /**
     * ERROR → RETRY_WAIT → (delay) → RUNNING. Returns false when the wait
     * was interrupted by pause/cancel (the caller finalizes instead).
     */
    private suspend fun waitForRetry(
        row: DownloadEntity,
        outcome: AttemptOutcome.Retryable,
        attempt: Int,
        delay: Long? = null,
    ): Boolean {
        val handle = workers[row.id] ?: return false
        // Phase 2.11 (T063): the network policy gates the wait itself —
        // a download that may not transfer never enters RETRY_WAIT for a
        // network it cannot use; it parks instead. The row is RUNNING
        // here (every caller is mid-run), so the park is the legal
        // RUNNING → WAITING_NETWORK edge.
        val entryRow = repository.get(row.id)
        if (entryRow != null) {
            when (val decision = currentPolicyDecision(entryRow)) {
                is NetworkDecision.Wait -> {
                    parkForNetwork(entryRow, decision.reason)
                    return false
                }
                NetworkDecision.Allowed -> Unit
            }
        }
        val waitMs = delay ?: outcome.retryAfterMs ?: ErrorClassifier.retryDelayMs(
            outcome.status, outcome.retryAfter, attempt - 1, nowMs(), random,
            maxAttempts = row.maxRetries,
        ) ?: return false
        val current = repository.get(row.id) ?: return false
        // Phase 2.4 (T047/FR-014): the persisted nextRetryAt and the
        // emitted RetryScheduled carry the same instant — one clock
        // read, used for both (two nowMs() calls could differ by a
        // millisecond and the event would disagree with the row).
        val nextRetryAt = nowMs() + waitMs
        repository.update(
            current.copy(
                status = DownloadStatus.RETRY_WAIT,
                errorReason = outcome.reason,
                retryCount = attempt,
                nextRetryAt = nextRetryAt,
                updatedAt = nowMs(),
            ),
        )
        emit(row.id, DownloadEvent.StateChanged(DownloadStatus.RETRY_WAIT, outcome.reason))
        // Phase 2.4 (T047/FR-014): the scheduled retry is emitted with its
        // reason, attempt, and next retry time.
        emit(row.id, DownloadEvent.RetryScheduled(outcome.reason, attempt, nextRetryAt))
        try {
            delayMs(waitMs)
        } catch (e: CancellationException) {
            if (handle.pauseRequested || handle.cancelRequested) return false
            throw e
        }
        if (handle.pauseRequested || handle.cancelRequested) return false
        val resumed = repository.get(row.id) ?: return false
        repository.update(
            resumed.copy(
                status = DownloadStatus.RUNNING,
                nextRetryAt = null,
                updatedAt = nowMs(),
            ),
        )
        emit(row.id, DownloadEvent.StateChanged(DownloadStatus.RUNNING))
        // Phase 2.11 (T063): the network changed during the wait — park
        // instead of transferring on a disallowed network. The row was
        // just written back to RUNNING above, so the park is the legal
        // RUNNING → WAITING_NETWORK edge.
        val afterWait = repository.get(row.id) ?: return false
        when (val decision = currentPolicyDecision(afterWait)) {
            is NetworkDecision.Wait -> {
                parkForNetwork(afterWait, decision.reason)
                return false
            }
            NetworkDecision.Allowed -> Unit
        }
        return true
    }

    /**
     * Phase 2.6 (T035/FR-605): the throughput sample for a completed
     * download — bytes/sec over this run's transfer window. Null when
     * the run was throttled (throttled samples are skipped, never
     * recorded), when the run never transferred (a VERIFYING-recovery
     * row), or when the window is unmeasurable. The sample is the
     * whole-download rate, not per-segment: the EWMA blends one sample
     * per completed download.
     */
    private fun throughputSample(row: DownloadEntity, handle: WorkerHandle): Double? {
        if (handle.wasThrottled) return null
        val startedAt = handle.transferStartedAtMs
        if (startedAt <= 0) return null
        val elapsedMs = nowMs() - startedAt
        if (elapsedMs <= 0) return null
        val bytes = row.totalBytes ?: row.downloadedBytes
        return bytes.toDouble() * 1000.0 / elapsedMs.toDouble()
    }

    /** Verify + publish in a single pass (Publisher owns SHA-256 + collisions). */
    /**
     * Phase 3.2 (T024, FR-3.2-06): the publish folder for a row. The
     * row's explicit destination (a folder picked in the add sheet)
     * wins; else the row's category folder via [categoryRepository]
     * (null repository or unknown/deleted category → General's
     * `Download/`); else the default `Download/`. Never throws — a
     * category read failure falls back to the default, never fails
     * the publish.
     */
    private suspend fun resolvePublishFolder(row: DownloadEntity): String {
        row.destination?.takeIf { it.isNotBlank() }?.let { return it }
        val categoryId = row.categoryId ?: return "Download/"
        val folder = runCatching {
            categoryRepository?.get(categoryId)?.targetFolder
        }.getOrNull()
        return folder?.takeIf { it.isNotBlank() } ?: "Download/"
    }

    // ---- Spec 025 G2 (§26): the A/V split audio leg ----

    /**
     * The audio leg's outcome — the same shapes as the video leg's
     * attempt outcomes, so the caller finalizes the row the same way
     * (pause / cancel / network-wait / fail).
     */
    private sealed interface AudioLegOutcome {
        data object Done : AudioLegOutcome
        data class Paused(val reason: String? = null) : AudioLegOutcome
        data object Cancelled : AudioLegOutcome
        data object NetworkWait : AudioLegOutcome
        data class Failed(val reason: String) : AudioLegOutcome
        /**
         * B-5: a retryable transport failure — the caller retries the
         * leg from its durable offset (like `ioFailure`'s Retryable),
         * never pauses the download for it.
         */
        data class Retryable(val reason: String) : AudioLegOutcome
    }

    // B16 (CP-ENG-3, P2-ENG-3): the pair-remux step is constructed
    // per publishStep run (see the remux block there), not shared —
    // its pause/cancel hooks and its mutable progress hook are
    // bound to that run's handle and row. A shared lazy step would
    // carry stale hooks across concurrent workers (and its mutable
    // onProgress would race). The old `directRemuxStep` lazy val
    // was removed for that reason.

    /**
     * Spec 025 G2 (§26): downloads the audio leg of an A/V-split row
     * (`audioUri`) to `<partPath>.audio`, after the video leg
     * completed. Single-stream, resumable from `avAudioFinished`,
     * throttled by the row's own speed cap (the same bucket as the
     * video leg), checkpointing `avAudioFinished` to the row every
     * 1 MiB and at the end — a kill mid-leg resumes from the durable
     * offset, never from zero.
     *
     * Safety rules (same as the video leg): the audio file's own
     * probe validators guard the leg (the row's ETag / Last-Modified
     * belong to the video leg and must never validate the audio leg);
     * a length change since the last run, or no range support, restarts
     * the leg from 0 — never splice a changed file. A transient
     * failure pauses the row (resumable from the offset); a
     * never-retry failure (TLS, …) fails it, exactly like the video
     * leg. The audio leg has no ETag column of its own yet — a
     * same-length content change is undetectable (noted in the proof).
     */
    private suspend fun downloadAudioLeg(row: DownloadEntity, handle: WorkerHandle): AudioLegOutcome {
        val audioUri = row.audioUri ?: return AudioLegOutcome.Done
        if (row.hasNoAudio) return AudioLegOutcome.Done
        val id = row.id
        val knownAudioLength = row.avAudioLength
        if (knownAudioLength != null && row.avAudioFinished >= knownAudioLength) {
            return AudioLegOutcome.Done
        }
        awaitHostGate(audioUri)
        val probe = probeFor(audioUri, credentialFor(row), proxyConfigFor(row), row = row)
        val probeFailure = probe.failureReason
        if (probeFailure != null) return AudioLegOutcome.Failed(probeFailure)
        // The length is nullable by design: a chunked response carries
        // no usable length (the probe's own rule — research Decision
        // 2), so the leg runs in STREAM mode and reads to EOF, exactly
        // like the video path's unknown-length downloads. An unknown
        // length is NOT a failure.
        val total = probe.totalBytes
        var offset = row.avAudioFinished
        // B13 (CP-ENG-4, P2-ENG-8): the leg's own validators — a host
        // that swaps the audio content at the same length between
        // runs splices silently on length + ranges alone. A validator
        // mismatch (or a vanished validator) restarts the leg from 0,
        // exactly like the video leg's FILE_CHANGED /
        // RESUME_UNSAFE_NO_VALIDATOR restarts. The row's video-leg
        // ETag / Last-Modified are never consulted here.
        val audioChanged = audioValidatorsChanged(row, probe)
        // The durable offset is trusted only when the probe proves the
        // file is the same (a matching length + proven ranges). A
        // missing length cannot validate the resume (the FTP SC-9.1
        // rule), so the leg restarts from 0.
        if (total == null || (knownAudioLength != null && knownAudioLength != total) ||
            !probe.rangeSupported || audioChanged
        ) {
            offset = 0
        }
        // Adopt the probe's audio validators when the row has none
        // stored (first run), or when the leg restarts on a change —
        // the next resume compares against THIS file, never the video
        // leg's validators and never a stale audio file. (The probe
        // is of the audio URI, so its validators are the audio host's;
        // a 206 probe carries no content hash by the probe's own
        // 200-only rule, so adoption usually stores ETag /
        // Last-Modified only — the same shape as the video leg's
        // probe adoption.)
        if (audioChanged || !hasValidators(
                row.avAudioEtag, row.avAudioEtagWeak, row.avAudioLastModified, row.avAudioContentHash,
            )
        ) {
            val fresh = repository.get(id) ?: row
            repository.update(
                fresh.copy(
                    avAudioEtag = probe.etag,
                    avAudioEtagWeak = probe.etagWeak,
                    avAudioLastModified = probe.lastModified,
                    avAudioContentHash = probe.contentHash,
                    updatedAt = nowMs(),
                ),
            )
        }
        // The space preflight needs a known remainder — in stream mode
        // there is none, so it is skipped (the video path does the same
        // for unknown-length downloads).
        if (total != null &&
            spacePreflight.check(partDir, (total - offset).coerceAtLeast(0L)) is PreflightResult.Insufficient
        ) {
            return AudioLegOutcome.Paused("OUT_OF_SPACE")
        }
        val audioFile = File(ResumeStore.audioLegPath(row.partPath))
        if (offset == 0L) runCatching { if (audioFile.exists()) audioFile.delete() }
        checkpointAudioLeg(id, offset, total, probe.rangeSupported)
        // B-5: the audio open is wired exactly like the video opens —
        // the pre-open attempt is registered on handle.pendingCall so
        // pause() can cancel a stalled open, the connection is
        // registered on handle.currentCall once it exists, and the
        // stall watchdog owns the read loop (readTimeout is 0).
        handle.lastByteAtMs = nowMs()
        var connection: TransportConnection? = null
        val watchdog = StallWatchdog(stallWatchdogThresholdMs).watch(scope, lastByteAtMs = { maxOf(handle.lastByteAtMs, handle.throttleWaitAtMs) }) {
            handle.stallDetected = true
            handle.pendingCall.get()?.cancel()
            connection?.cancel()
        }
        val buffer = pool.acquire()
        try {
            val opened = try {
                transportFor(row, audioUri).openRange(
                    audioUri,
                    TransportRange(offset, total?.minus(1)),
                    credentialFor(row),
                    TransportValidators(probe.etag, probe.lastModified),
                    headersFor(row),
                    onAttemptStarted = { handle.pendingCall.set(it) },
                )
            } catch (e: IOException) {
                return audioLegFailure(e, handle)
            }
            connection = opened
            handle.currentCall.set(opened)
            // The attempt produced its connection — the connection
            // owns the transfer now.
            handle.pendingCall.set(null)
            opened.use { conn ->
                if (conn.status != 200 && conn.status != 206) {
                    return AudioLegOutcome.Failed(ErrorClassifier.reasonForStatus(conn.status))
                }
                val source = throttledSource(conn.body.source(), id, handle, null)
                var downloaded = offset
                RandomAccessFile(audioFile, "rw").use { raf ->
                    raf.seek(offset)
                    var lastCheckpointMs = nowMs()
                    var lastCheckpointBytes = downloaded
                    // B16 (CP-ENG-3, P1-ENG-5): the progress tick —
                    // the leg's own checkpoints (1 MiB / 1 s, below)
                    // persist the audio position, but the UI heard
                    // nothing for the leg's whole duration. The tick
                    // rides the normal interval; `progressBytes`
                    // starts at the resume offset, so a resumed leg's
                    // rate counts only new bytes.
                    var progressAtMs = nowMs()
                    var progressBytes = downloaded
                    // Stream mode (total == null) reads to EOF; the
                    // bounded mode stops at the known length.
                    while (total == null || downloaded < total) {
                        if (handle.cancelRequested) {
                            checkpointAudioLeg(id, downloaded, total, probe.rangeSupported)
                            return AudioLegOutcome.Cancelled
                        }
                        if (handle.pauseRequested) {
                            checkpointAudioLeg(id, downloaded, total, probe.rangeSupported)
                            return AudioLegOutcome.Paused()
                        }
                        if (handle.networkWaitRequested) {
                            checkpointAudioLeg(id, downloaded, total, probe.rangeSupported)
                            return AudioLegOutcome.NetworkWait
                        }
                        val read = try {
                            // B-5: the same one-shot chaos faults as the
                            // video leg (downloadAttempt) — a stalled
                            // read waits for the watchdog to fire, then
                            // surfaces as a retryable failure the leg
                            // retries; a killed worker fails once, then
                            // the leg re-runs from its durable offset.
                            if (faultHooks?.stallReads == true && !handle.stallInjected) {
                                handle.stallInjected = true
                                while (!handle.stallDetected) {
                                    delay(100)
                                }
                                throw IOException("injected: stalled read")
                            }
                            if (faultHooks?.killWorker == true && !handle.workerKilled) {
                                handle.workerKilled = true
                                throw IOException("injected: worker killed")
                            }
                            source.read(buffer)
                        } catch (e: IOException) {
                            checkpointAudioLeg(id, downloaded, total, probe.rangeSupported)
                            return audioLegFailure(e, handle)
                        }
                        if (read == -1) break
                        handle.lastByteAtMs = nowMs()
                        raf.write(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastCheckpointBytes >= 1024 * 1024 ||
                            nowMs() - lastCheckpointMs >= 1000
                        ) {
                            checkpointAudioLeg(id, downloaded, total, probe.rangeSupported)
                            lastCheckpointMs = nowMs()
                            lastCheckpointBytes = downloaded
                        }
                        // B16 (CP-ENG-3, P1-ENG-5): the audio leg's
                        // Progress — `downloadedBytes` is the row's
                        // completed VIDEO bytes (frozen for the leg's
                        // whole duration, never regresses); the live
                        // rate is the audio throughput. The audio
                        // position itself is visible in the row's
                        // `avAudioFinished` checkpoints (persisted
                        // above); no new per-part audio semantics.
                        val progressNow = nowMs()
                        if (progressNow - progressAtMs >= deviceProfile.progressTickIntervalMs) {
                            val elapsed = (progressNow - progressAtMs).coerceAtLeast(1)
                            val audioRate = (downloaded - progressBytes) * 1_000 / elapsed
                            emit(
                                id,
                                DownloadEvent.Progress(
                                    downloadedBytes = row.downloadedBytes,
                                    totalBytes = row.totalBytes,
                                    bytesPerSecond = audioRate,
                                    perPartPercents = singleStreamPercents(row.downloadedBytes, row.totalBytes),
                                ),
                            )
                            progressBytes = downloaded
                            progressAtMs = progressNow
                        }
                    }
                    raf.channel.force(false)
                }
                // In stream mode the length IS what arrived — the final
                // checkpoint records it, so the row carries the real
                // audio size for the mux + the next resume.
                val finalLength = total ?: downloaded
                checkpointAudioLeg(id, downloaded.coerceAtMost(finalLength), finalLength, probe.rangeSupported)
                // A short read (the server closed early) is a failure,
                // never a silent short file. In stream mode "short" can
                // only mean "empty" — EOF with nothing arrived.
                val finished = repository.get(id)?.avAudioFinished ?: 0L
                if (total != null) {
                    if (finished < total) return AudioLegOutcome.Failed("AUDIO_SHORT_READ")
                } else if (finished == 0L) {
                    return AudioLegOutcome.Failed("AUDIO_SHORT_READ")
                }
                return AudioLegOutcome.Done
            }
        } finally {
            watchdog.cancel()
            handle.currentCall.set(null)
            handle.pendingCall.set(null)
            pool.release(buffer)
        }
    }

    /** Maps an audio-leg IOException the way the video leg maps one. */
    private fun audioLegFailure(e: IOException, handle: WorkerHandle): AudioLegOutcome {
        if (handle.cancelRequested) return AudioLegOutcome.Cancelled
        if (handle.pauseRequested) return AudioLegOutcome.Paused()
        if (handle.networkWaitRequested) return AudioLegOutcome.NetworkWait
        if (isOutOfSpace(e)) return AudioLegOutcome.Paused("OUT_OF_SPACE")
        if (ErrorClassifier.classifyException(e) == FailureClass.NEVER_RETRY) {
            return AudioLegOutcome.Failed(ErrorClassifier.reasonForException(e))
        }
        // B-5: a retryable transport failure retries the leg (the
        // ioFailure mapping), never pauses it — a network blip during
        // the audio leg must not pause a download whose video is
        // already 100%.
        return AudioLegOutcome.Retryable(ErrorClassifier.reasonForException(e))
    }

    /** Persists the audio leg's durable offset (re-reads the row fresh — never clobbers the video leg's progress). */
    private suspend fun checkpointAudioLeg(id: Long, finished: Long, length: Long?, acceptRanges: Boolean) {
        val fresh = repository.get(id) ?: return
        repository.update(
            fresh.copy(
                avAudioFinished = finished,
                avAudioLength = length,
                avAudioAcceptRanges = acceptRanges,
                updatedAt = nowMs(),
            ),
        )
    }

    /**
     * The publish funnel's audio-leg step: downloads the leg when the
     * row is an A/V split with the leg pending. Returns true when the
     * publish may proceed; false when the run ended here (the row was
     * already finalized by the leg's outcome).
     */
    private suspend fun finishAudioLeg(row: DownloadEntity, handle: WorkerHandle): Boolean {
        if (row.audioUri == null || row.hasNoAudio) return true
        // B-5: a retryable leg failure retries the leg (bounded by the
        // row's episode, like the video leg's single-stream loop) —
        // a network blip during the audio leg re-runs the leg from
        // its durable offset instead of pausing the download.
        var attempt = 0
        var current = row
        while (true) {
            when (val outcome = downloadAudioLeg(current, handle)) {
                AudioLegOutcome.Done -> return true
                is AudioLegOutcome.Retryable -> {
                    attempt++
                    val fresh = repository.get(current.id) ?: return false
                    if (!waitForRetry(fresh, AttemptOutcome.Retryable(outcome.reason, null, null), attempt)) {
                        if (handle.networkWaitRequested) {
                            finalizeNetworkWait(fresh, handle)
                            return false
                        }
                        if (handle.limitParkRequested) {
                            finalizeLimitPark(fresh, handle)
                            return false
                        }
                        if (handle.pauseRequested) {
                            finalizePause(fresh, handle)
                            return false
                        }
                        if (handle.cancelRequested) {
                            finalizeCancel(fresh, handle)
                            return false
                        }
                        handleEpisodeExhausted(fresh, outcome.reason)
                        return false
                    }
                    current = repository.get(current.id) ?: return false
                }
                is AudioLegOutcome.Paused -> {
                    if (outcome.reason == "OUT_OF_SPACE" || outcome.reason == "CHECKPOINT_FAILED") {
                        pauseWithReason(row.id, outcome.reason, handle)
                    }
                    finalizePause(repository.get(row.id) ?: row, handle)
                    return false
                }
                AudioLegOutcome.Cancelled -> {
                    finalizeCancel(repository.get(row.id) ?: row, handle)
                    return false
                }
                AudioLegOutcome.NetworkWait -> {
                    finalizeNetworkWait(repository.get(row.id) ?: row, handle)
                    return false
                }
                is AudioLegOutcome.Failed -> {
                    failRow(repository.get(row.id) ?: row, outcome.reason)
                    return false
                }
            }
        }
    }

    /**
     * Publishes the finished `.part` and marks the row COMPLETED.
     *
     * [onPublished] runs after the published copy exists but before
     * the COMPLETED commit, for cleanup the terminal status must
     * already imply (CI-fix-34: a playlist's segment rows + temps).
     * It is failure-isolated: a cleanup failure is recorded and the
     * row still completes — it must never turn a successful publish
     * into PUBLISH_FAILED.
     */
    private suspend fun publishStep(
        row: DownloadEntity,
        handle: WorkerHandle,
        onPublished: (suspend () -> Unit)? = null,
    ) {
        var current = repository.get(row.id) ?: return
        if (handle.cancelRequested) return finalizeCancel(current, handle)
        // Spec 025 G2 (§26): the A/V split — the audio leg downloads
        // before anything publishes. The video leg is complete here;
        // the recovery path re-enters with the leg pending after a
        // crash during the audio download, and the leg resumes from
        // its durable offset.
        if (!finishAudioLeg(current, handle)) return
        current = repository.get(current.id) ?: return
        if (current.status != DownloadStatus.VERIFYING) {
            // B-10 (2026-12-08): the illegal transition — the row is
            // PAUSED (or otherwise not RUNNING) with a finished `.part`.
            // transition() already logged INVALID_TRANSITION to the
            // HealLog; a silent return stranded the download at ~100%
            // with no signal and no retry (CI-fix-33's strand). Fail
            // loudly instead: the reason is written on the row, so the
            // list shows it (Beta Bug 3 pattern) and the existing
            // resume/retry affordance on a PAUSED row re-runs the
            // publish from the intact `.part` — runSingleStream
            // short-circuits a complete `.part` straight to
            // publishStep, and runParallel republishes from its DONE
            // segments. Nothing is deleted; the `.part` stays intact.
            val verified = transition(current, DownloadStatus.VERIFYING)
            if (verified == null) {
                healLog.log("core-engine", "PUBLISH_BLOCKED", "REPORTED", "APP_ALIVE")
                val latest = repository.get(row.id) ?: return
                repository.update(
                    latest.copy(
                        errorReason = "PUBLISH_BLOCKED",
                        updatedAt = nowMs(),
                    ),
                )
                emit(row.id, DownloadEvent.StateChanged(latest.status, "PUBLISH_BLOCKED"))
                return
            }
            current = verified
        }
        val partFile = File(current.partPath)
        // Spec 025 G2 (§26): both legs finished means the pair is
        // muxed into one MP4 before publishing (MediaMuxer, holdable
        // codecs only — the planner refuses the rest). A refusal keeps
        // both legs and marks the row `conversionNeeded` (the FFmpeg
        // pass in Batch I muxes it); no space pauses with
        // OUT_OF_SPACE and a resume re-runs the remux (idempotent).
        if (current.audioUri != null && !current.hasNoAudio &&
            current.avAudioLength.let { it != null && current.avAudioFinished >= it }
        ) {
            val audioFile = File(ResumeStore.audioLegPath(current.partPath))
            // B16 (CP-ENG-3, P2-ENG-3): the remux step is constructed
            // per run, not shared — its pause/cancel hooks and its
            // progress hook are bound to THIS run's handle and row.
            // A shared lazy step would carry stale hooks across
            // concurrent workers (and its mutable onProgress would
            // race). The progress hook tick-emits the remux copy
            // rate on the normal interval; `downloadedBytes` stays
            // the completed video bytes, so the bar never regresses.
            val remuxStep = RemuxStep(
                availableBytes = { dir -> spacePreflight.availableBytes(dir) },
                isPaused = { handle.pauseRequested },
                isCancelled = { handle.cancelRequested },
                // B23: remux start/finish lines reach the NeoLog export.
                logDiagnostic = healLog::logDiagnostic,
            )
            val remuxRow = current
            val remuxStartMs = nowMs()
            var remuxProgressAtMs = remuxStartMs
            var remuxProgressBytes = 0L
            remuxStep.onProgress = { copied ->
                val now = nowMs()
                if (now - remuxProgressAtMs >= deviceProfile.progressTickIntervalMs) {
                    val elapsed = (now - remuxProgressAtMs).coerceAtLeast(1)
                    val bps = (copied - remuxProgressBytes) * 1_000 / elapsed
                    emitProgressNow(
                        remuxRow.id,
                        DownloadEvent.Progress(
                            downloadedBytes = remuxRow.downloadedBytes,
                            totalBytes = remuxRow.totalBytes,
                            bytesPerSecond = bps,
                            perPartPercents = singleStreamPercents(remuxRow.downloadedBytes, remuxRow.totalBytes),
                        ),
                    )
                    remuxProgressBytes = copied
                    remuxProgressAtMs = now
                }
            }
            when (val muxed = remuxStep.remuxPair(partFile, audioFile)) {
                RemuxResult.Remuxed -> {
                    runCatching { audioFile.delete() }
                    // B23: a successful mux clears any conversion
                    // marker an earlier attempt left on the row.
                    repository.get(current.id)?.let { latest ->
                        if (latest.conversionNeeded) {
                            repository.update(
                                latest.copy(
                                    conversionNeeded = false,
                                    ffmpegConcatRequired = false,
                                    extraMessage = null,
                                    updatedAt = nowMs(),
                                ),
                            )
                        }
                    }
                    current = repository.get(current.id) ?: return
                }
                is RemuxResult.KeptOriginal -> {
                    // B23: the reason persists and the published
                    // name is honest about the kept container — a
                    // kept TS leg never publishes as `.mp4`.
                    val latest = repository.get(current.id) ?: return
                    val honestName = muxed.keptExtension?.let { ext ->
                        RemuxContainerSniff.honestFileName(latest.fileName, ext)
                    } ?: latest.fileName
                    val honestMime = when (muxed.keptExtension) {
                        ".ts" -> "video/mp2t"
                        ".mp4" -> "video/mp4"
                        else -> latest.mimeType
                    }
                    repository.update(
                        latest.copy(
                            conversionNeeded = true,
                            ffmpegConcatRequired = true,
                            extraMessage = "Conversion pending: ${muxed.reason}",
                            fileName = honestName,
                            mimeType = honestMime,
                            updatedAt = nowMs(),
                        ),
                    )
                    healLog.logDiagnostic(
                        "NeoDM/remux",
                        "Pair conversion kept-original id=${current.id}" +
                            " reason=${muxed.reason}" +
                            " keptExtension=${muxed.keptExtension ?: "unknown"}" +
                            " publishName=$honestName",
                    )
                    current = repository.get(current.id) ?: return
                }
                RemuxResult.NeedsSpace -> {
                    pauseWithReason(current.id, "OUT_OF_SPACE", handle)
                    return finalizePause(current, handle)
                }
                // B16 (CP-ENG-3, P2-ENG-3): a pause/cancel mid-remux
                // is an interruption, not a failure — the temp is
                // deleted, the `.part` is untouched, and a resume
                // re-runs the remux idempotently.
                RemuxResult.Paused -> return finalizePause(current, handle)
                RemuxResult.Cancelled -> return finalizeCancel(current, handle)
            }
        }
        // Phase 3.2 (T024, FR-3.2-06): the publish folder — the row's
        // explicit destination wins, else the row's category folder,
        // else `Download/`. The folder is recorded on the row
        // (`destination`) so the list can show where the file landed.
        val relativePath = resolvePublishFolder(current)
        // Phase 3.14 (T095): the destination conflict is decided
        // before anything is published. SKIP fails the row with
        // FILE_EXISTS and leaves the existing file untouched;
        // OVERWRITE deletes it first; RENAME (default) publishes
        // under the resolved name. The decision uses the row's
        // effective policy (carried from enqueue).
        val resolvedName = publisher.resolveCollision(current.fileName, relativePath)
        val conflictDecision =
            ConflictResolver.decide(current.conflictPolicy, current.fileName, resolvedName)
        if (conflictDecision is ConflictResolver.Decision.Skip) {
            failRow(current, conflictDecision.reason)
            return
        }
        if (conflictDecision is ConflictResolver.Decision.Overwrite) {
            publisher.deleteByDisplayName(current.fileName, relativePath)
        }
        val publishFileName = when (conflictDecision) {
            is ConflictResolver.Decision.PublishAs -> conflictDecision.fileName
            is ConflictResolver.Decision.Overwrite -> conflictDecision.fileName
            is ConflictResolver.Decision.Skip -> current.fileName // unreachable (returned above)
        }
        // Build 14 phone verdict, Bug 2 (2026-12-11): the B-7 start
        // reserve is gone, but a `.part` can still be LONGER than
        // totalBytes — a part written by build 14 (whose reserve grew
        // it to 2× total) survives an app upgrade, and the publisher
        // copies only the first totalBytes bytes (T044), so the
        // trailing sparse region is never published. Truncate a
        // single-leg over-long `.part` back to totalBytes here anyway,
        // so the file on disk is exactly the download. A remuxed A/V
        // part is never truncated (the muxed file legitimately exceeds
        // totalBytes). Then re-check: when another app ate the space
        // mid-transfer, PAUSE with OUT_OF_SPACE (a resume retries
        // the publish) instead of failing the download at 100%.
        val totalForPublish = current.totalBytes
        if (current.audioUri == null && totalForPublish != null &&
            partFile.length() > totalForPublish
        ) {
            runCatching {
                RandomAccessFile(partFile, "rw").use { it.setLength(totalForPublish) }
            }
        }
        val publishBytesNeeded = totalForPublish ?: partFile.length()
        if (spacePreflight.availableBytes(partDir) < publishBytesNeeded) {
            healLog.log("core-engine", "PUBLISH_NO_SPACE", "PAUSED", "APP_ALIVE")
            pauseWithReason(current.id, "OUT_OF_SPACE", handle)
            return finalizePause(current, handle)
        }
        try {
            // B16 (CP-ENG-3, P2-ENG-2): the publish progress — the
            // publish copy is a full read of the `.part` plus a
            // MediaStore write with no Progress anywhere on the path,
            // so a 500 MB publish froze the row at 100% / 0.0 MB/s.
            // The publisher reports copied bytes; this tick emits
            // them with the live copy rate on the normal tick
            // interval. `downloadedBytes` stays the completed video
            // bytes — the publish adds no new download bytes, so the
            // bar never regresses.
            val publishRow = current
            val publishStartMs = nowMs()
            var publishProgressAtMs = publishStartMs
            var publishProgressBytes = 0L
            val publishProgress: (Long, Long?) -> Unit = { copied, _ ->
                val now = nowMs()
                if (now - publishProgressAtMs >= deviceProfile.progressTickIntervalMs) {
                    val elapsed = (now - publishProgressAtMs).coerceAtLeast(1)
                    val bps = (copied - publishProgressBytes) * 1_000 / elapsed
                    emitProgressNow(
                        publishRow.id,
                        DownloadEvent.Progress(
                            downloadedBytes = publishRow.downloadedBytes,
                            totalBytes = publishRow.totalBytes,
                            bytesPerSecond = bps,
                            perPartPercents = singleStreamPercents(publishRow.downloadedBytes, publishRow.totalBytes),
                        ),
                    )
                    publishProgressBytes = copied
                    publishProgressAtMs = now
                }
            }
            val result = publisher.publish(
                partFile = partFile,
                fileName = publishFileName,
                mimeType = current.mimeType,
                totalBytes = current.totalBytes,
                expectedHash = current.expectedHash,
                relativePath = relativePath,
                onProgress = publishProgress,
                onPendingEntry = { uri ->
                    // Record the pending entry BEFORE the copy starts, so a
                    // crash during PUBLISHING is recoverable (FR-020).
                    // Synchronous (no launch): the row must carry the URI
                    // before the copy proceeds, or a crash would orphan it.
                    val latest = repository.get(current.id)
                    if (latest != null) {
                        repository.update(
                            latest.copy(
                                publishState = PublishState.PENDING_ENTRY,
                                publishedUri = uri,
                                updatedAt = nowMs(),
                            ),
                        )
                    }
                },
            )
            // CI-fix-34: the published copy exists now, so the
            // segments are unneeded on every exit path from here
            // (complete, cancel, or a later publish-step failure) —
            // and a crash past this point still recovers, because
            // re-publish reads the `.part`, never the segments.
            onPublished?.let { cleanup ->
                runCatching { cleanup() }.onFailure {
                    healLog.log("core-engine", "PLAYLIST_CLEANUP_FAILED", "REPORTED", "APP_ALIVE")
                }
            }
            if (handle.cancelRequested) {
                publisher.deletePending(result.publishedUri)
                return finalizeCancel(current, handle)
            }
            transition(current, DownloadStatus.PUBLISHING)
            val done = (repository.get(current.id) ?: return).copy(
                status = DownloadStatus.COMPLETED,
                publishedUri = result.publishedUri,
                publishState = PublishState.DONE,
                actualHash = result.actualHash,
                fileName = result.finalFileName,
                destination = relativePath,
                errorReason = null,
                // Phase 2.4 (T040/FR-011): success resets the queue-level
                // re-try counter. `retryCount` is NOT reset here: it is the
                // per-episode attempt count, and the pre-existing tests
                // (ErrorHarnessTest, EngineFaultTest) assert it survives a
                // retried completion as the record of the episode; it is
                // reset when a fresh episode starts (re-queue, pause,
                // manual retry), not on success.
                queueRetryCount = 0,
                nextRetryAt = null,
                updatedAt = nowMs(),
            )
            repository.update(done)
            emit(current.id, DownloadEvent.Completed(result.publishedUri, result.actualHash))
            // Phase 6.3 (T031, FR-636): the completion-time hash-index
            // write — whole-file SHA-256 + partial hash, both computed
            // in the publish pass (no extra read). The lookup runs
            // first: a row owned by another download is an exact
            // duplicate (emitted, never blocking); the newest
            // completion owns the row either way.
            hashIndexDao?.let { dao ->
                val existing = runCatching { dao.getBySha(result.actualHash) }.getOrNull()
                runCatching {
                    dao.upsert(
                        HashIndexEntity(
                            sha256 = result.actualHash,
                            downloadId = current.id,
                            sizeBytes = current.totalBytes ?: partFile.length(),
                            partialHash = result.partialHash,
                        ),
                    )
                }
                if (existing != null && existing.downloadId != current.id) {
                    emit(
                        current.id,
                        DownloadEvent.DuplicateDetected(existing.downloadId, result.actualHash),
                    )
                }
            }
            // Phase 2.6 (T035/FR-604/FR-605): the completion consumer. A
            // clean completion earns the host one connection back
            // (ceiling = tier max / 128); a run that shed connections on
            // host-limit evidence does NOT raise the limit it just
            // lowered (SC-6.1 — the row must still read the settled
            // limit after such a run; a later clean completion raises it
            // again, US-6.2). Throughput is recorded whenever the run
            // was unthrottled, evidence or not; throttled runs pass null.
            // A failed download raises nothing — see [failRow].
            val host = HostWaitRegistry.hostOf(done.finalUrl ?: done.url)
            if (host != null) {
                hostHistory?.recordCompletion(
                    host,
                    throughputSample(done, handle),
                    nowMs(),
                    raiseLimit = !handle.hostLimitEvidenceSeen,
                )
            }
            try {
                partFile.delete()
            } catch (_: Exception) {
            }
            reportHealth(Health.OK, null)
            // Phase 2.12 (T087): a completion removes the row from the
            // snapshot — a snapshot moment.
            noteStateChange()
        } catch (e: PublishException) {
            failRow(current, e.reason)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportHealth(Health.FAILED, "PUBLISH_FAILED")
            failRow(current, "PUBLISH_FAILED")
        }
    }

    private suspend fun finalizePause(row: DownloadEntity, handle: WorkerHandle) {
        // Finalization must complete even when the worker job was cancelled
        // to wake it (pause during a retry delay): run under NonCancellable.
        withContext(NonCancellable) {
            val current = repository.get(row.id) ?: return@withContext
            // CI-fix-38 round 2 (failure 1): ownership — only the
            // currently-registered worker may finalize a pause. A
            // zombie (pause-timeout) worker whose handle resume()
            // force-removed must NOT write PAUSED over a row a fresh
            // worker now owns: its runWorker CancellationException
            // catch and its Paused outcome both land here, and an
            // unguarded write flips the fresh worker's RUNNING row
            // back to PAUSED, so the fresh worker's publish then
            // drops on the illegal PAUSED → VERIFYING transition
            // and the row strands. The same guard covers the
            // stream/parallel zombie, whose pause checks already
            // read its own handle and whose finalize would otherwise
            // flip the fresh row the same way. Every legitimate
            // caller passes the registered handle (pause()'s force
            // path, the runWorker catch, runPlaylist, the
            // stream/parallel pause paths, publishStep's NeedsSpace
            // path), so the guard only ever skips a zombie — or a
            // pause/resume race the resume already won, which must
            // not be undone either.
            if (workers[row.id] !== handle) return@withContext
            if (current.status == DownloadStatus.RUNNING || current.status == DownloadStatus.RETRY_WAIT) {
                // Phase 2.4 (T013/FR-019): a pause is a user decision, not a
                // failure — the interrupted episode's retry count is
                // discarded, so resuming starts a fresh episode.
                repository.update(
                    current.copy(
                        status = DownloadStatus.PAUSED,
                        retryCount = 0,
                        nextRetryAt = null,
                        updatedAt = nowMs(),
                    ),
                )
                emit(row.id, DownloadEvent.StateChanged(DownloadStatus.PAUSED))
                // Spec 025 G2 (§26): the pause writes the final resume
                // snapshot — the record is what the next resume reads.
                runCatching { snapshotResumeRecord(row.id, nowMs()) }
            }
        }
        // Phase 2.11 (T063): a pause ends the episode — the resume
        // backoff resets (a later resume starts fresh).
        resumeAttempts.remove(row.id)
        // CI-fix-38 (Fix 1a): the handle is NOT removed here.
        // `runWorker`'s finally always removes it by (key, value)
        // when the worker unwinds — every finalizePause call site
        // except pause()'s force-finalize runs inside runWorker, so
        // the finally covers them. Removing it here made a worker
        // whose join timed out INVISIBLE while still alive: the row
        // was PAUSED but `isPaused(id)` (which reads the `workers`
        // map) answered false, so the zombie finished the download
        // and its publish silently dropped on the illegal
        // PAUSED → VERIFYING transition — while resume() started a
        // second live worker on the same row. Keeping the handle
        // registered (marked paused) until the worker's finally
        // removes it keeps the zombie visible: its pause checks
        // answer true and it takes the Paused outcome instead of
        // AllDone. resume()/forceStart() wait the stale handle out
        // (see clearStaleWorkerHandle) before starting a fresh one.
        // CI-fix-38 round 2 (failure 1): keeping the handle
        // registered is NOT sufficient on its own — resume()'s
        // clearStaleWorkerHandle force-removes it before the fresh
        // worker starts, so a zombie that read its pause flag off
        // the map went blind at exactly that moment. The zombie
        // now reads its OWN handle (EnginePlaylistHost holds it),
        // and finalizePause itself is ownership-guarded above: a
        // zombie finalizes nothing once a fresh handle owns the row.
        maybeStopHost()
    }

    private suspend fun finalizeCancel(row: DownloadEntity, handle: WorkerHandle) {
        withContext(NonCancellable) {
            val current = repository.get(row.id) ?: return@withContext
            deletePartAndPending(current)
            // Spec 025 G2 (§26): a cancelled download never resumes —
            // its resume record dies with it (the .part file is gone).
            runCatching { repository.deleteResumeRecord(row.id) }
            if (current.status != DownloadStatus.CANCELLED) {
                repository.update(
                    // Phase 2.7 (FR-706/T040): a cancelled publish must not
                    // leave a dangling pending-entry reference on the row —
                    // the entry was just deleted above; the row must not
                    // keep pointing at it.
                    current.copy(
                        status = DownloadStatus.CANCELLED,
                        updatedAt = nowMs(),
                        publishState = if (current.publishState == PublishState.PENDING_ENTRY) {
                            PublishState.NONE
                        } else {
                            current.publishState
                        },
                        publishedUri = if (current.publishState == PublishState.PENDING_ENTRY) {
                            null
                        } else {
                            current.publishedUri
                        },
                    ),
                )
                emit(row.id, DownloadEvent.StateChanged(DownloadStatus.CANCELLED))
            }
        }
        // Phase 2.11 (T063): a cancel ends the episode — the resume
        // backoff resets.
        resumeAttempts.remove(row.id)
        workers.remove(row.id, handle)
        maybeStopHost()
    }

    private suspend fun deletePartAndPending(row: DownloadEntity) {
        try {
            File(row.partPath).delete()
        } catch (_: Exception) {
        }
        row.publishedUri?.let { uri ->
            if (row.publishState == PublishState.PENDING_ENTRY) {
                publisher.deletePending(uri)
            }
        }
    }

    private fun maybeStopHost() {
        if (workers.isEmpty()) {
            try {
                executionHost?.stop()
            } catch (_: Exception) {
            }
        }
    }

    /** Probe with bounded retries (probe-level 429/503 honours Retry-After; other failures back off). */
    private suspend fun probeWithRetry(
        url: String,
        credential: CredentialRef? = null,
        proxyConfig: ProxyConfig? = null,
        row: DownloadEntity? = null,
    ): ProbeResult? {
        var attempt = 0
        while (true) {
            // Phase 2.4 (T043/FR-013): the host gate, as before every new request.
            awaitHostGate(url)
            // CI-fix-31 (F09-P0): the probe does blocking OkHttp
            // execute() — run 5 proved it throws
            // NetworkOnMainThreadException when the caller is Main
            // (the editor's Start enqueues from viewModelScope, so
            // enqueue → probeWithRetry ran on Main and the probe never
            // executed a real request). The probe I/O runs on the
            // engine's IO dispatcher regardless of the caller; the
            // worker paths already run there, so this is a no-op for
            // them. (probeFor's direct callers are all worker paths;
            // probeWithRetry is the choke point for the Main callers:
            // enqueue + the standalone probe().)
            val result = try {
                withContext(ioDispatcher) { probeFor(url, credential, proxyConfig, row) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // E2E run 3 (F09-P0): the probe used to fail silently —
                // the exception vanished and the row just went FAILED /
                // NETWORK_ERROR with no cause anywhere. Record the
                // transport cause (host + exception class/message; the
                // HealLog redacts any URL) so the next run can tell an
                // emulator-network failure from a host or engine one.
                // CI-fix-30: the same cause goes to logcat — run 4's
                // artifact had the Room entry but no exception class
                // or message, so the probe failure stayed unisolated.
                healLog.log(
                    "core-engine", "PROBE_FAILED", "EXCEPTION",
                    "host=${HostWaitRegistry.hostOf(url)} ${e::class.simpleName}: ${e.message}",
                )
                healLog.logDiagnostic(
                    "NeoDM/probe",
                    "host=${HostWaitRegistry.hostOf(url) ?: "unknown-host"} " +
                        "status=none reason=EXCEPTION exception=${e::class.simpleName}: ${e.message}",
                )
                return null
            }
            val failureReason = result.failureReason ?: return result
            val retryable = when (failureReason) {
                "NETWORK_ERROR", "RATE_LIMITED", "SERVICE_UNAVAILABLE" -> true
                else -> failureReason.startsWith("HTTP_5")
            }
            if (!retryable) return result
            // Phase 2.4 (T044/FR-013): a Retry-After on the probe binds the host.
            result.retryAfterMs?.let { waitMs ->
                HostWaitRegistry.hostOf(url)?.let { host -> hostWaitRegistry.record(host, waitMs) }
            }
            val waitMs = result.retryAfterMs
                ?: ErrorClassifier.backoffMs(attempt, random)
            attempt++
            if (attempt > ErrorClassifier.MAX_ATTEMPTS_PER_EPISODE) return result
            delayMs(waitMs)
        }
    }

    /**
     * Phase 3.14 (T100): switches [row] to [mirrorUrl] and restarts
     * it — the durable segments keep their bytes, so the new run
     * resumes the ranges from the mirror (whose validators the
     * provider already matched). The restart joins the winding-down
     * worker first (the handle is still registered while failRow runs
     * inside it), and a user pause/cancel in the meantime wins: the
     * restart fires only if the row is still QUEUED on this mirror.
     */
    private suspend fun switchToMirror(row: DownloadEntity, mirrorUrl: String) {
        runCatching {
            repository.update(
                row.copy(
                    status = DownloadStatus.QUEUED,
                    finalUrl = mirrorUrl,
                    nextRetryAt = null,
                    retryCount = 0,
                    queueRetryCount = 0,
                    errorReason = null,
                    updatedAt = nowMs(),
                ),
            )
        }
        healLog.log("core-engine", "MIRROR", "MIRROR_TRIED", "MIRROR: switched to alternate URL")
        emit(row.id, DownloadEvent.StateChanged(DownloadStatus.QUEUED, "MIRROR_TRIED"))
        noteStateChange()
        scope.launch {
            runCatching { workers[row.id]?.job?.join() }
            val again = runCatching { repository.get(row.id) }.getOrNull() ?: return@launch
            if (again.status == DownloadStatus.QUEUED && again.finalUrl == mirrorUrl) {
                startWorker(row.id)
            }
        }
    }

    /**
     * B7 (CP-ENG-6): a space gate that fires before any transfer
     * pauses the row instead of failing it. A full disk is transient
     * by nature — failing here would strand the download until a
     * manual retry and waste every durable byte's head start. A
     * paused row keeps its bytes
     * and is re-driven by the 2.12 auto-resume when space returns
     * (see [resumeIfSpaceAvailableInternal]) or by a manual resume.
     * The write mirrors [pauseWithReason] minus the worker handle —
     * these gates fire before any worker exists (enqueue) or before
     * the worker has transferred (start preflight) — and the
     * `runWorker` finally still removes the handle on return. The
     * stale `nextRetryAt` is cleared (a paused row has no wait
     * pending); `retryCount` is untouched — the 2.4 episode count
     * is owned by the retry ladder, not by a gate that never ran.
     */
    private suspend fun pauseForSpace(row: DownloadEntity) {
        val current = runCatching { repository.get(row.id) }.getOrNull() ?: return
        if (DownloadStateMachine.isTerminal(current.status)) return
        repository.update(
            current.copy(
                status = DownloadStatus.PAUSED,
                errorReason = "OUT_OF_SPACE",
                nextRetryAt = null,
                updatedAt = nowMs(),
            ),
        )
        emit(row.id, DownloadEvent.StateChanged(DownloadStatus.PAUSED, "OUT_OF_SPACE"))
        healLog.logDiagnostic(
            "NeoDM/download",
            "Space gate paused id=${row.id} status was ${current.status}",
        )
    }

    private suspend fun failRow(row: DownloadEntity, reason: String) {
        val current = runCatching { repository.get(row.id) }.getOrNull() ?: return
        if (DownloadStateMachine.isTerminal(current.status)) return
        if (!DownloadStateMachine.canTransition(current.status, DownloadStatus.FAILED)) return
        // Phase 3.14 (T100): a 404 means the file is gone from this
        // host, not from everywhere — try the next mirror before
        // failing. Only while the row is still on its primary URL
        // (finalUrl null or equal to url): one switch per download,
        // never a mirror loop. A 410 is LINK_EXPIRED, not a mirror
        // case — the LinkRefresher owns it.
        if (reason == "NOT_FOUND" &&
            (current.finalUrl == null || current.finalUrl == current.url)
        ) {
            val mirror = runCatching { mirrorProvider?.alternateUrl(current) }.getOrNull()
            if (mirror != null) {
                switchToMirror(current, mirror)
                return
            }
        }
        runCatching {
            repository.update(
                // Phase 2.7 (FR-706/T040): a failed publish must not leave
                // a dangling pending-entry reference on the row — the
                // publisher deletes the entry before this failure lands
                // (MediaStorePublisher/FakePublisher catch paths); the row
                // must not keep pointing at it, or the Doctor would
                // re-delete a dead entry on the next recovery. Safe to
                // gate on PENDING_ENTRY: no failRow path preserves a live
                // pending entry, and non-publish failures already carry
                // publishState NONE.
                current.copy(
                    status = DownloadStatus.FAILED,
                    errorReason = reason,
                    updatedAt = nowMs(),
                    publishState = if (current.publishState == PublishState.PENDING_ENTRY) {
                        PublishState.NONE
                    } else {
                        current.publishState
                    },
                    publishedUri = if (current.publishState == PublishState.PENDING_ENTRY) {
                        null
                    } else {
                        current.publishedUri
                    },
                ),
            )
        }
        // Phase 2.6 (T035/FR-604): a failed download raises nothing —
        // the learned limit is untouched. Only `lastOutcome` becomes
        // FAILED (and only when a row already exists — a failure never
        // creates a host row).
        val host = HostWaitRegistry.hostOf(current.finalUrl ?: current.url)
        if (host != null) hostHistory?.recordFailure(host, nowMs())
        emit(row.id, DownloadEvent.Failed(reason))
        // Phase 2.12 (T087): a terminal state change is a snapshot moment.
        noteStateChange()
    }

    /** Validated transition (invalid ones are logged, never silently accepted). */
    private suspend fun transition(
        row: DownloadEntity,
        to: DownloadStatus,
    ): DownloadEntity? {
        if (!DownloadStateMachine.canTransition(row.status, to)) {
            healLog.log(
                "core-engine",
                "INVALID_TRANSITION",
                "REPORTED",
                "APP_ALIVE",
            )
            return null
        }
        // Gate fix 2026-11-27: status-only write. A whole-row update
        // here carried the caller's (possibly stale) row and silently
        // reverted a concurrent targeted write — the worker-start
        // transition restored a 4 MiB cap a test had just set to 2 MiB.
        // No caller relies on transition() persisting non-status fields
        // (all callers pass a DB-fresh row and use only the returned
        // status), so the return value is unchanged.
        val now = nowMs()
        val updated = row.copy(status = to, updatedAt = now)
        repository.setStatus(row.id, to, now)
        emit(row.id, DownloadEvent.StateChanged(to))
        return updated
    }

    private fun trustedOffset(row: DownloadEntity): Long {
        val file = File(row.partPath)
        if (row.partPath.isEmpty() || !file.exists()) return 0
        return minOf(file.length(), row.downloadedBytes)
    }

    private fun reportHealth(health: Health, reason: String?) {
        try {
            healthBus.report(HealthReport("core-engine", health, reason, nowMs()))
        } catch (_: Exception) {
            // Reporting health never throws.
        }
    }

    /**
     * B16 (CP-ENG-3): the non-suspending Progress emit for blocking
     * copy loops (the publish copy, the remux copy) — a Progress
     * event must NEVER suspend a worker, and a blocking
     * `InputStream` / `MediaExtractor` loop has no suspension point
     * to call the suspending [emit] from. This is the Progress
     * branch of [emit] exactly, extracted so the blocking loops can
     * call it directly (the playlist path reaches it through
     * `PlaylistHost.emitProgressNow`).
     */
    private fun emitProgressNow(id: Long, event: DownloadEvent.Progress) {
        // Phase 3.2 (T006/Q4): the live rate rides on the worker handle
        // so observeAll can merge it without a per-row flow. Only
        // Progress carries a rate; any other event leaves the last rate
        // untouched (a stall keeps showing its last measured rate until
        // the next progress tick, never a fabricated 0 mid-transfer).
        workers[id]?.lastBytesPerSecond = event.bytesPerSecond
        workers[id]?.lastPerPartPercents = event.perPartPercents
        // Build 14 phone verdict, Bug 1 (2026-12-11): the skip
        // position rides the same choke point — a normal tick
        // carries 0 / 0 and clears a finished skip, so a stale
        // "Resuming…" can never linger past the skip.
        workers[id]?.lastSkippedBytes = event.skippedBytes
        workers[id]?.lastSkipTotalBytes = event.skipTotalBytes
        // Spec 025 gap-fix (2026-12-03, P0): a Progress emit must
        // NEVER suspend a worker — `tryEmit` returns immediately
        // (dropping the stalest buffered event when full) instead of
        // parking the caller. The fields above are already updated,
        // so a dropped event loses nothing the UI cannot re-derive.
        events.tryEmit(id to event)
    }

    private suspend fun emit(id: Long, event: DownloadEvent) {
        if (event is DownloadEvent.Progress) {
            // The Progress paths all funnel through here (or through
            // `emitProgressNow` directly, for the blocking copy
            // loops): segment `maybeEmit` (which holds its mutex
            // across this call), the single-stream read loop, the
            // audio leg, and the playlist tier emitter via
            // `host.emit`.
            emitProgressNow(id, event)
            return
        }
        // Non-Progress events keep the suspending emit: under
        // DROP_OLDEST it never suspends either (oldest drops instead),
        // but the call still delivers to an active collector before
        // returning whenever the buffer has room.
        events.emit(id to event)
    }

    /**
     * CI-fix-40 Lane B round 2 (2026-12-05): the startup async is
     * created HERE — the last initializer in the class body — not
     * in the `ready` property initializer (the original eager form,
     * which raced construction) and not in a `by lazy` delegate
     * (Lane B-A's form, which broke the eager-startup contract).
     * Kotlin runs property initializers and `init` blocks in
     * declaration order, so by the time this block runs every field
     * is initialized — `networkWaitReasons` (:1625),
     * `resumeAttempts` (:1622), the policy flags — and no async work
     * can ever read a field that still holds its JVM default. That
     * closes the Lane B-A race for the WHOLE class (present fields
     * and any future field added after `ready`), exactly like the
     * lazy form did. (B16 removed the `directRemuxStep` lazy val
     * named here before — the remux step is now constructed per
     * publishStep run, so there is no lazy field left to list.)
     *
     * Unlike the lazy form, startup timing is unchanged: the async
     * is created EAGERLY during construction, so the startup
     * reconcile runs at construction exactly as it did before
     * CI-fix-40 (RecoveryTest and EngineHarnessTest both rely on
     * that eager contract). No caller has to await anything first.
     */
    init {
        ready = scope.async(ioDispatcher) {
            // Phase 2.5 (T023, contracts §1.8/§1.9): observe the global-cap
            // and full-speed-when-away Flows live. The collectors are
            // children of `scope`, not of this async, so they keep running
            // after reconcile finishes; the next acquire uses the new rate
            // (existing tokens kept, capacity recomputed by the bucket).
            if (engineSettings != null) {
                scope.launch {
                    engineSettings.globalSpeedLimitBps.collect { limiter.setGlobalRate(it) }
                }
                scope.launch {
                    engineSettings.fullSpeedWhenAway.collect { fullSpeedWhenAwayEnabled = it }
                }
                // Phase 2.13 (T104): live read of the charging-only option.
                scope.launch {
                    engineSettings.chargingOnlyDownloads.collect { chargingOnlyEnabled = it }
                }
            }
            // Build-13 phone verdict (2026-12-11): seed the three
            // policy flags from the settings store BEFORE reconcile
            // starts anything. The fields default permissive
            // (wifiOnlyGlobal=false, allowMeteredGlobal=true) while
            // the setting default is Wi-Fi-only ON (S12) — and the
            // policy observers launch only AFTER reconcile, so a
            // republished/promoted start in that window could
            // transfer on cellular against Wi-Fi-only ON. `.first()`
            // returns immediately on the StateFlow-backed fakes and
            // promptly on the DataStore flows; a read failure keeps
            // the defaults and is logged (the observers below still
            // pick the live values up).
            if (engineSettings != null) {
                runCatching {
                    wifiOnlyGlobal = engineSettings.wifiOnlyGlobal.first()
                    allowMeteredGlobal = engineSettings.allowMeteredGlobal.first()
                    stopOnRoaming = engineSettings.stopOnRoaming.first()
                }.onFailure {
                    healLog.log(
                        "core-engine", "POLICY_SEED_FAILED", "REPORTED",
                        it.message ?: it.javaClass.simpleName,
                    )
                }
            }
            try {
                // Phase 2.12 (T086): the Doctor owns startup when one is
                // wired (an explicit [doctor] from tests, or one built
                // from the journal snapshot + database in production) —
                // health check, snapshot rebuild when corrupt, reconcile
                // (time-budgeted, large repairs in the background). Without
                // a Doctor the legacy inline path runs exactly as before.
                val activeDoctor = doctor
                    ?: if (journalSnapshot != null || database != null) buildDoctor() else null
                val republishIds: List<Long>
                // Spec 025 G2 (§11): the ids reconcile rested at PAUSED
                // because the download was killed mid-flight — the
                // smart-download resume step below re-queues them when the
                // pref is on. The legacy path reads them off the report;
                // the Doctor path reads them off its outcome (which now
                // carries them — see DoctorReconcileOutcome).
                var killedRunningIds: List<Long> = emptyList()
                if (activeDoctor != null) {
                    val doctorReport = activeDoctor.runAtStartup()
                    when (doctorReport.health) {
                        DoctorHealth.CHECK_TIMED_OUT -> {
                            databaseHealthy = false
                            reportHealth(Health.FAILED, "DB_CHECK_TIMEOUT")
                            healLog.log("core-engine", "DB_CHECK_TIMEOUT", "REPORTED", "APP_ALIVE")
                            return@async
                        }
                        DoctorHealth.CORRUPT -> when (val rebuilt = doctorReport.rebuilt) {
                            is DoctorRebuildOutcome.FailedSafe,
                            DoctorRebuildOutcome.NothingToRebuild -> {
                                databaseHealthy = false
                                reportHealth(Health.FAILED, "DB_CORRUPT")
                                healLog.log("core-engine", "DB_CORRUPT", "REPORTED", "APP_ALIVE")
                                return@async
                            }
                            is DoctorRebuildOutcome.Rebuilt -> {
                                // The database is fresh and reconcile already
                                // ran inside the Doctor. The user is told on
                                // the HealthBus (the RebuildNotifier posts
                                // it) and on the Self-heal activity screen
                                // (the Doctor's DB_REBUILD HealLog entry).
                                reportHealth(Health.DEGRADED, "DB_REBUILT")
                            }
                            null -> {
                                databaseHealthy = false
                                reportHealth(Health.FAILED, "DB_CORRUPT")
                                return@async
                            }
                        }
                        DoctorHealth.HEALTHY -> Unit
                    }
                    // A reconcile that went to the background re-publishes
                    // on the next start (its rows are still VERIFYING then);
                    // nothing is lost by not starting them now.
                    republishIds = doctorReport.reconcile?.republishIds.orEmpty()
                    killedRunningIds = doctorReport.reconcile?.killedRunningIds.orEmpty()
                } else {
                    when (val health = healthCheck?.invoke()) {
                        null, DatabaseHealth.Healthy -> Unit
                        is DatabaseHealth.Corrupt -> {
                            databaseHealthy = false
                            reportHealth(Health.FAILED, "DB_CORRUPT")
                            healLog.log("core-engine", "DB_CORRUPT", "REPORTED", "APP_ALIVE")
                            return@async
                        }
                        DatabaseHealth.CheckTimedOut -> {
                            databaseHealthy = false
                            reportHealth(Health.FAILED, "DB_CHECK_TIMEOUT")
                            healLog.log("core-engine", "DB_CHECK_TIMEOUT", "REPORTED", "APP_ALIVE")
                            return@async
                        }
                    }
                    republishIds = runRecoveryStep().also { report ->
                        killedRunningIds = report.perDownload
                            .filter { it.finding == RecoveryFindingKind.KILLED_RUNNING }
                            .map { it.downloadId }
                    }.republishIds
                }
                // Journal snapshot (T087): a fresh snapshot at startup —
                // forced, so the rebuild source exists even when the last
                // write was recent.
                noteStateChange(force = true)
                // Disk-full auto-resume on engine start (T091).
                resumeIfSpaceAvailableInternal()
                // Phase 3.5 (T044): cap-period auto-resume on engine start —
                // WAITING_LIMIT rows whose period rolled over restart
                // without a user tap (the cap paused them, not a crash).
                resumeLimitParked()
                // Spec 025 G2 (§26): a new session retries fresh — the
                // `retriedInSession` flag resets for every row at engine
                // start (a retry in the new session sets it again).
                runCatching { repository.clearRetriedInSession() }
                // Spec 025 G2 (§11): "smart download" — resume the rows
                // killed mid-flight (reconcile rested them at PAUSED) when
                // the pref is on. The re-queued rows join the normal
                // promotion below (same row ID, same byte count); the
                // network policy collectors still park any row the live
                // network does not allow. Off (or no settings wired) =
                // the old behaviour: the rows rest PAUSED until the user
                // resumes them.
                resumeInterruptedAfterKill(killedRunningIds)
                for (id in republishIds) startWorker(id)
                // Phase 2.4 (T032/FR-012, T040): REFRESHING_LINK rows re-enter
                // the refresh wait — LinkExpired is re-emitted once per engine
                // start so the expiry notification is re-posted once — and
                // QUEUED re-try rows whose nextRetryAt is already past are
                // startable by a later engine start. Recovery itself never
                // auto-starts them; this engine start does.
                for (row in repository.getByStatus(DownloadStatus.REFRESHING_LINK)) {
                    emit(row.id, DownloadEvent.LinkExpired(row.referrer, row.fileName, row.totalBytes, row.etag))
                    if (linkRefresher == null) {
                        failRow(row, "LINK_EXPIRED")
                    } else {
                        launchRefreshAwait(row)
                    }
                }
                // Phase 3.4 (T034, FR-3.4-02/03): engine start promotes every
                // queue — due re-try rows restart in priority order, up to each
                // queue's cap, and a row with a future nextRetryAt is never
                // promotable (the 2.4 rule, replicated in QueuePromotion).
                // Recovery itself still starts nothing; this engine start does,
                // through the dispatcher. The old loop started due rows
                // directly, without a cap.
                promoteAllQueues()
                // Phase 2.11 (T063/T065/T069): observe the network policy
                // and the two global network rules live. The collectors are
                // children of `scope`, not of this async, so they keep
                // running after reconcile finishes. They launch AFTER
                // reconcile: re-evaluation reads and writes rows, and must
                // never race the startup clamp. The snapshot flow emits its
                // current value on collect, so a WAITING_NETWORK row that
                // is already eligible schedules its resume at startup
                // (FR-1108: recovery leaves it waiting; the policy — not
                // recovery — restarts it). With no policy wired the engine
                // behaves exactly as before (the collectors do not exist).
                if (networkPolicy != null) {
                    scope.launch {
                        networkPolicy.snapshot.collect { reevaluateNetworkPolicy(mergedSnapshot()) }
                    }
                    if (engineSettings != null) {
                        scope.launch {
                            engineSettings.wifiOnlyGlobal.collect {
                                val wasWifiOnly = wifiOnlyGlobal
                                wifiOnlyGlobal = it
                                // Build-13 phone verdict (2026-12-11):
                                // a row created while Wi-Fi-only was ON
                                // carries the editor's snapshot of the
                                // global in its own `wifiOnly` flag, so
                                // flipping the global OFF never
                                // un-parked it — the OR in
                                // evaluateNetworkPolicy kept waiting on
                                // the stale row flag, and only remove +
                                // re-add started it. On the ON→OFF flip,
                                // clear the flag on the rows parked with
                                // WIFI_ONLY (the repair for snapshotted
                                // rows; the editor no longer snapshots,
                                // so a `wifiOnly=true` after this fix is
                                // an explicit choice — and the global
                                // flip is the user saying "mobile data is
                                // allowed now", which wins). Then
                                // re-evaluate as before: the cleared rows
                                // schedule their staggered resume.
                                if (wasWifiOnly && !it) {
                                    clearSnapshottedWifiOnlyFlags()
                                }
                                reevaluateNetworkPolicy(mergedSnapshot())
                            }
                        }
                        scope.launch {
                            engineSettings.allowMeteredGlobal.collect {
                                allowMeteredGlobal = it
                                reevaluateNetworkPolicy(mergedSnapshot())
                            }
                        }
                        scope.launch {
                            engineSettings.stopOnRoaming.collect {
                                stopOnRoaming = it
                                reevaluateNetworkPolicy(mergedSnapshot())
                            }
                        }
                    }
                }
                // Phase 2.13 (T104): wire the pressure reactions. The
                // collectors are children of `scope`, so they keep running
                // after reconcile finishes. When the signals allow starts
                // again, exactly the pressure-deferred downloads resume —
                // nothing else is ever auto-started by a signal change.
                reactor?.collectIn(scope)
                if (deviceSignals != null) {
                    scope.launch {
                        deviceSignals.thermalStatus.collect {
                            if (canStartNewDownloads()) resumePressureDeferred()
                            // Phase 3.14 (T103): a thermal change is also a
                            // policy change — a cooled device un-parks
                            // THERMAL_LIMIT rows.
                            reevaluateNetworkPolicy(mergedSnapshot())
                        }
                    }
                    scope.launch {
                        deviceSignals.isCharging.collect {
                            if (canStartNewDownloads()) resumePressureDeferred()
                            // Phase 3.14 (T103): plugging in un-parks
                            // CHARGING_REQUIRED rows (staggered resume).
                            reevaluateNetworkPolicy(mergedSnapshot())
                        }
                    }
                    scope.launch {
                        deviceSignals.batteryPct.collect {
                            // Phase 3.14 (T103): crossing the minimum
                            // un-parks BATTERY_LOW rows.
                            reevaluateNetworkPolicy(mergedSnapshot())
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportHealth(Health.DEGRADED, "RECOVERY_FAILED")
                healLog.log("core-engine", "RECOVERY_FAILED", "REPORTED", "APP_ALIVE")
            }
        }
    }

    companion object {
        /** The fixed 429 back-off — a headerless 429 binds the host for 5 s in the host gate. */
        private const val RATE_LIMIT_BACKOFF_MS = 5_000L
        private const val CHECKPOINT_BYTES = 4L * 1024 * 1024
        /**
         * B-1 (phone verdict #3, 2026-12-04): bound on the link-refresh
         * await ([launchRefreshAwait]) — 5 minutes. Reason: the
         * production refresher opens the referer tab and waits for a
         * `DownloadListener` capture, which on a working connection
         * lands in seconds (probe connect timeout is 10 s; page loads
         * are seconds to tens of seconds), and even a slow page plus a
         * user tap stays well inside 5 minutes. Past that the tab is
         * dead (a tab-load crash ends the wait with no capture and no
         * tab-closed event — Bug A) or the user walked away, so the
         * refresh is not coming back: the row fails honestly as
         * FAILED / LINK_EXPIRED instead of stranding in
         * REFRESHING_LINK forever, and the user can Retry (fresh
         * enqueue) or Refresh-link manually (which opens a fresh tab
         * and is not bounded by this timeout). 1DM has no equivalent
         * bound to copy — its refresh is user-driven via the browser
         * (FEATURE_MAP §10), never a background await — so the value
         * is NeoDM's own: an order of magnitude above any automatic
         * capture, still bounded inside one session.
         */
        const val DEFAULT_REFRESH_TIMEOUT_MS = 300_000L
        /**
         * Sim run 5 (S01/S02/S03): the bound on `pause()`'s join of
         * the worker supervisor. 1DM never joins its worker on pause
         * at all — its service flips the row to PAUSED (state 106)
         * and releases the work + callbacks fire-and-forget, so a
         * stuck worker thread can never wedge the pause call chain
         * (`DownloadService.m3377`, `DownloadInfo.updateStatusOnPause`
         * in the 1DM decompile). NeoDM keeps the join (FR-024: pause
         * returns only after the checkpoint is committed) but bounds
         * it: past this the pause force-finalizes, so the row still
         * flips to PAUSED promptly and the UI call chain never hangs.
         * 10 s is an order of magnitude above a healthy unwind
         * (checkpoint + fsync, milliseconds) and below the 20 s stall
         * watchdog, so a timeout here always means a genuinely stuck
         * worker, never a slow checkpoint.
         */
        const val PAUSE_JOIN_TIMEOUT_MS = 10_000L
        /**
         * CI-13: connection-settle grace before a replacement worker
         * (split thief / stranded relaunch) opens its request. A
         * worker that just completed has closed its connection
         * client-side, but the host still counts that request until
         * its handler returns — launching the replacement in the
         * same supervisor tick lets the new request arrive while
         * the old one is still counted, so a host with a limit of
         * 4 transiently sees 5–7 concurrent connections even
         * though the engine never runs more than 4 live workers
         * (HostLimits limit-4 flake). 25 ms is far more than the
         * handler-return lag (a few ms) and negligible against a
         * multi-second download; it applies only to replacements,
         * never to the initial fan-out.
         */
        private const val REPLACEMENT_SETTLE_MS = 25L
        /** Shared-flow id for the [DownloadEvent.RecoveryReport] event (no download of its own). */
        private const val RECOVERY_REPORT_ID = -1L
        /** Phase 2.4 (FR-011): queue-level re-try delay, at least 30 s after the failure. */
        const val QUEUE_RETRY_DELAY_MS = 30_000L
        /** Phase 2.4 (FR-011): exactly 3 queue-level re-tries; FAILED on the 4th episode exhaustion. */
        const val MAX_QUEUE_RETRIES = 3
        /**
         * Phase 2.12 (T091, contracts §8.7): disk-full auto-resume
         * margin floor — free space must cover the remaining bytes +
         * max(64 MiB, 10% of remaining). Resuming into exactly-enough
         * space re-fills the disk mid-download and re-pauses (a flap).
         */
        const val DISK_FULL_RESUME_MARGIN_MIN_BYTES: Long = 64L * 1024 * 1024
    }
}

/**
 * B24: durable part fractions for one summary, segment-index order.
 * A DONE part reads 1f even when its length is unknown; an open-ended
 * part uses the row total for its length; a part with no computable
 * length reads 0f (its bytes still count in the aggregate, and the
 * card never invents a fill). Pure — unit-tested.
 */
internal fun summaryPartProgress(
    segments: List<SegmentEntity>,
    totalBytes: Long?,
): List<Float> = segments.sortedBy { it.segmentIndex }.map { segment ->
    if (segment.state == SegmentState.DONE) {
        1f
    } else {
        val endByte = segment.endByte
        val length = when {
            endByte != null -> endByte - segment.startByte + 1
            totalBytes != null -> totalBytes - segment.startByte
            else -> null
        }
        if (length == null || length <= 0L) {
            0f
        } else {
            (segment.downloadedBytes.coerceIn(0L, length).toFloat() / length.toFloat())
                .coerceIn(0f, 1f)
        }
    }
}

/**
 * B24: 1-based QUEUED positions per queue, in promotion order
 * (priority descending, then oldest first, then id for stability).
 * Non-queued rows are absent. Pure — unit-tested.
 */
internal fun summaryQueuePositions(rows: List<DownloadEntity>): Map<Long, Int> {
    val positions = mutableMapOf<Long, Int>()
    rows.filter { it.status == DownloadStatus.QUEUED }
        .groupBy { it.queueId }
        .values
        .forEach { queued ->
            queued.sortedWith(
                compareByDescending<DownloadEntity> { it.priority }
                    .thenBy { it.createdAt }
                    .thenBy { it.id },
            ).forEachIndexed { index, row -> positions[row.id] = index + 1 }
        }
    return positions
}

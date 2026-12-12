package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.CredentialStore
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.data.HostHistoryDao
import com.dreamsofts.neodm.data.HostHistoryEntity
import com.dreamsofts.neodm.data.HlsAesKey
import com.dreamsofts.neodm.data.HlsAesKeyStore
import com.dreamsofts.neodm.data.PlaylistSegmentCounts
import com.dreamsofts.neodm.data.PlaylistSegmentDao
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.network.CommonsFtpProbeClient
import com.dreamsofts.neodm.network.DownloadHttpClient
import com.dreamsofts.neodm.network.FtpProbeClient
import com.dreamsofts.neodm.network.FtpTransport
import com.dreamsofts.neodm.network.FtpsTransport
import com.dreamsofts.neodm.network.OkHttpProbeClient
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProxyClientFactory
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.BrowserUserAgentProvider
import com.dreamsofts.neodm.runtime.DefaultHealthBus
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceSignals
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.Doctor
import com.dreamsofts.neodm.runtime.FaultHooks
import com.dreamsofts.neodm.runtime.HealLog
import com.dreamsofts.neodm.runtime.HealLogSink
import com.dreamsofts.neodm.runtime.InMemoryModuleRegistry
import com.dreamsofts.neodm.runtime.JournalSnapshot
import com.dreamsofts.neodm.runtime.ModuleDescriptor
import com.dreamsofts.neodm.runtime.PresenceProvider
import com.dreamsofts.neodm.runtime.QueueCapStore
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import okhttp3.Call
import okhttp3.OkHttpClient

/**
 * Builds a real [EngineImpl] wired to fakes (in-memory Room, fake
 * publisher/preflight, scenario server) for the harness-backed engine
 * tests. Delays are recorded, never waited — retry timing is asserted
 * from [delays], not wall time.
 */
class EngineTestKit(
    val server: ScenarioServer,
    var deviceProfile: DeviceProfile = DeviceProfile(DeviceTier.MID, 2_000),
    var faultHooks: FaultHooks? = null,
    var linkRefresher: LinkRefresher? = null,
    var executionHost: ExecutionHost? = null,
    /** Engine settings (T006); the fake defaults the toggle off. Tests set it via [FakeEngineSettings]. */
    var engineSettings: EngineSettings = FakeEngineSettings(),
    /**
     * Dedicated worker dispatcher (T029); owned by the kit, closed in [close].
     * Phase 2.13 (T102): built from the kit's device profile — the bound
     * is the tier knob, so a HIGH kit gets the 128-worker pool the
     * T024a 128-connection proof needs (a MID-default pool would cap it
     * at 96 and the peak-worker assertion would fail).
     */
    val workerDispatcher: CoroutineDispatcher = newWorkerDispatcher(deviceProfile),
    /** Test doubles for the probe/download clients (T027 fakes); null = the real ones. */
    var probeClientOverride: ProbeClient? = null,
    var downloadClientOverride: Call.Factory? = null,
    /**
     * B16 (CP-ENG-3) test seam: the publisher for the main [engine]
     * (null = the kit's [FakePublisher]). The publish-progress leg
     * passes a throttled publisher here so the publish takes long
     * enough for Progress ticks to arrive mid-publish.
     * [engineWithRecordingWriter] keeps the fake (it is not the
     * publish-progress leg's engine).
     */
    var publisherOverride: Publisher? = null,
    /**
     * CI-fix-30 (F09) test seam: the browser UA fallback provider.
     * Null = the engine's default (no fallback — the old behaviour).
     */
    var browserUserAgentProvider: BrowserUserAgentProvider? = null,
    /** Harness PEM for tls-both tests (T024a); null = cleartext only. */
    var tlsCertPem: File? = null,
    /**
     * Stall-watchdog threshold for the engine under test. Default 2 s
     * (fast stall tests); SC-003 passes a longer value because it does
     * not test stalls — a cold first byte on 1.5 shared CPUs can exceed
     * 2 s and the retries would inflate the N+1 connection count.
     */
    var stallWatchdogThresholdMs: Long = 2_000,
    /**
     * B-1 (phone verdict #3): the link-refresh await bound for the
     * engine under test. Default is the production 5 min; the B-1
     * legs pass a short value (2 s) so the honest-failure leg runs
     * in seconds instead of minutes.
     */
    var refreshTimeoutMs: Long = EngineImpl.DEFAULT_REFRESH_TIMEOUT_MS,
    /** Phase 2.2 test seam: `false` runs the single-split baseline (SC-001). */
    var resplittingEnabled: Boolean = true,
    /**
     * Phase 2.5 test seam (contract §9.1, FR-017): `false` builds the
     * no-fsync variant — `SegmentWriter.force()` is a no-op while
     * checkpoints still commit — whose only purpose is proving the
     * durability ordering matters (T037–T038). Default `true`; the
     * production wiring ([com.dreamsofts.neodm.engine.di.EngineModule])
     * never passes the flag, so the variant can never leak into a build.
     */
    var fsyncEnabled: Boolean = true,
    /**
     * Phase 2.5 test seam: the presence source for the
     * full-speed-when-away bypass (T024). Null = the engine's default
     * (always present). Tests pass a test-controlled provider whose
     * `isPresent` they flip mid-download.
     */
    var presenceProvider: PresenceProvider? = null,
    /**
     * Phase 2.11 test seam: the connectivity source for the network
     * policy (T062/T064/T066/T068). Null = the engine's default (no
     * policy — every network allowed, as before 2.11). Tests pass a
     * test-controlled [FakeNetworkPolicy] whose snapshot they flip
     * mid-download.
     */
    var networkPolicy: NetworkPolicy? = null,
    /**
     * B-8 test seam: the queue data-cap store (Phase 3.5). Null = no
     * cap support wired (the engine's default — no download ever
     * parks for a limit). Tests pass a fake store to drive
     * WAITING_LIMIT parks and cap rollovers.
     */
    var queueCapStore: QueueCapStore? = null,
    /**
     * Phase 2.6 test seam: the host-history store. The kit owns one
     * in-memory DAO per kit by default; a test passes its own DAO to
     * share the table across engine instances (the restart leg: a new
     * engine over the same store must still see the learned rows).
     */
    var hostHistoryDao: HostHistoryDao = InMemoryHostHistoryDao(),
    /**
     * Phase 2.9 test seams: the credential store for FTP/FTPS logins
     * (null = anonymous-only, as in production before Phase 3.6) and
     * the TLS trust for FTPS (null = the platform default, which does
     * NOT trust the harness self-signed certificate — the untrusted
     * leg; tests pass a PEM-trusting context for the trusted leg).
     */
    var credentialStore: CredentialStore? = null,
    var ftpSslContext: SSLContext? = null,
    /**
     * Phase 2.12 test seams: the HealLog sink (null = in-memory log
     * only, as before), the mirror provider (null = no implementor —
     * the ladder skips the mirror step), the Doctor (null = the engine
     * builds one from [journalSnapshot] + the database pieces, or
     * runs the legacy inline path when neither exists), and the
     * journal snapshot (null = no snapshot writes or rebuilds).
     */
    var healLogSink: HealLogSink? = null,
    /**
     * CI-fix-31 (F09): records the logcat diagnostics (probe /
     * transfer lines, incl. the error-response evidence) for tests.
     * Null = diagnostics are dropped, as before.
     */
    var logcatRecorder: ((String, String) -> Unit)? = null,
    var mirrorProvider: MirrorProvider? = null,
    /**
     * Phase 3.14 (T097): the per-site rule source behind the request
     * headers, and the credential store they resolve through. Null =
     * no rules / no store (headers without credentials).
     */
    var siteRuleProvider: HeaderProfiles.SiteRuleProvider? = null,
    var doctor: Doctor? = null,
    var journalSnapshot: JournalSnapshot? = null,
    /**
     * Phase 3.4 test seam: the per-queue concurrency cap the engine reads
     * (`queueMaxConcurrent`). Null = no queue table yet / no cap wired, so
     * the engine uses its spec default (4). Tests pass a lambda to force
     * a serial queue (cap 1) or a custom cap.
     */
    var queueMaxConcurrent: ((Long?) -> Int?)? = null,
    /**
     * Phase 5.3 (T112/T113): the in-memory `playlist_segments` table
     * for playlist tests. Production wires the Room DAO via
     * [di.EngineModule]; the kit defaults to the in-memory one so a
     * playlist test never needs a database.
     */
    var playlistSegmentDao: PlaylistSegmentDao = InMemoryPlaylistSegmentDao(),
    /**
     * Spec 025 Batch F (UX-28): the HLS AES key store for playlist
     * tests (null = no stored keys — the engine falls through to
     * the network fetch). Tests pass a fake store to prove the
     * stored key wins over the network.
     */
    var hlsAesKeyStore: HlsAesKeyStore? = null,
    /**
     * Phase 2.13 test seams: the read-buffer pool (null = the kit
     * builds one from the device profile, exactly like production)
     * and the device signals (null = no reactions, as before 2.13).
     * Tests pass a [FakeDeviceSignals] to drive thermal / battery /
     * trim reactions.
     */
    var bufferPool: BufferPool? = null,
    var deviceSignals: DeviceSignals? = null,
) : AutoCloseable {
    val tempDir: File = Files.createTempDirectory("neodm-engine-test").toFile()
    val partDir: File = File(tempDir, "parts").apply { mkdirs() }
    val publishedDir: File = File(tempDir, "published").apply { mkdirs() }
    val repository = InMemoryRepository()
    /** Phase 2.13: the pool the engine under test reads from (observable: reuse/miss counts). */
    val pool: BufferPool = bufferPool ?: BufferPool(
        bufferSizeBytes = deviceProfile.bufferSizeBytes,
        maxPooled = deviceProfile.maxConcurrentWorkers + 2,
    )
    val publisher = FakePublisher(publishedDir, pool)
    val spacePreflight = FakeSpacePreflight()
    // Gate fix 2026-11-28: a plain mutableList loses entries when the
    // engine's resume jobs add concurrently from several Default-
    // dispatcher threads (the network-loss test recorded 1 delay for 3
    // parked downloads — two adds were lost in an ArrayList resize
    // race). Synchronized: every delayMs call is recorded.
    val delays = Collections.synchronizedList(mutableListOf<Long>())
    val healthEvents = mutableListOf<String>()
    /** Phase 2.6: the learned-limits side of [hostHistoryDao]. */
    val hostHistory: HostHistory = HostHistory(
        hostHistoryDao,
        deviceProfile.tier,
    ) { engineSettings.manyConnections.first() }
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val registry = InMemoryModuleRegistry().also {
        it.register(ModuleDescriptor("core-engine", safeModeEligible = true))
    }
    val healthBus = DefaultHealthBus(registry, onLog = { healthEvents.add(it) })
    /** Phase 2.12 test seam: a sink makes HealLog entries observable to the test. */
    val healLog = HealLog(healLogSink, logcatRecorder)

    /**
     * Phase 2.10 test seam: the probe base client, kept as a val so
     * the proxy factory can be built from the same client the probe
     * path uses (including the TLS-trusting variant).
     */
    val baseProbeOkHttp: OkHttpClient = run {
        val base = OkHttpClient.Builder().followRedirects(false).build()
        if (tlsCertPem != null) HarnessTls.trusting(base, tlsCertPem!!) else base
    }

    val probeClient: ProbeClient = probeClientOverride ?: OkHttpProbeClient(baseProbeOkHttp)
    val downloadClient: Call.Factory = downloadClientOverride ?: run {
        val base = DownloadHttpClient.create()
        if (tlsCertPem != null) HarnessTls.trusting(base, tlsCertPem!!) else base
    }

    /**
     * Phase 2.10 test seam: the proxy factory, built from the kit's
     * effective base clients. Null when a test passes a non-OkHttp
     * download factory (the factory needs `newBuilder()`): those tests
     * never configure a proxy, so the engine falls back to its
     * pre-2.10 path exactly.
     */
    val proxyClientFactory: ProxyClientFactory? =
        (downloadClient as? OkHttpClient)?.let { download ->
            // The FTPS context is passed through too: without it an
            // FTPS download via a SOCKS proxy would trust only the
            // default roots (no harness test cert) and fail the TLS
            // handshake, while the direct FTPS adapter trusts it.
            ProxyClientFactory(download, baseProbeOkHttp, credentialStore, ftpSslContext)
        }

    /** Phase 2.9: the FTP/FTPS transports (adapters) + probe, wired from the kit's seams. */
    val transports: List<Transport> = listOf(
        FtpTransportAdapter(FtpTransport(credentialStore)),
        FtpsTransportAdapter(FtpsTransport(credentialStore, ftpSslContext)),
    )
    val ftpProbeClient: FtpProbeClient = CommonsFtpProbeClient(credentialStore, ftpSslContext)

    val engine: EngineImpl = EngineImpl(
        repository = repository,
        probeClient = probeClient,
        downloadClient = downloadClient,
        partDir = partDir,
        deviceProfile = deviceProfile,
        healthBus = healthBus,
        healLog = healLog,
        spacePreflight = spacePreflight,
        publisher = publisherOverride ?: publisher,
        recovery = Recovery(
            repository,
            partDir,
            deletePending = { uri -> publisher.deletePending(uri) },
            // B10 (CP-ENG-2): the playlist-aware clamp + republish
            // test read the kit's in-memory `playlist_segments`
            // table (the same DAO the engine's coordinator uses).
            playlistSegmentDao = playlistSegmentDao,
        ),
        linkRefresher = linkRefresher,
        executionHost = executionHost,
        faultHooks = faultHooks,
        scope = scope,
        delayMs = { delays.add(it) },
        // Short watchdog in tests: a stalled attempt must recover in ~2 s,
        // not the production 20 s, or the full retry sequence outruns the
        // tests' 60 s observation window (see EngineImpl docs).
        stallWatchdogThresholdMs = stallWatchdogThresholdMs,
        refreshTimeoutMs = refreshTimeoutMs,
        resplittingEnabled = resplittingEnabled,
        fsyncEnabled = fsyncEnabled,
        engineSettings = engineSettings,
        workerDispatcher = workerDispatcher,
        presenceProvider = presenceProvider,
        networkPolicy = networkPolicy,
        hostHistory = hostHistory,
        transports = transports,
        ftpProbeClient = ftpProbeClient,
        proxyClientFactory = proxyClientFactory,
        // Phase 2.12: mirror (null = hook, no implementor), the
        // Doctor (null = built from the snapshot pieces or the legacy
        // inline path), and the journal snapshot (null = no writes).
        mirrorProvider = mirrorProvider,
        credentialStore = credentialStore,
        siteRuleProvider = siteRuleProvider,
        // CI-fix-30 (F09): the browser UA fallback (null = no fallback).
        browserUserAgentProvider = browserUserAgentProvider,
        doctor = doctor,
        journalSnapshot = journalSnapshot,
        // Phase 2.13: the shared buffer pool + live device signals.
        bufferPool = pool,
        deviceSignals = deviceSignals,
        // Phase 3.4: the per-queue concurrency cap (null = spec default 4).
        queueMaxConcurrent = queueMaxConcurrent,
        // B-8: the queue data-cap store (null = no cap support wired).
        queueCapStore = queueCapStore,
        // Phase 5.3 (T112/T113): the playlist segment DAO.
        playlistSegmentDao = playlistSegmentDao,
        // Spec 025 Batch F (UX-28): the HLS AES key store (null = no
        // stored keys — the engine falls through to the network fetch).
        hlsAesKeyStore = hlsAesKeyStore,
    )

    /** Engine wired with a recording writer (durability-ordering tests). */
    fun engineWithRecordingWriter(events: MutableList<String>): EngineImpl = EngineImpl(
        repository = repository,
        probeClient = probeClient,
        downloadClient = downloadClient,
        partDir = partDir,
        deviceProfile = deviceProfile,
        healthBus = healthBus,
        healLog = healLog,
        spacePreflight = spacePreflight,
        publisher = publisher,
        recovery = Recovery(
            repository,
            partDir,
            deletePending = { uri -> publisher.deletePending(uri) },
            // B10 (CP-ENG-2): as above — the recording-writer engine
            // gets the same playlist-aware Recovery.
            playlistSegmentDao = playlistSegmentDao,
        ),
        linkRefresher = linkRefresher,
        executionHost = executionHost,
        faultHooks = faultHooks,
        scope = scope,
        delayMs = { delays.add(it) },
        stallWatchdogThresholdMs = stallWatchdogThresholdMs,
        refreshTimeoutMs = refreshTimeoutMs,
        resplittingEnabled = resplittingEnabled,
        writerFactory = { file -> RecordingSegmentWriter(file, events, fsyncEnabled) },
        fsyncEnabled = fsyncEnabled,
        engineSettings = engineSettings,
        workerDispatcher = workerDispatcher,
        presenceProvider = presenceProvider,
        networkPolicy = networkPolicy,
        hostHistory = hostHistory,
        transports = transports,
        ftpProbeClient = ftpProbeClient,
        proxyClientFactory = proxyClientFactory,
        mirrorProvider = mirrorProvider,
        credentialStore = credentialStore,
        siteRuleProvider = siteRuleProvider,
        doctor = doctor,
        journalSnapshot = journalSnapshot,
        // Phase 2.13: the shared buffer pool + live device signals.
        bufferPool = pool,
        deviceSignals = deviceSignals,
        // Phase 3.4: the per-queue concurrency cap (null = spec default 4).
        queueMaxConcurrent = queueMaxConcurrent,
        // B-8: the queue data-cap store (null = no cap support wired).
        queueCapStore = queueCapStore,
        // Phase 5.3 (T112/T113): the playlist segment DAO.
        playlistSegmentDao = playlistSegmentDao,
        // Spec 025 Batch F (UX-28): the HLS AES key store (null = no
        // stored keys — the engine falls through to the network fetch).
        hlsAesKeyStore = hlsAesKeyStore,
    )

    override fun close() {
        (workerDispatcher as? ExecutorCoroutineDispatcher)?.close()
        scope.cancel()
        tempDir.deleteRecursively()
    }
}

// ---------------------------------------------------------------------
// Phase 2.3 test instruments (T036, T041). Test-kit only; no production
// code reads them.
// ---------------------------------------------------------------------

/**
 * Repository wrapper that counts every database write the engine makes,
 * tagged with the call-site method inside the engine (T041, SC-007).
 * The trigger (periodic / completion / pause / error / clip) is not
 * passed to the repository, so the site is derived from the stack: the
 * first frame outside the repository/wrapper classes. The count is the
 * assertion — a checkpoint-per-buffer-write bug would show up as
 * thousands of calls for one download, while the FR-003 cadence stays
 * in the dozens.
 */
class CountingRepository(
    private val delegate: DownloadRepository,
) : DownloadRepository by delegate {
    /** Call-site method name per write call, in order. */
    val writeCalls: MutableList<String> = mutableListOf()

    private fun record() {
        val site = Thread.currentThread().stackTrace.firstOrNull { frame ->
            frame.className.startsWith("com.dreamsofts.neodm.engine.") &&
                !frame.className.startsWith("com.dreamsofts.neodm.engine.CountingRepository")
        }?.methodName ?: "unknown"
        synchronized(writeCalls) { writeCalls.add(site) }
    }

    override suspend fun update(download: DownloadEntity) {
        record()
        delegate.update(download)
    }

    override suspend fun updateSegment(segment: SegmentEntity) {
        record()
        delegate.updateSegment(segment)
    }

    override suspend fun checkpoint(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) {
        record()
        delegate.checkpoint(downloadId, segmentId, downloadedBytes, now)
    }

    override suspend fun checkpointSegments(downloadId: Long, checkpoints: Map<Long, Long>, now: Long) {
        record()
        delegate.checkpointSegments(downloadId, checkpoints, now)
    }

    override suspend fun completeSegment(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) {
        record()
        delegate.completeSegment(downloadId, segmentId, downloadedBytes, now)
    }

    override suspend fun splitSegment(
        downloadId: Long,
        victimId: Long,
        splitPoint: Long,
        newSegmentIndex: Int,
        now: Long,
    ): Long? {
        record()
        return delegate.splitSegment(downloadId, victimId, splitPoint, newSegmentIndex, now)
    }
}

/**
 * Simulated power loss (Phase 2.3 T036, contract §10). Test-kit only.
 *
 * A recording [SegmentWriter] tracks, per segment, the live offset (bytes
 * written past the segment start) and the last-forced offset (the live
 * offset at the last [SegmentWriter.force] that really fsynced — when
 * [fsyncEnabled] is false, `force()` is a no-op and the forced offset
 * never advances, which is exactly the no-fsync variant's lie).
 *
 * [simulatePowerLoss] models the loss at a captured [LossSnapshot] (the
 * test pauses first to stop the workers, then rolls the loss back to
 * the snapshot moment — the pause checkpoint itself is a test artifact,
 * not part of the loss): it zeroes each segment's `.part` range
 * `[startByte + forcedOffset, startByte + liveOffset)` — never a
 * file-length truncate, since segments share one `.part` file and a
 * later segment's forced bytes sit past an earlier segment's unforced
 * tail — and restores the snapshot's rows (FULL commits survive by
 * construction; the restore only undoes the pause checkpoint that
 * landed after the snapshot). No repository rollback is modelled: the
 * variant keeps `PRAGMA synchronous = FULL` (T011 sets it on every
 * connection), so a FULL commit would not roll back, and a rollback
 * would model a WAL + `synchronous = NORMAL` configuration the variant
 * does not use. SC-008's expected variant failure comes from the
 * byte-zeroing alone (claimed-but-unforced bytes gone). There is no
 * checkpoint-snapshotting repository wrapper: it recorded snapshots
 * nothing consumed.
 */
class SimulatedPowerLoss(
    private val delegate: DownloadRepository,
    private val partDir: File,
    private val fsyncEnabled: Boolean,
) {
    /** Segment rows + writer offsets captured at the loss moment. */
    data class LossSnapshot(
        val downloadId: Long,
        val row: DownloadEntity,
        val segments: List<SegmentEntity>,
        /** Segment startByte → bytes written past the start at the loss moment. */
        val liveOffsets: Map<Long, Long>,
        /** Segment startByte → last-forced bytes past the start at the loss moment. */
        val forcedOffsets: Map<Long, Long>,
    )

    private val liveOffsets = ConcurrentHashMap<Long, Long>()
    private val forcedOffsets = ConcurrentHashMap<Long, Long>()
    private val forceCalls = AtomicInteger(0)

    /** Number of `force()` calls observed so far (the test waits for ≥ 2). */
    val forceCallCount: Int
        get() = forceCalls.get()

    /** Writer factory for the engine under test: one recording writer per `.part` file. */
    fun writerFor(file: File): SegmentWriter = PowerLossRecordingWriter(file, fsyncEnabled, this)

    internal fun noteWrite(segmentStart: Long, endOffset: Long) {
        liveOffsets.merge(segmentStart, endOffset) { old, new -> maxOf(old, new) }
    }

    internal fun noteForce() {
        forceCalls.incrementAndGet()
        if (!fsyncEnabled) return
        for ((start, live) in liveOffsets) forcedOffsets[start] = live
    }

    internal fun segmentStartFor(file: File, absoluteOffset: Long): Long? {
        val id = file.nameWithoutExtension.toLongOrNull() ?: return null
        // Segments are stable for the run (re-splitting is off in the
        // power-loss tests); a cached read would go stale on a split, so
        // read the table fresh — the in-memory repository makes this cheap.
        val segments = runBlockingRead { delegate.getSegments(id) }
        return segments.filter { absoluteOffset in it.startByte..(it.endByte ?: Long.MAX_VALUE) }
            .maxByOrNull { it.startByte }?.startByte
    }

    /** Captures the loss moment: current rows + writer offsets, deep-copied. */
    suspend fun captureLossMoment(downloadId: Long): LossSnapshot {
        val row = delegate.get(downloadId) ?: error("no download $downloadId")
        return LossSnapshot(
            downloadId = downloadId,
            row = row.copy(),
            segments = delegate.getSegments(downloadId).map { it.copy() },
            liveOffsets = liveOffsets.toMap(),
            forcedOffsets = forcedOffsets.toMap(),
        )
    }

    /**
     * Zeroes the unforced tail of every segment and restores the
     * snapshot's rows (undoing only the pause checkpoint that landed
     * after the snapshot). Must be called after the workers have
     * stopped (the test pauses first).
     */
    suspend fun simulatePowerLoss(snapshot: LossSnapshot) {
        val partFile = File(partDir, "${snapshot.downloadId}.part")
        RandomAccessFile(partFile, "rw").use { raf ->
            for (segment in snapshot.segments) {
                val forced = snapshot.forcedOffsets[segment.startByte] ?: 0L
                val live = snapshot.liveOffsets[segment.startByte] ?: 0L
                val length = (segment.endByte?.plus(1) ?: snapshot.row.totalBytes ?: 0L) - segment.startByte
                val from = segment.startByte + forced.coerceIn(0L, length)
                val to = segment.startByte + live.coerceIn(0L, length)
                if (to > from) {
                    raf.seek(from)
                    var remaining = to - from
                    val zeros = ByteArray(8192)
                    while (remaining > 0) {
                        val n = minOf(remaining, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, n)
                        remaining -= n
                    }
                }
            }
        }
        // Restore the snapshot's rows: the pause checkpoint that landed
        // after the snapshot is a test artifact, not part of the loss.
        val restoreRows: List<SegmentEntity> = snapshot.segments
        for (segment in restoreRows) delegate.updateSegment(segment)
        val row = delegate.get(snapshot.downloadId)
        if (row != null) {
            delegate.update(row.copy(downloadedBytes = restoreRows.sumOf { it.downloadedBytes }))
        }
    }

    /** Blocking read from a non-suspending context (writer callbacks). */
    private fun <T> runBlockingRead(block: suspend () -> T): T =
        kotlinx.coroutines.runBlocking { block() }

    private class PowerLossRecordingWriter(
        private val partFile: File,
        fsyncEnabled: Boolean,
        private val loss: SimulatedPowerLoss,
    ) : SegmentWriter(partFile, fsyncEnabled) {
        // Phase 2.13: the 4-arg write is the virtual one now (the 3-arg
        // form delegates to it), so the override moves here — every
        // write, pooled-slice or whole-buffer, is still recorded.
        override fun write(bytes: ByteArray, arrayOffset: Int, length: Int, offset: Long): Int {
            val n = super.write(bytes, arrayOffset, length, offset)
            if (n > 0) {
                loss.segmentStartFor(partFile, offset)?.let { start ->
                    loss.noteWrite(start, offset - start + n)
                }
            }
            return n
        }

        override fun force() {
            super.force()
            loss.noteForce()
        }
    }
}

/**
 * Phase 2.6 test double for [HostHistoryDao]: an in-memory map keyed by
 * the lower-cased host. One instance per kit by default; a test passes
 * its own instance to share the table across engine instances (the
 * restart leg). Mirrors the real DAO's upsert semantics (`ON CONFLICT
 * REPLACE`): [upsert] overwrites the row for the host.
 */
class InMemoryHostHistoryDao : HostHistoryDao {
    private val rows = LinkedHashMap<String, HostHistoryEntity>()

    override suspend fun get(host: String): HostHistoryEntity? = synchronized(rows) { rows[host] }

    override suspend fun upsert(entity: HostHistoryEntity) {
        synchronized(rows) { rows[entity.host] = entity }
    }

    override suspend fun delete(host: String) {
        synchronized(rows) { rows.remove(host) }
    }
}

/**
 * Phase 5.3 (T112/T113): the in-memory `playlist_segments` table for
 * playlist tests — a `ConcurrentHashMap` keyed by (downloadId,
 * segmentIndex), the same composite key as the Room table. The kit
 * owns one per test run; a test that needs a pre-seeded table writes
 * through it before enqueueing.
 */
class InMemoryPlaylistSegmentDao : PlaylistSegmentDao {
    private val rows = java.util.concurrent.ConcurrentHashMap<Pair<Long, Int>, PlaylistSegmentEntity>()

    override suspend fun insertAll(segments: List<PlaylistSegmentEntity>) {
        segments.forEach { rows[it.downloadId to it.segmentIndex] = it }
    }

    override suspend fun getSegments(downloadId: Long): List<PlaylistSegmentEntity> =
        rows.values.filter { it.downloadId == downloadId }.sortedBy { it.segmentIndex }

    override suspend fun countDone(downloadId: Long): Int =
        rows.values.count { it.downloadId == downloadId && it.state == SegmentState.DONE }

    // B24: grouped counts for the Downloads card; a snapshot flow is
    // enough for tests (the Room DAO re-emits on table change).
    override fun observeCounts(): Flow<List<PlaylistSegmentCounts>> = flowOf(
        rows.values.groupBy { it.downloadId }.map { (downloadId, segments) ->
            PlaylistSegmentCounts(
                downloadId = downloadId,
                doneCount = segments.count { it.state == SegmentState.DONE },
                totalCount = segments.size,
            )
        },
    )

    override suspend fun update(segment: PlaylistSegmentEntity) {
        rows[segment.downloadId to segment.segmentIndex] = segment
    }

    override suspend fun deleteForDownload(downloadId: Long) {
        rows.keys.removeIf { it.first == downloadId }
    }
}

package com.dreamsofts.neodm.engine.di

import android.content.Context
import android.net.ConnectivityManager
import com.dreamsofts.neodm.data.DatabaseHealthGate
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.data.HlsAesKeyStore
import com.dreamsofts.neodm.data.NeoDMDatabase
import com.dreamsofts.neodm.data.QueueEntity
import com.dreamsofts.neodm.data.RoomQueueCapStore
import com.dreamsofts.neodm.runtime.CredentialStore
import com.dreamsofts.neodm.engine.AndroidSpacePreflight
import com.dreamsofts.neodm.engine.ConnectivityManagerNetworkPolicy
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.EngineImpl
import com.dreamsofts.neodm.engine.ExecutionHost
import com.dreamsofts.neodm.engine.FtpTransportAdapter
import com.dreamsofts.neodm.engine.FtpsTransportAdapter
import com.dreamsofts.neodm.engine.HeaderProfiles
import com.dreamsofts.neodm.engine.HostHistory
import com.dreamsofts.neodm.engine.LinkRefresher
import com.dreamsofts.neodm.engine.MediaStorePublishedFileOps
import com.dreamsofts.neodm.engine.MediaStorePublisher
import com.dreamsofts.neodm.engine.MirrorProviderImpl
import com.dreamsofts.neodm.engine.NetworkPolicy
import com.dreamsofts.neodm.engine.PublishedFileOps
import com.dreamsofts.neodm.engine.Publisher
import com.dreamsofts.neodm.engine.Recovery
import com.dreamsofts.neodm.engine.SpacePreflight
import com.dreamsofts.neodm.engine.newWorkerDispatcher
import com.dreamsofts.neodm.network.CommonsFtpProbeClient
import com.dreamsofts.neodm.network.DownloadOkHttp
import com.dreamsofts.neodm.network.FtpTransport
import com.dreamsofts.neodm.network.FtpsTransport
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProxyClientFactory
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.BrowserUserAgentProvider
import com.dreamsofts.neodm.runtime.DeviceProfileProvider
import com.dreamsofts.neodm.runtime.DeviceSignals
import com.dreamsofts.neodm.runtime.FaultHooks
import com.dreamsofts.neodm.runtime.HealLog
import com.dreamsofts.neodm.runtime.HealthBus
import com.dreamsofts.neodm.runtime.JournalSnapshot
import com.dreamsofts.neodm.runtime.PresenceProvider
import com.dreamsofts.neodm.runtime.QueueCapStore
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.util.Optional
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

/**
 * Hilt wiring for `:core-engine` (T034): `DownloadEngine` → [EngineImpl],
 * nullable [LinkRefresher] (no implementor in Phase 1 — FR-046), the
 * [ExecutionHost] binding (the dataSync foreground service, provided by
 * `:app`), and the debug-only [FaultHooks] (absent in release builds).
 * Replaces the Phase 0 placeholder object `Engine` (deleted).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class EngineModule {

    @BindsOptionalOf
    abstract fun optionalLinkRefresher(): LinkRefresher

    @BindsOptionalOf
    abstract fun optionalExecutionHost(): ExecutionHost

    @BindsOptionalOf
    abstract fun optionalFaultHooks(): FaultHooks

    @BindsOptionalOf
    abstract fun optionalPresenceProvider(): PresenceProvider

    /**
     * CI-fix-30 (F09): the browser's User-Agent provider is supplied
     * by `:app` (`AppBrowserUserAgentProvider`); the optional binding
     * keeps the engine constructible without it (unit tests — the
     * fallback is then absent and the old behaviour holds).
     */
    @BindsOptionalOf
    abstract fun optionalBrowserUserAgentProvider(): BrowserUserAgentProvider

    /**
     * Phase 2.9: the credential store is Phase 3.6 (Keystore+Tink) —
     * no binding exists yet, so FTP logins are anonymous-only in
     * production until then. The optional binding keeps the FTP
     * transports constructible without a store.
     */
    @BindsOptionalOf
    abstract fun optionalCredentialStore(): CredentialStore

    /**
     * Phase 2.13 (T104): the live device signals are provided by
     * `:core-runtime` ([RuntimeModule]); the optional binding keeps
     * the engine constructible when the binding is absent (tests).
     */
    @BindsOptionalOf
    abstract fun optionalDeviceSignals(): DeviceSignals

    /**
     * Phase 3.14 (T105): the DoH resolver ([Dns]) is provided by
     * `:app` (AppModule.provideDns). The @BindsOptionalOf is what
     * creates the `Optional<Dns>` binding the network clients take:
     * present in the app graph (from AppModule's Dns), empty in
     * graphs without it (unit tests, engines built without the app
     * graph — the clients then keep the system resolver). A
     * `@Provides Optional<Dns>` in AppModule would duplicate this
     * binding (and would break the empty case); do not add one.
     */
    @BindsOptionalOf
    abstract fun optionalDns(): okhttp3.Dns

    companion object {
        @Provides
        @Singleton
        fun provideEngineScope(): CoroutineScope =
            CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /**
         * Dedicated segment-worker dispatcher (T029): one bounded pool
         * for the whole app (Phase 2.13: fixed size from the tier knob,
         * never the old unbounded cached pool — its 64-thread ceiling
         * is not the issue, its unbounded growth is). Threads are
         * `neodm-worker-*`.
         */
        @Provides
        @Singleton
        fun provideWorkerDispatcher(
            deviceProfileProvider: DeviceProfileProvider,
        ): CoroutineDispatcher = newWorkerDispatcher(deviceProfileProvider.current().value)

        /**
         * Phase 2.13 (T101, contracts §9.2): the shared read-buffer
         * pool — one pool for the whole engine, sized from the tier
         * knob (tier buffer size, idle ceiling = tier worker bound +
         * headroom for the publish copy). Shared by the read loops and
         * the publisher, so a buffer borrowed for a chunk is reused
         * for the next one instead of reallocated.
         */
        @Provides
        @Singleton
        fun provideBufferPool(
            deviceProfileProvider: DeviceProfileProvider,
        ): BufferPool {
            val profile = deviceProfileProvider.current().value
            return BufferPool(
                bufferSizeBytes = profile.bufferSizeBytes,
                maxPooled = profile.maxConcurrentWorkers + 2,
            )
        }

        @Provides
        @Singleton
        fun provideSpacePreflight(): SpacePreflight = AndroidSpacePreflight()

        @Provides
        @Singleton
        fun providePublisher(
            @ApplicationContext context: Context,
            bufferPool: BufferPool,
        ): Publisher = MediaStorePublisher(context.contentResolver, bufferPool)

        /**
         * Spec 025 UX-16: the MediaStore half of the post-download
         * file ops (decrypt / merge split files) — the command layer
         * injects this instead of a ContentResolver, so the ops stay
         * testable behind the [PublishedFileOps] seam.
         */
        @Provides
        @Singleton
        fun providePublishedFileOps(
            @ApplicationContext context: Context,
            publisher: Publisher,
        ): PublishedFileOps = MediaStorePublishedFileOps(context, publisher)

        /**
         * Phase 2.11 (T063, contracts §7): the production connectivity
         * source for the network policy — one `ConnectivityManager`
         * default-network-callback registration (see
         * [ConnectivityManagerNetworkPolicy]). A null system service is
         * a broken device, never a silent no-policy engine: fail fast
         * at startup rather than downloading on networks the user
         * forbade.
         */
        @Provides
        @Singleton
        fun provideNetworkPolicy(
            @ApplicationContext context: Context,
        ): NetworkPolicy = ConnectivityManagerNetworkPolicy(
            requireNotNull(context.getSystemService(ConnectivityManager::class.java)) {
                "ConnectivityManager unavailable"
            },
        )

        /**
         * Phase 3.5 (T044): the Room-backed queue data-cap store —
         * the engine reads it to park rows at WAITING_LIMIT when a
         * queue's cap is spent, and the checkpoint transaction writes
         * it. The DAO exists since lane A's T007 v4 migration.
         */
        @Provides
        @Singleton
        fun provideQueueCapStore(db: NeoDMDatabase): QueueCapStore =
            RoomQueueCapStore(db.queueCapDao())

        @Provides
        @Singleton
        fun provideDownloadEngine(
            repository: DownloadRepository,
            db: NeoDMDatabase,
            probeClient: ProbeClient,
            @DownloadOkHttp downloadClient: OkHttpClient,
            @ApplicationContext context: Context,
            deviceProfileProvider: DeviceProfileProvider,
            healthBus: HealthBus,
            healLog: HealLog,
            spacePreflight: SpacePreflight,
            publisher: Publisher,
            linkRefresher: Optional<LinkRefresher>,
            executionHost: Optional<ExecutionHost>,
            faultHooks: Optional<FaultHooks>,
            presenceProvider: Optional<PresenceProvider>,
            // CI-fix-30 (F09): the browser UA fallback for probe /
            // transfer requests whose row and site rule carry no UA.
            browserUserAgentProvider: Optional<BrowserUserAgentProvider>,
            credentialStore: Optional<CredentialStore>,
            proxyClientFactory: ProxyClientFactory,
            networkPolicy: NetworkPolicy,
            scope: CoroutineScope,
            engineSettings: EngineSettings,
            workerDispatcher: CoroutineDispatcher,
            // Spec 025 Batch F (UX-28): the stored HLS AES keys.
            hlsAesKeyStore: HlsAesKeyStore,
            // Phase 2.13 (T101/T104): the shared buffer pool and the
            // live device signals (both @Singleton, from :core-runtime
            // via the optional binding — absent only in tests).
            bufferPool: BufferPool,
            deviceSignals: Optional<DeviceSignals>,
            // Phase 2.12 (T086/T087): the journal snapshot (from
            // :core-runtime) and the database pieces the Doctor's
            // snapshot rebuild needs.
            journalSnapshot: JournalSnapshot,
            // Phase 3.5 (T044): the Room-backed queue data-cap store.
            queueCapStore: QueueCapStore,
        ): DownloadEngine {
            val partDir = File(context.filesDir, "parts")
            // CI-fix-32 (F09 P0): the dir must exist before the first
            // worker's space preflight — StatFs on a missing dir throws
            // IllegalArgumentException and fails the worker before any
            // byte moves. AndroidSpacePreflight also mkdirs + fails
            // open, but the dir belongs to the engine: create it here.
            partDir.mkdirs()
            val recovery = Recovery(
                repository = repository,
                partDir = partDir,
                deletePending = { uri -> publisher.deletePending(uri) },
                // B10 (CP-ENG-2): the playlist-aware clamp + republish
                // test read the `playlist_segments` table through this
                // DAO (the same DAO the engine passes to its playlist
                // coordinator below).
                playlistSegmentDao = db.playlistSegmentDao(),
            )
            // Phase 2.9: FTP/FTPS behind the Transport interface. The
            // store is absent until Phase 3.6, so production FTP is
            // anonymous-only; a credential reference with no store
            // fails fast (FTP_CREDENTIAL_UNAVAILABLE, never retried).
            // The adapters bridge the module graph (see Transport.kt):
            // the Commons Net clients live in :core-network, the
            // interface in :core-engine.
            val store = if (credentialStore.isPresent) credentialStore.get() else null
            // CI-fix-30 (F09): the browser UA fallback provider (null
            // when the app graph has no binding — unit-test engines).
            val browserUaProvider =
                if (browserUserAgentProvider.isPresent) browserUserAgentProvider.get() else null
            return EngineImpl(
                repository = repository,
                probeClient = probeClient,
                downloadClient = downloadClient,
                partDir = partDir,
                deviceProfile = deviceProfileProvider.current().value,
                healthBus = healthBus,
                healLog = healLog,
                spacePreflight = spacePreflight,
                publisher = publisher,
                recovery = recovery,
                linkRefresher = if (linkRefresher.isPresent) linkRefresher.get() else null,
                executionHost = if (executionHost.isPresent) executionHost.get() else null,
                faultHooks = if (faultHooks.isPresent) faultHooks.get() else null,
                presenceProvider = if (presenceProvider.isPresent) presenceProvider.get() else null,
                // Phase 2.13 (T101/T104): the shared buffer pool and the
                // live device signals for the pressure reactions.
                bufferPool = bufferPool,
                deviceSignals = if (deviceSignals.isPresent) deviceSignals.get() else null,
                // Phase 2.6: the Room-backed host history — one table,
                // shared with Phase 6.1. The ceiling toggle is read live
                // from the settings flow (same pattern as EngineImpl's
                // own `manyConnections` reads).
                hostHistory = HostHistory(
                    dao = db.hostHistoryDao(),
                    tier = deviceProfileProvider.current().value.tier,
                ) {
                    try {
                        engineSettings.manyConnections.first()
                    } catch (_: Exception) {
                        false
                    }
                },
                transports = listOf(
                    FtpTransportAdapter(FtpTransport(store)),
                    FtpsTransportAdapter(FtpsTransport(store)),
                ),
                ftpProbeClient = CommonsFtpProbeClient(store),
                // Phase 3.14 (T100): the mirror implementor — the
                // 2.12 hook finally has one. The headers lambda repeats
                // the engine's own resolution (the engine does not exist
                // yet at construction): same inputs, same function.
                // CI-fix-30 (F09): the mirror probe carries the same
                // browser-UA fallback as the engine's own headers.
                mirrorProvider = MirrorProviderImpl(
                    mirrorDao = db.downloadMirrorDao(),
                    probeClient = probeClient,
                    healLog = healLog,
                    headersFor = { download ->
                        val host = HeaderProfiles.hostOf(download.finalUrl ?: download.url)
                        val rule = host?.let {
                            runCatching { db.siteRuleDao().getByHost(it) }.getOrNull()
                        }
                        runCatching {
                            HeaderProfiles.headersFor(
                                download, rule, store,
                                fallbackUserAgent = runCatching { browserUaProvider?.userAgent() }.getOrNull(),
                            )
                        }.getOrNull() ?: emptyMap()
                    },
                ),
                // Phase 3.14 (T097): the credential store + site rules
                // behind the request headers.
                credentialStore = store,
                // CI-fix-30 (F09): the browser UA fallback.
                browserUserAgentProvider = browserUaProvider,
                siteRuleProvider = HeaderProfiles.SiteRuleProvider { host ->
                    runCatching { db.siteRuleDao().getByHost(host) }.getOrNull()
                },
                // Phase 2.10: per-download proxy clients/transports,
                // built from the factory in NetworkModule.
                proxyClientFactory = proxyClientFactory,
                // Phase 2.11: the network policy's connectivity source.
                networkPolicy = networkPolicy,
                scope = scope,
                engineSettings = engineSettings,
                // Spec 025 Batch F (UX-28): the stored HLS AES keys.
                hlsAesKeyStore = hlsAesKeyStore,
                workerDispatcher = workerDispatcher,
                // Phase 2.3: production uses the real health gate with
                // the default fsync / checkpoint seams (never flipped).
                healthCheck = { DatabaseHealthGate().check(db) },
                // Phase 2.12 (T086/T087): the Doctor's snapshot rebuild
                // pieces — the Room database and its file on disk.
                // `doctor` stays null: EngineImpl builds it from these
                // pieces at the first ready() (buildDoctor).
                database = db,
                // Phase 5.3 (T114/T115): the playlist segment DAO — the
                // read/write side of `playlist_segments`.
                playlistSegmentDao = db.playlistSegmentDao(),
                // Phase 6.3 (T031, FR-636): the `hash_index` write side
                // — whole-file SHA-256 + partial hash at completion.
                hashIndexDao = db.hashIndexDao(),
                databaseFile = context.getDatabasePath(db.openHelper.databaseName),
                journalSnapshot = journalSnapshot,
                // Phase 3.5 (T044): the queue data-cap store.
                queueCapStore = queueCapStore,
                // Phase 3.4 (T034): the per-queue concurrency cap, read
                // live from the queue row (null = Main by name; a missing
                // row = the spec default 4). The lambda is suspend: it
                // reads Room, and promotion calls it from a suspend
                // context. Without this wiring every queue would use the
                // default 4 and a queue's `maxConcurrent` would be dead.
                queueMaxConcurrent = { queueId: Long? ->
                    val row = if (queueId == null) {
                        db.queueDao().getByName(QueueEntity.MAIN_NAME)
                    } else {
                        db.queueDao().get(queueId)
                    }
                    row?.maxConcurrent
                },
            )
        }
    }
}

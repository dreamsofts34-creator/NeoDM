package com.dreamsofts.neodm

import android.content.Context
import android.os.Build
import androidx.work.WorkManager
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.NeoDMDatabase
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.downloads.DownloadScheduleEvaluator
import com.dreamsofts.neodm.downloads.SchedulerEngine
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DuplicateCheck
import com.dreamsofts.neodm.engine.ExecutionHost
import com.dreamsofts.neodm.engine.LinkRefresher
import com.dreamsofts.neodm.engine.RoomDownloadLookup
import com.dreamsofts.neodm.network.OkHttpPartialHashFetcher
import com.dreamsofts.neodm.neo.BrowserRefreshCoordinator
import com.dreamsofts.neodm.execution.AlarmSource
import com.dreamsofts.neodm.execution.BootHandler
import com.dreamsofts.neodm.execution.ChunkIdStore
import com.dreamsofts.neodm.execution.ChunkWorkState
import com.dreamsofts.neodm.execution.DownloadScheduleRunner
import com.dreamsofts.neodm.execution.DownloadTotalsSource
import com.dreamsofts.neodm.execution.EngineSettingsChunkIdStore
import com.dreamsofts.neodm.execution.ExactAlarmHost
import com.dreamsofts.neodm.execution.FgsHost
import com.dreamsofts.neodm.execution.HostSelector
import com.dreamsofts.neodm.execution.RealAlarmSource
import com.dreamsofts.neodm.execution.RealScheduleFallbackWork
import com.dreamsofts.neodm.execution.RealUidtScheduler
import com.dreamsofts.neodm.execution.RealWorkEnqueuer
import com.dreamsofts.neodm.execution.ResumeNotifier
import com.dreamsofts.neodm.execution.RoomDownloadTotalsSource
import com.dreamsofts.neodm.execution.ScheduleDriver
import com.dreamsofts.neodm.execution.ScheduleFallbackWork
import com.dreamsofts.neodm.execution.SchedulerRunner
import com.dreamsofts.neodm.execution.SystemResumeNotifier
import com.dreamsofts.neodm.execution.SystemUidtProgressNotifier
import com.dreamsofts.neodm.execution.UidtHost
import com.dreamsofts.neodm.execution.UidtJobState
import com.dreamsofts.neodm.execution.UidtProgressNotifier
import com.dreamsofts.neodm.execution.UidtScheduler
import com.dreamsofts.neodm.execution.WorkChunkHost
import com.dreamsofts.neodm.execution.WorkEnqueuer
import com.dreamsofts.neodm.execution.isWifiNow
import com.dreamsofts.neodm.execution.toQueueSchedule
import com.dreamsofts.neodm.extractor.Extractor
import com.dreamsofts.neodm.extractor.ExtractorLinkRefresh
import com.dreamsofts.neodm.extractor.ExtractorRegistry
import com.dreamsofts.neodm.extractor.FakeExtractor
import com.dreamsofts.neodm.extractor.GenericManifestExtractor
import com.dreamsofts.neodm.extractor.OkHttpManifestFetcher
import com.dreamsofts.neodm.extractor.sites.SiteExtractors
import com.dreamsofts.neodm.network.ProbeOkHttp
import com.dreamsofts.neodm.browser.AppBrowserUserAgentProvider
import com.dreamsofts.neodm.browser.CaptureSink
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.network.DohResolver
import com.dreamsofts.neodm.presence.AppPresenceProvider
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.runtime.BrowserUserAgentProvider
import com.dreamsofts.neodm.runtime.HealLog
import com.dreamsofts.neodm.runtime.HealLogExportSink
import com.dreamsofts.neodm.runtime.PresenceProvider
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import okhttp3.Dns
import okhttp3.OkHttpClient
import kotlinx.coroutines.flow.map

/**
 * App-level Hilt bindings.
 *
 * Phase 2.8 (T073): the engine's [ExecutionHost] is the rung-1 host —
 * the UIDT job on API 34+, the dataSync foreground service on
 * API 29–33 — selected by [HostSelector]. The old Phase 1
 * `ServiceExecutionHost` (always the FGS) is replaced by [FgsHost];
 * the UIDT job ([UidtHost]) is the new API 34+ branch. The background
 * chunk host ([WorkChunkHost]) and the exact-alarm host are separate
 * singletons — the scheduler and the boot receiver drive them, not the
 * engine — so they are bound here, not as the engine's host.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppModule {

    @Binds
    @Singleton
    abstract fun bindUidtScheduler(scheduler: RealUidtScheduler): UidtScheduler

    @Binds
    @Singleton
    abstract fun bindDownloadTotalsSource(source: RoomDownloadTotalsSource): DownloadTotalsSource

    @Binds
    @Singleton
    abstract fun bindUidtProgressNotifier(notifier: SystemUidtProgressNotifier): UidtProgressNotifier

    @Binds
    @Singleton
    abstract fun bindWorkEnqueuer(enqueuer: RealWorkEnqueuer): WorkEnqueuer

    @Binds
    @Singleton
    abstract fun bindChunkIdStore(store: EngineSettingsChunkIdStore): ChunkIdStore

    @Binds
    @Singleton
    abstract fun bindResumeNotifier(notifier: SystemResumeNotifier): ResumeNotifier

    @Binds
    @Singleton
    abstract fun bindAlarmSource(source: RealAlarmSource): AlarmSource

    /** Spec 025 UX-15: the inexact fallback driver for the schedule runners. */
    @Binds
    @Singleton
    abstract fun bindScheduleFallbackWork(work: RealScheduleFallbackWork): ScheduleFallbackWork

    /** Phase 2.5 (T025): the engine's presence source is the app provider. */
    @Binds
    @Singleton
    abstract fun bindPresenceProvider(provider: AppPresenceProvider): PresenceProvider

    /** CI-fix-30 (F09): the engine's browser-UA fallback is the app provider. */
    @Binds
    @Singleton
    abstract fun bindBrowserUserAgentProvider(provider: AppBrowserUserAgentProvider): BrowserUserAgentProvider

    /**
     * Phase 4.2 (T031): the browser→engine handoff sink is the bridge
     * (the 4.6 browser UI injects `CaptureSink` and passes it to the
     * engine when it creates it).
     */
    @Binds
    @Singleton
    abstract fun bindCaptureSink(bridge: BrowserBridge): CaptureSink

    companion object {
        /**
         * Engine-power (2026-12-05): the heal-log export sink — every
         * redacted diagnostic line (pause/resume offsets, Range/206 vs
         * 200, segment plan, multithreading decision) ALSO goes to
         * NeoLog, so the owner's Debug export carries it. Logcat alone
         * never reached him (phone verdict #4: the export had no
         * engine lines at all). NeoLog is thread-safe and the export
         * includes every buffered entry.
         */
        @Provides
        @Singleton
        fun provideHealLogExportSink(): HealLogExportSink =
            HealLogExportSink { tag, message -> NeoLog.i(tag, message) }

        /** Rung-1 host selection (T073): UIDT on API 34+, dataSync FGS below. */
        @Provides
        @Singleton
        fun provideExecutionHost(uidtHost: UidtHost, fgsHost: FgsHost): ExecutionHost =
            HostSelector.select(Build.VERSION.SDK_INT, uidtHost, fgsHost)

        /**
         * The UIDT host (T072). Provided (not `@Inject`) because Dagger
         * cannot provide the test seams (`sdkInt`, `scope`).
         */
        @Provides
        @Singleton
        fun provideUidtHost(
            scheduler: UidtScheduler,
            totals: DownloadTotalsSource,
            jobState: UidtJobState,
            notifier: UidtProgressNotifier,
        ): UidtHost = UidtHost(scheduler, totals, jobState, notifier)

        /**
         * The chunk host (T075). Provided (not `@Inject`) because
         * Dagger cannot provide the test seams (`nowMs`,
         * `stallWindowMs`, `scope`).
         */
        @Provides
        @Singleton
        fun provideWorkChunkHost(
            enqueuer: WorkEnqueuer,
            notifier: ResumeNotifier,
            chunkIdStore: ChunkIdStore,
            workStates: Flow<@JvmSuppressWildcards ChunkWorkState>,
        ): WorkChunkHost = WorkChunkHost(enqueuer, notifier, chunkIdStore, workStates)

        /**
         * Spec 025 UX-15 (gap audit, 2026-12-03): the production
         * driver for BOTH schedule runners. Provided (not `@Inject`)
         * because Dagger cannot provide the runner seams (the
         * repository/engine lambdas) — the same reason the chunk host
         * and the boot handler are provided.
         *
         * Seams: the per-download runner reads its rows from
         * `observeSchedules` (own row wins over the global row, id 0)
         * and resumes/pauses through the engine; the queue runner
         * reads its rows from the queue repository and schedules
         * chunks through [WorkChunkHost]. The next-window arm reads
         * both schedule sets through the pure evaluators
         * ([DownloadScheduleEvaluator] /
         * [SchedulerEngine.nextWindowStart]).
         */
        @Provides
        @Singleton
        fun provideScheduleDriver(
            @ApplicationContext context: Context,
            repository: DownloadRepository,
            queueRepository: QueueRepository,
            engine: DownloadEngine,
            chunkHost: WorkChunkHost,
            alarms: AlarmSource,
            alarmHost: ExactAlarmHost,
            fallbackWork: ScheduleFallbackWork,
            healLog: HealLog,
        ): ScheduleDriver {
            val perDownloadRunner = DownloadScheduleRunner(
                schedules = { repository.observeSchedules().first() },
                allDownloadIds = {
                    repository.getByStatuses(
                        listOf(
                            DownloadStatus.QUEUED,
                            DownloadStatus.RUNNING,
                            DownloadStatus.PAUSED,
                        ),
                    ).map { it.id }
                },
                downloadStatus = { repository.get(it)?.status },
                currentSpeedLimit = { repository.get(it)?.speedLimitBytesPerSec },
                resumeDownloads = { ids -> ids.forEach { engine.resume(it) } },
                pauseDownloads = { ids -> ids.forEach { engine.pause(it) } },
                applySpeedLimit = { id, limit -> engine.setDownloadSpeedLimit(id, limit) },
                isWifi = { isWifiNow(context) },
                alarmSource = alarms,
                healLog = healLog,
            )
            val queueRunner = SchedulerRunner(
                chunkScheduler = chunkHost,
                alarmSource = alarms,
                queueSchedules = { queueRepository.getAll().map { it.toQueueSchedule() } },
                queueDownloadIds = { queueId ->
                    repository.getByQueueAndStatuses(
                        queueId,
                        listOf(DownloadStatus.QUEUED, DownloadStatus.RUNNING),
                    ).map { it.id }
                },
                pauseDownloads = { ids -> ids.forEach { engine.pause(it) } },
                healLog = healLog,
            )
            return ScheduleDriver(
                perDownloadRunner = perDownloadRunner,
                queueRunner = queueRunner,
                alarmHost = alarmHost,
                nextWindowStart = { nowMs ->
                    val fromDownloads = repository.observeSchedules().first()
                        .mapNotNull { DownloadScheduleEvaluator.nextWindowStart(it, nowMs) }
                    val fromQueues = queueRepository.getAll()
                        .map { it.toQueueSchedule() }
                        .mapNotNull { SchedulerEngine.nextWindowStart(it, nowMs) }
                    (fromDownloads + fromQueues).minOrNull()
                },
                fallbackWork = fallbackWork,
                healLog = healLog,
            )
        }

        /**
         * The boot handler (T079). Provided (not `@Inject`) because
         * Dagger cannot provide the test seam (`scope`).
         *
         * Spec 025 G2 (§11): the smart-download seam is wired here —
         * the engine's `awaitReady` (its startup reconcile + resume)
         * gated on the `smartDownload` pref (default ON). The handler
         * itself still holds no engine reference; the lambda is the
         * only bridge, and it runs only at boot with the pref on.
         */
        @Provides
        @Singleton
        fun provideBootHandler(
            chunkHost: WorkChunkHost,
            notifier: ResumeNotifier,
            engine: DownloadEngine,
            settings: EngineSettings,
            scheduleDriver: ScheduleDriver,
        ): BootHandler = BootHandler(
            chunkHost,
            notifier,
            smartResume = { engine.awaitReady() },
            smartDownloadEnabled = { settings.smartDownload.first() },
            // Spec 025 UX-15: boot re-arms the schedule alarm /
            // fallback tick for the next window — a re-schedule,
            // never a start (no runner evaluates at boot).
            rearmSchedules = { scheduleDriver.rearmAlarms() },
        )

        /**
         * Phase 4.4 (T054): the single bound `LinkRefresher` is the
         * composite router (FR-483, contracts §4.6). The browser
         * implementor slot is null until lane 4A's `BrowserBridge` (T031)
         * supplies the forwarded listener-event flow the browser
         * implementor suspends on. Phase 5.5 (T133) fills the extractor
         * slot: the composite routes `EXTRACTOR` rows to
         * `ExtractorLinkRefresh`, which re-resolves the manifest and
         * returns the fresh segment list. Until the browser slot is
         * filled, a `BROWSER` refresh returns null and the download
         * stays FAILED with LINK_EXPIRED — the same outcome as no
         * binding, with the routing live in the graph.
         */
        @Provides
        @Singleton
        fun provideLinkRefresher(
            extractor: Extractor,
            browserRefreshCoordinator: BrowserRefreshCoordinator,
        ): LinkRefresher =
            CompositeLinkRefresher(
                browser = browserRefreshCoordinator,
                extractor = ExtractorLinkRefresh(extractor),
            )

        /**
         * Phase 5.1 (T100): the single bound [Extractor] is the
         * registry (FR-501, contracts §9.1). The fake extractor is
         * the debug/test seam — registered only in debug builds, so
         * a release build never answers a real URL with canned data
         * (the fake only handles its one `example.com` test URL, but
         * even that must not ship as behaviour). Real extractors
         * register here in their own chunks: the generic manifest
         * extractor in 5.2/5.3, the site extractors in 5.6.
         *
         * Registration order is the precedence: the fake first (its
         * one test URL), then the generic manifest extractor (the
         * fallback for any `http(s)` URL — it claims everything, so
         * it must come after every specific extractor). Site
         * extractors (5.6) register between the fake and the generic.
         */
        @Provides
        @Singleton
        fun provideExtractor(@ProbeOkHttp probeClient: OkHttpClient): Extractor {
            val registry = ExtractorRegistry()
            val fetcher = OkHttpManifestFetcher(probeClient)
            if (BuildConfig.DEBUG) registry.register(FakeExtractor())
            // Phase 5.6 (T137/T138): site extractors before the generic
            // fallback — they claim only their own hosts, the generic
            // claims every http(s) URL and must come last.
            SiteExtractors.registerInto(registry, fetcher)
            registry.register(GenericManifestExtractor(fetcher))
            return registry
        }

        /** The chunk work's observed state, for the host's stall machine (T074/T075). */
        @Provides
        @Singleton
        @JvmSuppressWildcards
        fun provideChunkWorkStates(@ApplicationContext context: Context): Flow<ChunkWorkState> =
            WorkManager.getInstance(context)
                .getWorkInfosForUniqueWorkFlow(WorkChunkHost.CHUNK_WORK_NAME)
                .map { infos -> WorkChunkHost.mapStates(infos.map { it.state }) }

        /**
         * Phase 3.14 (T105): the DoH resolver behind the `Dns` binding
         * the network clients take (optionally). The settings are read
         * live per lookup through a 200 ms-bounded `first()` — the
         * DataStore flow replays its current value from memory, so a
         * Settings change applies without rebuilding the @Singleton
         * OkHttp clients. The DoH query client is pinned to the system
         * resolver, so the resolver never resolves its own endpoint
         * through itself.
         */
        /**
         * Phase 6.3 (T030): the duplicate check behind the add sheet's
         * warning — the Room lookup + hash index + a ranged fetcher on
         * the probe client (the same client the probe uses, so
         * proxy/redirect rules match the download path).
         */
        @Provides
        @Singleton
        fun provideDuplicateCheck(
            db: NeoDMDatabase,
            @ProbeOkHttp probeClient: OkHttpClient,
        ): DuplicateCheck = DuplicateCheck(
            downloads = RoomDownloadLookup(db.downloadDao()),
            hashIndex = db.hashIndexDao(),
            fetcher = OkHttpPartialHashFetcher(probeClient),
        )

        @Provides
        @Singleton
        fun provideDns(settings: EngineSettings): Dns {
            val dohHttp = OkHttpClient.Builder()
                .dns(Dns.SYSTEM)
                .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            return DohResolver(
                httpClient = dohHttp,
                settingsSource = DohResolver.DohSettingsSource {
                    kotlinx.coroutines.runBlocking {
                        val enabled = kotlinx.coroutines.withTimeoutOrNull(200) {
                            settings.dohEnabled.first()
                        } ?: false
                        val endpoint = kotlinx.coroutines.withTimeoutOrNull(200) {
                            settings.dohEndpoint.first()
                        }
                        DohResolver.DohSettings(enabled, endpoint)
                    }
                },
            )
        }
    }
}

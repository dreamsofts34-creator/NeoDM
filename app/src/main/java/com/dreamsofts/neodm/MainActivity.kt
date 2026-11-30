package com.dreamsofts.neodm

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.browser.BrowserActivity
import com.dreamsofts.neodm.data.CategoryRepository
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.data.HealLogDao
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.debug.DebugDownloadScreen
import com.dreamsofts.neodm.debug.HealthScreen
import com.dreamsofts.neodm.debug.SelfHealActivityScreen
import com.dreamsofts.neodm.downloads.ViewTarget
import com.dreamsofts.neodm.downloads.di.ListPreferences
import com.dreamsofts.neodm.downloads.navigation.NeoDMDestination
import com.dreamsofts.neodm.downloads.navigation.navigateToBottomTab
import com.dreamsofts.neodm.extractor.Extractor
import com.dreamsofts.neodm.extractor.ExtractorScreen
import com.dreamsofts.neodm.extractor.ExtractorViewModel
import com.dreamsofts.neodm.extractor.ExtractorViewModelFactory
import com.dreamsofts.neodm.downloads.ui.AddDownloadSheet
import com.dreamsofts.neodm.downloads.ui.AddDownloadViewModel
import com.dreamsofts.neodm.downloads.ui.AddDownloadViewModelFactory
import com.dreamsofts.neodm.downloads.ui.CategoriesScreen
import com.dreamsofts.neodm.downloads.ui.CategoriesViewModel
import com.dreamsofts.neodm.downloads.ui.CategoriesViewModelFactory
import com.dreamsofts.neodm.downloads.ui.DownloadDetailScreen
import com.dreamsofts.neodm.downloads.ui.DownloadsListScreen
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModel
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModelFactory
import com.dreamsofts.neodm.downloads.ui.SettingsScreen
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DuplicateCheck
import com.dreamsofts.neodm.data.AuditLogDao
import com.dreamsofts.neodm.mcp.McpServer
import com.dreamsofts.neodm.mcp.PairingManager
import com.dreamsofts.neodm.mcp.RoomAuditLogger
import com.dreamsofts.neodm.onboarding.OnboardingHost
import com.dreamsofts.neodm.privacy.AppLock
import com.dreamsofts.neodm.privacy.AppLockScreen
import com.dreamsofts.neodm.quickaccess.ClipboardDismissStore
import com.dreamsofts.neodm.quickaccess.ClipboardPromptBanner
import com.dreamsofts.neodm.quickaccess.ClipboardPromptDecider
import com.dreamsofts.neodm.quickaccess.ClipboardReader
import com.dreamsofts.neodm.quickaccess.QuickAccessActions
import com.dreamsofts.neodm.quickaccess.ShareIntent
import com.dreamsofts.neodm.runtime.DeviceProfileProvider
import com.dreamsofts.neodm.runtime.HealthBus
import com.dreamsofts.neodm.runtime.LinkHealthStore
import com.dreamsofts.neodm.runtime.ModuleRegistry
import com.dreamsofts.neodm.runtime.SafeMode
import com.dreamsofts.neodm.service.DownloadService
import com.dreamsofts.neodm.service.LinkExpiredNotifier
import com.dreamsofts.neodm.ui.settings.AuditLogScreen
import com.dreamsofts.neodm.ui.settings.MuseConnectScreen
import com.dreamsofts.neodm.ui.theme.NeoDMTheme
import com.dreamsofts.neodm.ui.theme.Pri
import com.dreamsofts.neodm.ui.theme.ThemeMode
import com.dreamsofts.neodm.widget.DownloadsWidgetUpdater
import com.dreamsofts.neodm.widget.WidgetDownloadState
import com.dreamsofts.neodm.widget.updateWidgetState
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Single activity (T054, FR-042/FR-043).
 *
 * Phase 3 (T005): the token bottom nav — Browser / Downloads /
 * Settings (design-tokens.md) — over a NavHost whose routes come
 * from [NeoDMDestination]. The middle item (Downloads) is a raised
 * 52dp ink button, orange when active; side items carry a `pri`
 * underline when active. The Downloads tab opens on the Downloads
 * list (3.2, Chunk 3); until then it shows a placeholder, never the
 * debug screen. The Settings tab hosts the real Settings screen
 * (3.6). The Browser tab opens the browser process host when the
 * `browser_enabled` flag is on (Phase 4.11); while it is off the tab
 * states plainly that the browser arrives in Phase 4 — the tab
 * itself never disappears, so the 3-item nav stays stable.
 *
 * Debug routes (`download` / `health` / `selfheal`) leave the release
 * nav: they exist only in debug builds ([BuildConfig.DEBUG]), as a
 * small debug row above the bottom bar and as NavHost entries. A
 * release build has no path to them.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var engine: DownloadEngine

    @Inject
    lateinit var engineSettings: EngineSettings

    @Inject
    lateinit var healthBus: HealthBus

    @Inject
    lateinit var moduleRegistry: ModuleRegistry

    @Inject
    lateinit var deviceProfileProvider: DeviceProfileProvider

    @Inject
    lateinit var healLogDao: HealLogDao

    @Inject
    lateinit var safeMode: SafeMode

    @Inject
    lateinit var downloadCommands: DownloadCommands

    /**
     * Phase 6.4 (T044): the dead-link health verdicts — the worker
     * writes, the downloads list reads. Provided by
     * [com.dreamsofts.neodm.runtime.RuntimeModule].
     */
    @Inject
    lateinit var linkHealthStore: LinkHealthStore

    /**
     * Phase 6.3 (T030): the duplicate check behind the add sheet's
     * warning (provided by [AppModule.provideDuplicateCheck]).
     */
    @Inject
    lateinit var duplicateCheck: DuplicateCheck

    /**
     * Phase 7.5 (T065, Lane 7B): pairing for the "Connect to Muse"
     * screen, and the MCP server whose status carries the LAN URL
     * the pairing link is built on (null while the server is down).
     */
    @Inject
    lateinit var pairingManager: PairingManager

    @Inject
    lateinit var mcpServer: McpServer

    /**
     * Phase 7.8 (T074, Lane 7B): the audit-log DAO and the logger
     * whose write-failure counter the audit-log screen shows.
     */
    @Inject
    lateinit var auditLogDao: AuditLogDao

    @Inject
    lateinit var roomAuditLogger: RoomAuditLogger

    /**
     * Phase 5.3 (T117): the extractor behind the media-flow entry —
     * the registry (generic manifest extractor + debug fake) from
     * [AppModule.provideExtractor].
     */
    @Inject
    lateinit var extractor: Extractor

    @Inject
    lateinit var downloadRepository: DownloadRepository

    @Inject
    lateinit var listPreferences: ListPreferences

    @Inject
    lateinit var categoryRepository: CategoryRepository

    @Inject
    lateinit var queueRepository: QueueRepository

    /**
     * Phase 3.9 (T066) + 3.12 (T081/T084): cross-intent state, read
     * inside setContent. `pendingShareUrl` is the URL a share intent
     * (or the Add shortcut) handed in; `openAddRequested` opens the
     * Add sheet with no URL. `clipboardOffer` is the URL the
     * foreground clipboard read offered. All three are activity-level
     * Compose state so onCreate/onNewIntent/onResume (outside
     * composition) can set them and the NavHost can consume them.
     */
    private var pendingShareUrl by mutableStateOf<String?>(null)
    private var openAddRequested by mutableStateOf(false)
    private var clipboardOffer by mutableStateOf<String?>(null)
    private val clipboardDismissStore by lazy { ClipboardDismissStore(this) }

    /**
     * Phase 3.13 (T092): the app-lock state — set when the app goes
     * to the background with the lock on, cleared only by a
     * successful biometric / device-credential unlock.
     */
    private var appLocked by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExpiredLinkIntent(intent)
        handleQuickAccessIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        // Phase 3.13 (T092): going to the background locks the app
        // when the lock is on. The lock stays pending until unlocked.
        lifecycleScope.launch {
            if (engineSettings.appLockEnabled.first()) appLocked = true
        }
    }

    override fun onResume() {
        super.onResume()
        // Phase 3.12 (T081): the foreground-only clipboard read —
        // onResume IS foreground, so this is the one place the
        // clipboard is ever read (ClipboardReader.readForeground).
        lifecycleScope.launch {
            val dismissed = clipboardDismissStore.dismissedUrls.first()
            val text = ClipboardReader(this@MainActivity).readForeground()
            clipboardOffer = ClipboardPromptDecider.shouldPrompt(
                clipboardText = text,
                isForeground = true,
                dismissedUrls = dismissed,
            )
        }
    }

    /**
     * Phase 3.12 (T081/T084): share target + app shortcuts.
     *
     * - ACTION_SEND text/plain → the URL is stashed; the Add route
     *   opens with it (the Add sheet reads
     *   `savedStateHandle["shared_url"]` and runs the same
     *   probe-then-add flow as 3.1.1 — never a silent add).
     * - ACTION_VIEW → the URL is stashed ONLY when
     *   `ViewTarget.isDownloadableViewTarget` says it is a download
     *   (FR-3.1-07/08); ordinary `https://` navigation never opens
     *   the Add sheet.
     * - ACTION_ADD_DOWNLOAD (Add shortcut) opens the Add route empty.
     * - ACTION_PAUSE_ALL (Pause all shortcut) pauses every RUNNING
     *   download through DownloadCommands; it never resumes anything.
     *
     * The Add route is registered by lane A's 3.1 — until then the
     * request stays pending and is retried on the next composition
     * (the setContent effect guards with `findNode`, never a crash).
     */
    private fun handleQuickAccessIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                ShareIntent.extractSharedUrl(intent)?.let { pendingShareUrl = it }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data
                if (uri != null &&
                    ViewTarget.isDownloadableViewTarget(uri.toString(), intent.type)
                ) {
                    pendingShareUrl = uri.toString()
                }
            }
            ACTION_ADD_DOWNLOAD -> openAddRequested = true
            ACTION_PAUSE_ALL -> lifecycleScope.launch {
                val summaries = downloadCommands.list().first()
                QuickAccessActions.pauseAll(downloadCommands, summaries)
            }
        }
    }

    companion object {
        const val ACTION_ADD_DOWNLOAD = "com.dreamsofts.neodm.action.ADD_DOWNLOAD"
        const val ACTION_PAUSE_ALL = "com.dreamsofts.neodm.action.PAUSE_ALL"
    }

    /**
     * Expired-link notification tap (Phase 4.4, T052; FR-423). The 2.4
     * `LinkExpiredNotifier` posts the notification on the
     * `neodm_link_expired` channel with `ACTION_LINK_EXPIRED` +
     * `EXTRA_REFERRER_URL` + `EXTRA_DOWNLOAD_ID`; the tap (with
     * `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TOP`) lands here —
     * cold via [onCreate], warm via [onNewIntent]. The tap opens the
     * stored referrer page in the browser (`BrowserActivity`, the
     * `:browser`-process host). The refresh SESSION itself starts when
     * the engine calls `LinkRefresher.refresh()` on the parked row and
     * awaits the next forwarded listener event (`BrowserLinkRefresher`);
     * the tap's only job is opening the referrer page — no second
     * notification is posted here, and nothing starts silently.
     * A missing/blank referrer opens nothing.
     */
    private fun handleExpiredLinkIntent(intent: Intent?) {
        if (intent?.action != LinkExpiredNotifier.ACTION_LINK_EXPIRED) return
        val referrer = intent.getStringExtra(LinkExpiredNotifier.EXTRA_REFERRER_URL)
        if (referrer.isNullOrBlank()) return
        startActivity(
            Intent(this, BrowserActivity::class.java)
                .putExtra(BrowserActivity.EXTRA_URL, referrer),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // T038 (Phase 8.2): edge-to-edge — target SDK 36 enforces it,
        // so the app draws behind the system bars and the Scaffold's
        // content padding (system bars) keeps content clear of them.
        // No extra WindowInsets modifiers are needed in the Scaffold:
        // Material 3 places the bottom bar above the navigation bar
        // and insets the content for the status bar by default.
        enableEdgeToEdge()
        handleExpiredLinkIntent(intent)
        handleQuickAccessIntent(intent)
        setContent {
            // Phase 3.13 (T086): the Settings theme choice applies
            // without a restart — NeoDMTheme recomposes on the setting.
            val themeMode by engineSettings.themeMode.collectAsState(initial = null)
            // T038: the system-bar icon contrast follows the RESOLVED
            // theme (the Settings choice, not just the system), so a
            // user-picked light theme on a dark-mode system still gets
            // dark icons, and vice versa.
            val systemDark = isSystemInDarkTheme()
            val resolvedDark = when (ThemeMode.fromSetting(themeMode)) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK, ThemeMode.AMOLED -> true
                ThemeMode.AUTO, ThemeMode.MATERIAL_YOU -> systemDark
            }
            SideEffect {
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !resolvedDark
                    isAppearanceLightNavigationBars = !resolvedDark
                }
            }
            NeoDMTheme(themeMode = themeMode) {
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = backStackEntry?.destination?.route
                // Phase 2.12 (T088/T091): Safe Mode state, refreshed by
                // the 60-second ticker below; disk-full auto-resume is
                // attempted once when the activity first appears.
                var safeModeOn by remember { mutableStateOf(safeMode.isSafeMode()) }
                LaunchedEffect(Unit) {
                    engine.resumeIfSpaceAvailable()
                }
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(60_000)
                        safeMode.maybeExitAfterCleanRun()
                        safeModeOn = safeMode.isSafeMode()
                    }
                }
                // Phase 3.9 (T066): first-run onboarding — null while
                // the store loads (no flash of onboarding on a
                // returning install), false on a fresh install.
                var onboardingDone by remember { mutableStateOf(false) }
                val onboardingCompleted by (application as NeoDMApplication)
                    .onboardingStore.onboardingCompleted.collectAsState(initial = null)
                // Phase 3.13 (T092): the app-lock toggle.
                val appLockEnabled by engineSettings.appLockEnabled.collectAsState(initial = false)
                // Phase 3.12 (T081/T084): a pending share/shortcut
                // opens the Add route once lane A's 3.1 registers it
                // (findNode guard — never a crash before then).
                LaunchedEffect(pendingShareUrl, openAddRequested) {
                    val open = openAddRequested || pendingShareUrl != null
                    if (!open) return@LaunchedEffect
                    if (navController.graph.findNode(NeoDMDestination.Add.route) == null) {
                        return@LaunchedEffect
                    }
                    navController.navigate(NeoDMDestination.Add.route)
                    navController.getBackStackEntry(NeoDMDestination.Add.route)
                        .savedStateHandle["shared_url"] = pendingShareUrl
                    pendingShareUrl = null
                    openAddRequested = false
                }
                // Phase 3.12 (T084): the widget trigger — the engine's
                // own list flow drives it (event-driven); the updater
                // coalesces to at most one widget update per 5 s.
                val widgetScope = rememberCoroutineScope()
                val clipboardScope = rememberCoroutineScope()
                val widgetUpdater = remember {
                    DownloadsWidgetUpdater { state ->
                        widgetScope.launch { updateWidgetState(applicationContext, state) }
                    }
                }
                LaunchedEffect(Unit) {
                    downloadCommands.list().collect { summaries ->
                        val running = summaries.firstOrNull {
                            it.status == DownloadStatus.RUNNING
                        }
                        val state = if (running != null) {
                            WidgetDownloadState(
                                fileName = running.fileName,
                                downloadedBytes = running.downloadedBytes,
                                totalBytes = running.totalBytes,
                                isRunning = true,
                            )
                        } else {
                            WidgetDownloadState("", 0, null, isRunning = false)
                        }
                        widgetUpdater.onStateChanged(System.currentTimeMillis(), state)
                    }
                }
                val browserEnabled by engineSettings.browserEnabled.collectAsState(initial = false)
                Box(modifier = Modifier.fillMaxSize()) {
                Scaffold(
                    bottomBar = {
                        Column {
                            if (BuildConfig.DEBUG) {
                                DebugNavRow(navController = navController)
                            }
                            TokenBottomNav(
                                currentRoute = currentRoute,
                                onTab = { navController.navigateToBottomTab(it) },
                            )
                        }
                    },
                ) { padding ->
                    Column(modifier = Modifier.padding(padding)) {
                        // Phase 2.12 (T088): the Safe Mode banner — the
                        // app crashed repeatedly, so only safe modules
                        // are running. The user can exit it here, or it
                        // exits itself after 10 clean minutes (ticker).
                        if (safeModeOn) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                ),
                                shape = MaterialTheme.shapes.large,
                                modifier = Modifier
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = "Safe Mode is on — only safe modules are running.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    Button(
                                        onClick = {
                                            safeMode.exitByUser()
                                            safeModeOn = safeMode.isSafeMode()
                                        },
                                    ) {
                                        Text(text = "Exit Safe Mode")
                                    }
                                }
                            }
                        }
                        // Phase 3.12 (T081): the foreground clipboard
                        // prompt — one line; Add opens the Add sheet
                        // with the URL, Dismiss never repeats it.
                        clipboardOffer?.let { url ->
                            ClipboardPromptBanner(
                                url = url,
                                onAdd = { shared ->
                                    clipboardScope.launch {
                                        clipboardDismissStore.dismiss(shared)
                                    }
                                    clipboardOffer = null
                                    pendingShareUrl = shared
                                },
                                onDismiss = { dismissed ->
                                    clipboardScope.launch {
                                        clipboardDismissStore.dismiss(dismissed)
                                    }
                                    clipboardOffer = null
                                },
                            )
                        }
                        NavHost(
                            navController = navController,
                            startDestination = NeoDMDestination.Downloads.route,
                            modifier = Modifier.weight(1f),
                        ) {
                            // Phase 3.2 (T020): the real Downloads
                            // list — the placeholder and its
                            // MainActivity FAB are gone; the screen
                            // owns its own "Add download" FAB.
                            composable(NeoDMDestination.Downloads.route) {
                                val listViewModel: DownloadsListViewModel = viewModel(
                                    factory = DownloadsListViewModelFactory(
                                        downloadCommands,
                                        listPreferences,
                                        queueRepository,
                                        linkHealthStore,
                                    ),
                                )
                                DownloadsListScreen(
                                    viewModel = listViewModel,
                                    onAddClick = {
                                        navController.navigate(
                                            NeoDMDestination.Add.route,
                                        )
                                    },
                                    onDownloadClick = { id ->
                                        navController.navigate(
                                            NeoDMDestination.Detail.createRoute(id),
                                        )
                                    },
                                    onCategoriesClick = {
                                        navController.navigate(
                                            NeoDMDestination.Categories.route,
                                        )
                                    },
                                )
                            }
                            // Phase 3.2 (T023): the categories screen.
                            composable(NeoDMDestination.Categories.route) {
                                val categoriesViewModel: CategoriesViewModel = viewModel(
                                    factory = CategoriesViewModelFactory(
                                        categoryRepository,
                                    ),
                                )
                                CategoriesScreen(
                                    viewModel = categoriesViewModel,
                                    onBack = { navController.navigateUp() },
                                )
                            }
                            // Phase 3.2 (T020): the download detail —
                            // lane B/C's screen, wired here so a list
                            // row opens it. Its actions go through
                            // DownloadCommands (the single write path);
                            // remove also navigates back.
                            composable(
                                route = NeoDMDestination.Detail.route,
                                arguments = listOf(
                                    androidx.navigation.navArgument(
                                        NeoDMDestination.Detail.ARG_ID,
                                    ) {
                                        type = androidx.navigation.NavType.LongType
                                    },
                                ),
                            ) { backStackEntry ->
                                val detailId = backStackEntry.arguments
                                    ?.getLong(NeoDMDestination.Detail.ARG_ID)
                                    ?: return@composable
                                val detailScope = rememberCoroutineScope()
                                DownloadDetailScreen(
                                    downloadId = detailId,
                                    rowFlow = downloadRepository.observe(detailId),
                                    eventFlow = engine.observe(detailId),
                                    onPause = {
                                        detailScope.launch {
                                            downloadCommands.pause(detailId)
                                        }
                                    },
                                    onResume = {
                                        detailScope.launch {
                                            downloadCommands.resume(detailId)
                                        }
                                    },
                                    onRemove = {
                                        detailScope.launch {
                                            downloadCommands.remove(detailId)
                                            navController.navigateUp()
                                        }
                                    },
                                    onBack = { navController.navigateUp() },
                                )
                            }
                            // Phase 3.1 (T013/T014/T016): the Add route —
                            // lane C's 3.12 effect navigates here with
                            // the shared URL in savedStateHandle
                            // ("shared_url"); the sheet reads it as a
                            // StateFlow so a value set just after
                            // navigation still arrives. The FAB, the Add
                            // shortcut and the clipboard prompt land
                            // here with no URL.
                            composable(NeoDMDestination.Add.route) { backStackEntry ->
                                val sharedUrl by backStackEntry.savedStateHandle
                                    .getStateFlow<String?>("shared_url", null)
                                    .collectAsState()
                                val addViewModel: AddDownloadViewModel = viewModel(
                                    factory = AddDownloadViewModelFactory(
                                        downloadCommands,
                                        categoryRepository,
                                        queueRepository,
                                        niaEnabled = engineSettings.niaEnabled,
                                        duplicateCheck = duplicateCheck,
                                    ),
                                )
                                AddDownloadSheet(
                                    viewModel = addViewModel,
                                    initialUrl = sharedUrl,
                                    onDismiss = { navController.navigateUp() },
                                    onAdded = { navController.navigateUp() },
                                )
                            }
                            composable(NeoDMDestination.Browser.route) {
                                if (browserEnabled) {
                                    BrowserPlaceholder(
                                        onOpenBrowser = {
                                            startActivity(
                                                Intent(
                                                    this@MainActivity,
                                                    BrowserActivity::class.java,
                                                ),
                                            )
                                        },
                                    )
                                } else {
                                    BrowserNotReadyPlaceholder()
                                }
                            }
                            // Phase 5.3 (T117, G-3): the extractor media
                            // flow — the quality picker for a page /
                            // manifest URL. Reached from the media panel
                            // (once the browser UI host exists) or any
                            // other media-flow entry; the pick enqueues
                            // through DownloadCommands and lands on the
                            // download's detail screen.
                            composable(
                                route = NeoDMDestination.Extractor.route,
                                arguments = listOf(
                                    androidx.navigation.navArgument(
                                        NeoDMDestination.Extractor.ARG_URL,
                                    ) {
                                        type = androidx.navigation.NavType.StringType
                                    },
                                ),
                            ) { backStackEntry ->
                                val extractorUrl = backStackEntry.arguments
                                    ?.getString(NeoDMDestination.Extractor.ARG_URL)
                                    ?: return@composable
                                val extractorViewModel: ExtractorViewModel = viewModel(
                                    factory = ExtractorViewModelFactory(
                                        extractor,
                                        downloadCommands,
                                    ),
                                )
                                ExtractorScreen(
                                    viewModel = extractorViewModel,
                                    url = extractorUrl,
                                    onDone = { id ->
                                        navController.navigate(
                                            NeoDMDestination.Detail.createRoute(id),
                                        )
                                    },
                                    onBack = { navController.navigateUp() },
                                )
                            }
                            composable(NeoDMDestination.Settings.route) {
                                // Phase 7.5 (T065): the "Connect to
                                // Muse" row shows the connected
                                // client, if any, and navigates to
                                // the pairing screen.
                                val devices by pairingManager.observeDevices()
                                    .collectAsState(initial = emptyList())
                                SettingsScreen(
                                    settings = engineSettings,
                                    museConnected = devices.isNotEmpty(),
                                    museClientName = devices.firstOrNull()?.displayName,
                                    onMuseConnectClick = {
                                        navController.navigate(
                                            NeoDMDestination.MuseConnect.route,
                                        )
                                    },
                                    onAuditLogClick = {
                                        navController.navigate(
                                            NeoDMDestination.AuditLog.route,
                                        )
                                    },
                                )
                            }
                            composable(NeoDMDestination.AuditLog.route) {
                                // Phase 7.8 (T074): the audit log —
                                // every AI action, newest first.
                                AuditLogScreen(
                                    auditLogDao = auditLogDao,
                                    failedWrites = roomAuditLogger.failedWrites,
                                    onBack = { navController.navigateUp() },
                                )
                            }
                            composable(NeoDMDestination.MuseConnect.route) {
                                // Phase 7.5 (T065): baseUrl is the
                                // LAN URL from the server status —
                                // null while the server is down, and
                                // the screen disables pairing then.
                                val serverStatus by mcpServer.status.collectAsState()
                                MuseConnectScreen(
                                    pairingManager = pairingManager,
                                    lastPairingAt = engineSettings.mcpLastPairingAt,
                                    baseUrl = serverStatus.url,
                                    onBack = { navController.navigateUp() },
                                )
                            }
                            if (BuildConfig.DEBUG) {
                                composable("download") {
                                    DebugDownloadScreen(
                                        engine = engine,
                                        engineSettings = engineSettings,
                                        onStartService = {
                                            startForegroundService(
                                                Intent(
                                                    this@MainActivity,
                                                    DownloadService::class.java,
                                                ),
                                            )
                                        },
                                    )
                                }
                                composable("health") {
                                    HealthScreen(
                                        healthBus = healthBus,
                                        moduleRegistry = moduleRegistry,
                                        deviceProfileProvider = deviceProfileProvider,
                                    )
                                }
                                composable("selfheal") {
                                    SelfHealActivityScreen(
                                        healLogDao = healLogDao,
                                        safeMode = safeMode,
                                        healthBus = healthBus,
                                    )
                                }
                            }
                        }
                    }
                }
                }
                // Phase 3.9 (T066): first-run onboarding overlay — a
                // full-screen cover (background = theme background) so
                // the list and bottom bar never show through it. While
                // the store loads (null) nothing is overlaid (no flash
                // of onboarding on a returning install). Finish/Skip
                // marks it completed and shows Downloads.
                if (onboardingCompleted == false && !onboardingDone) {
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    ) {
                        OnboardingHost(
                            store = (application as NeoDMApplication).onboardingStore,
                            settings = engineSettings,
                            onFinished = { onboardingDone = true },
                        )
                    }
                }
                // Phase 3.13 (T092): the app-lock overlay — shown while
                // locked (backgrounded with the lock on). The prompt
                // opens at once; a failed or cancelled attempt stays
                // locked, and the Unlock button retries.
                if (appLockEnabled && appLocked) {
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    ) {
                        AppLockScreen(
                            onRequestUnlock = {
                                AppLock(this@MainActivity).prompt(
                                    onUnlocked = { appLocked = false },
                                    onFailed = { /* stays locked */ },
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The token bottom nav (T005, design-tokens.md): 3 items (Browser /
 * Downloads / Settings). The middle item is a raised 52dp ink button
 * (orange when active); side items are icon + label with a `pri`
 * underline when active. No NavigationBar — Material's item cannot
 * express the raised middle button.
 */
@Composable
private fun TokenBottomNav(
    currentRoute: String?,
    onTab: (NeoDMDestination) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TokenNavItem(
            label = "Browser",
            icon = Icons.Filled.Language,
            selected = currentRoute == NeoDMDestination.Browser.route,
            onClick = { onTab(NeoDMDestination.Browser) },
        )
        // Raised middle button (52dp, ink; orange when active).
        val downloadsSelected = currentRoute == NeoDMDestination.Downloads.route ||
            currentRoute?.startsWith("downloads/") == true
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(if (downloadsSelected) Pri else MaterialTheme.colorScheme.inverseSurface)
                .clickable { onTab(NeoDMDestination.Downloads) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Download,
                contentDescription = "Downloads",
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
        TokenNavItem(
            label = "Settings",
            icon = Icons.Filled.Settings,
            selected = currentRoute == NeoDMDestination.Settings.route,
            onClick = { onTab(NeoDMDestination.Settings) },
        )
    }
}

@Composable
private fun TokenNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) Pri else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Pri else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // `pri` underline on active (the filter-tab pattern).
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(if (selected) Pri else Color.Transparent),
        )
    }
}

/**
 * Debug-only row (T005): the three debug destinations, reachable only
 * in debug builds. Never compiled into the release nav.
 */
@Composable
private fun DebugNavRow(
    navController: androidx.navigation.NavController,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Debug:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for ((label, route) in listOf(
            "Download" to "download",
            "Health" to "health",
            "Self heal" to "selfheal",
        )) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = Pri,
                modifier = Modifier.clickable { navController.navigate(route) },
            )
        }
    }
}

/** The browser tab while the flag is on (Phase 4.6 lands the real UI). */
@Composable
private fun BrowserPlaceholder(onOpenBrowser: () -> Unit) {
    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = "Browser",
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = "The full browser UI lands in Phase 4.6. " +
                "This opens the browser process host.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = onOpenBrowser) {
            Text(text = "Open browser")
        }
    }
}

/** The browser tab while the `browser_enabled` flag is off. */
@Composable
private fun BrowserNotReadyPlaceholder() {
    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = "Browser",
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = "The browser arrives in Phase 4.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

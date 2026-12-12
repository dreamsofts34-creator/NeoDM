package com.dreamsofts.neodm

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.speech.RecognizerIntent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.launch
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.browser.BrowserActivity
import com.dreamsofts.neodm.browser.DownloadRefresh
import com.dreamsofts.neodm.browser.MegaTokenStore
import com.dreamsofts.neodm.neo.BrowserRefreshCoordinator
import com.dreamsofts.neodm.data.CategoryRepository
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.data.HealLogDao
import com.dreamsofts.neodm.data.HlsAesKeyStore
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
import com.dreamsofts.neodm.downloads.AutoDeleteChoice
import com.dreamsofts.neodm.downloads.Diagnostics
import com.dreamsofts.neodm.downloads.SchedulerEngine
import com.dreamsofts.neodm.downloads.StorageAnalyzer
import com.dreamsofts.neodm.downloads.StorageItem
import com.dreamsofts.neodm.downloads.ui.DiagnosticsScreen
import com.dreamsofts.neodm.downloads.ui.HelpScreen
import com.dreamsofts.neodm.downloads.ui.QueueScreen
import com.dreamsofts.neodm.downloads.ui.QueueViewModel
import com.dreamsofts.neodm.downloads.ui.SchedulerScreen
import com.dreamsofts.neodm.downloads.ui.StorageScreen
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DuplicateCheck
import com.dreamsofts.neodm.execution.ExactAlarmGuide
import com.dreamsofts.neodm.execution.ScheduleDriver
import com.dreamsofts.neodm.neo.BookmarkStore
import com.dreamsofts.neodm.neo.HistoryStore
import com.dreamsofts.neodm.neo.ReadingListStore
import com.dreamsofts.neodm.neo.FulgurisBrowserHost
import com.dreamsofts.neodm.neo.FulgurisBrowserPage
import com.dreamsofts.neodm.neo.NeoSettingsSyncState
import com.dreamsofts.neodm.neo.NetworkAvailabilitySource
import com.dreamsofts.neodm.neo.NeoViewModel
import com.dreamsofts.neodm.neo.NeoViewModelFactory
import com.dreamsofts.neodm.neo.StoragePermissionGate
import com.dreamsofts.neodm.neo.ShortcutStore
import com.dreamsofts.neodm.neo.collectNeoSettingsSync
import com.neodm.ui.NeoDmApp
import com.neodm.ui.RemoveDownloadDialog
import com.neodm.ui.model.FileChooserSource
import com.neodm.ui.model.NavTab
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.shouldOfferCamera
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * Single activity (T054, FR-042/FR-043).
 *
 * UI v2 (2026-11-30): [NeoDmApp] is the shell — its own 3-item
 * bottom nav (Browser / Downloads / Settings, preview design) over a
 * NavHost whose routes come from [NeoDMDestination]. NeoDmApp is the
 * NavHost start destination; the feature routes (Detail, Add,
 * Categories, Extractor, Queues, Scheduler, Storage, Help,
 * Diagnostics) push on top of it. The old
 * TokenBottomNav and the old Downloads/Settings screens are
 * superseded — they are no longer hosted (kept in the tree for their
 * logic/tests, not deleted yet). The Downloads tab opens on the real
 * download list (NeoViewModel over DownloadCommands); the Browser tab
 * hosts the real in-process Fulguris-core browser (FulgurisBrowserHost);
 * the Settings tab hosts the real settings (NeoSettingsSync over
 * EngineSettings).
 *
 * Debug routes (`download` / `health` / `selfheal`) leave the release
 * nav: they exist only in debug builds ([BuildConfig.DEBUG]), as a
 * small debug row above the shell and as NavHost entries. A
 * release build has no path to them.
 *
 * Spec 019 (Fulguris-core browser): the Browser tab hosts the real
 * in-process Fulguris-core browser (FulgurisBrowserHost); the launchers
 * below are the Activity-owned pieces the browser needs — the voice
 * recognizer, the file picker, and the Android runtime permissions
 * the site-permission flow requests (see FulgurisBrowserHost).
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var engine: DownloadEngine

    @Inject
    lateinit var engineSettings: EngineSettings

    /**
     * The HLS AES key store (provided by
     * [com.dreamsofts.neodm.data.DataModule]), passed to the
     * browser host (optional on the host — null when a test host
     * is built without it).
     */
    @Inject
    lateinit var hlsAesKeyStore: HlsAesKeyStore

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
     * Spec 025 Batch G1 (§10): the browser refresh coordinator (the
     * production `LinkRefresher` for BROWSER rows + the manual
     * "Refresh link" opener). Passed to the host and the ViewModel.
     */
    @Inject
    lateinit var refreshCoordinator: BrowserRefreshCoordinator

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
     * Spec 025 UX-15: the schedule driver — the queue scheduler
     * save path re-arms the alarm / fallback tick after persisting,
     * so a queue schedule saved while the service is dead and the
     * exact-alarm grant is missing is picked up without waiting for
     * the next service start or boot. Same Hilt field-injection
     * access path as `DownloadService` (the driver is a
     * `@Singleton` binding in `AppModule`).
     */
    @Inject
    lateinit var scheduleDriver: ScheduleDriver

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
     * Spec 025 G2 (§11): the foreground clipboard listener (1DM's
     * `onPrimaryClipChanged`). Registered in `onResume`, unregistered
     * in `onPause`, so it can only ever fire while the app is
     * foregrounded — Android 10+ forbids background reads, and the
     * listener is the foreground-only equivalent of 1DM's listener.
     * Gated by the `clipboardCapture` pref (default OFF). It re-runs
     * the same read + [ClipboardPromptDecider] as the onResume read.
     */
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        lifecycleScope.launch {
            if (!engineSettings.clipboardCapture.first()) return@launch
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
     * Spec 015 (§4): the URL a home-screen shortcut (Add to Home
     * screen) handed in — the browser opens at it (the same pattern
     * as `pendingShareUrl`, consumed in setContent).
     */
    private var pendingBrowserUrl by mutableStateOf<String?>(null)

    /**
     * Spec 025 Batch G1 (§10): the download row being refreshed when
     * [pendingBrowserUrl] is a referrer page (the expired-link
     * notification tap / the manual "Refresh link"). The browser tab
     * opens with the row's DownloadInfo attached, so the hand-off
     * opens the editor pre-filled when the fresh link is tapped.
     * Null = a plain browser URL (a shortcut / an external link).
     */
    private var pendingRefreshDownloadId by mutableStateOf<Long?>(null)

    /** Spec 025 §4/§9 (gap fix 2026-12-03, Gap 15): the batch — the
     *  expired-download ids a batch launch intent carries (see
     *  `LinkExpiredNotifier.parseBatch`). Null = no batch pending (a
     *  single-item tap uses `pendingRefreshDownloadId` instead). */
    private var pendingRefreshDownloadIds by mutableStateOf<List<Long>?>(null)

    /**
     * Spec 015 (§4): the voice search recognizer (the omnibox mic).
     * The result is the first recognised phrase, submitted as a
     * search / URL by NeoState. A missing recognizer (no Google app)
     * is a toast, never a crash.
     */
    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        val text = matches?.firstOrNull()?.trim().orEmpty()
        if (text.isNotBlank()) voiceSearchResult?.invoke(text)
    }

    /** The voice-search result consumer (set in setContent — the NeoState hook). */
    private var voiceSearchResult: ((String) -> Unit)? = null

    /**
     * Spec 015 (§4): the file picker for a page's `<input type=file>`
     * (the WebView file chooser). Single-file by default; multiple
     * when the page asked for it. The URIs go back through the host
     * (`answerFileChooser`) — a cancel is an empty list.
     */
    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        fileChooserResult?.invoke(if (uri == null) emptyList() else listOf(uri.toString()))
    }

    private val fileChooserMultipleLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        fileChooserResult?.invoke(uris.map { it.toString() })
    }

    /**
     * Spec 025 H (§15): the camera capture for a page's file input
     * that accepts images. The photo goes to a cache file
     * (FileProvider URI — the camera app cannot write to our
     * private files directly); a cancel answers the file callback
     * with an empty list, like the picker cancel.
     */
    private var cameraPhotoUri: Uri? = null

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = cameraPhotoUri
        cameraPhotoUri = null
        fileChooserResult?.invoke(
            if (success && uri != null) listOf(uri.toString()) else emptyList(),
        )
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) launchCameraCapture() else fileChooserResult?.invoke(emptyList())
    }

    private fun createCameraPhotoUri(): Uri? {
        return runCatching {
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            val file = File(dir, "capture-${java.util.UUID.randomUUID()}.jpg")
            androidx.core.content.FileProvider.getUriForFile(
                this,
                "${applicationContext.packageName}.fileprovider",
                file,
            )
        }.getOrNull()
    }

    private fun launchCameraCapture() {
        val uri = createCameraPhotoUri()
        if (uri == null) {
            fileChooserResult?.invoke(emptyList())
            return
        }
        cameraPhotoUri = uri
        takePictureLauncher.launch(uri)
    }

    /**
     * Spec 021 A-10: the page's accept types travel with the
     * request — an image-accepting input gets an image picker, not
     * a generic one.
     */
    private fun launchFilePicker(multiple: Boolean, acceptTypes: Array<String>) {
        val types = acceptTypes.ifEmpty { arrayOf("*/*") }
        // Spec 025 UX-12: no app on the device can pick this type —
        // guide the user instead of leaving the page's file request
        // hanging (answer it empty, then show the guidance dialog).
        if (!isFilePickerAvailable(types.first())) {
            fileChooserResult?.invoke(emptyList())
            neoStateRef?.filePickerUnavailable = true
            return
        }
        if (multiple) {
            fileChooserMultipleLauncher.launch(types)
        } else {
            fileChooserLauncher.launch(types.first())
        }
    }

    /**
     * Spec 025 UX-12: true when some app on the device can pick a
     * file of [mimeType] (an ACTION_GET_CONTENT handler exists).
     */
    private fun isFilePickerAvailable(mimeType: String): Boolean {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply { type = mimeType }
        return packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .isNotEmpty()
    }

    /** The file-chooser result consumer (set in setContent — the NeoState hook). */
    private var fileChooserResult: ((List<String>) -> Unit)? = null

    /**
     * Spec 021 (B-04): the system default-browser request. The result
     * re-checks the role — the user may have accepted, declined, or
     * picked another browser in the dialog.
     */
    private val defaultBrowserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { refreshDefaultBrowser() }

    /** Re-reads the BROWSER role holder into the state (spec 021 B-04). */
    private fun refreshDefaultBrowser() {
        val roleManager = getSystemService(android.app.role.RoleManager::class.java)
        val isDefault = roleManager
            ?.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER) == true
        neoStateRef?.setDefaultBrowser(isDefault)
    }

    /** The UI state, set in setContent (spec 021 B-04 — onResume refreshes the default-browser role). */
    private var neoStateRef: NeoState? = null

    /**
     * Spec 015 (§4): the Android runtime permissions the
     * site-permission flow requests (CAMERA / RECORD_AUDIO /
     * location). The callback receives true only when EVERY requested
     * permission was granted.
     */
    private var androidPermissionResult: ((Boolean) -> Unit)? = null

    private val androidPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        androidPermissionResult?.invoke(grants.values.all { it })
        androidPermissionResult = null
    }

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
        // Spec 021 (B-04): the default browser can change in system
        // settings while NeoDM is backgrounded — re-read on return.
        refreshDefaultBrowser()
        // Phone-failure UX audit (2026-12-03): a download held for
        // the storage permission survives "Open Settings" — if the
        // user granted it in Settings, resume the held start on
        // return. (The launcher result covers the in-app prompt;
        // the Settings round-trip has no result callback, so this
        // is its only resume path.) No held start = no-op; still
        // denied = no-op. The grant re-enters the gated start, so
        // the roaming / cap / warn gates still run.
        neoStateRef?.let { state ->
            if ((state.pendingStorageUrl != null || state.pendingStorageCapture != null) &&
                ContextCompat.checkSelfPermission(this, StoragePermissionGate.PERMISSION) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                state.onStoragePermissionResult(granted = true, permanentlyDenied = false)
            }
        }
        // Spec 025 G2 (§11): the foreground clipboard listener is
        // registered here and unregistered in onPause — it can only
        // fire while the app is foregrounded. A copy made while the
        // app is open offers the URL without leaving and returning.
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.addPrimaryClipChangedListener(clipboardListener)
        // Phase 3.12 (T081): the foreground-only clipboard read —
        // onResume IS foreground, so this is the one place the
        // clipboard is ever read (ClipboardReader.readForeground).
        // Spec 025 G2 (§11): gated by the clipboardCapture pref
        // (default OFF) — the prompt is opt-in, like 1DM's.
        lifecycleScope.launch {
            if (!engineSettings.clipboardCapture.first()) return@launch
            val dismissed = clipboardDismissStore.dismissedUrls.first()
            val text = ClipboardReader(this@MainActivity).readForeground()
            clipboardOffer = ClipboardPromptDecider.shouldPrompt(
                clipboardText = text,
                isForeground = true,
                dismissedUrls = dismissed,
            )
        }
    }

    override fun onPause() {
        // Spec 025 G2 (§11): the clipboard listener is unregistered
        // here — Android 10+ forbids background clipboard reads, so
        // the listener must never outlive the foreground.
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.removePrimaryClipChangedListener(clipboardListener)
        super.onPause()
    }

    /**
     * Phase 3.12 (T081/T084): share target + app shortcuts.
     *
     * - ACTION_SEND text/plain → the URL is stashed; the new Add
     *   sheet opens with it (`NeoState.openAddSheet`) and runs the
     *   same probe-then-add flow as 3.1.1 — never a silent add.
     * - ACTION_VIEW → the URL is stashed ONLY when
     *   `ViewTarget.isDownloadableViewTarget` says it is a download
     *   (FR-3.1-07/08); ordinary `https://` navigation never opens
     *   the Add sheet.
     * - ACTION_ADD_DOWNLOAD (Add shortcut) opens the Add sheet empty.
     * - ACTION_PAUSE_ALL (Pause all shortcut) pauses every RUNNING
     *   download through DownloadCommands; it never resumes anything.
     *
     * The share/shortcut request opens the Downloads tab first (the
     * sheet lives in NeoDmApp there) and then the sheet — see the
     * setContent effect. The old Add route stays registered but
     * nothing navigates to it any more.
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
                } else if (uri != null && (uri.scheme == "http" || uri.scheme == "https")) {
                    // Spec 021 (B-04): a plain web link (NeoDM is the
                    // default browser, or the user picked it from the
                    // chooser) opens in a browser tab — the Add sheet
                    // is only for downloads.
                    pendingBrowserUrl = uri.toString()
                }
            }
            ACTION_ADD_DOWNLOAD -> openAddRequested = true
            ACTION_PAUSE_ALL -> lifecycleScope.launch {
                val summaries = downloadCommands.list().first()
                QuickAccessActions.pauseAll(downloadCommands, summaries)
            }
            // Spec 015 (§4): a home-screen shortcut (Add to Home
            // screen) — the browser opens at its URL (consumed in
            // setContent, the same pattern as pendingShareUrl).
            FulgurisBrowserHost.ACTION_OPEN_BROWSER_URL -> {
                intent.getStringExtra(FulgurisBrowserHost.EXTRA_BROWSER_URL)
                    ?.takeIf { it.isNotBlank() }?.let { pendingBrowserUrl = it }
            }
        }
    }

    companion object {
        const val ACTION_ADD_DOWNLOAD = "com.dreamsofts.neodm.action.ADD_DOWNLOAD"
        const val ACTION_PAUSE_ALL = "com.dreamsofts.neodm.action.PAUSE_ALL"
    }

    /**
     * Expired-link notification tap (Phase 4.4, T052; FR-423; spec
     * 025 Batch G1 §10). The 2.4 `LinkExpiredNotifier` posts the
     * notification on the `neodm_link_expired` channel with
     * `ACTION_LINK_EXPIRED` + `EXTRA_REFERRER_URL` +
     * `EXTRA_DOWNLOAD_ID`; the tap (with `FLAG_ACTIVITY_NEW_TASK |
     * FLAG_ACTIVITY_CLEAR_TOP`) lands here — cold via [onCreate],
     * warm via [onNewIntent]. The tap opens the stored referrer
     * page in the BROWSER tab (the real browser — the old code
     * started the `:browser`-process placeholder activity, whose
     * content is just "The full browser UI lands in Phase 4.6") with
     * the row's DownloadInfo attached, so the hand-off opens the
     * editor pre-filled when the fresh link is tapped. The refresh
     * SESSION itself starts when the engine calls
     * `LinkRefresher.refresh()` on the parked row and awaits the
     * next capture from the referrer tab (`BrowserRefreshCoordinator`);
     * the tap's only job is opening the referrer page — no second
     * notification is posted here, and nothing starts silently.
     * A missing/blank referrer opens nothing.
     */
    private fun handleExpiredLinkIntent(intent: Intent?) {
        if (intent?.action != LinkExpiredNotifier.ACTION_LINK_EXPIRED) return
        val referrer = intent.getStringExtra(LinkExpiredNotifier.EXTRA_REFERRER_URL)
        if (referrer.isNullOrBlank()) return
        pendingRefreshDownloadId = intent.getLongExtra(LinkExpiredNotifier.EXTRA_DOWNLOAD_ID, -1L)
            .takeIf { it >= 0 }
        pendingRefreshDownloadIds = LinkExpiredNotifier.parseBatch(intent).takeIf { it.isNotEmpty() }
        pendingBrowserUrl = referrer
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Spec 013 (Bug 4): Android 12 splash screen — installed before
        // super.onCreate() (the library's documented order) so the
        // splash shows the NeoDM mark on cream from the first frame.
        // No keep-on-screen condition and no delay: it shows only for
        // E2E run 2 (S-1): keep the system splash up until the
        // onboarding gate resolves (Android Developers, "Splash
        // screens": setKeepOnScreenCondition keeps the splash
        // on-screen while small local data — e.g. in-app settings
        // from disk — loads). The first DataStore read can take
        // seconds on a slow device; without this the app composes
        // live UI first and onboarding pops in over it mid-flow.
        // The condition reads a plain flag flipped by a Main-scope
        // coroutine the moment the first value arrives; the app UI
        // composes underneath meanwhile, so when the splash lifts
        // the user sees onboarding (fresh) or the app (returning)
        // — never live UI first.
        val splashScreen = installSplashScreen()
        var onboardingGateResolved = false
        lifecycleScope.launch {
            (application as NeoDMApplication).onboardingStore.onboardingCompleted.first()
            onboardingGateResolved = true
        }
        splashScreen.setKeepOnScreenCondition { !onboardingGateResolved }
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
                // UI v2 (2026-11-30): the new shell's view model —
                // the real engine, never demo mode (NeoState is built
                // with the engine, so no sample downloads ever appear).
                val neoViewModel: NeoViewModel = viewModel(
                    factory = NeoViewModelFactory(
                        downloadCommands,
                        refreshCoordinator,
                        // Spec 025 UX-15 (R-4): the per-download
                        // schedule save-path re-arm — the same
                        // `scheduleDriver.rearmAlarms()` the queue
                        // SchedulerScreen save calls. Best-effort
                        // inside the ViewModel; evaluates nothing,
                        // so no download starts on save.
                        rearmSchedules = { scheduleDriver.rearmAlarms() },
                    ),
                )
                val neoState = neoViewModel.ui
                neoStateRef = neoState
                val uiScope = rememberCoroutineScope()
                // UI v2: the settings sync — loads the real
                // EngineSettings into NeoState and writes back on
                // change (echo-guarded, never clobbers stored data).
                val settingsSyncState = remember { NeoSettingsSyncState() }
                LaunchedEffect(Unit) {
                    collectNeoSettingsSync(
                        state = neoState,
                        settings = engineSettings,
                        syncState = settingsSyncState,
                        deviceProfileProvider = deviceProfileProvider,
                        healthBus = healthBus,
                        moduleRegistry = moduleRegistry,
                    )
                }
                // Beta: the real network — Wi-Fi / cellular availability,
                // the active transport and roaming — into NeoState, so the
                // warn / roaming / cap gates read the real network (see
                // NetworkAvailabilitySource). The network change is
                // logged once per real change (spec 017 §2).
                val networkAvailability = remember { NetworkAvailabilitySource(this@MainActivity) }
                DisposableEffect(networkAvailability) {
                    onDispose { networkAvailability.close() }
                }
                LaunchedEffect(networkAvailability) {
                    networkAvailability.availability.collect { availability ->
                        neoState.wifiAvailable = availability.wifiAvailable
                        neoState.cellularAvailable = availability.cellularAvailable
                        neoState.activeIsWifi = availability.activeIsWifi
                        neoState.isRoaming = availability.isRoaming
                        neoState.noteNetworkChange()
                    }
                }
                // UI v2: the NeoState hooks — the extractor and share
                // actions go to the real backend.
                LaunchedEffect(Unit) {
                    neoState.onOpenExtractor = { url ->
                        navController.navigate(NeoDMDestination.Extractor.createRoute(url))
                    }
                    // Beta: the remove confirmation — the UI asks first
                    // (askBeforeRemove); this hook does the actual removal
                    // once the user confirms. Assumes the Detail context
                    // (navigateUp after removing); a list remove would
                    // need its own hook.
                    neoState.onRemoveConfirmed = { id ->
                        uiScope.launch {
                            downloadCommands.remove(id)
                            navController.navigateUp()
                        }
                    }
                }
                // UI v2: the real browser host — the forked Fulguris
                // core (TabsManager + WebPageTab + WebViewEx) with the
                // app's ad blocker (see FulgurisBrowserHost). Spec
                // 019: the old System WebView engine is gone. Spec
                // 025 Batch F: the host also gets the HLS AES key
                // store.
                val browserHost = remember {
                    // Spec 025 Batch G1 (UX-27): the MEGA token store
                    // — the EngineSettings `megaToken` key (a
                    // credential: never logged, never in a row).
                    val megaTokenStore = object : MegaTokenStore {
                        override suspend fun token(): String? =
                            engineSettings.megaToken.first()

                        override suspend fun setToken(token: String?) {
                            engineSettings.setMegaToken(token)
                        }
                    }
                    FulgurisBrowserHost(
                        this@MainActivity,
                        neoState,
                        hlsAesKeyStore = hlsAesKeyStore,
                        refreshCoordinator = refreshCoordinator,
                        megaTokenStore = megaTokenStore,
                        // Crash-loop guard (spec 025 §13): the host
                        // reads `lastStartCrashed` before the session
                        // restore and clears the startup marker on
                        // the first page finish.
                        safeMode = safeMode,
                    )
                }
                LaunchedEffect(browserHost) {
                    neoState.browserBridge = browserHost
                    // Spec 025 Batch G1 (§10): the coordinator opens
                    // the referer tab through the host (position 0,
                    // with the DownloadInfo attached) and returns the
                    // engine tab id. A row with no referer opens
                    // nothing — the coordinator reports that honestly.
                    refreshCoordinator.openReferrerPage = { download, info ->
                        val referer = DownloadRefresh.refererFor(download)
                        if (referer == null) null else browserHost.openRefreshTab(referer, info)
                    }
                    // Build-13 phone verdict (2026-12-11): the coordinator
                    // closes a refresh tab whose session ended without a
                    // capture (timeout / cancel) — otherwise dead refresh
                    // tabs pile up. The host posts the close to Main.
                    refreshCoordinator.closeRefreshTab = { tabId ->
                        browserHost.closeRefreshTab(tabId)
                    }
                }
                // Spec 015 (§4): the browser's Activity-owned pieces —
                // the voice recognizer (omnibox mic), the file picker
                // (a page's `<input type=file>`), and the Android
                // runtime permissions the site-permission flow requests.
                // The search engine loads once at startup and is saved
                // on every change (the same hook pattern as the stores
                // below); page darkening follows the resolved theme.
                LaunchedEffect(browserHost) {
                    neoState.searchEngineId = browserHost.prefsStore.loadSearchEngine()
                    neoState.onSearchEngineChange = { id ->
                        uiScope.launch { browserHost.prefsStore.saveSearchEngine(id) }
                    }
                    neoState.onVoiceSearchRequest = {
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                            )
                            putExtra(RecognizerIntent.EXTRA_PROMPT, "Search or type a URL")
                        }
                        runCatching { voiceSearchLauncher.launch(intent) }
                            .onFailure { neoState.toast("Voice search is not available") }
                    }
                    voiceSearchResult = { text -> neoState.onVoiceSearchResult(text) }
                    // Spec 021 (B-04): the default-browser request — the
                    // system role dialog when the role is available,
                    // else the default-apps settings page. The result
                    // re-checks the role (see defaultBrowserLauncher).
                    neoState.onRequestDefaultBrowser = {
                        val roleManager = getSystemService(android.app.role.RoleManager::class.java)
                        val requestIntent = roleManager
                            ?.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER)
                        if (requestIntent != null) {
                            runCatching { defaultBrowserLauncher.launch(requestIntent) }
                                .onFailure {
                                    startActivity(
                                        Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                                    )
                                }
                        } else {
                            startActivity(
                                Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                            )
                        }
                    }
                    refreshDefaultBrowser()
                    neoState.onFileChooserRequest = { multiple, acceptTypes ->
                        fileChooserResult = { uris ->
                            (neoState.browserBridge as? FulgurisBrowserHost)?.answerFileChooser(uris)
                        }
                        // Spec 025 H (§15): an image-accepting input
                        // offers a camera capture first (a source
                        // choice); any other input goes straight to
                        // the picker with no extra tap.
                        if (shouldOfferCamera(acceptTypes)) {
                            neoState.showFileChooserOptions(multiple, acceptTypes)
                        } else {
                            launchFilePicker(multiple, acceptTypes)
                        }
                    }
                    neoState.onFileChooserSource = { source, multiple, acceptTypes ->
                        when (source) {
                            FileChooserSource.FILES -> launchFilePicker(multiple, acceptTypes)
                            FileChooserSource.CAMERA -> {
                                if (ContextCompat.checkSelfPermission(
                                        this@MainActivity,
                                        Manifest.permission.CAMERA,
                                    ) == PackageManager.PERMISSION_GRANTED
                                ) {
                                    launchCameraCapture()
                                } else {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            }
                        }
                    }
                    neoState.onAndroidPermissionRequest = { permissions, onResult ->
                        androidPermissionResult = onResult
                        androidPermissionLauncher.launch(permissions)
                    }
                }
                LaunchedEffect(resolvedDark) {
                    browserHost.setPageDarkMode(resolvedDark)
                }
                // Spec 013 (Phase A): custom browser shortcuts — loaded
                // once at startup from the DataStore, saved on every
                // change (the same hook pattern as the other hooks
                // above). A corrupt stored value loads as an empty list.
                val shortcutStore = remember { ShortcutStore(this@MainActivity) }
                LaunchedEffect(shortcutStore) {
                    neoState.setCustomShortcuts(shortcutStore.load())
                    neoState.onCustomShortcutsChange = { list ->
                        uiScope.launch { shortcutStore.save(list) }
                    }
                }
                // Spec 013 (A5): bookmarks + history — the same pattern.
                // Both are the app's own persistent stores (the
                // browser.db DAOs are :browser-process-only and never
                // written by production code — see BookmarkStore /
                // HistoryStore).
                val bookmarkStore = remember { BookmarkStore(this@MainActivity) }
                LaunchedEffect(bookmarkStore) {
                    neoState.setBookmarks(bookmarkStore.load())
                    neoState.setBookmarkFolders(bookmarkStore.loadFolders())
                    neoState.onBookmarksChange = { list ->
                        uiScope.launch { bookmarkStore.save(list) }
                    }
                    neoState.onBookmarkFoldersChange = { list ->
                        uiScope.launch { bookmarkStore.saveFolders(list) }
                    }
                }
                val historyStore = remember { HistoryStore(this@MainActivity) }
                LaunchedEffect(historyStore) {
                    // Spec 025 UX-02: the user's history cap loads
                    // before the list, so the load prunes to it.
                    neoState.loadHistoryLimitEntries(historyStore.loadLimit())
                    neoState.setHistory(historyStore.load())
                    neoState.onHistoryChange = { list ->
                        uiScope.launch { historyStore.save(list) }
                    }
                    neoState.onHistoryLimitChange = { limit ->
                        uiScope.launch { historyStore.saveLimit(limit) }
                    }
                }
                // Lane G4: the reading list — the same hook pattern.
                val readingListStore = remember { ReadingListStore(this@MainActivity) }
                LaunchedEffect(readingListStore) {
                    neoState.setReadingList(readingListStore.load())
                    neoState.onReadingListChange = { list ->
                        uiScope.launch { readingListStore.save(list) }
                    }
                }
                // Spec 019 (§4): the NTP shortcuts resolve a page's
                // favicon through the host's FaviconModel (the UI must
                // never read the core directly). Resolved once per URL
                // into `urlFavicons`; a failed lookup leaves the
                // first-letter tile in place.
                LaunchedEffect(browserHost) {
                    neoState.onRequestUrlFavicon = { url, title ->
                        uiScope.launch {
                            runCatching { browserHost.faviconForUrl(url, title) }
                                .onSuccess { neoState.urlFavicons[url] = it.asImageBitmap() }
                        }
                    }
                    // B18 (CP-VS-7, P2-VS-2): the picker's poster
                    // tiles load through the host's poster loader
                    // (the UI must never read the network directly).
                    // Resolved once per URL into `vsPosterBitmaps`;
                    // a failed load leaves the Play icon in place.
                    neoState.onRequestVsPoster = { url, referer, userAgent ->
                        uiScope.launch {
                            runCatching { browserHost.loadVsPoster(url, referer, userAgent) }
                                .onSuccess { bitmap ->
                                    if (bitmap != null) neoState.vsPosterBitmaps[url] = bitmap
                                }
                        }
                    }
                }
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
                // the store loads; the system splash is held until
                // the first value arrives (E2E run 2, S-1), so the
                // overlay can only ever appear at launch, never
                // mid-flow over live UI. False on a fresh install.
                var onboardingDone by remember { mutableStateOf(false) }
                val onboardingCompleted by (application as NeoDMApplication)
                    .onboardingStore.onboardingCompleted.collectAsState(initial = null)
                // Phase 3.13 (T092): the app-lock toggle.
                val appLockEnabled by engineSettings.appLockEnabled.collectAsState(initial = false)
                // UI v2 (2026-11-30): a pending share/shortcut opens
                // the NEW Add sheet — first go to the Downloads tab
                // (the sheet lives in NeoDmApp there), then open the
                // sheet with the shared URL (empty for the shortcut).
                LaunchedEffect(pendingShareUrl, openAddRequested) {
                    val open = openAddRequested || pendingShareUrl != null
                    if (!open) return@LaunchedEffect
                    if (navController.currentDestination?.route != NeoDMDestination.Downloads.route) {
                        navController.navigateToBottomTab(NeoDMDestination.Downloads)
                    }
                    neoState.openAddSheet(pendingShareUrl ?: "")
                    pendingShareUrl = null
                    openAddRequested = false
                }
                // Spec 015 (§4): a home-screen shortcut — go to the
                // Browser tab and open its URL (a new tab when the URL
                // is not already open). Spec 025 Batch G1 (§10): an
                // expired-link tap carries the download id — the tab
                // opens with the row's DownloadInfo attached, so the
                // hand-off opens the editor pre-filled when the fresh
                // link is tapped.
                LaunchedEffect(pendingBrowserUrl) {
                    val url = pendingBrowserUrl ?: return@LaunchedEffect
                    // Browser has NO NavHost entry (it renders inside
                    // NeoDmApp via navTab) — navigating to its route
                    // threw IllegalArgumentException on every tap
                    // (2026-12-03). Go to the shell host, then switch
                    // the visible tab.
                    if (navController.currentDestination?.route != NeoDMDestination.Downloads.route) {
                        navController.navigateToBottomTab(NeoDMDestination.Downloads)
                    }
                    neoState.go(NavTab.Browser)
                    val refreshId = pendingRefreshDownloadId
                    val refreshIds = pendingRefreshDownloadIds
                    if (refreshIds != null) {
                        uiScope.launch {
                            val rows = refreshIds.mapNotNull { id ->
                                runCatching { downloadCommands.get(id) }.getOrNull()
                            }
                            if (rows.isNotEmpty()) {
                                refreshCoordinator.openRefreshTabsForBatch(rows)
                            } else {
                                neoState.openUrl(url)
                            }
                        }
                    } else if (refreshId != null) {
                        uiScope.launch {
                            val row = runCatching { downloadCommands.get(refreshId) }.getOrNull()
                            if (row != null) {
                                refreshCoordinator.openRefreshTabManually(row)
                            } else {
                                neoState.openUrl(url)
                            }
                        }
                    } else {
                        neoState.openUrl(url)
                    }
                    pendingBrowserUrl = null
                    pendingRefreshDownloadId = null
                    pendingRefreshDownloadIds = null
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
                Box(modifier = Modifier.fillMaxSize()) {
                    // UI v2 (2026-11-30): NeoDmApp is the shell and
                    // owns the 3-item bottom nav — no Scaffold bottom
                    // bar any more. The Safe Mode banner and the
                    // clipboard prompt sit above the NavHost in-flow;
                    // the NavHost fills the rest.
                    Column(
                        modifier = Modifier.fillMaxSize().statusBarsPadding(),
                    ) {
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
                            startDestination = NeoDMDestination.START_DESTINATION.route,
                            modifier = Modifier.weight(1f),
                        ) {
                            // UI v2 (2026-11-30): the new shell is the
                            // NavHost start destination — Browser /
                            // Downloads / Settings with the preview
                            // design, real data via NeoViewModel. The
                            // start MUST be Downloads (see
                            // NeoDMDestination.START_DESTINATION):
                            // Browser and Settings have NO NavHost
                            // entry — they render inside NeoDmApp,
                            // switched by NeoState.navTab. Setting the
                            // start to Browser threw
                            // IllegalArgumentException on every launch
                            // (2026-12-03, fixed the same day). The
                            // visible launch tab is still Browser, via
                            // the navTab default. A row tap opens the
                            // download's Detail route; the media sheet
                            // overlays when open. The debug row sits
                            // above the shell in debug builds only. The
                            // old DownloadsListScreen is superseded
                            // (kept in the tree, no longer hosted).
                            composable(NeoDMDestination.Downloads.route) {
                                Column(modifier = Modifier.fillMaxSize()) {
                                    if (BuildConfig.DEBUG) {
                                        DebugNavRow(navController = navController)
                                    }
                                    Box(modifier = Modifier.weight(1f)) {
                                        NeoDmApp(
                                            state = neoState,
                                            onItemClick = { name ->
                                                handleNeoItemClick(name, navController, neoState)
                                            },
                                            pageContent = { url ->
                                                FulgurisBrowserPage(
                                                    state = neoState,
                                                    host = browserHost,
                                                    url = url,
                                                )
                                            },
                                            onDownloadClick = { id ->
                                                navController.navigate(
                                                    NeoDMDestination.Detail.createRoute(id),
                                                )
                                            },
                                            connectionsPerFile = settingsSyncState.connectionsPerFile,
                                            connectionsCeiling = settingsSyncState.connectionsCeiling,
                                            deviceTierName = settingsSyncState.deviceTierName,
                                            manyConnections = settingsSyncState.manyConnections,
                                            onManyConnectionsChange = { many ->
                                                uiScope.launch {
                                                    engineSettings.setManyConnections(many)
                                                }
                                            },
                                            speedLimitBps = settingsSyncState.speedLimitBps,
                                            speedLimitKnown = settingsSyncState.speedLimitKnown,
                                            onSpeedLimitChange = { bps ->
                                                uiScope.launch {
                                                    engineSettings.setGlobalSpeedLimitBps(bps)
                                                }
                                            },
                                            healthSummary = settingsSyncState.healthSummary,
                                            onStorage = {
                                                navController.navigate(NeoDMDestination.Storage.route)
                                            },
                                        )
                                    }
                                }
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
                                        // Beta: ask-before-remove — the UI
                                        // asks first; the actual removal runs
                                        // through neoState.onRemoveConfirmed.
                                        neoState.requestRemove(detailId)
                                    },
                                    // B21: FAILED rows retry by resuming
                                    // the same row (part / segments reused).
                                    onRetry = { neoViewModel.resume(detailId) },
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
                            // UI v2 (2026-11-30): the Browser tab lives
                            // inside NeoDmApp now (real WebView via
                            // FulgurisBrowserHost) — no NavHost entry any
                            // more. The :browser-process BrowserActivity
                            // is still used for expired-link taps.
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
                            // UI v2 (2026-11-30): the Settings tab lives
                            // inside NeoDmApp now (real settings via
                            // NeoSettingsSync) — no NavHost entry any
                            // more. Its rows land on the routes below.
                            // Queues & schedule — the "Queues & schedule"
                            // Settings row lands here; the Scheduler
                            // button on the screen reaches the scheduler.
                            composable(NeoDMDestination.Queues.route) {
                                val queueViewModel: QueueViewModel = viewModel(
                                    factory = QueueViewModelFactory(
                                        downloadCommands,
                                        queueRepository,
                                        deviceProfileProvider,
                                    ),
                                )
                                QueueScreen(
                                    viewModel = queueViewModel,
                                    onSchedulerClick = {
                                        navController.navigate(
                                            NeoDMDestination.Scheduler.route,
                                        )
                                    },
                                )
                            }
                            composable(NeoDMDestination.Scheduler.route) {
                                val queues by queueRepository.observeAll()
                                    .collectAsState(initial = emptyList())
                                val schedules = queues.map { entity ->
                                    SchedulerEngine.QueueSchedule(
                                        queueId = entity.id,
                                        queueName = entity.name,
                                        scheduleEnabled = entity.scheduleEnabled,
                                        scheduleStartMinutes = entity.scheduleStartMinutes,
                                        scheduleStopMinutes = entity.scheduleStopMinutes,
                                        scheduleDays = entity.scheduleDays,
                                        scheduleOnceDate = entity.scheduleOnceDate,
                                        capEnabled = entity.capEnabled,
                                        capBytes = entity.capBytes,
                                        capHours = entity.capHours,
                                        // No period accounting is kept
                                        // per queue — null means the
                                        // period has not started.
                                        capPeriodStartMs = null,
                                        capBytesUsed = 0,
                                    )
                                }
                                val schedulerScope = rememberCoroutineScope()
                                SchedulerScreen(
                                    schedules = schedules,
                                    onSave = { schedule ->
                                        schedulerScope.launch {
                                            val entity = queueRepository.get(schedule.queueId)
                                                ?: return@launch
                                            queueRepository.update(
                                                entity.copy(
                                                    scheduleEnabled = schedule.scheduleEnabled,
                                                    scheduleStartMinutes = schedule.scheduleStartMinutes,
                                                    scheduleStopMinutes = schedule.scheduleStopMinutes,
                                                    scheduleDays = schedule.scheduleDays,
                                                    scheduleOnceDate = schedule.scheduleOnceDate,
                                                    capEnabled = schedule.capEnabled,
                                                    capBytes = schedule.capBytes,
                                                    capHours = schedule.capHours,
                                                ),
                                            )
                                            // Spec 025 UX-15: re-arm
                                            // after the save — the
                                            // re-arm reads the stored
                                            // rows for the next window
                                            // start, so it must see
                                            // the update. Best-effort
                                            // (runCatching) so a
                                            // throwing re-arm can't
                                            // break the save; the next
                                            // service start or boot
                                            // re-arms instead.
                                            // `rearmAlarms()` evaluates
                                            // nothing, so no download
                                            // starts on save.
                                            runCatching { scheduleDriver.rearmAlarms() }
                                        }
                                    },
                                    onExactAlarmGuide = {
                                        startActivity(
                                            ExactAlarmGuide.exactAlarmSettingsIntent(packageName),
                                        )
                                    },
                                )
                            }
                            // Storage — the "Download folder" Settings
                            // row lands here. Items are the COMPLETED
                            // downloads, read from Room; the path is
                            // the real public Downloads file, the size
                            // is the file on disk when it exists.
                            composable(NeoDMDestination.Storage.route) {
                                val downloadsDir = Environment.getExternalStoragePublicDirectory(
                                    Environment.DIRECTORY_DOWNLOADS,
                                )
                                // Spec 022 (L-5): the Flow operator must
                                // not run in composition — it re-collects
                                // on every recomposition. Build the mapped
                                // Flow once per repository, then collect it.
                                val storageItemsFlow = remember(downloadRepository) {
                                    downloadRepository.observeAll()
                                        .map { entities ->
                                            entities.filter {
                                                it.status == DownloadStatus.COMPLETED
                                            }.map { entity ->
                                                val file = File(downloadsDir, entity.fileName)
                                                StorageItem(
                                                    downloadId = entity.id,
                                                    fileName = entity.fileName,
                                                    path = file.absolutePath,
                                                    sizeBytes = if (file.exists()) {
                                                        file.length()
                                                    } else {
                                                        entity.totalBytes ?: entity.downloadedBytes
                                                    },
                                                    status = entity.status,
                                                    // updatedAt moves on every
                                                    // status change — for a
                                                // COMPLETED row that is
                                                // the completion time.
                                                completedAtMs = entity.updatedAt,
                                            )
                                        }
                                    }
                                }
                                val storageItems by storageItemsFlow.collectAsState(initial = emptyList())
                                val totalBytes = storageItems.sumOf { it.sizeBytes }
                                val storageScope = rememberCoroutineScope()
                                StorageScreen(
                                    items = storageItems,
                                    totalBytes = totalBytes,
                                    safFolderUri = neoState.safDownloadFolderUri,
                                    onSafFolderChange = { uri -> neoState.safDownloadFolderUri = uri },
                                    onAutoDelete = { candidates, choice ->
                                        storageScope.launch {
                                            for (item in candidates) {
                                                when (choice) {
                                                    AutoDeleteChoice.FILES_ONLY ->
                                                        File(item.path).delete()
                                                    AutoDeleteChoice.FILES_AND_RECORDS ->
                                                        downloadCommands.remove(
                                                            item.downloadId,
                                                            deleteFiles = true,
                                                        )
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                            // Help — the "Keep downloads running"
                            // Settings row lands here: the real
                            // battery-optimization guidance.
                            composable(NeoDMDestination.Help.route) {
                                HelpScreen(
                                    onOpenBatterySettings = {
                                        startActivity(ExactAlarmGuide.batterySettingsIntent())
                                    },
                                )
                            }
                            // Diagnostics — the "Self-heal activity"
                            // Settings row lands here: the heal log +
                            // module health, with a shareable export.
                            composable(NeoDMDestination.Diagnostics.route) {
                                DiagnosticsScreen(
                                    healEntries = healLogDao.observeRecent(100),
                                    appVersion = BuildConfig.VERSION_NAME,
                                    onExport = { text ->
                                        val intent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, text)
                                        }
                                        startActivity(
                                            Intent.createChooser(intent, "Share diagnostics"),
                                        )
                                    },
                                    body = {
                                        SelfHealActivityScreen(
                                            healLogDao = healLogDao,
                                            safeMode = safeMode,
                                            healthBus = healthBus,
                                        )
                                    },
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
                // CI-fix-32 (F13 P0): the "Remove download?" dialog
                // lives at the Activity root, next to the NavHost — NOT
                // inside NeoDmApp, which is only composed in the
                // Downloads route. Remove on the Detail screen used to
                // set pendingRemoveId with nothing ever rendering it
                // (run 6, flow 08). Composed here it appears from any
                // destination (Downloads list, Detail, or elsewhere).
                RemoveDownloadDialog(neoState)
                // Phase 3.9 (T066): first-run onboarding overlay — a
                // full-screen cover (background = theme background) so
                // the list and bottom bar never show through it. The
                // system splash is held until the gate resolves (E2E
                // run 2, S-1), so this overlay only ever appears at
                // launch, never mid-flow. Finish/Skip marks it
                // completed and shows Downloads.
                if (onboardingCompleted == false && !onboardingDone) {
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            // E2E run 2 (S-4): the overlay is
                            // touch-modal — a tap anywhere on it is
                            // consumed here and never reaches the UI
                            // underneath (a tap on the covered bottom
                            // bar used to switch tabs behind it).
                            // No ripple: the tap is a swallow, not an
                            // action. The overlay's own buttons still
                            // receive their taps first (child-first).
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { /* consume */ },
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
 * UI v2 (2026-11-30): the named rows / menu items from NeoDmApp,
 * routed to real destinations. Rows with no real destination never
 * reach this handler — the dead menu rows (Bookmark / History /
 * Bookmarks) are hidden in the UI, and the Dual cap rows are
 * display-only — so every name that arrives here has a real action.
 * Anything unknown is a no-op: it must never toast as a placeholder
 * for a real action.
 */
private fun handleNeoItemClick(
    name: String,
    navController: NavController,
    state: NeoState,
) {
    when (name) {
        "Queues & schedule" -> navController.navigate(NeoDMDestination.Queues.route)
        "Download folder" -> navController.navigate(NeoDMDestination.Storage.route)
        "Keep downloads running" -> navController.navigate(NeoDMDestination.Help.route)
        "Self-heal activity" -> navController.navigate(NeoDMDestination.Diagnostics.route)
        "Reload" -> state.reloadPage()
        "Add tab to new group" -> state.groupCurrentTab()
        "Clear browsing data" -> state.requestClearBrowsingData()
        "Desktop site" -> state.toggleDesktopSite()
    }
}

/**
 * UI v2 (2026-11-30): the manual factory for QueueViewModel (the
 * plain-ViewModel pattern used across this activity — no Hilt
 * ViewModel injection for these screens).
 */
private class QueueViewModelFactory(
    private val commands: DownloadCommands,
    private val queueRepository: QueueRepository,
    private val deviceProfileProvider: DeviceProfileProvider,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass == QueueViewModel::class.java) {
            "QueueViewModelFactory only creates QueueViewModel"
        }
        return QueueViewModel(commands, queueRepository, deviceProfileProvider) as T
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

// UI v2 (2026-11-30): the old BrowserPlaceholder /
// BrowserNotReadyPlaceholder are gone — the Browser tab is the real
// WebView inside NeoDmApp now, and the :browser-process
// BrowserActivity is only opened for expired-link taps.

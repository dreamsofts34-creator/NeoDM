package com.neodm.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.neo.FulgurisBrowserHost
import com.dreamsofts.neodm.neo.StoragePermissionGate
import com.neodm.ui.components.*
import com.neodm.ui.model.NavTab
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.SubPage
import com.neodm.ui.model.isWebLink
import com.neodm.ui.screens.*
import com.neodm.ui.theme.Neo
import com.neodm.ui.theme.NeoTheme
import kotlinx.coroutines.delay

/**
 * The entry point for the whole UI.
 *
 * @param state        UI state (connect the app's real data here)
 * @param onItemClick  named rows / menu items routed to real destinations
 * @param pageContent  the web page area; provide the real WebView here
 * @param onDownloadClick  opens a download's detail screen
 * @param connectionsPerFile / connectionsCeiling / deviceTierName /
 *   manyConnections / onManyConnectionsChange  the real per-file
 *   connection values from the settings sync (null = not loaded yet)
 * @param speedLimitBps / speedLimitKnown / onSpeedLimitChange  the real
 *   global speed limit from the settings sync
 * @param healthSummary  the real module-health summary from the sync
 */
@Composable
fun NeoDmApp(
    state: NeoState = remember { NeoState() },
    onItemClick: (String) -> Unit = {},
    pageContent: @Composable (url: String) -> Unit = { SamplePage() },
    onDownloadClick: (Long) -> Unit = {},
    // Real settings values (from NeoSettingsSync) — null / false until
    // the sync loads, so the screens show honest unknowns, never defaults.
    connectionsPerFile: Int? = null,
    connectionsCeiling: Int? = null,
    deviceTierName: String? = null,
    manyConnections: Boolean = false,
    onManyConnectionsChange: ((Boolean) -> Unit)? = null,
    speedLimitBps: Long? = null,
    speedLimitKnown: Boolean = false,
    onSpeedLimitChange: ((Long?) -> Unit)? = null,
    healthSummary: String? = null,
    // Spec 025 Batch G1 (UX-13): the overflow menu's "Storage" opens
    // the Storage screen (MainActivity navigates there).
    onStorage: () -> Unit = {},
) {
    if (state.isDemo) {
        LaunchedEffect(state) {
            while (true) {
                delay(1500)
                state.demoTick()
            }
        }
    }
    LaunchedEffect(state.toastKey) {
        if (state.toastMessage != null) {
            delay(1800)
            state.clearToast()
        }
    }
    // "Tab closed — Undo" (spec 021 A-18): the snackbar dismisses
    // itself after 5 seconds; Recently closed keeps the tab longer.
    LaunchedEffect(state.tabClosedUndoKey) {
        if (state.tabClosedUndo != null) {
            delay(5000)
            state.clearTabClosedUndo()
        }
    }
    // "Pop-up blocked" (spec 021 B-09; spec 025 Gap 13 / re-audit
    // R-3, 2026-12-03): the notice is persistent — it NEVER
    // auto-dismisses, so the held pop-up is never dropped unseen.
    // It leaves only when the user picks Show / Always allow /
    // Dismiss in the snackbar. (The old 8 s auto-dismiss lived
    // here; it dropped the held pop-up with the notice.)

    // The blocked-download notice (spec 025 §9; 1DM's 3000 ms
    // SnackBar — phone-failure UX audit, 2026-12-03: the state
    // existed and the host set it, but nothing ever rendered it, so
    // a blocked download vanished silently). The key restarts the
    // timer for each new block.
    LaunchedEffect(state.blockedDownloadKey) {
        if (state.blockedDownloadUrl != null) {
            delay(3000)
            state.dismissBlockedDownload()
        }
    }

    // Remember each screen's scroll position across tab switches.
    val screens = rememberSaveableStateHolder()
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    LaunchedEffect(state.sheetOpen) {
        if (!state.sheetOpen) focus.clearFocus() // dismiss the keyboard
    }

    // Beta Bug 3: storage permission at download time (Fulguris
    // shape). The granted state resolves once at startup, so a
    // returning user who already granted never sees a request; the
    // request fires whenever a start holds on it (the launch
    // counter), and the result re-enters the gated start.
    val appContext = LocalContext.current
    val storageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val activity = appContext.findActivity()
        val permanentlyDenied = !granted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(
                activity, StoragePermissionGate.PERMISSION,
            )
        state.onStoragePermissionResult(granted, permanentlyDenied)
    }
    LaunchedEffect(Unit) {
        state.deviceApiLevel = android.os.Build.VERSION.SDK_INT
        state.storageGranted = ContextCompat.checkSelfPermission(
            appContext, StoragePermissionGate.PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
    }
    LaunchedEffect(state.storageLaunchRequest) {
        if (state.storageLaunchRequest > 0) {
            storageLauncher.launch(StoragePermissionGate.PERMISSION)
        }
    }

    NeoTheme(state.themeMode) {
        val c = Neo.colors
        SystemBarIcons(darkBackground = c.isDark)
        // Batch B6 (CP-BRW-6 / P0-BRW-1): fullscreen video hides the
        // system bars too — the status bar drawing over the video is
        // not fullscreen.
        FullscreenSystemBars(fullscreenActive = state.fullscreenActive)
        BackHandler(
            enabled = state.fullscreenActive || state.omniboxOpen || state.sheetOpen || state.menuOpen || state.tabsOpen ||
                state.subPage != null || state.bookmarksOpen || state.historyOpen || state.readingListOpen ||
                state.siteInfoOpen || state.vsPickerOpen || state.downloadEditorTarget != null || state.findBarOpen ||
                (state.navTab == NavTab.Browser && state.pageUrl != null) ||
                state.navTab != NavTab.Downloads,
        ) {
            // The decision lives in NeoState.handleBack (spec 021 A-01)
            // so it is unit-testable; the enabled condition mirrors
            // it exactly (some branch would run). The overlay flags
            // are in the condition too (Batch B5, CP-BRW-1): an
            // overlay open on the Downloads tab — the download editor
            // from the Add flow — must enable Back so it closes the
            // editor instead of exiting the app with it open. The page branch is
            // Browser-only (phone-failure UX audit, 2026-12-03): the
            // page URL is preserved across bottom-tab switches, so a
            // Back press on Downloads must not claim to handle
            // anything — otherwise Back would stop exiting the app
            // there while doing nothing.
            state.handleBack()
        }

        Box(Modifier.fillMaxSize().background(c.bg)) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    screens.SaveableStateProvider(state.navTab) {
                        when (state.navTab) {
                            // One persistent browser screen (spec 016,
                            // §3): the home and the page are one
                            // screen now — no PageOverlay on top of it.
                            NavTab.Browser -> BrowserScreen(state, pageContent)
                            NavTab.Downloads -> DownloadsScreen(
                                state,
                                Modifier.statusBarsPadding(),
                                onDownloadClick = onDownloadClick,
                                onStorage = onStorage,
                            )
                            NavTab.Settings -> SettingsScreen(
                                state,
                                Modifier.statusBarsPadding(),
                                onItemClick,
                                connectionsPerFile = connectionsPerFile,
                                connectionsCeiling = connectionsCeiling,
                                deviceTierName = deviceTierName,
                                manyConnections = manyConnections,
                                onManyConnectionsChange = onManyConnectionsChange,
                                speedLimitBps = speedLimitBps,
                                speedLimitKnown = speedLimitKnown,
                                onSpeedLimitChange = onSpeedLimitChange,
                                healthSummary = healthSummary,
                            )
                        }
                    }
                }
                // Batch B6 (CP-BRW-6 / P0-BRW-1): fullscreen video is
                // actually fullscreen — the bottom nav hides while a
                // video is fullscreen, so it can neither cover the
                // video nor be tapped mid-video (a tap on Downloads /
                // Settings used to leave the video playing behind
                // another tab). The content Box above has weight(1f),
                // so it expands to the whole screen when the bar is
                // gone. The condition is fullscreen-only: a wrong
                // condition here would hide the nav on non-video
                // screens, and fullscreen can only be entered from
                // the browser page.
                if (!state.fullscreenActive) BottomBar(state.navTab, state::go)
            }

            when (state.subPage) {
                SubPage.MobileData -> MobileDataScreen(state, onBack = { state.subPage = null }, onItemClick = onItemClick)
                SubPage.About -> AboutScreen(state, onBack = { state.subPage = null })
                // Spec 017 (§2): the Debug logs screen (Settings → Debug logs).
                SubPage.DebugLogs -> DebugLogsScreen(state, onBack = { state.subPage = null })
                // Spec 025 Batch C (§7): the Ad-blocker screen (Settings → Ad-blocker).
                SubPage.AdBlocker -> AdBlockerSettingsScreen(state, onBack = { state.subPage = null })
                null -> Unit
            }
            // Lane G4: the overflow menu fades + scales in from the
            // top-right (150/200 ms, Chrome's menu timing) and out
            // over 100/150 ms. The AnimatedVisibility keeps the menu
            // composed while it closes — a bare `if (menuOpen)` would
            // cut the exit short.
            AnimatedVisibility(
                visible = state.menuOpen,
                enter = fadeIn(tween(150)) + scaleIn(
                    tween(200), initialScale = 0.98f,
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0f),
                ),
                exit = fadeOut(tween(100)) + scaleOut(
                    tween(150), targetScale = 0.98f,
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0f),
                ),
            ) {
                BrowserMenu(state, onItemClick)
            }
            // The shortcut editor (bottom sheet) lives here, above
            // the browser, so it opens from the "Add" tile on any
            // screen. (The QR scanner was removed 2026-12-11: it
            // kept crashing on the owner's phone on build 14 after
            // the build-14 lifecycle fix, with no crash log to
            // diagnose from — removed rather than fixed blind.)
            if (state.shortcutEditorOpen) {
                AnimatedVisibility(
                    state.shortcutEditorOpen,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                ) {
                    ShortcutEditorSheet(state)
                }
            }
            // Spec 013 (A5): the Bookmarks + History screens (full-screen
            // overlays from the menu) and the tab-group picker (a bottom
            // sheet from a long-press on a tab card).
            if (state.bookmarksOpen) BookmarksScreen(state)
            if (state.historyOpen) HistoryScreen(state)
            // Lane G4: the Reading list screen (the menu's "Reading
            // list" row) — saved-for-later pages, newest first.
            if (state.readingListOpen) ReadingListScreen(state)
            if (state.sitePermissionsOpen) SitePermissionsScreen(state)
            if (state.groupPickerOpen) {
                AnimatedVisibility(
                    state.groupPickerOpen,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                ) {
                    GroupPickerSheet(state)
                }
            }
            // Spec 015 (§4): the browser's page-request dialogs (site
            // permission / JS / HTTP auth / form resubmission / external
            // URL / back-forward history) and the site-info sheet (the
            // omnibox lock icon). They live here, above every screen,
            // so they can appear from any entry point — the same pattern
            // as the warn-before-data / remove confirmations below.
            BrowserPermissionDialog(state)
            TabCreateFailedDialog(state)
            OpenTabConfirmDialog(state)
            FileChooserSourceDialog(state)
            FilePickerUnavailableDialog(state)
            AddToHomeScreenDialog(state)
            BrowserJsDialog(state)
            BrowserHttpAuthDialog(state)
            BrowserFormResubmissionDialog(state)
            BrowserExternalUrlDialog(state)
            BrowserAppLaunchDialog(state)
            ClearBrowsingDataDialog(state)
            BrowserBlobDownloadConfirmDialog(state)
            BrowserBlockedLocalFileDialog(state)
            BackForwardMenu(state)
            // Spec 016 (§4/§6): the download editor (the capture
            // flow's confirm step) and the long-press link menu.
            state.downloadEditorTarget?.let { target ->
                DownloadEditorDialog(state, target)
            }
            // Lane F (VS Engine): the detected-videos picker sheet
            // (bottom sheet from the floating Videos chip).
            if (state.vsPickerOpen) {
                AnimatedVisibility(
                    state.vsPickerOpen,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                ) {
                    VsPickerSheet(state)
                }
            }
            AnimatedVisibility(
                state.linkMenuUrl != null,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it },
                exit = slideOutVertically { it },
            ) {
                LinkMenuSheet(state)
            }
            AnimatedVisibility(
                state.imageMenuUrl != null,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it },
                exit = slideOutVertically { it },
            ) {
                ImageMenuSheet(state)
            }
            if (state.siteInfoOpen) {
                AnimatedVisibility(
                    state.siteInfoOpen,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                ) {
                    SiteInfoSheet(state)
                }
            }

            AnimatedVisibility(state.sheetOpen, enter = fadeIn(), exit = fadeOut()) {
                Box(
                    Modifier.fillMaxSize().background(Color(0xFF15110F).copy(alpha = .5f))
                        .plainClick { state.sheetOpen = false },
                )
            }
            AnimatedVisibility(
                state.sheetOpen,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it },
                exit = slideOutVertically { it },
            ) {
                AddDownloadSheet(
                    url = state.sheetUrl,
                    onUrlChange = { state.sheetUrl = it },
                    isDemo = state.isDemo,
                    onPaste = {
                        val text = clipboard.getText()?.text?.trim().orEmpty()
                        if (isWebLink(text)) {
                            state.sheetUrl = text
                            state.toast("Link pasted")
                        } else {
                            state.toast("No link in clipboard")
                        }
                    },
                    onStart = {
                        // Avoid a double tap creating two downloads while closing.
                        if (state.sheetOpen) {
                            if (isWebLink(state.sheetUrl.trim())) state.sheetOpen = false
                            state.startDownload(state.sheetUrl)
                        }
                    },
                )
            }

            // Beta: the two settings confirmations (warn-before-data and
            // ask-before-remove). Both live here, above every screen, so
            // they can appear from any entry point (Add sheet, feed card,
            // detail screen).
            // Spec 023 (B-01): the dialog watches [NeoState.warnDialogPending],
            // not just the Add-sheet URL — a browser capture parks in
            // pendingWarnCapture, and before this fix that hold had no
            // dialog at all, so the download vanished silently.
            if (state.warnDialogPending) {
                AlertDialog(
                    onDismissRequest = { state.cancelWarnDownload() },
                    title = { Text("Use mobile data?", fontWeight = FontWeight.Bold) },
                    text = {
                        // The dialog names the file (phone-failure UX
                        // audit, 2026-12-03): the editor had already
                        // closed when this dialog appeared, so "this
                        // download" no longer said which file it
                        // meant. A bulk confirm names the count.
                        val count = state.pendingWarnCount
                        val name = state.pendingWarnFileName
                        Text(
                            when {
                                count > 1 -> "You are on mobile data. These $count downloads will use your mobile data allowance."
                                name != null -> "You are on mobile data. “$name” will use your mobile data allowance."
                                else -> "You are on mobile data. This download will use your mobile data allowance."
                            },
                            color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { state.confirmWarnDownload() }) { Text("Download") }
                    },
                    dismissButton = {
                        TextButton(onClick = { state.cancelWarnDownload() }) { Text("Cancel") }
                    },
                )
            }
            // Beta Bug 3: storage permission — denied once explains
            // and re-asks; denied twice / permanently opens Settings.
            if (state.storageRationaleVisible) {
                AlertDialog(
                    onDismissRequest = { state.abandonHeldStorageStart() },
                    title = { Text("Storage permission needed", fontWeight = FontWeight.Bold) },
                    text = {
                        Text(
                            "NeoDM saves downloads to your Downloads folder. Allow storage access to start this download.",
                            color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { state.retryStoragePermission() }) { Text("Try again") }
                    },
                    dismissButton = {
                        TextButton(onClick = { state.abandonHeldStorageStart() }) { Text("Cancel") }
                    },
                )
            }
            if (state.storageSettingsVisible) {
                AlertDialog(
                    onDismissRequest = { state.abandonHeldStorageStart() },
                    title = { Text("Storage permission denied", fontWeight = FontWeight.Bold) },
                    text = {
                        Text(
                            "Storage access is off. Open app settings to allow it, then try again.",
                            color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            // Hide the dialogs but KEEP the held start
                            // (cancelStoragePermission, not abandon):
                            // granting in Settings resumes it on
                            // return via MainActivity.onResume.
                            state.cancelStoragePermission()
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", appContext.packageName, null),
                            )
                            appContext.startActivity(intent)
                        }) { Text("Open Settings") }
                    },
                    dismissButton = {
                        TextButton(onClick = { state.abandonHeldStorageStart() }) { Text("Cancel") }
                    },
                )
            }
            // CI-fix-32 (F13 P0): the "Remove download?" dialog NO LONGER
            // lives here. It was composed inside NeoDmApp, which only
            // exists in the Downloads route — so Remove on the Detail
            // screen set pendingRemoveId and nothing ever rendered it
            // (run 6, flow 08). It now lives in [RemoveDownloadDialog],
            // hosted at the Activity root (MainActivity, next to the
            // NavHost), so it appears from any destination.

            // "Tab closed — Undo" (spec 021 A-18) takes the bottom
            // slot over a plain toast while it is showing.
            if (state.tabClosedUndo != null) {
                TabClosedUndoSnackbar(state)
            } else if (state.blockedPopupDomain != null) {
                BlockedPopupSnackbar(state)
            } else if (state.blockedDownloadUrl != null) {
                BlockedDownloadSnackbar(state)
            } else {
                state.toastMessage?.let { message ->
                    Text(
                        message, color = c.bg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                            .padding(start = 20.dp, end = 20.dp, bottom = 92.dp)
                            .background(c.ink, RoundedCornerShape(14.dp))
                            .padding(horizontal = 18.dp, vertical = 11.dp),
                    )
                }
            }
        }
    }
}

/**
 * CI-fix-32 (F13 P0): the "Remove download?" confirmation — hosted at
 * the Activity root (MainActivity, next to the NavHost) so it can
 * appear from ANY destination. It used to live inside [NeoDmApp],
 * which is only composed in the Downloads route — so Remove on the
 * Detail screen set pendingRemoveId and nothing ever rendered it
 * (E2E run 6, flow 08: assert failed after 17.2 s, row not removed).
 * The dialog itself is unchanged (same copy, same buttons); only the
 * host moved. The shown-log proves the composition in run 7.
 */
@Composable
fun RemoveDownloadDialog(state: NeoState) {
    val c = Neo.colors
    val pendingId = state.pendingRemoveId
    LaunchedEffect(pendingId) {
        if (pendingId != null) NeoLog.i(LogTags.UI, "Remove dialog shown id=$pendingId")
    }
    pendingId?.let { id ->
        val name = state.downloads.firstOrNull { it.id == id }?.name ?: "this download"
        AlertDialog(
            onDismissRequest = { state.cancelRemove() },
            title = { Text("Remove download?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove \"$name\" from the list?",
                    color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = { state.confirmRemove() }) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { state.cancelRemove() }) { Text("Cancel") }
            },
        )
    }
}

/** Unwraps a Context to its Activity, if it has one. */
private fun Context.findActivity(): Activity? {
    var context: Context = this
    while (context !is Activity && context is ContextWrapper) context = context.baseContext
    return context as? Activity
}

/**
 * "Tab closed — Undo" (spec 021 A-18): the bottom snackbar shown
 * after a single tab closes. Undo restores the tab from Recently
 * closed; the snackbar dismisses itself after 5 seconds (the
 * LaunchedEffect in [NeoDmApp]).
 */
@Composable
fun androidx.compose.foundation.layout.BoxScope.TabClosedUndoSnackbar(state: NeoState) {
    val c = Neo.colors
    Row(
        Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = 92.dp)
            .background(c.ink, RoundedCornerShape(14.dp))
            .padding(start = 18.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Tab closed", color = c.bg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { state.undoCloseTab() }) {
            Text("Undo", color = c.pri, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * "Pop-up blocked" (spec 021 B-09, spec 025 Batch C §8; Gap 13 /
 * re-audit R-3, 2026-12-03): the bottom snackbar shown when a
 * non-gesture pop-up is blocked. Show opens it once; Always allow
 * stores a per-site exception and opens it; Dismiss drops it. The
 * notice is persistent — it never auto-dismisses — and when
 * several pop-ups are blocked it shows the oldest held one plus a
 * count of the rest; acting on / dismissing one surfaces the next.
 * The notice carries the pop-up's URL (the §3.4 token's URL when
 * known, else the opener's URL) so the user can judge it.
 */
@Composable
fun androidx.compose.foundation.layout.BoxScope.BlockedPopupSnackbar(state: NeoState) {
    val c = Neo.colors
    val domain = state.blockedPopupDomain ?: return
    val popupUrl = state.blockedPopupUrl
    val queuedCount = state.blockedPopupQueuedCount
    Column(
        Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = 92.dp)
            .background(c.ink, RoundedCornerShape(14.dp))
            .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
    ) {
        Text(
            "Pop-up blocked · $domain", color = c.bg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        if (popupUrl != null && popupUrl != domain) {
            Text(
                popupUrl, color = c.bg.copy(alpha = 0.75f), fontSize = 12.sp,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        if (queuedCount > 0) {
            Text(
                if (queuedCount == 1) "1 more pop-up blocked" else "$queuedCount more pop-ups blocked",
                color = c.bg.copy(alpha = 0.75f), fontSize = 12.sp,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { state.dismissBlockedPopup() }) {
                Text("Dismiss", color = c.pri, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = { state.showBlockedPopupOnce() }) {
                Text("Show", color = c.pri, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = { state.allowBlockedPopupForSite() }) {
                Text("Always allow", color = c.pri, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * "Download blocked" (spec 025 §9; 1DM's 3000 ms SnackBar with
 * action — phone-failure UX audit, 2026-12-03: the state and the
 * host call sites existed but no composable rendered it, so a
 * blocked download vanished silently). Allow once re-opens the
 * editor for the blocked URL anyway (the user's explicit override);
 * Dismiss drops it. The 3 s auto-dismiss lives in the LaunchedEffect
 * in [NeoDmApp]; this snackbar only renders the state.
 */
@Composable
fun androidx.compose.foundation.layout.BoxScope.BlockedDownloadSnackbar(state: NeoState) {
    val c = Neo.colors
    val url = state.blockedDownloadUrl ?: return
    val rule = state.blockedDownloadRule
    Column(
        Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = 92.dp)
            .background(c.ink, RoundedCornerShape(14.dp))
            .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
    ) {
        Text(
            "Download blocked", color = c.bg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        Text(
            url, color = c.bg.copy(alpha = 0.75f), fontSize = 12.sp,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        if (rule != null) {
            Text(
                "Blocked by: $rule", color = c.bg.copy(alpha = 0.75f), fontSize = 12.sp,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { state.dismissBlockedDownload() }) {
                Text("Dismiss", color = c.pri, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = { state.allowBlockedDownloadOnce() }) {
                Text("Allow once", color = c.pri, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * Fullscreen video (Batch B6, CP-BRW-6 / P0-BRW-1): while a video is
 * fullscreen the system bars hide too — the status bar drawing over
 * the video is not fullscreen. The flags are a pure function of
 * [NeoState.fullscreenActive], applied when the flag changes, so
 * every exit path restores them: Back through
 * [NeoState.hideFullscreen], and the page's own exit, which the host
 * reports via `onHideCustomView` and which bypasses `hideFullscreen()`
 * — an imperative restore inside `hideFullscreen()` alone would leave
 * the bars hidden on a page-initiated exit. `LaunchedEffect` (not a
 * `SideEffect` on every recomposition) applies the flags only on a
 * flag change, so a transient swipe-reveal mid-video is not
 * immediately re-hidden by the next recomposition. The behaviour is
 * restored to the default swipe on exit, so normal screens keep
 * their usual bars.
 */
@Composable
private fun FullscreenSystemBars(fullscreenActive: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    LaunchedEffect(fullscreenActive) {
        var context: Context = view.context
        while (context !is Activity && context is ContextWrapper) context = context.baseContext
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(window, view).apply {
            if (fullscreenActive) {
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            } else {
                show(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_BARS_BY_SWIPE
            }
        }
    }
}

/** Keep the status / navigation bar icons readable even when the theme is forced inside the app. */
@Composable
private fun SystemBarIcons(darkBackground: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        var context: Context = view.context
        while (context !is Activity && context is ContextWrapper) context = context.baseContext
        val window = (context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !darkBackground
            isAppearanceLightNavigationBars = !darkBackground
        }
    }
}

@Composable
private fun BottomBar(selected: NavTab, onSelect: (NavTab) -> Unit) {
    val c = Neo.colors
    // A Box does not clip, so the middle button rises above the bar.
    // Batch B6: the "bottom-bar" tag pins the bar's presence for the
    // fullscreen tests — the bar must not be composed while a video
    // is fullscreen.
    Column(Modifier.fillMaxWidth().background(c.card).navigationBarsPadding().testTag("bottom-bar")) {
        Divider1()
        Row(Modifier.fillMaxWidth().height(71.dp), verticalAlignment = Alignment.CenterVertically) {
            NavItem("Browser", NeoIcon.Globe, selected == NavTab.Browser, Modifier.weight(1f)) {
                onSelect(NavTab.Browser)
            }
            CenterNavItem(selected == NavTab.Downloads, Modifier.weight(1f)) { onSelect(NavTab.Downloads) }
            NavItem("Settings", NeoIcon.Sliders, selected == NavTab.Settings, Modifier.weight(1f)) {
                onSelect(NavTab.Settings)
            }
        }
    }
}

@Composable
private fun NavItem(label: String, icon: NeoIcon, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (on) Neo.colors.ink else Neo.colors.mute
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Ico(icon, tint = color)
        Text(label, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun CenterNavItem(on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Neo.colors
    Column(
        modifier.offset(y = (-12).dp).plainClick(onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.size(56.dp).background(c.bg, RoundedCornerShape(20.dp)).padding(4.dp)
                .background(if (on) c.pri else c.ink, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Down, tint = if (on) Color.White else c.bg) }
        Text(
            "Downloads", color = if (on) c.ink else c.mute,
            fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * The long-press link menu (spec 016, §4): a bottom sheet over the
 * browser with the link's URL and four real actions — Open in new
 * tab, Download (through the download editor), Copy link, Share.
 * The sheet's visibility is the state's [NeoState.linkMenuUrl]
 * (null = hidden); every row closes it through the state action.
 */
@Composable
private fun LinkMenuSheet(state: NeoState) {
    val c = Neo.colors
    val url = state.linkMenuUrl ?: return
    Column(
        Modifier.fillMaxWidth().background(c.card, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            url, color = c.mute, fontSize = 13.sp, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        LinkMenuRow(NeoIcon.NewTab, "Open in new tab") { state.openLinkInNewTab() }
        LinkMenuRow(NeoIcon.Group, "Open in new tab in group") { state.openLinkInNewTabInGroup() }
        LinkMenuRow(NeoIcon.Ghost, "Open in incognito tab") { state.openLinkInIncognitoTab() }
        LinkMenuRow(NeoIcon.Down, "Download") { state.downloadLink() }
        LinkMenuRow(NeoIcon.Copy, "Copy link") { state.copyLinkMenu() }
        if (state.linkMenuText != null) {
            LinkMenuRow(NeoIcon.Copy, "Copy link text") { state.copyLinkText() }
        }
        LinkMenuRow(NeoIcon.Share, "Share") { state.shareLinkMenu() }
    }
}

/**
 * The long-press image menu (spec 019): a bottom sheet over the
 * browser with the image's URL and the real actions — open the image
 * in a new tab, download it (through the download editor), copy the
 * image URL, share it. When the image sits in a link, the link's own
 * actions stay on the link menu (long-press the link text for those).
 * The sheet's visibility is the state's [NeoState.imageMenuUrl]
 * (null = hidden); every row closes it through the state action.
 */
@Composable
private fun ImageMenuSheet(state: NeoState) {
    val c = Neo.colors
    val url = state.imageMenuUrl ?: return
    Column(
        Modifier.fillMaxWidth().background(c.card, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            url, color = c.mute, fontSize = 13.sp, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        LinkMenuRow(NeoIcon.NewTab, "Open image in new tab") { state.openImageInNewTab() }
        LinkMenuRow(NeoIcon.Search, "Search image with Google Lens") { state.searchImageWithLens() }
        LinkMenuRow(NeoIcon.Down, "Download image") { state.downloadImage() }
        LinkMenuRow(NeoIcon.Copy, "Copy image URL") { state.copyImageUrl() }
        LinkMenuRow(NeoIcon.Share, "Share") { state.shareImageUrl() }
    }
}

@Composable
private fun LinkMenuRow(icon: NeoIcon, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ico(icon, size = 20.dp)
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp))
    }
}

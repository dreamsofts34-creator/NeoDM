/*
 * The contents of this file are subject to the Common Public Attribution License Version 1.0.
 * (the "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * https://github.com/Slion/Fulguris/blob/main/LICENSE.CPAL-1.0.
 * The License is based on the Mozilla Public License Version 1.1, but Sections 14 and 15 have been
 * added to cover use of software over a computer network and provide for limited attribution for
 * the Original Developer. In addition, Exhibit A has been modified to be consistent with Exhibit B.
 *
 * Software distributed under the License is distributed on an "AS IS" basis, WITHOUT WARRANTY OF
 * ANY KIND, either express or implied. See the License for the specific language governing rights
 * and limitations under the License.
 *
 * The Original Code is Fulguris.
 *
 * The Original Developer is the Initial Developer.
 * The Initial Developer of the Original Code is Stéphane Lenclud.
 *
 * All portions of the code written by Stéphane Lenclud are Copyright © 2020 Stéphane Lenclud.
 * All Rights Reserved.
 *
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.browser. Adaptations:
 * - The `WebBrowser` Activity interface is replaced by
 *   [com.dreamsofts.neodm.fulguris.FulgurisHost]. The host is set by
 *   the app wiring after construction (the host itself holds this
 *   manager, so constructor injection would be circular — Fulguris
 *   solved the same circle with a global `app.iWebBrowser`).
 * - `SearchEngineProvider` is dropped (TabsManager took it but never
 *   used it).
 * - The tab cap comes from FulgurisCorePreferences.maxTabCount, not
 *   Entitlement/Sponsorship (NeoDM has no paid tier; Fulguris capped
 *   free users at 20 tabs — that cap is deliberately NOT carried
 *   over). NOTE (faithful to the original): hitting the cap notifies
 *   the host but the tab is still created.
 * - The `Component` lifecycle base is dropped; the host calls
 *   [onStop] explicitly. The two coroutine scopes keep Component's
 *   construction (SupervisorJob, never cancelled — session saves must
 *   complete even as the process quits).
 * - The HTML page initializers are gone (no HTML factories); special
 *   URLs map to the home / incognito initializer (bookmarks, history
 *   and downloads are Compose screens, not tabs).
 * - `closedTabs` is initialised inline (it was a lateinit set by the
 *   Activity in Fulguris).
 * - Snackbar calls route to host.showMessage with the resolved string.
 * - Timber calls route to FulgurisLog.
 */

package com.dreamsofts.neodm.fulguris.browser

import android.app.Application
import android.os.Bundle
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.R
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.browser.sessions.Session
import com.dreamsofts.neodm.fulguris.favicon.FaviconModel
import com.dreamsofts.neodm.fulguris.utils.FileUtils
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import com.dreamsofts.neodm.fulguris.utils.SessionRecovery
import com.dreamsofts.neodm.fulguris.utils.isHomeUri
import com.dreamsofts.neodm.fulguris.utils.isIncognitoUri
import com.dreamsofts.neodm.fulguris.utils.isSpecialUrl
import com.dreamsofts.neodm.fulguris.view.FreezableBundleInitializer
import com.dreamsofts.neodm.fulguris.view.HomePageInitializer
import com.dreamsofts.neodm.fulguris.view.IncognitoPageInitializer
import com.dreamsofts.neodm.fulguris.view.NewTabPosition
import com.dreamsofts.neodm.fulguris.view.NoOpInitializer
import com.dreamsofts.neodm.fulguris.view.TabInitializer
import com.dreamsofts.neodm.fulguris.view.WebPageTab
import com.dreamsofts.neodm.fulguris.view.webrtc.WebRtcPermissionsModel
import com.dreamsofts.neodm.fulguris.extensions.createDefaultFavicon
import com.dreamsofts.neodm.fulguris.ssl.SslState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A manager singleton that holds all the [WebPageTab] and tracks the current tab. It handles
 * creation, deletion, restoration, state saving, and switching of tabs and sessions.
 */
@Singleton
class TabsManager @Inject constructor(
    private val application: Application,
    private val homePageInitializer: HomePageInitializer,
    private val incognitoPageInitializer: IncognitoPageInitializer,
    private val noOpPageInitializer: NoOpInitializer,
    private val prefs: FulgurisCorePreferences,
    private val sessionsManager: SessionsManager,
    private val domainSettings: DomainSettings,
    /** The §7 ad-block engine (spec 025 Batch C — the real three-engine AdBlock, via the host). */
    private val networkAdBlock: NetworkAdBlock,
    private val faviconModel: FaviconModel,
    private val webRtcPermissionsModel: WebRtcPermissionsModel
) {

    /**
     * The host. Set by the app wiring right after construction (see
     * the class KDoc — constructor injection would be circular).
     * Must be set before [setupTabs] / [initializeTabs] is called.
     */
    lateinit var host: FulgurisHost

    // Setup an async scope on the main/UI thread dispatcher.
    // This one as opposed to viewModelScope will not be cancelled therefore all operation will complete before the process quits.
    // Use this if you want to manipulate views and other object bound to the UI thread.
    private val iScopeMainThread = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // CI-fix-31 (Lane A): the session write is fire-and-forget —
    // [saveCurrentSession] hands the temp-write + rename to
    // [sessionSaveQueue], which serializes + coalesces the writes on
    // a single thread (the CI-fix-30 tracking set above only observed
    // the race — two overlapping saves on Dispatchers.IO raced the
    // shared temp/backup files and could delete the only copy; see
    // the proof doc `proof-e2e-run4-buglist.md` §CI failure). A caller
    // that needs the file on disk (a test asserting on it, or a
    // close-browser flow) awaits quiescence via
    // [awaitPendingSessionSaves], which delegates to the queue.
    internal val sessionSaveQueue = SessionSaveQueue<Bundle>()

    private val tabList = arrayListOf<WebPageTab>()
    var iRecentTabs = mutableSetOf<WebPageTab>()
    // This is just used when loading and saving sessions.
    // TODO: Ideally it should not be a data member.
    val savedRecentTabsIndices = mutableSetOf<Int>()


    /**
     * Return the current [WebPageTab] or null if no current tab has been set.
     *
     * @return a [WebPageTab] or null if there is no current tab.
     */
    var currentTab: WebPageTab? = null
        private set

    private var tabNumberListeners = emptySet<(Int) -> Unit>()

    var isInitialized = false
    private var postInitializationWorkList = mutableListOf<InitializationListener>()

    /**
     * Crash-loop guard (spec 025 §13): when true, [initializeTabs]
     * drops the tab that was current when the previous process died
     * from the restored session instead of re-loading it. The host
     * sets this from `SafeMode.lastStartCrashed` before [setupTabs]
     * runs; it is consumed once by [initializeTabs] (a later session
     * switch re-reads the session file, so the flag must not leak
     * into it). Default false — a normal start restores everything.
     */
    var dropCrashedTabOnRestore: Boolean = false

    /**
     * Spec 025 H (§13) + 2026-12-03 gap audit A1: the crash card's
     * "Close browser" action deletes the saved tabs (1DM's
     * `deleteSavedTabs` semantics). Once set, NO later save may
     * re-persist them — [saveState] / [saveIfNeeded] delete instead
     * of saving, and an already-launched async session write aborts
     * — so the next launch cannot restore the crashed tab (the
     * crash loop). Set by [deleteSavedTabs]; a normal start never
     * sets it. Public like [dropCrashedTabOnRestore]: the host owns
     * the close-browser action and the tests assert it.
     */
    var discardSavedTabs: Boolean = false

    /**
     * Spec 025 H (§13) + audit A1: deletes the saved tabs from
     * disk NOW (the current session file + the legacy default
     * session file + any in-flight temp/backup variants) and arms
     * [discardSavedTabs] so a later save cannot resurrect them.
     * The in-memory tabs are untouched — the activity finishes
     * right after this, and the next launch finds no session to
     * restore. Called by the host's `closeBrowser()` before it
     * finishes the activity.
     */
    fun deleteSavedTabs() {
        discardSavedTabs = true
        deleteSessionFiles()
    }

    private fun deleteSessionFiles() {
        val current = sessionsManager.currentSessionName()
        if (current.isNotBlank()) {
            val session = sessionsManager.fileNameFromSessionName(current)
            FileUtils.deleteBundleInStorage(application, session)
            FileUtils.deleteBundleInStorage(application, FILENAME_TEMP_PREFIX + current)
            FileUtils.deleteBundleInStorage(application, FILENAME_BACKUP_PREFIX + current)
        }
        FileUtils.deleteBundleInStorage(application, FILENAME_SESSION_DEFAULT)
        FileUtils.deleteBundleInStorage(application, FILENAME_TEMP_PREFIX + FILENAME_SESSION_DEFAULT)
        FileUtils.deleteBundleInStorage(application, FILENAME_BACKUP_PREFIX + FILENAME_SESSION_DEFAULT)
    }

    init {

        addTabNumberChangedListener {
            // Update current session tab count
            //TODO: Have a getCurrentSession function
            //TODO: during shutdown initiated by session switch we get stray events here not matching the proper session since it current session name was changed
            //TODO: it's no big deal and does no harm at all but still not consistent, we may want to fix it at some point
            //TODO: after shutdown our tab counts are fixed by [loadSessions]
            val session = sessionsManager.sessions().filter { s -> s.name == sessionsManager.currentSessionName() }
            if (session.isNotEmpty()) {
                session[0].tabCount = it
            }
        }
    }

    /**
     * Called once our activity is not visible anymore.
     * That's where we should save our data according to the docs.
     * https://developer.android.com/guide/components/activities/activity-lifecycle#onstop
     * Saving data can't wait for onDestroy as there is no guarantee onDestroy will ever be called.
     * In fact even when user closes our Task from recent Task list our activity is just terminated without getting any notifications.
     * (The host calls this from its own onStop.)
     */
    fun onStop() {
        // Once we go background make sure the current tab is not new anymore
        currentTab?.iIntent = null
        saveIfNeeded()
    }

    /**
     * Adds a listener to be notified when the number of tabs changes.
     */
    fun addTabNumberChangedListener(listener: ((Int) -> Unit)) {
        tabNumberListeners += listener
    }

    /**
     * Cancels any pending work that was scheduled to run after initialization.
     */
    fun cancelPendingWork() {
        postInitializationWorkList.clear()
    }


    /**
     * Executes the [runnable] once after the next time this manager has been initialized.
     */
    fun doOnceAfterInitialization(runnable: () -> Unit) {
        if (isInitialized) {
            runnable()
        } else {
            postInitializationWorkList.add(object :
                InitializationListener {
                override fun onInitializationComplete() {
                    runnable()
                    postInitializationWorkList.remove(this)
                }
            })
        }
    }

    /**
     * Executes the [runnable] every time after this manager has been initialized.
     */
    fun doAfterInitialization(runnable: () -> Unit) {
        if (isInitialized) {
            runnable()
        } else {
            postInitializationWorkList.add(object :
                InitializationListener {
                override fun onInitializationComplete() {
                    runnable()
                }
            })
        }
    }

    /**
     *
     */
    private fun finishInitialization() {

        try {
            if (allTabs.size == savedRecentTabsIndices.size) { // Defensive
                // Populate our recent tab list from our persisted indices
                iRecentTabs.clear()
                // Looks like we can somehow persist -1 as a tab index
                // TODO: That should never be the case. We ought to find out what's causing this.
                savedRecentTabsIndices.forEach { iRecentTabs.add(allTabs.elementAt(it)) }
            } else {
                // Defensive, if we have missing tabs in our recent tab list just reset it
                resetRecentTabsList()
            }
        } catch (ex: Exception) {
            FulgurisLog.d("Failed to load recent tab list (${ex.message})")
            resetRecentTabsList()
        }

        isInitialized = true

        // Iterate through our collection while allowing item to be removed and avoid ConcurrentModificationException
        // To do that we need to make a copy of our list
        val listCopy = postInitializationWorkList.toList()
        for (listener in listCopy) {
            listener.onInitializationComplete()
        }
    }

    /**
     *
     */
    private fun resetRecentTabsList() {
        FulgurisLog.d("resetRecentTabsList")
        // Reset recent tabs list to arbitrary order
        iRecentTabs.clear()
        iRecentTabs.addAll(allTabs)

        // Put back current tab on top
        currentTab?.let {
            iRecentTabs.apply {
                remove(it)
                add(it)
            }
        }
    }

    /**
     * Initialize the state of the [TabsManager] based on previous state of the browser.
     *
     * TODO: See how you can offload IO to a background thread
     */
    /**
     * Bug A-1 (phone verdict #3, 2026-12-04): tab construction no
     * longer throws — a failed `createWebView` records the failure
     * on the tab and leaves `webView` null. A restore-loop caller
     * drops such a tab and reports the §12 dialog, exactly like
     * the old catch branch. Returns the tab, or null when it was
     * dropped. A frozen tab (null view, no recorded failure) is
     * kept: its thaw runs on the restore switch.
     */
    private fun dropFailedCreation(tab: WebPageTab): WebPageTab? {
        val failureDetail = tab.takeThawFailureDetail()
        if (tab.webView == null && failureDetail != null) {
            tabList.remove(tab)
            tabNumberListeners.forEach { it(size()) }
            runCatching { tab.destroy() }
            host.onTabCreateFailed(failureDetail)
            return null
        }
        return tab
    }

    fun initializeTabs(): MutableList<WebPageTab> {
        FulgurisLog.d("initializeTabs")

        shutdown()

        val list = mutableListOf<WebPageTab>()

        if (host.isIncognito()) {
            // Audit A6: the incognito branch had no failure path —
            // a throwing WebView constructor propagated uncaught.
            // The dialog is the 1DM failure surface (its dismiss
            // closes the browser when zero tabs remain).
            runCatching { newTab(incognitoPageInitializer, NewTabPosition.END_OF_TAB_LIST) }
                .onSuccess { tab -> dropFailedCreation(tab)?.let { list.add(it) } }
                .onFailure { ex ->
                    FulgurisLog.e(ex, "Failed to create incognito tab")
                    host.onTabCreateFailed(formatTabCreateFailureDetail(ex))
                }
        } else {
            val tabInitializers = tryRestorePreviousTabs()

            // Crash-loop guard (spec 025 §13): the previous process
            // died before its startup marker was cleared, so the tab
            // that was current then is the prime crash suspect — drop
            // it from the restore instead of loading its URL again
            // (that is the loop: restore → load → crash → restore).
            // The other tabs restore normally; the dropped tab's
            // index leaves `savedRecentTabsIndices` too, so
            // `setupTabs` switches to the previous tab (or home when
            // nothing is left). One-shot: a session switch re-reads
            // the file and must restore everything.
            val (initializers, recentIndices) =
                if (dropCrashedTabOnRestore) {
                    dropCrashedCurrentTab(tabInitializers, savedRecentTabsIndices.toList())
                } else {
                    tabInitializers to savedRecentTabsIndices.toList()
                }
            dropCrashedTabOnRestore = false
            savedRecentTabsIndices.clear()
            savedRecentTabsIndices.addAll(recentIndices)
            initializers.forEach { initializer ->
                try {
                    val tab = newTab(initializer, NewTabPosition.END_OF_TAB_LIST)
                    dropFailedCreation(tab)?.let { list.add(it) }
                } catch (ex: Throwable) {
                    FulgurisLog.e(ex, "Failed to create tab for ${initializer.url()}")
                    // Audit A6: the restore path showed a toast for a
                    // tab-view construction failure — 1DM shows the
                    // non-cancelable tab-creation error dialog (with
                    // the exception detail, A7) instead. A corrupt
                    // session entry is the same failure class: the
                    // tab could not be created.
                    host.onTabCreateFailed(formatTabCreateFailureDetail(ex))
                }
            }

            // Make sure we have one tab
            if (list.isEmpty()) {
                // Audit A6: the home-tab fallback was unwrapped too —
                // a broken WebView throws here just as on restore.
                runCatching { newTab(homePageInitializer, NewTabPosition.END_OF_TAB_LIST) }
                    .onSuccess { tab -> dropFailedCreation(tab)?.let { list.add(it) } }
                    .onFailure { ex ->
                        FulgurisLog.e(ex, "Failed to create home tab")
                        host.onTabCreateFailed(formatTabCreateFailureDetail(ex))
                    }
            }
        }

        FulgurisLog.d("initializeTabs: created ${list.size} tabs")
        finishInitialization()

        return list
    }


    /**
     * Load tabs from the given file
     */
    private fun loadSession(aFilename: String): MutableList<TabInitializer> {
        FulgurisLog.d("loadSession: $aFilename")
        val bundle = FileUtils.readBundleFromStorage(application, aFilename)

        // Defensive. should have happened in the shutdown already
        savedRecentTabsIndices.clear()
        // Read saved current tab index if any
        bundle?.let {
            try {
                it.getIntArray(RECENT_TAB_INDICES)?.toList()?.let { it1 -> savedRecentTabsIndices.addAll(it1) }
            } catch (e: Exception) {
                FulgurisLog.w(e, "Failed to read recent tab indices")
            }
        }

        val list = mutableListOf<TabInitializer>()
        var tabModels = readSavedStateFromDisk(bundle)

        // If normal loading failed or returned no tabs, try binary recovery
        if (tabModels.isEmpty()) {
            FulgurisLog.w("Normal loading failed, attempting binary recovery")
            val recoveredTabs = SessionRecovery.recoverTabsFromSession(application, aFilename)
            if (recoveredTabs.isNotEmpty()) {
                FulgurisLog.i("Binary recovery found ${recoveredTabs.size} tabs")
                tabModels = recoveredTabs.map {
                    RecoveredTabModel(it.url, it.title, application.createDefaultFavicon())
                }.toMutableList()
            }
        }

        tabModels.forEach {
            list.add(if (it.url.isSpecialUrl()) tabInitializerForSpecialUrl(it.url) else FreezableBundleInitializer(it))
        }

        // Make sure we have at least one tab
        if (list.isEmpty()) {
            list.add(homePageInitializer)
        }

        FulgurisLog.d("loadSession: ${list.size} tabs loaded")
        return list
    }

    /**
     * Create a recovery session
     */
    private fun loadRecoverySession(): MutableList<TabInitializer> {
        // Defensive. should have happened in the shutdown already
        savedRecentTabsIndices.clear()
        val list = mutableListOf<TabInitializer>()

        // Make sure we have at least one tab
        if (list.isEmpty()) {
            list.add(noOpPageInitializer)
        }
        return list
    }



    /**
     * Returns an observable that emits the [TabInitializer] for each previously opened tab as
     * saved on disk. Can potentially be empty.
     */
    private fun restorePreviousTabs(): MutableList<TabInitializer> {
        // Check if we have a current session
        val currentSessionName = sessionsManager.currentSessionName()

        if (currentSessionName.isBlank()) {
            // No current session name meaning first load with version support
            // Add our default session
            val newSessionName = application.getString(R.string.session_default)
            val sessions = sessionsManager.sessions()
            sessions.add(Session(newSessionName))
            sessionsManager.setCurrentSession(newSessionName)
            // Than load legacy session file to make sure tabs from earlier version are preserved
            return loadSession(FILENAME_SESSION_DEFAULT)
            // TODO: delete legacy session file at some point
        } else {
            // Load current session then
            return loadSession(sessionsManager.fileNameFromSessionName(currentSessionName))
        }
    }

    /**
     * Safely restore previous tabs
     */
    private fun tryRestorePreviousTabs(): MutableList<TabInitializer> {
        return try {
            restorePreviousTabs()
        } catch (ex: Throwable) {
            // TODO: report this using firebase or local crash logs
            FulgurisLog.e(ex, "restorePreviousTabs failed")
            host.showMessage(application.getString(R.string.error_recovery_session))
            createRecoverySession()
        }
    }


    /**
     * Called whenever we fail to load a session properly.
     * The idea is that it should enable the app to start even when it's pointing to a corrupted session.
     */
    private fun createRecoverySession(): MutableList<TabInitializer> {
        // Force reload of sessions from disk to recover any orphaned session files
        sessionsManager.reloadSessions()

        // Add our recovery session using timestamp
        val recoverySessionName = application.getString(R.string.session_recovery) + "-" + Date().time
        val sessions = sessionsManager.sessions()
        sessions.add(Session(recoverySessionName, 1, true))
        sessionsManager.setCurrentSession(recoverySessionName)

        return loadRecoverySession()
    }




    /**
     * Provide a tab initializer for the given special URL.
     * Fork: bookmarks / history / downloads are Compose screens, not
     * tabs, so every special URL maps to the home (or incognito)
     * initializer — the host shows the Compose NTP for it.
     */
    fun tabInitializerForSpecialUrl(url: String): TabInitializer {
        return when {
            url.isIncognitoUri() -> incognitoPageInitializer
            url.isHomeUri() -> homePageInitializer
            else -> homePageInitializer
        }
    }

    /**
     * Method used to resume all the tabs in the browser. This is necessary because we cannot pause
     * the WebView when the application is open currently due to a bug in the WebView, where calling
     * onResume doesn't consistently resume it.
     */
    fun resumeAll() {
        currentTab?.resumeTimers()
        for (tab in tabList) {
            tab.onResume()
            tab.initializePreferences()
        }
    }

    /**
     * Method used to pause all the tabs in the browser. This is necessary because we cannot pause
     * the WebView when the application is open currently due to a bug in the WebView, where calling
     * onResume doesn't consistently resume it.
     */
    fun pauseAll() {
        currentTab?.pauseTimers()
        tabList.forEach(WebPageTab::onPause)
    }

    /**
     * Pause all tabs except the current one.
     * Used in PiP mode to keep the current tab's video playing.
     */
    fun pauseAllExceptCurrent() {
        tabList.filter { it != currentTab }.forEach(WebPageTab::onPause)
    }

    /**
     * Return the tab at the given position in tabs list, or null if position is not in tabs list
     * range.
     *
     * @param position the index in tabs list
     * @return the corespondent [WebPageTab], or null if the index is invalid
     */
    fun getTabAtPosition(position: Int): WebPageTab? =
        if (position < 0 || position >= tabList.size) {
            null
        } else {
            tabList[position]
        }

    val allTabs: List<WebPageTab>
        get() = tabList

    /**
     * Shutdown the manager. This destroys all tabs and clears the references to those tabs.
     * Current tab is also released for garbage collection.
     */
    fun shutdown() {
        FulgurisLog.d("shutdown")
        // Deleting from the top of the array should be more efficient
        repeat(tabList.size) { doDeleteTab(tabList.size - 1) }
        savedRecentTabsIndices.clear()
        isInitialized = false
        currentTab = null
    }

    /**
     * The current number of tabs in the manager.
     *
     * @return the number of tabs in the list.
     */
    fun size(): Int = tabList.size

    /**
     * The index of the last tab in the manager.
     *
     * @return the last tab in the list or -1 if there are no tabs.
     */
    fun last(): Int = tabList.size - 1


    /**
     * The last tab in the tab manager.
     *
     * @return the last tab, or null if there are no tabs.
     */
    fun lastTab(): WebPageTab? = tabList.lastOrNull()

    /**
     * Create and return a new tab. The tab is automatically added to the tabs list.
     *
     * Audit A8 (2026-12-03): this used to insert inline while
     * [newTabAt] sat unused (zero production callers). The position
     * enum now resolves to an explicit index and the insert goes
     * through [newTabAt] — one insertion path, one clamp rule
     * ([clampTabInsertIndex]), for every tab creation.
     *
     * @param tabInitializer the initializer to run on the tab after it's been created.
     * @return a valid initialized tab.
     */
    fun newTab(
        tabInitializer: TabInitializer,
        newTabPosition: NewTabPosition
    ): WebPageTab {
        val currentIndex = indexOfCurrentTab()
        val index = when (newTabPosition) {
            NewTabPosition.BEFORE_CURRENT_TAB -> if (currentIndex >= 0) currentIndex else tabList.size
            NewTabPosition.AFTER_CURRENT_TAB -> if (currentIndex >= 0) currentIndex + 1 else tabList.size
            NewTabPosition.START_OF_TAB_LIST -> 0
            NewTabPosition.END_OF_TAB_LIST -> tabList.size
        }
        return newTabAt(tabInitializer, index)
    }

    /**
     * Spec 025 H (§12): creates a tab at an explicit index — an
     * out-of-range index appends (1DM's rule: `i3 < 0` or `i3 >=
     * size` → append, else insert at `i3`). Audit A8: this is the
     * single insertion primitive — [newTab] resolves its position
     * enum to an index and inserts here, so the explicit-index
     * behaviour is exercised by every tab creation, not only by
     * direct callers.
     */
    fun newTabAt(tabInitializer: TabInitializer, index: Int): WebPageTab {
        FulgurisLog.i("New tab")
        val tab = createTab(tabInitializer)
        tabList.add(clampTabInsertIndex(index, tabList.size), tab)
        tabNumberListeners.forEach { it(size()) }
        return tab
    }

    private fun createTab(tabInitializer: TabInitializer): WebPageTab = WebPageTab(
        host.activityContext,
        tabInitializer,
        host.isIncognito(),
        homePageInitializer,
        incognitoPageInitializer,
        host,
        prefs,
        domainSettings,
        networkAdBlock,
        faviconModel,
        webRtcPermissionsModel
    )

    /**
     * Removes a tab from the list and destroys the tab. If the tab removed is the current tab, the
     * reference to the current tab will be nullified.
     *
     * @param position The position of the tab to remove.
     */
    @Synchronized
    private fun removeTab(position: Int) {
        if (position >= tabList.size) {
            return
        }

        val tab = tabList.removeAt(position)
        iRecentTabs.remove(tab)
        if (currentTab == tab) {
            currentTab = null
        }
        tab.destroy()
    }

    /**
     * Deletes a tab from the manager. If the tab being deleted is the current tab, this method will
     * switch the current tab to a new valid tab.
     *
     * @param aIndex the position of the tab to delete.
     * @return returns true if the current tab was deleted, false otherwise.
     */
    private fun doDeleteTab(aIndex: Int, aShutdown: Boolean = false): Boolean {
        FulgurisLog.i("doDeleteTab: $aIndex")
        val currentTab = currentTab
        val current = positionOf(currentTab)

        if (current == aIndex) {
            when {
                size() == 1 -> this.currentTab = null
                // Switch to previous tab, but not during shutdown
                !aShutdown -> switchToTab(indexOfTab(iRecentTabs.elementAt(iRecentTabs.size - 2)))
            }
        }

        removeTab(aIndex)
        // Skip notifications during shutdown, except the last one
        // tabNumberListeners is used by UI to update tab count display and incognito notification
        if (!aShutdown || size() == 0) {
            tabNumberListeners.forEach { it(size()) }
        }
        return current == aIndex
    }

    /**
     * Return the position of the given tab.
     *
     * @param tab the tab to look for.
     * @return the position of the tab or -1 if the tab is not in the list.
     */
    fun positionOf(tab: WebPageTab?): Int = tabList.indexOf(tab)


    /**
     * Save our states if needed.
     *
     * NeoDM adaptation: incognito is PER TAB here, not a global mode
     * (Fulguris's Activity was either incognito or not). Skipping
     * ALL persistence whenever an incognito tab happens to be current
     * would lose the normal tabs, so there is no incognito early
     * return — [saveCurrentSession] leaves incognito tabs out of the
     * file instead.
     */
    private fun saveIfNeeded() {
        if (prefs.restoreTabsOnStartup) {
            saveState()
        } else {
            FileUtils.deleteBundleInStorage(application, FILENAME_SESSION_DEFAULT)
        }
    }

    /**
     * Saves the state of the current WebViews, to a bundle which is then stored in persistent
     * storage and can be unparceled.
     */
    fun saveState() {
        FulgurisLog.d("saveState")

        // Spec 025 H (§13) + audit A1: the saved tabs were deleted
        // (crash card "Close browser") — a later save must not
        // resurrect them; delete (again — a save may already have
        // been in flight) instead of writing.
        if (discardSavedTabs) {
            deleteSessionFiles()
            return
        }

        // Fix bug where all tabs would get lost
        // See: https://github.com/Slion/Fulguris/issues/193
        if (!isInitialized) {
            FulgurisLog.d("saveState - Don't do that")
            return
        }

        // Save sessions info
        sessionsManager.saveSessions()
        // Save our session
        saveCurrentSession(sessionsManager.currentSessionName())
    }

    /**
     * Save current session including WebView tab states and recent tab list in the specified file.
     *
     * NeoDM adaptation: incognito tabs are NEVER written to disk
     * (their URLs must not survive a restart). Only the normal tabs
     * are persisted, re-indexed sequentially so the restore order is
     * preserved.
     */
    private fun saveCurrentSession(aName: String) {
        FulgurisLog.d("saveCurrentSession - $aName, ${tabList.size} tabs")
        val outState = Bundle(ClassLoader.getSystemClassLoader())
        // Spec 025 H (§13): a retried crashed tab is omitted (see
        // [shouldPersistTabInSession]) — a kill during the retried
        // load must not restore the crash-loop URL.
        val savableTabs = tabList.filter { shouldPersistTabInSession(it.isIncognito, it.excludeFromSession) }
        savableTabs
            .withIndex()
            .forEach { (index, tab) ->
                // Index padding with zero to make sure they are restored in the correct order
                // That gives us proper sorting up to 99999 tabs which should be more than enough :)
                outState.putBundle(TAB_KEY_PREFIX + String.format(java.util.Locale.US, "%05d", index), tab.saveState())
            }

        //Now save our recent tabs
        // Create an array of tab indices from our recent tab list to be persisted.
        // Phone-failure audit (spec 025, 2026-12-03): the old code
        // wrote `savableTabs.indexOf(it)` raw — a tab in the recent
        // list but NOT in the savable list (a retried crashed tab,
        // `excludeFromSession`) indexed -1, and that -1 was persisted
        // as the "current" index (finishInitialization's TODO had
        // already seen -1s in the wild). A -1 last index defeats
        // both the crash-loop drop (it no-ops on an invalid current)
        // and the restore switch (tabChanged(-1) selects nothing —
        // no tab opens). Unmapped tabs are dropped from the list.
        savedRecentTabsIndices.clear()
        savedRecentTabsIndices.addAll(
            recentIndicesFor(savableTabs, iRecentTabs.filterNot { it.isIncognito }),
        )
        outState.putIntArray(RECENT_TAB_INDICES, savedRecentTabsIndices.toIntArray())

        // Write our bundle to disk — serialized + coalesced through
        // the session-save queue (CI-fix-31): overlapping saves no
        // longer race the shared temp/backup files. The snapshot was
        // built above, on the caller's (Main) thread — WebView
        // saveState must stay there; only the file I/O moves.
        sessionSaveQueue.submit(outState, aName) { snapshot, name ->
            // Audit A1: the saved tabs were deleted while this write
            // was queued — abort, so the delete is not undone by a
            // stale snapshot landing after it.
            if (discardSavedTabs) return@submit
            val temp = FILENAME_TEMP_PREFIX + name
            val backup = FILENAME_BACKUP_PREFIX + name
            val session = sessionsManager.fileNameFromSessionName(name)

            // Save to temporary session file
            FileUtils.writeBundleToStorage(application, snapshot, temp)
            // Defensively delete session backup, that should never be needed really
            FileUtils.deleteBundleInStorage(application, backup)
            // Rename our session file as backup
            FileUtils.renameBundleInStorage(application, session, backup)
            // Rename our temporary session to actual session
            FileUtils.renameBundleInStorage(application, temp, session)
            // Delete session backup
            FileUtils.deleteBundleInStorage(application, backup)
        }
    }

    /**
     * CI-fix-30 (Lane A) / CI-fix-31: suspends until no session-file
     * write submitted by [saveCurrentSession] is still running or
     * pending (delegates to the queue — a coalesced follow-up write
     * is awaited too). Returns immediately when nothing is in
     * flight. Test hook — production callers never need it (the
     * writes are fire-and-forget by design); it only observes.
     */
    suspend fun awaitPendingSessionSaves() {
        sessionSaveQueue.awaitIdle()
    }



    /**
     *
     */
    private fun readSavedStateFromDisk(aBundle: Bundle?): MutableList<TabModel> {
        if (aBundle == null) {
            return mutableListOf()
        }

        // Accessing keySet() can throw BadParcelableException if bundle is corrupted
        val tabKeys = try {
            aBundle.keySet().filter { it.startsWith(TAB_KEY_PREFIX) }
        } catch (e: Exception) {
            FulgurisLog.e(e, "Bundle keySet() failed - data corrupted or incompatible")
            return mutableListOf()
        }

        val list = mutableListOf<TabModel>()
        tabKeys.forEach { bundleKey ->
            try {
                aBundle.getBundle(bundleKey)?.let { tabBundle ->
                    val tabModel = TabModelFromBundle(tabBundle, application.createDefaultFavicon())
                    // Only add tabs that have a valid URL
                    if (tabModel.url.isNotEmpty()) {
                        list.add(tabModel)
                    }
                }
            } catch (e: Exception) {
                FulgurisLog.w(e, "Failed to restore tab '$bundleKey'")
            }
        }

        return list
    }


    /**
     * Returns the index of the current tab.
     *
     * @return Return the index of the current tab, or -1 if the current tab is null.
     */
    fun indexOfCurrentTab(): Int = tabList.indexOf(currentTab)

    /**
     * Returns the index of the tab.
     *
     * @return Return the index of the tab, or -1 if the tab isn't in the list.
     */
    fun indexOfTab(tab: WebPageTab): Int = tabList.indexOf(tab)

    /**
     * Returns the [WebPageTab] with the provided hash, or null if there is no tab with the hash.
     *
     * @param hashCode the hashcode.
     * @return the tab with an identical hash, or null.
     */
    fun getTabForHashCode(hashCode: Int): WebPageTab? =
        tabList.firstOrNull { webPageTab -> webPageTab.webView?.let { it.hashCode() == hashCode } == true }

    /**
     * Switch from the current tab to the one at the given [aPosition].
     *
     * @param aPosition Index of the tab we want to switch to.
     * @exception IndexOutOfBoundsException if the provided index is out of range.
     * @return The selected tab we just switched to.
     */
    fun switchToTab(aPosition: Int): WebPageTab? {
        FulgurisLog.i("switch to tab: $aPosition")

        // Be defensive here
        if (aPosition < 0 || aPosition >= tabList.size) {
            FulgurisLog.w("Tab out of range: $aPosition / ${tabList.size}")
            return null
        }

        return tabList[aPosition].also {
            currentTab = it
            // Put that tab at the top of our recent tab list
            iRecentTabs.apply {
                remove(it)
                add(it)
            }
        }
    }

    /**
     * Was needed instead of simple runnable to be able to implement run once after init function
     */
    interface InitializationListener {
        fun onInitializationComplete()
    }

    ///////////////////
    // From here we have the former browser presenter stuff
    ///////////////////
    private var currentTabFromPresenter: WebPageTab? = null
    val closedTabs: RecentTabsModel = RecentTabsModel()

    /**
     * Switch to the session with the given name
     */
    fun switchToSession(aSessionName: String) {
        // Don't do anything if given session name is already the current one or if such session does not exists
        if (!isInitialized
            || sessionsManager.currentSessionName() == aSessionName
            || sessionsManager.sessions().none { s -> s.name == aSessionName }
        ) {
            return
        }

        // Save current states
        saveState()
        //
        isInitialized = false
        // Change current session
        sessionsManager.setCurrentSession(aSessionName)
        // Save it again to preserve new current session name
        sessionsManager.saveSessions()
        // Then reload our tabs
        setupTabs()
    }


    /**
     * Initializes our tab manager.
     * Called when the activity is created and when switching sessions.
     */
    fun setupTabs() {
        FulgurisLog.d("setupTabs")
        iScopeMainThread.launch {
            delay(1L)
            val tabs = initializeTabs()
            if (tabs.isNotEmpty()) {
                // Switch to persisted current tab. Phone-failure
                // audit (spec 025, 2026-12-03): the switch is the
                // thaw — a frozen tab builds its WebView here, and
                // that build can throw (broken system WebView) just
                // like the construction `initializeTabs` already
                // guards. 1DM's rule (§12) is "on ANY failure: the
                // non-cancelable dialog, never a process death" —
                // the switch gets the same guard, so a thaw failure
                // shows the dialog instead of crashing on open.
                // `notifyTabViewInitialized` runs AFTER the switch
                // on purpose: the host's clean-startup signal
                // (SafeMode.markCleanStartup) must only fire once
                // the restored tab is actually live — a switch that
                // failed leaves the marker in place, so the next
                // start drops the tab instead of re-thawing it.
                val current = resolveRestoreCurrentIndex(savedRecentTabsIndices.toList(), tabs.size)
                try {
                    tabChanged(current, false, false)
                } catch (ex: Throwable) {
                    FulgurisLog.e(ex, "Failed to switch to restored tab $current")
                    host.onTabCreateFailed(formatTabCreateFailureDetail(ex))
                }
            }
            // Audit A6: every restore can fail (a broken WebView
            // throws on every construction) — an empty restore must
            // not crash on `tabs.last()` below; the failure dialog
            // is already showing, and its dismiss closes the browser
            // when zero tabs remain (1DM's dismiss rule).
            host.notifyTabViewInitialized()
            host.updateTabNumber(size())
        }
    }

    /**
     * Called when the foreground is changing.
     *
     * [aTab] The tab we are switching to.
     * [aWasTabAdded] True if [aTab] was just created.
     * [aGoingBack] Tells in which direction we are going, this can help determine what kind of tab animation will be used.
     */
    private fun onTabChanged(aTab: WebPageTab, aWasTabAdded: Boolean, aPreviousTabClosed: Boolean, aGoingBack: Boolean) {
        FulgurisLog.d("onTabChanged")

        currentTabFromPresenter?.let {
            // TODO: Restore this when Google fixes the bug where the WebView is
            // blank after calling onPause followed by onResume.
            // it.onPause();
            it.isForeground = false
        }

        // Must come first so that frozen tabs are unfrozen
        // This will create frozen tab WebView, before that WebView is not available
        aTab.isForeground = true

        aTab.resumeTimers()
        aTab.onResume()

        // Phone-failure audit (spec 025, 2026-12-03): the thaw
        // above can fail (a broken system WebView throws in
        // createWebView, and the tab keeps its frozen initializer
        // for a retry) — `webView` is then still null, and the old
        // `webView!!` crashed the process with an NPE right here,
        // on the restore switch, with no tab ever opening. 1DM's
        // rule (§12) is the dialog, never a process death: report
        // the failure (with the thaw's own detail when the tab
        // recorded one) and stop — the tab stays listed, frozen,
        // and a later foreground retries the build.
        val view = aTab.webView
        if (view == null) {
            FulgurisLog.e("onTabChanged: no WebView for tab ${aTab.id} after foreground")
            host.onTabCreateFailed(aTab.takeThawFailureDetail())
            return
        }
        host.setTabView(view, aWasTabAdded, aPreviousTabClosed, aGoingBack)
        val index = indexOfTab(aTab)
        if (index >= 0) {
            host.notifyTabViewChanged(indexOfTab(aTab))
        }

        // Must come late as it needs a webview
        host.updateSslState(aTab.currentSslState())

        currentTabFromPresenter = aTab
    }

    /**
     * Closes all tabs but the current tab.
     */
    fun closeAllOtherTabs() {
        FulgurisLog.d("closeAllOtherTabs")
        while (last() != indexOfCurrentTab()) {
            deleteTab(last())
        }

        while (0 != indexOfCurrentTab()) {
            deleteTab(0)
        }
    }

    /**
     * SL: That's not quite working for some reason.
     * Close all tabs
     */
    fun closeAllTabs() {
        // That should never be the case though
        if (allTabs.count() == 0) return

        while (allTabs.count() > 1) {
            deleteTab(last())
        }
    }

    /**
     * Moves a tab in the switcher order (the tab drawer's drag-reorder).
     * NeoDM addition — Fulguris had no reorder API. The recent-tab
     * indices are recomputed from the tab list at the next save
     * ([saveCurrentSession]), so reordering cannot stale them.
     * No-op on an out-of-range index or a no-op move.
     */
    fun moveTab(fromPosition: Int, toPosition: Int) {
        if (fromPosition !in tabList.indices || toPosition !in tabList.indices) return
        if (fromPosition == toPosition) return
        val tab = tabList.removeAt(fromPosition)
        tabList.add(toPosition, tab)
        host.notifyTabViewChanged(toPosition)
    }

    /**
     * Deletes the tab at the specified position.
     *
     * @param position the position at which to delete the tab.
     */
    fun deleteTab(position: Int) {
        FulgurisLog.d("deleteTab - position=$position")
        val tabToDelete = getTabAtPosition(position) ?: return

        FulgurisLog.v("deleteTab - Tab to delete: url=${tabToDelete.url}, isNewTab=${tabToDelete.isNewTab}")

        // NeoDM adaptation: an incognito tab must never be recoverable
        // from Recently closed — its URL must not survive the close.
        if (!tabToDelete.isIncognito) {
            closedTabs.add(tabToDelete.saveState())
        }

        val isShown = tabToDelete.isShown
        val intent = tabToDelete.iIntent
        val shouldClose = isShown && tabToDelete.isNewTab
        val beforeTab = currentTab

        FulgurisLog.v("deleteTab - isShown=$isShown, shouldClose=$shouldClose, beforeTab=${beforeTab?.url}")

        val currentDeleted = doDeleteTab(position)
        if (currentDeleted) {
            tabChanged(indexOfCurrentTab(), isShown, false)
        }

        val afterTab = currentTab
        host.notifyTabViewRemoved(position)

        FulgurisLog.v("deleteTab - currentDeleted=$currentDeleted, afterTab=${afterTab?.url}")

        if (afterTab == null) {
            // No tab left: the browser stays alive and shows its empty state
            // (the large app logo). updateTabNumber(0) was already delivered to the
            // tab number listeners above, no need to call it again here.
            FulgurisLog.d("deleteTab - No tabs left, showing empty state")
            host.showNoTabs()
            return
        } else if (afterTab !== beforeTab) {
            host.notifyTabViewChanged(indexOfCurrentTab())
        }

        if (shouldClose) {
            FulgurisLog.d("deleteTab - Closing activity due to shouldClose=true")
            // Defensive: We must have an intent if going through here but using let saves us from using !!
            intent?.let { host.closeActivity(it) }
        }

        host.updateTabNumber(size())

        FulgurisLog.v("deleteTab - END")
    }


    /**
     * Recover last closed tab.
     */
    fun recoverClosedTab(show: Boolean = true) {
        closedTabs.popLast()?.let { bundle ->
            // Audit A6: the closed-tab recovery had no failure path
            // — a throwing WebView constructor propagated uncaught.
            // The dialog is the 1DM failure surface; the entry stays
            // popped (a retry re-opens it from Recently closed).
            try {
                TabModelFromBundle(bundle, application.createDefaultFavicon()).let {
                    if (it.url.isSpecialUrl()) {
                        // That's a special URL
                        newTab(tabInitializerForSpecialUrl(it.url), show)
                    } else {
                        // That's an actual WebView bundle
                        newTab(FreezableBundleInitializer(it), show)
                    }
                }
                host.showMessage(application.getString(R.string.reopening_recent_tab))
            } catch (ex: Throwable) {
                FulgurisLog.e(ex, "Failed to recover closed tab")
                host.onTabCreateFailed(formatTabCreateFailureDetail(ex))
            }
        }
    }

    /**
     * Recover all closed tabs
     */
    fun recoverAllClosedTabs() {
        while (closedTabs.bundleStack.count() > 0) {
            recoverClosedTab(false)
        }
    }

    /**
     * Loads a URL in the current tab.
     *
     * @param url the URL to load, must not be null.
     */
    fun loadUrlInCurrentView(url: String) {
        currentTab?.loadUrl(url)
    }

    /**
     * Notifies the presenter that we wish to switch to a different tab at the specified position.
     * If the position is not in the model, this method will do nothing.
     *
     * [position] the position of the tab to switch to.
     * [aPreviousTabClosed] Tells if the previous tab was closed, this can help determine what kind of tab animation will be used.
     * [aGoingBack] Tells in which direction we are going, this can help determine what kind of tab animation will be used.
     */
    fun tabChanged(position: Int, aPreviousTabClosed: Boolean, aGoingBack: Boolean) {
        if (position < 0 || position >= size()) {
            FulgurisLog.d("tabChanged invalid position: $position")
            return
        }

        FulgurisLog.d("tabChanged: $position")
        switchToTab(position)?.let { onTabChanged(it, false, aPreviousTabClosed, aGoingBack) }
    }




    /**
     * Open a new tab with the specified URL. You can choose to show the tab or load it in the
     * background.
     *
     * @param tabInitializer the tab initializer to run after the tab as been created.
     * @param show whether or not to switch to this tab after opening it.
     * @return The newly created tab instance
     */
    fun newTab(tabInitializer: TabInitializer, show: Boolean): WebPageTab {
        // Limit number of tabs according to the host's cap (see class
        // KDoc: the notification fires but the tab is still created,
        // faithful to the original).
        if (size() >= prefs.maxTabCount) {
            host.onMaxTabReached()
        }

        FulgurisLog.d("New tab, show: $show")

        val newTab = newTab(tabInitializer, prefs.newTabPosition)
        if (size() == 1) {
            newTab.resumeTimers()
        }

        host.notifyTabViewAdded()
        host.updateTabNumber(size())

        if (show) {
            switchToTab(indexOfTab(newTab))?.let { onTabChanged(it, true, false, false) }
        } else {
            // We still need to add it to our recent tabs
            // Adding at the beginning of a Set is doggy though
            val recentTabs = iRecentTabs.toSet()
            iRecentTabs.clear()
            iRecentTabs.add(newTab)
            iRecentTabs.addAll(recentTabs)
        }

        return newTab
    }

    companion object {

        private const val TAB_KEY_PREFIX = "TAB_"
        // Preserve this file name for compatibility
        private const val FILENAME_SESSION_DEFAULT = "SAVED_TABS.parcel"
        // Temp and backup prefixes for session saving
        const val FILENAME_TEMP_PREFIX = "TEMP_SESSION_"
        const val FILENAME_BACKUP_PREFIX = "BACKUP_SESSION_"

        private const val RECENT_TAB_INDICES = "RECENT_TAB_INDICES"

    }

}

/**
 * Spec 025 H (§12): the explicit-index insert clamp (1DM's rule) —
 * an index inside the list inserts there; anything else appends
 * (returns [size], the append position). Pure, so the rule is
 * testable without a tab manager fixture.
 */
fun clampTabInsertIndex(index: Int, size: Int): Int =
    if (index < 0 || index >= size) size else index

/**
 * Spec 025 H (§13): whether a tab belongs in the persisted session
 * — an incognito tab never does (its URL must not survive a
 * restart), and a retried crashed tab does not either until its next
 * page finishes loading (crash-loop protection: a kill during the
 * retried load must not restore the crash URL). Pure, so the rule is
 * testable without a tab manager fixture.
 */
fun shouldPersistTabInSession(isIncognito: Boolean, excludeFromSession: Boolean): Boolean =
    !isIncognito && !excludeFromSession

/**
 * Phone-failure audit (spec 025, 2026-12-03): the persisted
 * recent-tab indices for a restore — the [savableTabs] positions of
 * the [recentTabs], in recent order. A recent tab with no savable
 * position (a retried crashed tab, `excludeFromSession`, or an
 * incognito tab that slipped in) maps to -1 and is DROPPED, never
 * persisted: a -1 in the file defeats the crash-loop drop (it
 * no-ops on an invalid current index) and leaves the restore switch
 * selecting nothing. Pure, so the rule is testable without a tab
 * manager fixture.
 */
fun <T> recentIndicesFor(savableTabs: List<T>, recentTabs: List<T>): List<Int> =
    recentTabs.mapNotNull { savableTabs.indexOf(it).takeIf { index -> index >= 0 } }

/**
 * Phone-failure audit (spec 025, 2026-12-03): which restored tab
 * the startup switch selects. The persisted current tab is the LAST
 * recent index when it is valid; an empty list or an invalid last
 * index (blank, -1, out of range — e.g. a session file written
 * before the -1 fix above) falls back to the LAST tab instead of
 * selecting nothing. Pure, so the rule is testable without a tab
 * manager fixture.
 */
fun resolveRestoreCurrentIndex(recentIndices: List<Int>, tabCount: Int): Int {
    if (tabCount <= 0) return -1
    val last = recentIndices.lastOrNull()
    if (last != null && last in 0 until tabCount) return last
    return tabCount - 1
}

/**
 * Crash-loop guard (spec 025 §13): drop the tab that was current
 * when the previous process died from a restored session.
 *
 * Sim run 2 S08 exemption: a current tab whose persisted model is
 * the target-only form (a [FreezableBundleInitializer] with no
 * committed WebView bundle — a navigation was in flight when the
 * process died) is KEPT: its restore re-loads the URL instead of
 * restoring a bundle, so it cannot be the crash loop. A current tab
 * WITH a committed bundle is still dropped.
 *
 * [initializers] are the restored tabs in order;
 * [recentIndices] are the persisted recent-tab indices into them
 * (the LAST one is the current tab — the one whose load was in
 * flight when the process died, 1DM's `delete from browser_tab_urls
 * where tab_id = ?` applied to the current tab). Returns the
 * surviving initializers + the re-indexed recent list (the dropped
 * index removed, indices above it decremented). An empty/invalid
 * current index (blank, -1, out of range) changes nothing — the
 * restore proceeds as-is. Pure, so the guard is testable without a
 * tab manager fixture.
 */
fun dropCrashedCurrentTab(
    initializers: List<TabInitializer>,
    recentIndices: List<Int>,
): Pair<List<TabInitializer>, List<Int>> {
    val current = recentIndices.lastOrNull() ?: return initializers to recentIndices
    if (current < 0 || current >= initializers.size) return initializers to recentIndices
    // Sim run 2 S08: a target-only restore is exempt from the drop.
    // The run-1 fix persists a navigation in flight as a TabModel
    // with no committed WebView bundle (`WebPageTab.getModel`) — its
    // restore re-loads the URL via `loadUrlFallback` instead of
    // restoring a bundle, so it cannot be the poisoned-bundle crash
    // loop this guard exists to stop (a tab that never committed a
    // page cannot be in one). A tab WITH a committed bundle is
    // still dropped: restoring that bundle is the loop.
    val currentInitializer = initializers[current]
    if (currentInitializer is FreezableBundleInitializer &&
        currentInitializer.tabModel.webView == null
    ) {
        return initializers to recentIndices
    }
    val kept = initializers.filterIndexed { index, _ -> index != current }
    val keptRecent = recentIndices
        .filter { it != current }
        .map { if (it > current) it - 1 else it }
    return kept to keptRecent
}

/**
 * Spec 025 H (§12) + 2026-12-03 gap audit A7: the tab-creation
 * failure dialog's detail — 1DM's dialog content is the error
 * message + the exception class. A blank message falls back to the
 * class name alone, so the dialog never shows an empty detail.
 * Pure, so the format is testable without a tab manager fixture.
 */
fun formatTabCreateFailureDetail(ex: Throwable): String {
    val message = ex.message?.trim().orEmpty()
    val className = ex.javaClass.simpleName.ifBlank { "Exception" }
    return if (message.isEmpty()) className else "$message ($className)"
}

package com.dreamsofts.neodm.browser

import java.util.ArrayDeque
import java.util.UUID

/**
 * Tab model + state machine (Phase 4.1, FR-403/FR-404, contracts §1.4–§1.5).
 *
 * Pure Kotlin — no WebView, no Android imports — so the state machine is
 * JVM unit-testable (`TabStateTest`). Live WebViews live in the
 * Fulguris core (`:fulguris-core`, spec 019) and consult this machine;
 * persistence lives in [TabRepository] (Room, `browser.db`).
 *
 * A tab is `{id, url, title, scroll/form state, profile, group, pinned}`
 * (contracts §1.5; favicon/snapshot bytes live in the Room entity, not
 * in this in-memory model — a `ByteArray` would break data-class
 * equality). Suspension order: LRU-first, pinned last (contracts §1.4).
 */
data class TabState(
    override val id: String,
    val url: String,
    val title: String? = null,
    val scrollX: Int = 0,
    val scrollY: Int = 0,
    val formState: String? = null,
    val profile: BrowserProfile = BrowserProfile.NORMAL,
    val groupId: String? = null,
    override val pinned: Boolean = false,
    override val suspended: Boolean = false,
    override val lastActiveAt: Long = 0,
) : SuspendableTab

/**
 * The tab state machine. [liveCap] is `DeviceProfile.browserTabs`
 * (LOW 2 / MID 4 / HIGH 8); opening or restoring a tab past the cap
 * suspends the least-recently-used live tab (unpinned first, pinned
 * last). Suspension saves snapshot + state first — the caller (the
 * engine) destroys the WebView only after this machine marks the tab
 * suspended. Tabs are ordered: the list order is the switcher order.
 */
class TabManager(
    private val liveCap: Int,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val tabsInternal = mutableListOf<TabState>()
    private val closedStack = ArrayDeque<TabState>()

    /** Tabs in switcher order. */
    val tabs: List<TabState> get() = tabsInternal.toList()

    /** Tabs closed most recently first (max [MAX_RECENTLY_CLOSED]). */
    fun recentlyClosed(): List<TabState> = closedStack.toList()

    fun liveTabs(): List<TabState> = tabsInternal.filter { !it.suspended }

    fun suspendedTabs(): List<TabState> = tabsInternal.filter { it.suspended }

    fun getTab(id: String): TabState? = tabsInternal.find { it.id == id }

    /** Opens a tab (optionally at [url]) and returns it. Enforces the live cap. */
    fun openTab(url: String, profile: BrowserProfile = BrowserProfile.NORMAL, nowMs: Long): TabState {
        val tab = TabState(id = newId(), url = url, profile = profile, lastActiveAt = nowMs)
        tabsInternal.add(tab)
        // Gate fix 2026-11-28: the just-opened tab is never the
        // suspension victim (same exceptId rule as restoreTab) — without
        // it, opening a tab at the cap suspended the NEW tab itself
        // (it is unpinned and the only unpinned candidate when every
        // other live tab is pinned), leaving the user staring at a
        // suspended tab they just opened.
        enforceCap(exceptId = tab.id)
        return tab
    }

    /**
     * Opens a tab right AFTER [afterId] and returns it (spec 016, §4:
     * a `target=_blank` / `window.open` tab opens NEXT TO its parent —
     * the 1DM/Chrome placement — instead of at the end of the list).
     * Appends at the end when the parent is unknown. Enforces the
     * live cap, never suspending the new tab (same exceptId rule as
     * [openTab]).
     */
    fun openTabAfter(afterId: String?, url: String, profile: BrowserProfile = BrowserProfile.NORMAL, nowMs: Long): TabState {
        val tab = TabState(id = newId(), url = url, profile = profile, lastActiveAt = nowMs)
        val index = afterId?.let { tabsInternal.indexOfFirst { it.id == afterId } } ?: -1
        if (index >= 0) tabsInternal.add(index + 1, tab) else tabsInternal.add(tab)
        enforceCap(exceptId = tab.id)
        return tab
    }

    /** Closes a tab; it can be restored from [recentlyClosed]. Null when unknown. */
    fun closeTab(id: String): TabState? {
        val index = tabsInternal.indexOfFirst { it.id == id }
        if (index < 0) return null
        val removed = tabsInternal.removeAt(index)
        pushClosed(removed)
        return removed
    }

    /** Closes every tab except [id]; returns the closed tabs. */
    fun closeOthers(id: String): List<TabState> {
        val closed = tabsInternal.filter { it.id != id }
        tabsInternal.removeAll(closed)
        closed.forEach { pushClosed(it) }
        return closed
    }

    /** Duplicates a tab (new id, same URL/title/scroll/form/profile/group; not pinned). Null when unknown. */
    fun duplicate(id: String, nowMs: Long): TabState? {
        val source = getTab(id) ?: return null
        val copy = source.copy(id = newId(), pinned = false, suspended = false, lastActiveAt = nowMs)
        val index = tabsInternal.indexOf(source)
        tabsInternal.add(index + 1, copy)
        enforceCap()
        return copy
    }

    /** Moves a tab in the switcher order. No-op on an out-of-range index. */
    fun reorder(fromIndex: Int, toIndex: Int) {
        if (fromIndex !in tabsInternal.indices || toIndex !in tabsInternal.indices) return
        if (fromIndex == toIndex) return
        val tab = tabsInternal.removeAt(fromIndex)
        tabsInternal.add(toIndex, tab)
    }

    fun setPinned(id: String, pinned: Boolean): Boolean = updateTab(id) { it.copy(pinned = pinned) }

    fun setGroup(id: String, groupId: String?): Boolean = updateTab(id) { it.copy(groupId = groupId) }

    /** Marks a tab active (LRU order). */
    fun markActive(id: String, nowMs: Long): Boolean = updateTab(id) { it.copy(lastActiveAt = nowMs) }

    /** Updates a live tab's page state (from the WebView callbacks). */
    fun updateState(
        id: String,
        url: String? = null,
        title: String? = null,
        scrollX: Int? = null,
        scrollY: Int? = null,
        formState: String? = null,
    ): Boolean = updateTab(id) {
        it.copy(
            url = url ?: it.url,
            title = title ?: it.title,
            scrollX = scrollX ?: it.scrollX,
            scrollY = scrollY ?: it.scrollY,
            formState = formState ?: it.formState,
        )
    }

    /**
     * Suspends a live tab (snapshot + state are saved by the caller
     * before the WebView is destroyed). False when unknown or already
     * suspended.
     */
    fun suspendTab(id: String): Boolean {
        val tab = getTab(id) ?: return false
        if (tab.suspended) return false
        return updateTab(id) { it.copy(suspended = true) }
    }

    /** Restores a suspended tab to live. Enforces the live cap. False when unknown or already live. */
    fun restoreTab(id: String, nowMs: Long): Boolean {
        val tab = getTab(id) ?: return false
        if (!tab.suspended) return false
        updateTab(id) { it.copy(suspended = false, lastActiveAt = nowMs) }
        enforceCap(exceptId = id)
        return true
    }

    /** Restores the most recently closed tab (URL + scroll + form state intact). Null when none. */
    fun restoreClosed(nowMs: Long): TabState? {
        val tab = closedStack.pollFirst() ?: return null
        val restored = tab.copy(suspended = false, lastActiveAt = nowMs)
        tabsInternal.add(restored)
        enforceCap()
        return restored
    }

    /** Restores one closed tab by id (the Recently closed list). Null when that tab is not in the closed stack. */
    fun restoreClosed(id: String, nowMs: Long): TabState? {
        val tab = closedStack.firstOrNull { it.id == id } ?: return null
        closedStack.remove(tab)
        val restored = tab.copy(suspended = false, lastActiveAt = nowMs)
        tabsInternal.add(restored)
        enforceCap()
        return restored
    }

    /**
     * Restores persisted tabs into this manager (T060, FR-437): the
     * startup path after process death / browser-process kill. Tabs
     * already present are skipped; suspended tabs stay suspended with
     * their saved state; live tabs re-enter up to the cap (the rest
     * suspend, LRU-first, pinned last — the one [TabSuspensionPolicy]).
     * Returns the tabs now held by the manager.
     *
     * Recently-closed tabs are NOT restored here — they arrive through
     * [restoreClosedAll] (spec 022, E-5): closing deletes the live
     * row (`TabRepository.delete`), so the closed list is a separate
     * persisted record the startup path feeds in after the live tabs.
     */
    fun restoreAll(states: List<TabState>): List<TabState> {
        for (state in states) {
            if (getTab(state.id) == null) tabsInternal.add(state)
        }
        val victims = TabSuspensionPolicy.selectToSuspend(tabsInternal.toList(), liveCap)
        victims.forEach { updateTab(it.id) { tab -> tab.copy(suspended = true) } }
        return tabs
    }

    /**
     * Seeds the recently-closed stack from the persisted closed list
     * (spec 022, E-5): the startup path after process death, fed by
     * the store that kept the closed rows (the app-level TabStore
     * closed list for the in-process host). Most-recent first, capped
     * at [MAX_RECENTLY_CLOSED]; a closed tab that is live again is
     * skipped (it was re-opened, not closed). Returns the restored
     * closed list.
     */
    fun restoreClosedAll(states: List<TabState>): List<TabState> {
        closedStack.clear()
        for (state in states) {
            if (getTab(state.id) != null) continue
            closedStack.addLast(state)
            while (closedStack.size > MAX_RECENTLY_CLOSED) closedStack.removeLast()
        }
        return recentlyClosed()
    }

    /**
     * Suspends live tabs past the cap, LRU-first, pinned last (T059,
     * FR-438/FR-444, contracts §1.4/§6.2) — via the one
     * [TabSuspensionPolicy], shared with the switcher. [exceptId] is
     * never the victim (the tab just restored).
     */
    private fun enforceCap(exceptId: String? = null) {
        val victims = TabSuspensionPolicy.selectToSuspend(tabsInternal.toList(), liveCap, exceptId)
        victims.forEach { victim -> updateTab(victim.id) { it.copy(suspended = true) } }
    }

    private fun updateTab(id: String, change: (TabState) -> TabState): Boolean {
        val index = tabsInternal.indexOfFirst { it.id == id }
        if (index < 0) return false
        tabsInternal[index] = change(tabsInternal[index])
        return true
    }

    private fun pushClosed(tab: TabState) {
        closedStack.addFirst(tab)
        while (closedStack.size > MAX_RECENTLY_CLOSED) closedStack.removeLast()
    }

    companion object {
        const val MAX_RECENTLY_CLOSED: Int = 10
    }
}

/**
 * Tab persistence (Phase 4.1, FR-403, contracts §1.5): maps [TabState]
 * to the `tabs` table in `browser.db` and back. Restore after process
 * death and browser-process kill reads through here. Snapshot/favicon
 * bytes are written by the engine at suspension time ([saveSnapshot],
 * [saveFavicon]) — they are not part of the in-memory state machine.
 */
class TabRepository(private val tabDao: TabDao) {

    /** Loads every persisted tab, most recently active first. */
    suspend fun loadAll(): List<TabState> = tabDao.getAll().map { it.toState() }

    /** Saves one tab (insert or replace). */
    suspend fun save(tab: TabState) {
        tabDao.upsert(tab.toEntity())
    }

    /** Saves all tabs and drops rows for tabs that no longer exist. */
    suspend fun saveAll(tabs: List<TabState>) {
        tabs.forEach { tabDao.upsert(it.toEntity()) }
        tabDao.deleteNotIn(tabs.map { it.id })
    }

    /** Deletes one persisted tab. */
    suspend fun delete(id: String) {
        tabDao.deleteById(id)
    }

    /** Deletes every persisted tab of one profile (incognito close). */
    suspend fun deleteByProfile(profile: BrowserProfile) {
        tabDao.deleteByProfile(profile.name)
    }

    /** Stores the suspension snapshot for a tab (taken before the WebView is destroyed). */
    suspend fun saveSnapshot(id: String, snapshot: ByteArray?) {
        val entity = tabDao.getById(id) ?: return
        tabDao.upsert(entity.copy(snapshot = snapshot))
    }

    /** Stores the favicon bytes for a tab. */
    suspend fun saveFavicon(id: String, favicon: ByteArray?) {
        val entity = tabDao.getById(id) ?: return
        tabDao.upsert(entity.copy(favicon = favicon))
    }

    private fun TabEntity.toState(): TabState = TabState(
        id = id,
        url = url,
        title = title,
        scrollX = scrollX,
        scrollY = scrollY,
        formState = formState,
        profile = BrowserProfile.valueOf(profile),
        groupId = groupId,
        pinned = pinned,
        suspended = suspended,
        lastActiveAt = lastActiveAt,
    )

    private fun TabState.toEntity(): TabEntity = TabEntity(
        id = id,
        url = url,
        title = title,
        scrollX = scrollX,
        scrollY = scrollY,
        formState = formState,
        profile = profile.name,
        groupId = groupId,
        pinned = pinned,
        suspended = suspended,
        lastActiveAt = lastActiveAt,
    )
}

/**
 * Startup tab restore (T060, FR-437): loads the persisted tabs from
 * `browser.db` and restores them into the manager. The call site is the
 * browser host (BrowserActivity / engine init, lane 4A) — it runs once
 * at browser start, before the first tab opens. WebViews are created
 * lazily by the engine for live tabs only; suspended tabs restore
 * URL + scroll + form state on tap (FR-437, contracts §6.2).
 */
object TabRestorer {
    suspend fun restore(repository: TabRepository, manager: TabManager): List<TabState> =
        manager.restoreAll(repository.loadAll())
}

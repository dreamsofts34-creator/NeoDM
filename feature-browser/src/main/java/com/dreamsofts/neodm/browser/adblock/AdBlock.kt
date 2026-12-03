package com.dreamsofts.neodm.browser.adblock

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** What the engine wants returned when a request is blocked. */
enum class BlockResponseKind {
    /** A blocked subdocument: answer with the `noopframe` stub (1DM's `noopframe`). */
    NOOP_FRAME,
    /** A blocked non-subdocument resource: answer with an empty response. */
    EMPTY,
    /** A blocked main-frame navigation: answer with the block page (rule name + allow once / whitelist). */
    BLOCK_PAGE,
}

/** The engine's answer for one request (1DM's `i.m70` network response, in our words). */
sealed interface AdBlockDecision {
    data object Allowed : AdBlockDecision
    data class Blocked(val rule: String, val responseKind: BlockResponseKind) : AdBlockDecision
    data class Redirect(val resourceName: String, val rule: String) : AdBlockDecision
}

/** The Ad-blocker screen's state (Settings → Ad-blocker). */
data class AdBlockUiState(
    val lists: List<FilterSourceEntity> = emptyList(),
    val whitelist: List<String> = emptyList(),
    val manualFilters: List<ManualFilterEntity> = emptyList(),
    /** The `$badfilter` source texts (rules disabled by their twin). */
    val badFilters: List<String> = emptyList(),
    val autoRebuildHosts: Boolean = true,
    val useHostsToBlock: Boolean = true,
    val lastUpdateAt: Long = 0,
    val isUpdating: Boolean = false,
    /** The last update's failures (list names), shown once. */
    val lastUpdateFailures: List<String> = emptyList(),
)

/**
 * The Ad-blocker screen's controller (Settings → Ad-blocker, UX-32 /
 * UX-33): list management, manual rules/hosts, whitelist, bad
 * filters, maintenance actions. Implemented by [AdBlock].
 */
interface AdBlockController {
    val uiState: StateFlow<AdBlockUiState>
    fun setListEnabled(uuid: String, enabled: Boolean)
    fun updateListsNow()
    fun deleteFilterCache()
    fun resetToDefaults()
    fun setAutoRebuildHosts(enabled: Boolean)
    fun setUseHostsToBlock(enabled: Boolean)
    fun addWhitelistHost(host: String)
    fun removeWhitelistHost(host: String)
    fun addManualRule(text: String)
    fun deleteManualRule(id: Long)
    fun addManualHost(host: String)
    fun removeManualHost(host: String)
}

/**
 * The ad-block facade (spec 025 Batch C, §7): 1DM's
 * `acr.browser.lightning.utils.AdBlock` in NeoDM's own code, with the
 * same API shape — `getNetworkResponse` (4 overloads),
 * `getAjaxResponse`, `getDownloadResponse`, `getLoadUrlResponse`,
 * `getCosmeticsFilters`, `isBlockAd`, `getUrlSkipTarget`, whitelist /
 * manual / temp APIs, `clearPageState`,
 * `getCompletedCosmeticEngineLoadVersion` — over our own three-engine
 * [FilterEngine] (base / manual / temp, compiled filter lists,
 * loadurl rules, cosmetics).
 *
 * The facade owns the engine's lifecycle: [start] loads the store,
 * restores the compiled binary (fast path) or compiles from the
 * bundled list, and keeps the UI state in step. Requests always use
 * the last completed generation — a list update never blocks one.
 */
class AdBlock(
    private val store: AdBlockStore,
    private val prefs: FilterPrefs,
    private val fetch: suspend (String) -> ByteArray,
    private val ownListText: () -> String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Per-site ad-block-off (the host's domain settings). Set by the host after construction. */
    var isBlockAdForPage: (String) -> Boolean = { true },
    /** The global Ad & tracker blocker toggle (NeoState.adBlock). Set by the host after construction. */
    var globalEnabled: () -> Boolean = { true },
    val engine: FilterEngine = FilterEngine(),
    val cosmetics: CosmeticFilters = CosmeticFilters(engine),
    private val sync: FilterListSync = FilterListSync(store, fetch),
) : AdBlockController {

    private val _uiState = MutableStateFlow(AdBlockUiState())
    override val uiState: StateFlow<AdBlockUiState> = _uiState.asStateFlow()

    /** The manual-engine source texts (user rules + hosts), in order. */
    private val manualTexts = mutableListOf<String>()

    /** The temp-engine source texts (session-only rules). */
    private val tempTexts = mutableListOf<String>()

    // ---- Lifecycle ----

    /**
     * Loads the store, restores the compiled binary (fast path) or
     * compiles from the bundled list, and publishes the UI state.
     * Called once at startup (the host's init).
     */
    suspend fun start() {
        store.seedIfEmpty()
        engine.useHostsToBlock = prefs.useHostsToBlock
        val whitelist = store.whitelist()
        engine.whitelist = whitelist.toSet()
        val manual = store.manualFilters()
        manualTexts.clear()
        manualTexts += manual.map { it.text }
        engine.manualStore.compileNow(manualTexts.map { "manual" to it })
        val sources = store.sources()
        val binaryFile = store.compiledBinaryFile()
        val loaded = engine.baseStore.loadBinary(binaryFile)
        if (!loaded) {
            val baseSources = baseSourcesFor(sources, ownListText(), store::listFile)
            engine.baseStore.compileNow(baseSources)
            saveBaseBinary()
        }
        if (prefs.autoRebuildHosts) sync.rebuildHosts(engine.baseStore.current())
        refreshUiState()
    }

    private fun saveBaseBinary() {
        try {
            store.filterDir.mkdirs()
            engine.baseStore.saveBinary(store.compiledBinaryFile())
        } catch (_: Exception) {
            // A failed binary save is not fatal — the next start
            // recompiles from the lists.
        }
    }

    private fun recompileBaseAsync() {
        scope.launch {
            val sources = store.sources()
            val baseSources = baseSourcesFor(sources, ownListText(), store::listFile)
            engine.baseStore.compileAsync(baseSources) {
                saveBaseBinary()
                if (prefs.autoRebuildHosts) sync.rebuildHosts(engine.baseStore.current())
                scope.launch { refreshUiState() }
            }
        }
    }

    private fun recompileManualAsync() {
        engine.manualStore.compileAsync(manualTexts.map { "manual" to it }) {
            scope.launch { refreshUiState() }
        }
    }

    private suspend fun refreshUiState() {
        val current = _uiState.value
        _uiState.value = current.copy(
            lists = store.sources(),
            whitelist = store.whitelist(),
            manualFilters = store.manualFilters(),
            badFilters = engine.badFilters.sorted(),
            autoRebuildHosts = prefs.autoRebuildHosts,
            useHostsToBlock = prefs.useHostsToBlock,
            lastUpdateAt = prefs.lastUpdateAt,
        )
    }

    // ---- Engine API (1DM-shaped) ----

    /** Step 8: is ad-blocking on for this page? Global + per-site + not whitelisted. */
    fun isBlockAd(pageUrl: String): Boolean =
        globalEnabled() && isBlockAdForPage(pageUrl) && !engine.isWhitelisted(pageUrl)

    /**
     * Step 12, canonical overload (1DM's `getNetworkResponse(tabId,
     * pageUrl, url, isBlockAd, headers, mainFrame, subdoc,
     * xhrConsumed, method, hint, waiter)` — the waiter is not a
     * parameter here: the pipeline resolves the resource-type hint at
     * step 11 before calling, so there is nothing to wait for on the
     * intercept path).
     */
    fun getNetworkResponse(
        tabId: String,
        pageUrl: String,
        url: String,
        isBlockAd: Boolean,
        headers: Map<String, String>,
        mainFrame: Boolean,
        subdoc: Boolean,
        xhrConsumed: Boolean,
        method: String,
        hint: FilterResourceType,
    ): AdBlockDecision {
        if (!isBlockAd) return AdBlockDecision.Allowed
        val request = FilterRequest(
            url = url, pageUrl = pageUrl, type = hint, method = method,
            isMainFrame = mainFrame, isSubdocument = subdoc, xhrConsumed = xhrConsumed,
        )
        return decide(tabId, request)
    }

    /** Step 12, without headers. */
    fun getNetworkResponse(
        tabId: String,
        pageUrl: String,
        url: String,
        isBlockAd: Boolean,
        mainFrame: Boolean,
        subdoc: Boolean,
        method: String,
        hint: FilterResourceType,
    ): AdBlockDecision = getNetworkResponse(
        tabId, pageUrl, url, isBlockAd, emptyMap(), mainFrame, subdoc, false, method, hint,
    )

    /** Step 12, minimal (main-frame only). */
    fun getNetworkResponse(
        pageUrl: String,
        url: String,
        isBlockAd: Boolean,
        mainFrame: Boolean,
    ): AdBlockDecision = getNetworkResponse(
        "", pageUrl, url, isBlockAd, emptyMap(), mainFrame, false, false, "GET",
        if (mainFrame) FilterResourceType.DOCUMENT else FilterResourceType.OTHER,
    )

    /** Step 12, from a pre-built request. */
    fun getNetworkResponse(tabId: String, request: FilterRequest, isBlockAd: Boolean): AdBlockDecision {
        if (!isBlockAd) return AdBlockDecision.Allowed
        return decide(tabId, request)
    }

    private fun decide(tabId: String, request: FilterRequest): AdBlockDecision {
        return when (val decision = engine.decide(request)) {
            FilterDecision.Allowed -> AdBlockDecision.Allowed
            is FilterDecision.Blocked -> {
                if (tabId.isNotEmpty()) engine.noteBlocked(tabId, decision.rule.sourceText)
                val kind = when {
                    request.isMainFrame -> BlockResponseKind.BLOCK_PAGE
                    request.isSubdocument -> BlockResponseKind.NOOP_FRAME
                    else -> BlockResponseKind.EMPTY
                }
                AdBlockDecision.Blocked(decision.rule.sourceText, kind)
            }
            is FilterDecision.Redirect -> {
                if (tabId.isNotEmpty()) engine.noteBlocked(tabId, decision.rule.sourceText)
                AdBlockDecision.Redirect(decision.resourceName, decision.rule.sourceText)
            }
        }
    }

    /** The AJAX/fetch decision (same rules, XHR type). */
    fun getAjaxResponse(
        tabId: String,
        pageUrl: String,
        url: String,
        isBlockAd: Boolean,
        headers: Map<String, String>,
        method: String,
    ): AdBlockDecision = getNetworkResponse(
        tabId, pageUrl, url, isBlockAd, headers, false, false, true, method, FilterResourceType.XHR,
    )

    /** The download decision (§9.1): is this download URL blocked? */
    fun getDownloadResponse(
        isBlockAd: Boolean,
        tabId: String,
        refererOrUrl: String,
        url: String,
    ): AdBlockDecision = getNetworkResponse(
        tabId, refererOrUrl, url, isBlockAd, emptyMap(), false, false, false, "GET",
        FilterResourceType.OTHER,
    )

    /** The loadurl/skip response for a main-frame navigation (step 13's target). */
    fun getLoadUrlResponse(tabId: String, url: String, pageUrl: String): String? =
        engine.getUrlSkipTarget(url, pageUrl)

    /**
     * Step 13: the loadurl/skip target for a main-frame navigation,
     * or null. The 3-arg shape is kept for the host lambda until it
     * switches to the 4-arg form; it passes the navigation URL as
     * its own page (the old behaviour — third-party /
     * domain-restricted skip rules cannot match that way). [blocked]
     * is the step 12 decision's flag (kept for the 1DM signature
     * shape — the skip check itself does not depend on it).
     */
    fun getUrlSkipTarget(tabId: String, url: String, blocked: Boolean): String? =
        getUrlSkipTarget(tabId, url, url, blocked)

    /**
     * Step 13 with the REAL page URL (gap fix 2026-12-03, Gap 12):
     * 1DM's `AdBlock.getUrlSkipTarget` resolves the skip against
     * the tab's document request (its delegate's page state), never
     * against the request URL as its own page.
     */
    fun getUrlSkipTarget(tabId: String, url: String, pageUrl: String, blocked: Boolean): String? =
        engine.getUrlSkipTarget(url, pageUrl)

    /** Step 15: the hiding selectors for a page. */
    fun getCosmeticsFilters(pageUrl: String): List<String> = cosmetics.getCosmeticsFilters(pageUrl)

    /** Records one blocked resource on the tab's current page state (§7.5). */
    fun noteBlocked(tabId: String, rule: String) {
        engine.noteBlocked(tabId, rule)
    }

    /** Starts a new page state for a tab (main-frame navigation). */
    fun newPageState(tabId: String) {
        engine.newPageState(tabId)
    }

    /** The tab's current page state (blocked count + rules), or null. */
    fun currentPageState(tabId: String): PageState? = engine.currentPageState(tabId)

    /** Clears a tab's page states. */
    fun clearPageState(tabId: String) {
        engine.clearPageState(tabId)
    }

    /** The completed cosmetic-engine load version. */
    fun getCompletedCosmeticEngineLoadVersion(): Long =
        cosmetics.getCompletedCosmeticEngineLoadVersion()

    /** Adds a host to the whitelist (ad-blocking off for it). */
    fun addWhiteList(host: String) {
        scope.launch {
            store.addWhitelist(host)
            engine.whitelist = store.whitelist().toSet()
            refreshUiState()
        }
    }

    /** Removes a host from the whitelist. */
    fun removeWhiteList(host: String) {
        scope.launch {
            store.removeWhitelist(host)
            engine.whitelist = store.whitelist().toSet()
            refreshUiState()
        }
    }

    /**
     * Adds a `$badfilter` rule to the manual engine: the rule text
     * (with `$badfilter` appended to its options — or as its options
     * when it has none) disables its identical twin in the base
     * engine.
     */
    fun addBadFilterToManualEngine(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val withMarker = if (trimmed.contains("\$badfilter")) trimmed
        else if (trimmed.contains('$')) "$trimmed,badfilter"
        else "$trimmed\$badfilter"
        scope.launch {
            store.addManualFilter(withMarker, "badfilter")
            manualTexts += withMarker
            recompileManualAsync()
        }
    }

    /** Adds a host to the manual engine's hosts (blocks the host + subdomains). */
    fun addDomainToManualEngineHosts(host: String) {
        val clean = host.trim().lowercase()
        if (clean.isEmpty()) return
        scope.launch {
            store.addManualFilter(clean, "host")
            manualTexts += clean
            recompileManualAsync()
        }
    }

    /** Removes a host from the manual engine's hosts. */
    fun removeDomainFromManualEngineHosts(host: String) {
        val clean = host.trim().lowercase()
        scope.launch {
            store.deleteManualFilterByText(clean, "host")
            manualTexts.remove(clean)
            recompileManualAsync()
        }
    }

    /** Adds a rule to the temp engine (session-only — not persisted). */
    fun addFilterToTempEngine(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (FilterRuleParser.parseLine(trimmed) == null) return
        tempTexts += trimmed
        engine.tempStore.compileAsync(tempTexts.map { "temp" to it }) {
            scope.launch { refreshUiState() }
        }
    }

    /**
     * Adds a session-only exception for [url] (`@@url$document`) and
     * suspends until the temp engine has recompiled — the caller
     * (the block page's "allow once") reloads only after the
     * exception is live, or the reload would block again.
     */
    suspend fun addTempExceptionAndWait(url: String): Boolean {
        val text = "@@$url\$document"
        if (FilterRuleParser.parseLine(text) == null) return false
        tempTexts += text
        return suspendCancellableCoroutine { cont ->
            engine.tempStore.compileAsync(tempTexts.map { "temp" to it }) {
                scope.launch { refreshUiState() }
                cont.resume(true)
            }
        }
    }

    /**
     * Adds [host] to the whitelist and suspends until the engine
     * has picked it up — the caller (the block page's "always allow
     * this site") reloads only after the whitelist is live.
     */
    suspend fun addWhiteListAndWait(host: String) {
        store.addWhitelist(host)
        engine.whitelist = store.whitelist().toSet()
        refreshUiState()
    }

    // ---- Controller API (Settings → Ad-blocker) ----

    override fun setListEnabled(uuid: String, enabled: Boolean) {
        scope.launch {
            store.setEnabled(uuid, enabled)
            recompileBaseAsync()
            refreshUiState()
        }
    }

    override fun updateListsNow() {
        scope.launch {
            _uiState.value = _uiState.value.copy(isUpdating = true)
            val result = sync.updateAll()
            if (result.updated.isNotEmpty()) prefs.lastUpdateAt = System.currentTimeMillis()
            _uiState.value = _uiState.value.copy(
                isUpdating = false,
                lastUpdateFailures = result.failed.mapNotNull { uuid ->
                    store.sources().firstOrNull { it.uuid == uuid }?.name ?: uuid
                },
            )
            recompileBaseAsync()
            refreshUiState()
        }
    }

    override fun deleteFilterCache() {
        scope.launch {
            sync.deleteFilterCache()
            recompileBaseAsync()
            refreshUiState()
        }
    }

    override fun resetToDefaults() {
        scope.launch {
            sync.resetToDefaults()
            recompileBaseAsync()
            refreshUiState()
        }
    }

    override fun setAutoRebuildHosts(enabled: Boolean) {
        prefs.autoRebuildHosts = enabled
        if (enabled) sync.rebuildHosts(engine.baseStore.current())
        scope.launch { refreshUiState() }
    }

    override fun setUseHostsToBlock(enabled: Boolean) {
        prefs.useHostsToBlock = enabled
        engine.useHostsToBlock = enabled
        scope.launch { refreshUiState() }
    }

    override fun addWhitelistHost(host: String) {
        addWhiteList(host)
    }

    override fun removeWhitelistHost(host: String) {
        removeWhiteList(host)
    }

    override fun addManualRule(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (FilterRuleParser.parseLine(trimmed) == null) return
        scope.launch {
            store.addManualFilter(trimmed, "rule")
            manualTexts += trimmed
            recompileManualAsync()
        }
    }

    override fun deleteManualRule(id: Long) {
        scope.launch {
            val row = store.manualFilters().firstOrNull { it.id == id } ?: return@launch
            store.deleteManualFilter(id)
            manualTexts.remove(row.text)
            recompileManualAsync()
        }
    }

    override fun addManualHost(host: String) {
        addDomainToManualEngineHosts(host)
    }

    override fun removeManualHost(host: String) {
        removeDomainFromManualEngineHosts(host)
    }
}

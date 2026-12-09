package com.dreamsofts.neodm.browser.adblock

import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * One request, as the engine sees it (spec 025 Batch C, §7).
 * [type] is the resource type the pipeline resolved (step 11 hint);
 * [xhrConsumed] is Batch B's XHR marker (a request the document-start
 * engine already captured — it is still decided here; the marker only
 * records that the request was XHR-consumed).
 */
data class FilterRequest(
    val url: String,
    val pageUrl: String,
    val type: FilterResourceType = FilterResourceType.OTHER,
    val method: String = "GET",
    val isMainFrame: Boolean = false,
    val isSubdocument: Boolean = false,
    val xhrConsumed: Boolean = false,
)

/** The engine's answer for one request. */
sealed interface FilterDecision {
    data object Allowed : FilterDecision
    /** Blocked by [rule]; [rule] is shown on the block page / notice. */
    data class Blocked(val rule: FilterRule) : FilterDecision
    /** Answer with the catalog resource [resourceName] instead of the blocked resource. */
    data class Redirect(val resourceName: String, val rule: FilterRule) : FilterDecision
}

/**
 * The blocked state of one page (spec 025 Batch C, §7.5): how many
 * resources were blocked on it and by which rules. The site-info
 * sheet and the shield icon read this — a blocked resource is never
 * silent.
 */
data class PageState(
    val blockedCount: Int = 0,
    val blockedRules: List<String> = emptyList(),
    val version: Long = 0,
)

/**
 * The three-engine filter model (spec 025 Batch C, §7): a base engine
 * (compiled public lists), a manual engine (user rules/hosts), and a
 * temp engine (session-only rules). Each engine is a
 * [CompiledFilterStore] with its own generation counter, so a list
 * update never blocks a request — a request always uses the last
 * completed generation of each engine.
 *
 * Match order (our own, documented here because the decompiled
 * blueprint did not pin it): an exception rule (`@@`) in ANY engine
 * allows the request, unless an `$important` block rule matches;
 * otherwise the first block rule wins, temp first, then manual, then
 * base. A block rule whose source text is in the combined
 * `$badfilter` set is ignored (the rule's twin disabled it). A block
 * rule with `$redirect=NAME` answers with the catalog resource
 * instead of a block.
 */
class FilterEngine(
    val baseStore: CompiledFilterStore = CompiledFilterStore("base"),
    val manualStore: CompiledFilterStore = CompiledFilterStore("manual"),
    val tempStore: CompiledFilterStore = CompiledFilterStore("temp"),
) {
    // ---- Generations (FEATURE_MAP §7) ----
    val baseGeneration: Long get() = baseStore.requestedGeneration
    val completedBaseGeneration: Long get() = baseStore.completedGenerationValue
    val manualGeneration: Long get() = manualStore.requestedGeneration
    val completedManualGeneration: Long get() = manualStore.completedGenerationValue

    /** The `$badfilter` source texts across all three engines. */
    val badFilters: Set<String>
        get() = baseStore.current().badFilters +
            manualStore.current().badFilters +
            tempStore.current().badFilters

    /** The user whitelist (hosts ad-blocking is off for). Set by the facade. */
    @Volatile
    var whitelist: Set<String> = emptySet()

    /**
     * When false, the hosts set (bare hostnames / `hosts.txt`) does not
     * block — only full filter rules do (UX-33 "use-hosts-to-block"
     * toggle). Default true.
     */
    @Volatile
    var useHostsToBlock: Boolean = true

    fun isWhitelisted(pageUrl: String): Boolean {
        val host = hostOf(pageUrl) ?: return false
        return whitelist.any { matchesHost(it, host) }
    }

    fun decide(request: FilterRequest): FilterDecision {
        val thirdParty = isThirdParty(request.url, request.pageUrl)
        val engines = listOf(tempStore.current(), manualStore.current(), baseStore.current())
        // 1. `$important` blocks beat exceptions.
        for (compiled in engines) {
            val important = firstBlockRule(compiled, request, thirdParty, importantOnly = true)
            if (important != null) return toDecision(important)
        }
        // 2. An exception in any engine allows the request.
        for (compiled in engines) {
            if (firstExceptionRule(compiled, request, thirdParty) != null) return FilterDecision.Allowed
        }
        // 3. First block rule wins: temp, manual, base.
        for (compiled in engines) {
            val block = firstBlockRule(compiled, request, thirdParty, importantOnly = false)
            if (block != null) return toDecision(block)
        }
        return FilterDecision.Allowed
    }

    private fun toDecision(rule: FilterRule): FilterDecision {
        val redirect = rule.options.redirect
        return if (redirect != null) FilterDecision.Redirect(redirect, rule)
        else FilterDecision.Blocked(rule)
    }

    /**
     * True when a `$badfilter` rule disables [rule]. The badfilter
     * list holds the badfilter rule's own text
     * (`||host^$badfilter`); the twin it disables is the same rule
     * without the option — so a rule is disabled when its own text,
     * or its text with `$badfilter` appended to its options, is in
     * [bad]. (The canonical form is badfilter last, which is what
     * the lists and `addBadFilterToManualEngine` produce; a
     * differently-ordered options list does not disable its twin.)
     */
    private fun isBadfiltered(rule: FilterRule, bad: Set<String>): Boolean {
        if (rule.sourceText in bad) return true
        val text = rule.sourceText
        val dollar = text.indexOf('$')
        val twin = if (dollar < 0) "$text\$badfilter"
            else text.substring(0, dollar + 1) + text.substring(dollar + 1) + ",badfilter"
        return twin in bad
    }

    private fun firstBlockRule(
        compiled: CompiledFilters,
        request: FilterRequest,
        thirdParty: Boolean,
        importantOnly: Boolean,
    ): FilterRule? {
        val bad = badFilters
        val all: List<FilterRule> = compiled.domainRules + compiled.urlRules + compiled.regexRules
        for (rule in all) {
            if (rule.isException) continue
            if (importantOnly && !rule.options.important) continue
            if (!importantOnly && rule.options.important) continue
            if (isBadfiltered(rule, bad)) continue
            if (rule.matches(request.url, request.pageUrl, request.type, thirdParty)) return rule
        }
        // The hosts set is a HostsRule per host (source text = the host).
        // Skipped entirely when the user turned hosts-blocking off (UX-33).
        if (!useHostsToBlock) return null
        val urlHost = hostOf(request.url) ?: return null
        for (host in compiled.hosts) {
            if (matchesHost(host, urlHost)) {
                val rule = HostsRule(host, false, RuleOptions.NONE, host)
                if (isBadfiltered(rule, bad)) continue
                if (importantOnly) continue
                return rule
            }
        }
        return null
    }

    private fun firstExceptionRule(
        compiled: CompiledFilters,
        request: FilterRequest,
        thirdParty: Boolean,
    ): FilterRule? {
        val bad = badFilters
        val all: List<FilterRule> = compiled.domainRules + compiled.urlRules + compiled.regexRules
        for (rule in all) {
            if (!rule.isException) continue
            if (isBadfiltered(rule, bad)) continue
            if (rule.matches(request.url, request.pageUrl, request.type, thirdParty)) return rule
        }
        return null
    }

    /**
     * The loadurl/skip target for a main-frame navigation (FEATURE_MAP
     * §7.3): the first matching loadurl rule's target, or null. The
     * caller (the pipeline, step 13) enforces main-frame-only.
     */
    fun getUrlSkipTarget(url: String, pageUrl: String): String? {
        val thirdParty = isThirdParty(url, pageUrl)
        for (compiled in listOf(tempStore.current(), manualStore.current(), baseStore.current())) {
            for (rule in compiled.loadUrlRules) {
                if (isBadfiltered(rule, badFilters)) continue
                if (rule.matches(url, pageUrl, FilterResourceType.DOCUMENT, thirdParty)) return rule.target
            }
        }
        return null
    }

    /**
     * The cosmetic (hiding) selectors for a page: generic rules plus
     * rules for the page's host, minus the selectors an exception
     * (`#@#`) rule removes.
     */
    fun getCosmeticsFilters(pageUrl: String): List<String> {
        val pageHost = hostOf(pageUrl)
        val hidden = mutableSetOf<String>()
        val excepted = mutableSetOf<String>()
        for (compiled in listOf(tempStore.current(), manualStore.current(), baseStore.current())) {
            for (rule in compiled.cosmeticRules) {
                if (rule.domains.isEmpty() || (pageHost != null && rule.domains.any { matchesHost(it, pageHost) })) {
                    if (rule.isException) excepted += rule.selector else hidden += rule.selector
                }
            }
        }
        return (hidden - excepted).toList()
    }

    /**
     * The resource-type hint for a URL from the compiled rules (Batch
     * B step 11 follow-up): when a rule matches with a `$script` /
     * `$image` / … option, the option's type IS the hint. Null when no
     * rule pins a type — the caller falls back to the extension hint.
     */
    fun hintFor(url: String, pageUrl: String): FilterResourceType? {
        val thirdParty = isThirdParty(url, pageUrl)
        for (compiled in listOf(tempStore.current(), manualStore.current(), baseStore.current())) {
            val all: List<FilterRule> = compiled.domainRules + compiled.urlRules + compiled.regexRules
            for (rule in all) {
                if (rule.options.types.size != 1) continue
                if (rule.matches(url, pageUrl, rule.options.types.first(), thirdParty)) {
                    return rule.options.types.first()
                }
            }
        }
        return null
    }

    // ---- Page state (max 4 states per tab, 64 tabs, LRU) ----

    /** Bumped on every page-state change (FEATURE_MAP §7 `pageStateVersion`). */
    val pageStateVersion = AtomicLong(0)

    private val pageStates: LinkedHashMap<String, ArrayDeque<PageState>> =
        object : LinkedHashMap<String, ArrayDeque<PageState>>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, ArrayDeque<PageState>>): Boolean =
                size > MAX_TABS
        }

    companion object {
        const val MAX_TABS: Int = 64
        const val MAX_STATES_PER_TAB: Int = 4
    }

    /** A new page state for a tab (called on main-frame navigation). */
    @Synchronized
    fun newPageState(tabId: String) {
        val deque = pageStates.getOrPut(tabId) { ArrayDeque() }
        deque.addLast(PageState(version = pageStateVersion.incrementAndGet()))
        while (deque.size > MAX_STATES_PER_TAB) deque.removeFirst()
    }

    /** Records one blocked resource on the tab's current page state. */
    @Synchronized
    fun noteBlocked(tabId: String, rule: String) {
        val deque = pageStates.getOrPut(tabId) { ArrayDeque() }
        val current = deque.lastOrNull() ?: PageState()
        val updated = current.copy(
            blockedCount = current.blockedCount + 1,
            blockedRules = (current.blockedRules + rule).takeLast(20),
            version = pageStateVersion.incrementAndGet(),
        )
        if (deque.isEmpty()) deque.addLast(updated) else deque[deque.size - 1] = updated
    }

    /** The tab's current page state, or null when the tab has none. */
    @Synchronized
    fun currentPageState(tabId: String): PageState? = pageStates[tabId]?.lastOrNull()

    /** Clears a tab's page states (FEATURE_MAP `clearPageState`). */
    @Synchronized
    fun clearPageState(tabId: String) {
        pageStates.remove(tabId)
        pageStateVersion.incrementAndGet()
    }

    /** Clears every tab's page states. */
    @Synchronized
    fun clearAllPageState() {
        pageStates.clear()
        pageStateVersion.incrementAndGet()
    }
}

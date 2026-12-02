package com.dreamsofts.neodm.browser.adblock

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Cosmetic (hiding) filters (spec 025 Batch C, §7): the versioned
 * cache + async resolution + our own injector (FEATURE_MAP §7).
 * Hiding rules are resolved asynchronously per page and cached by
 * (URL, engine version); the injector adds a `<style>` element that
 * hides the selectors — our own JS, not 1DM's.
 *
 * Versions: [cosmeticVersion] is bumped whenever the engine's
 * completed generation changes; [completedCosmeticVersion] is the
 * version the cache was built for (`getCompletedCosmeticEngineLoadVersion`).
 */
class CosmeticFilters(
    private val engine: FilterEngine,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "neodm-cosmetics").apply { isDaemon = true }
    },
) {
    private val cosmeticVersion = AtomicLong(0)
    private val completedCosmeticVersion = AtomicLong(-1)
    private val cache = mutableMapOf<String, CachedCosmetics>()
    private val lastBaseGeneration = AtomicLong(-1)
    private val lastManualGeneration = AtomicLong(-1)

    private data class CachedCosmetics(val version: Long, val selectors: List<String>)

    val version: Long get() = cosmeticVersion.get()
    val completedVersion: Long get() = completedCosmeticVersion.get()

    /** The 1DM-shaped `getCompletedCosmeticEngineLoadVersion()`. */
    fun getCompletedCosmeticEngineLoadVersion(): Long = completedCosmeticVersion.get()

    /** The hiding selectors for a page (synchronous — reads the cache or resolves inline). */
    fun getCosmeticsFilters(pageUrl: String): List<String> {
        refreshVersionIfNeeded()
        val cached = synchronized(cache) { cache[pageUrl] }
        if (cached != null && cached.version == completedCosmeticVersion.get()) return cached.selectors
        val selectors = engine.getCosmeticsFilters(pageUrl)
        synchronized(cache) { cache[pageUrl] = CachedCosmetics(completedCosmeticVersion.get(), selectors) }
        return selectors
    }

    /** The 1DM-shaped async resolution (`resolveCosmeticFiltersInfoAsync(url, callback)`). */
    fun resolveCosmeticFiltersInfoAsync(pageUrl: String, callback: (List<String>) -> Unit) {
        executor.execute {
            val selectors = getCosmeticsFilters(pageUrl)
            callback(selectors)
        }
    }

    /**
     * The 1DM-shaped `cacheCosmeticFiltersInfo(pageUrl)` — runs on
     * main-frame navigation (§2 step 15): starts a new page state and
     * warms the cosmetic cache for the page, off the caller's thread.
     */
    fun cacheCosmeticFiltersInfo(pageUrl: String) {
        executor.execute {
            getCosmeticsFilters(pageUrl)
        }
    }

    /** The CSS that hides [selectors] on a page (our own injector input). */
    fun cosmeticCss(selectors: List<String>): String {
        if (selectors.isEmpty()) return ""
        return selectors.joinToString(",") + "{display:none!important}"
    }

    /**
     * The JS that injects the hiding CSS for [pageUrl] (our own
     * injector — a `<style>` element, appended once). Returns null
     * when the page has no hiding selectors.
     */
    fun cosmeticJs(pageUrl: String): String? {
        val selectors = getCosmeticsFilters(pageUrl)
        if (selectors.isEmpty()) return null
        val css = cosmeticCss(selectors)
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", " ")
        return "(function(){var s=document.createElement('style');s.id='neodm-cosmetics';" +
            "s.textContent='$css';(document.head||document.documentElement).appendChild(s);})();"
    }

    /**
     * The 1DM-shaped `applyCosmeticFilters(webView, url)`: injects the
     * hiding CSS into the page through [evaluateJavascript] (the host
     * passes `webView.evaluateJavascript`).
     */
    fun applyCosmeticFilters(pageUrl: String, evaluateJavascript: (String) -> Unit) {
        val js = cosmeticJs(pageUrl) ?: return
        evaluateJavascript(js)
    }

    /** Re-resolves the initial page's cosmetics (1DM `retryInitialCosmeticFilters`). */
    fun retryInitialCosmeticFilters(pageUrl: String) {
        synchronized(cache) { cache.remove(pageUrl) }
        cacheCosmeticFiltersInfo(pageUrl)
    }

    /** Drops the whole cosmetic cache (1DM `resetCosmeticFiltersInfo`). */
    fun resetCosmeticFiltersInfo() {
        synchronized(cache) { cache.clear() }
        cosmeticVersion.incrementAndGet()
    }

    /** Drops the cached cosmetics for one page (1DM `resetCosmeticFiltersInfoForStartedUrl`). */
    fun resetCosmeticFiltersInfoForStartedUrl(pageUrl: String) {
        synchronized(cache) { cache.remove(pageUrl) }
    }

    private fun refreshVersionIfNeeded() {
        val base = engine.completedBaseGeneration
        val manual = engine.completedManualGeneration
        if (base != lastBaseGeneration.get() || manual != lastManualGeneration.get()) {
            lastBaseGeneration.set(base)
            lastManualGeneration.set(manual)
            cosmeticVersion.incrementAndGet()
            completedCosmeticVersion.set(cosmeticVersion.get())
            synchronized(cache) { cache.clear() }
        }
    }

    fun shutdown() {
        executor.shutdown()
    }
}

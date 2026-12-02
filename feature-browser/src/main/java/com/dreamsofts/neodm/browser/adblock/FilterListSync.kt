package com.dreamsofts.neodm.browser.adblock

import android.content.Context
import android.content.SharedPreferences

/**
 * The filter-list preferences (spec 025 Batch C, UX-33): the two
 * maintenance toggles. Stored in SharedPreferences (not Room — they
 * are engine behaviour flags, not list data). Takes the preferences
 * directly so tests can pass a fake.
 */
class FilterPrefs(private val prefs: SharedPreferences) {

    /** Rebuild `hosts.txt` from the compiled domain set after each compile (default on). */
    var autoRebuildHosts: Boolean
        get() = prefs.getBoolean("auto_rebuild_hosts", true)
        set(value) { prefs.edit().putBoolean("auto_rebuild_hosts", value).apply() }

    /** The hosts set participates in matching (default on). */
    var useHostsToBlock: Boolean
        get() = prefs.getBoolean("use_hosts_to_block", true)
        set(value) { prefs.edit().putBoolean("use_hosts_to_block", value).apply() }

    /** The last successful list update (epoch ms, 0 = never). */
    var lastUpdateAt: Long
        get() = prefs.getLong("last_update_at", 0)
        set(value) { prefs.edit().putLong("last_update_at", value).apply() }

    companion object {
        fun fromContext(context: Context): FilterPrefs =
            FilterPrefs(context.getSharedPreferences("neodm_filter_prefs", Context.MODE_PRIVATE))
    }
}

/** The result of one list update: which lists downloaded, which failed. */
data class FilterSyncResult(
    val updated: List<String> = emptyList(),
    val failed: List<String> = emptyList(),
)

/**
 * The background list updater (spec 025 Batch C, §7): downloads the
 * ENABLED remote lists and recompiles. A disabled list is never
 * downloaded, never compiled, never bundled — the user subscribing to
 * it (enabling it in Settings) is what starts the download. The
 * network fetch is injected (OkHttp in the app, a fake in tests), so
 * this class never touches the network itself.
 */
class FilterListSync(
    private val store: AdBlockStore,
    private val fetch: suspend (String) -> ByteArray,
) {
    /** Downloads every enabled remote list; returns what updated and what failed. */
    suspend fun updateAll(): FilterSyncResult {
        val updated = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (source in store.sources()) {
            if (!source.enabled || source.sourceType != "remote") continue
            if (updateOne(source)) updated += source.uuid else failed += source.uuid
        }
        return FilterSyncResult(updated, failed)
    }

    /** Downloads one list by UUID; false when the list is unknown, local, or the fetch failed. */
    suspend fun forceUpdate(uuid: String): Boolean {
        val source = store.sources().firstOrNull { it.uuid == uuid } ?: return false
        if (source.sourceType != "remote") return false
        return updateOne(source)
    }

    private suspend fun updateOne(source: FilterSourceEntity): Boolean {
        val bytes = try {
            fetch(source.sourceUrl)
        } catch (_: Exception) {
            return false
        }
        if (bytes.isEmpty()) return false
        val text = try {
            bytes.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            return false
        }
        // A downloaded list must look like a filter list (at least one
        // parseable rule) — a 404 HTML page or an empty file is not one.
        if (FilterCompiler.compile(text, source.name).ruleCount == 0) return false
        val file = store.listFile(source.uuid)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        store.setLocalPath(source.uuid, file.name)
        return true
    }

    /**
     * Deletes the filter cache (UX-33): every downloaded list file
     * plus the compiled binary. The bundled own list is untouched
     * (it is an asset, not a download), so the engine still has its
     * base rules after a cache delete — the caller recompiles from
     * the bundled list.
     */
    fun deleteFilterCache() {
        val dir = store.filterDir
        if (!dir.exists()) return
        for (file in dir.listFiles().orEmpty()) {
            if (file.name == "hosts.txt") continue
            file.delete()
        }
    }

    /**
     * Resets the lists to their defaults (UX-33): every source's
     * enabled flag back to the seed value. The caller recompiles.
     */
    suspend fun resetToDefaults() {
        val seed = FilterListSeed.seedRows().associateBy { it.uuid }
        for (source in store.sources()) {
            val wanted = seed[source.uuid]?.enabled ?: continue
            if (source.enabled != wanted) store.setEnabled(source.uuid, wanted)
        }
    }

    /**
     * Rebuilds `hosts.txt` (1DM's blocked-domains list file) from the
     * compiled domain set + hosts set — the "auto-rebuild hosts"
     * action. The file is what the browser extension (neodm-bridge)
     * reads; rebuilding it keeps the extension in step with the
     * engine.
     */
    fun rebuildHosts(compiled: CompiledFilters) {
        val file = store.hostsFile()
        file.parentFile?.mkdirs()
        val hosts = (compiled.domainRules.map { it.host } + compiled.hosts).toSortedSet()
        file.writeText(hosts.joinToString("\n") + if (hosts.isEmpty()) "" else "\n")
    }
}

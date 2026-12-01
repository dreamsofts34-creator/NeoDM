package com.dreamsofts.neodm.browser

import android.content.Context
import java.io.File

/**
 * Ad/tracker blocker (Phase 4.5, T045–T046; FR-430–FR-434, contracts §5).
 *
 * Pure Kotlin (no `android.webkit.*`) apart from the asset loader, which
 * only needs a [Context] to read the shipped list file. The extension
 * (`neodm-bridge`, spec 013) enforces this list — the engine sends the
 * host set to it once at startup; this class is the source of truth
 * for the set and for the per-site exemption logic. Order is blocker
 * FIRST, then the sniffer (D-4B-10): a blocked request is never
 * observed by the sniffer, and a download capture never consults the
 * blocker at all (FR-431 regression test in [AdBlockerTest]).
 *
 * Matching is a compiled matcher (FR-434): the shipped list is parsed
 * once into a hash set; each request costs one host extraction plus a
 * label walk (host, then each parent suffix) against the set — no
 * per-request list scan.
 *
 * The list (T043 licence check — see
 * `specs/010-phase-4-5/logs/filter-list-license-check.md`) is NeoDM's own
 * curated hostname list (`neodm-blocklist.txt`): EasyList/EasyPrivacy are
 * GPLv3+/CC BY-SA 3.0+ and must not ship. Hostnames are facts, not copied
 * expression.
 *
 * Settings wiring (T047 — needs lane 4A's `EngineSettings` browser keys,
 * `site_settings` DAO and IPC settings snapshot) is intentionally kept
 * out of this class: the global on/off arrives as the [enabled] lambda
 * and the per-site off as [isSiteExempt]. The production wiring passes
 * the DataStore key and the DAO-backed predicate; the defaults are ON
 * globally (FR-433) and exempt nowhere.
 */
class AdBlocker(
    blockedHosts: Set<String>,
    /** Per-site off: true when this host's `site_settings.adBlockerOff` is set. */
    private val isSiteExempt: (host: String) -> Boolean = { false },
    /** Global on/off — production reads `EngineSettings.ad_blocker_enabled` (default true). */
    private val enabled: () -> Boolean = { true },
) {

    private val blocked: Set<String> = blockedHosts
        .map { it.lowercase().trim() }
        .filter { it.isNotEmpty() }
        .toSet()

    /**
     * Whether this request URL should be blocked. False for anything the
     * blocker must never touch: non-http(s) schemes, the global toggle
     * off, a per-site exemption.
     */
    fun shouldBlock(url: String): Boolean {
        if (!enabled()) return false
        val host = hostOf(url) ?: return false
        if (isSiteExempt(host)) return false
        // Host, then each parent suffix: a listed host blocks its subdomains.
        var candidate: String? = host
        while (candidate != null) {
            if (candidate in blocked) return true
            val dot = candidate.indexOf('.')
            candidate = if (dot < 0) null else candidate.substring(dot + 1)
        }
        return false
    }

    companion object {
        /**
         * Host of an http(s) URL, lower-cased, or null for any other
         * scheme / unparseable URL. Never throws.
         */
        fun hostOf(url: String): String? {
            val lower = url.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
            val afterScheme = lower.substringAfter("://")
            val hostPort = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            val host = hostPort.substringBefore(':')
            if (host.isEmpty()) return null
            // A host is labels of letters/digits/hyphens separated by dots.
            if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' }) return null
            if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return null
            return host
        }

        /**
         * Parses a filter-list file into hostnames. One hostname per line;
         * `#` / `!` comment lines and blanks are skipped; an
         * EasyList-style `||host^` line yields `host`. Any other line
         * makes the whole parse fail (empty set) — a list that does not
         * parse as hostnames is data this blocker refuses to trust.
         */
        fun parseList(text: String): Set<String> {
            val hosts = mutableSetOf<String>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith('#') || line.startsWith('!')) continue
                if (line.startsWith('[')) continue // "[Adblock Plus ...]" header
                val host = when {
                    line.startsWith("||") -> line.removePrefix("||").substringBefore('^').trim()
                    else -> line
                }
                if (!isPlausibleHost(host)) return emptySet()
                hosts += host.lowercase()
            }
            return hosts
        }

        private fun isPlausibleHost(host: String): Boolean {
            if (host.isEmpty() || host.length > 253) return false
            if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return false
            if (!host.contains('.')) return false // bare TLDs / single labels are not hosts
            return host.all { it.isLetterOrDigit() || it == '.' || it == '-' }
        }
    }
}

/** Loads the shipped own list from the module's assets (once, at startup). */
object AdBlockListLoader {
    private const val ASSET_NAME = "neodm-blocklist.txt"

    fun load(context: Context): Set<String> = try {
        context.assets.open(ASSET_NAME).bufferedReader().use { AdBlocker.parseList(it.readText()) }
    } catch (_: Exception) {
        emptySet()
    }
}

/**
 * Filter-list updater (Phase 4.5, T046; FR-432, contracts §5.3).
 *
 * Updates are **data downloads only, never executable code**: the fetched
 * bytes must parse as a hostname list ([AdBlocker.parseList]); anything
 * else is rejected and the old list stays. The swap is atomic — write a
 * temp file beside the list, then rename — so a crash mid-update can
 * never leave a half-written list. A failed fetch, an empty parse, or a
 * failed write returns false and the old list stays in place.
 *
 * The [fetch] function is injected: production passes a plain HTTP GET
 * (OkHttp, no script execution, no redirects to executable content —
 * the parse gate is the enforcement). The updater itself never executes
 * anything it downloads.
 */
class FilterListUpdater(
    private val listFile: File,
    private val fetch: suspend (url: String) -> ByteArray?,
) {

    /** Downloads and swaps in a new list. True on success, false otherwise. */
    suspend fun update(url: String): Boolean {
        val bytes = try {
            fetch(url)
        } catch (_: Exception) {
            return false
        } ?: return false
        val text = try {
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            return false
        }
        val hosts = AdBlocker.parseList(text)
        if (hosts.isEmpty()) return false
        val temp = File(listFile.parentFile, "${listFile.name}.tmp")
        return try {
            temp.writeText(hosts.joinToString("\n", postfix = "\n"))
            // Atomic swap on the same filesystem; fall back to copy-then-delete.
            if (!temp.renameTo(listFile)) {
                temp.copyTo(listFile, overwrite = true)
                temp.delete()
            }
            true
        } catch (_: Exception) {
            try {
                temp.delete()
            } catch (_: Exception) {
                // Best effort; the old list file is untouched.
            }
            false
        }
    }
}

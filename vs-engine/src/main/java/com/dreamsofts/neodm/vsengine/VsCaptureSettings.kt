package com.dreamsofts.neodm.vsengine

/**
 * Per-site video-capture settings (VS Engine compat batch,
 * 2026-12-11 — owner order: stability + compatibility).
 *
 * 1DM's `WebsiteSettingsInfo` capture/sniffer fields (§21), mapped
 * onto NeoDM's boolean model (the same shape as the rest of
 * [com.dreamsofts.neodm.browser.SiteSettings] — the app layer maps
 * that record onto this one; this module stays Android-free and
 * never reads a store itself).
 *
 * Semantics (researched from the 1DM decompiled source):
 * - [captureEnabled] — 1DM `getCaptureResources()` (tri-state;
 *   `m9076` returns the per-site value when it is 0/1 and falls
 *   back to the global default otherwise; the global default
 *   captures — DECOMPILE.md:258). NeoDM stores it as a boolean,
 *   default ON everywhere. OFF = the sniffer is silent on this
 *   site: no detection, no picker.
 * - [cacheIFrameUrls] — 1DM `getCacheIFrameUrlsEnabled()` (an
 *   adblocker-side flag in 1DM; the sniffer-side reading is the
 *   step-3 iframe-context cache: intercept records from
 *   subdocuments are what let an iframe video carry its own
 *   document's Referer). Default ON. OFF = subdocument intercept
 *   records are never used for referer upgrades on this site —
 *   iframe videos fall back to the page-URL Referer.
 * - [additionalResourceSniffing] — 1DM
 *   `getAdditionalResourceSniffing()` (tri-state 0/1/2;
 *   `w53.m9179` + `JSInterface`: 2 = the SITE's additional lists
 *   apply, 1 = the GLOBAL lists apply, 0 = additional sniffing
 *   off). NeoDM has no global additional lists, so the boolean
 *   reads as: false = the additional lists are ignored (built-in
 *   detection only); true = the site's lists apply (mode-2
 *   semantics — see [parseAdditionalExtensions] /
 *   [parseAdditionalContentTypes] for the `!` negation rule).
 * - [additionalContentTypes] / [additionalFileExtensions] —
 *   1DM `getAdditionalContentTypesInSniffer()` /
 *   `getAdditionalFileExtensionsInSniffer()`: comma-separated
 *   lists stored per site. A plain entry EXTENDS detection (a URL
 *   ending in that extension, or a probe answering with that
 *   content type, counts as media); an entry starting with `!`
 *   EXCLUDES it from the additional set (1DM's negation — the
 *   `!ext` check in `m9179` / the pattern builder in
 *   `JSInterface`). Negation only removes from the ADDITIONAL
 *   set; built-in detection (`.mp4`, `video/` MIME types, …) is never
 *   negated away.
 */
data class VsCaptureSettings(
    val captureEnabled: Boolean = true,
    val cacheIFrameUrls: Boolean = true,
    val additionalResourceSniffing: Boolean = false,
    val additionalContentTypes: List<String> = emptyList(),
    val additionalFileExtensions: List<String> = emptyList(),
) {
    companion object {
        /**
         * Parses a stored comma-separated list (`"mp4, m2ts, !ts"`).
         * Entries are trimmed and lower-cased; blanks are dropped.
         * The `!` prefix is preserved (negation — see the class
         * doc). Used by the app layer for the DataStore/Room
         * string columns.
         */
        fun parseAdditionalList(raw: String): List<String> =
            raw.split(',')
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }
                .distinct()

        /**
         * The additional-extension match set: entries normalised
         * to a bare lowercase extension (no leading dot), with
         * `!`-negated entries removed — and the extension they
         * negate removed too (an exclusion wins over an inclusion
         * of the same extension).
         */
        fun additionalExtensionSet(entries: List<String>): Set<String> {
            val negated = entries
                .filter { it.startsWith("!") }
                .map { it.removePrefix("!").removePrefix(".") }
                .toSet()
            return entries
                .filter { !it.startsWith("!") }
                .map { it.removePrefix(".") }
                .filter { it.isNotBlank() && it !in negated }
                .toSet()
        }

        /**
         * The additional content-type match set: entries normalised
         * to a lowercase MIME type without parameters
         * (`"video/x-matroska; charset=utf-8"` → `"video/x-matroska"`),
         * with `!`-negated entries (and what they negate) removed.
         */
        fun additionalContentTypeSet(entries: List<String>): Set<String> {
            fun normalise(raw: String): String =
                raw.removePrefix("!").substringBefore(';').trim().lowercase()
            val negated = entries
                .filter { it.startsWith("!") }
                .map { normalise(it) }
                .toSet()
            return entries
                .filter { !it.startsWith("!") }
                .map { normalise(it) }
                .filter { it.isNotBlank() && it !in negated }
                .toSet()
        }
    }
}

package com.dreamsofts.neodm.browser

/**
 * Subdomain lookup for per-site settings (spec 025 Batch A, §21
 * minimal — the stub; the full model lands in Batch J).
 *
 * Given a host, walks up the domain — `a.b.example.com` →
 * `b.example.com` → `example.com` — and returns the nearest stored
 * [SiteSettings], or the default when nothing is stored for the host
 * or any parent. Pure, so it is unit-testable.
 *
 * Batch J adds the `isUseForSubDomain` gate: a parent record then
 * only applies to subdomains when the site opted into it. Until
 * then this is the lookup seam the later batches build on — the
 * live lookup path still uses exact-host matching
 * ([BrowserPrefsStore.get] / `NeoDomainSettings.siteSettings`);
 * nothing in Batch A changes which settings a page gets.
 */
object SiteSettingsResolver {

    /**
     * The stored settings for [host], walking up to parent domains.
     * [host] is lower-cased; a blank host returns the default.
     * The lookup is over the stored map only — no network, no I/O.
     */
    fun resolve(host: String, stored: Map<String, SiteSettings>): SiteSettings {
        val lower = host.lowercase().trim()
        if (lower.isEmpty()) return SiteSettings()
        var candidate: String? = lower
        while (candidate != null) {
            stored[candidate]?.let { return it }
            candidate = parentDomain(candidate)
        }
        return SiteSettings()
    }

    /** The parent of [host] (`a.b.example.com` → `b.example.com`), or null at the top. */
    fun parentDomain(host: String): String? {
        val dot = host.indexOf('.')
        if (dot < 0) return null
        val parent = host.substring(dot + 1)
        return parent.takeIf { it.isNotBlank() && it.contains('.') }
    }
}

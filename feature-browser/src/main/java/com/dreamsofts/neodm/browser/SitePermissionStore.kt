package com.dreamsofts.neodm.browser

/**
 * Port to the per-site permission store (spec 015, §3 — site
 * permissions are now REAL on WebView).
 *
 * The production implementation reads/writes the app's own DataStore
 * (`BrowserPrefsStore` in `:app`) — the same pattern as bookmarks /
 * history. `browser.db` `permissions_per_site` is `:browser`-process
 * only and is never written by production code, so the main-process
 * browser cannot use it (the Room impl exists only for the
 * `:browser` process, which owns that DB).
 *
 * The engine consults this store in `WebChromeClient`
 * (`onPermissionRequest` for camera/mic, `onGeolocationPermissions-
 * ShowPrompt` for location) via `WebPlatform.decidePermission`:
 * no stored grant (or ASK) means PROMPT — the host shows the
 * Chrome-style dialog and persists the user's choice here when they
 * choose to remember it.
 */
interface SitePermissionStore {
    /** The stored grant for [permission] on [host] (canonical — see [canonicalPermissionHost]); null = never asked. */
    suspend fun get(host: String, permission: SitePermission): PermissionGrant?

    /** Persists the grant for [permission] on [host] (canonical — see [canonicalPermissionHost]). */
    suspend fun set(host: String, permission: SitePermission, grant: PermissionGrant)

    /** Every stored grant, by canonical host then permission — the Site settings screen's source. */
    suspend fun all(): Map<String, Map<SitePermission, PermissionGrant>>
}

/**
 * Spec 025 H (P-2, spec 022 deferred): the canonical permission
 * store key — the lowercased HOST, never a full origin (no scheme,
 * port, or path). Grants were stored under full origins
 * (`https://example.com:443`) and looked up by host, so a stored
 * grant was invisible to the per-site revoke and the stored-grant
 * auto-allow/deny never fired.
 *
 * Every write site and the store itself normalise through here, so
 * no caller can store a non-canonical key; loads re-key legacy
 * origin-keys the same way (see [mergePermissionGrant]).
 */
fun canonicalPermissionHost(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val lower = trimmed.lowercase()
    val host = runCatching { java.net.URI(lower).host }.getOrNull()
        ?: runCatching { java.net.URI("https://$lower").host }.getOrNull()
    if (host != null) return host.lowercase()
    return lower.substringBefore("/").substringBefore(":")
}

/**
 * Spec 025 H (P-2): merges two grants for the same canonical host +
 * permission when legacy keys collapse onto one host: DENY wins
 * (fail closed), then ALLOW, then ASK.
 */
fun mergePermissionGrant(a: PermissionGrant?, b: PermissionGrant?): PermissionGrant? {
    if (a == PermissionGrant.DENY || b == PermissionGrant.DENY) return PermissionGrant.DENY
    if (a == PermissionGrant.ALLOW || b == PermissionGrant.ALLOW) return PermissionGrant.ALLOW
    return a ?: b
}

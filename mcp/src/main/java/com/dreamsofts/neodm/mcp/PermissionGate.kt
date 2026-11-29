package com.dreamsofts.neodm.mcp

/**
 * Phase 7 (D7-5, contracts §6.3/§7.4): the permission-gate seam.
 *
 * The registry calls [PermissionGate.require] before every tool call;
 * the gate is implemented by Lane 7B (Chunk 7) from the Settings
 * AI-access toggles (`ai_perm_downloads` / `ai_perm_queue` /
 * `ai_perm_browser`, all default OFF). A denied category refuses the
 * call with a permission reason, and the refusal is audit-logged.
 *
 * The seam is defined here (Chunk 6) so the registry is written
 * against it; the implementation + Hilt binding land in Chunk 7.
 * Until then, [McpModule] binds a deny-all placeholder — the server
 * starts, but every tool refuses (fail-closed, never permissive).
 */
enum class McpPermissionCategory {
    DOWNLOADS,
    QUEUE,
    BROWSER,
}

/** Thrown when the caller's category toggle is OFF. */
class PermissionDeniedException(
    val category: McpPermissionCategory,
    reason: String,
) : IllegalStateException(reason)

fun interface PermissionGate {
    /**
     * Returns normally when [category] is allowed for this caller.
     * Throws [PermissionDeniedException] otherwise. Reads the toggle
     * (and the caller's revocation state, Chunk 8) on every call —
     * no caching of revocation.
     */
    suspend fun require(category: McpPermissionCategory)
}

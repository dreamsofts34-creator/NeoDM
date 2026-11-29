package com.dreamsofts.neodm.mcp

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * Phase 7.7 (T071, spec FR-761–FR-767, contracts §12): the
 * permission gate — the real implementation behind the
 * [PermissionGate] seam (Chunk 6 bound a deny-all placeholder).
 *
 * Three category toggles from Settings → AI access, all default OFF
 * (keys from T015). The check reads the toggle live on EVERY call
 * ([Flow.first], no caching of any kind), so flipping a category OFF
 * mid-session stops its tools at once (FR-765), and server ON never
 * implies tools allowed (FR-766 — this gate knows nothing about the
 * server switch; the master switch is enforced separately by the
 * [AutomationGate] wrapped around the commands).
 *
 * Only the user, in-app, can change the toggles (FR-763): there is
 * no MCP path to them — the registry exposes no settings tool, and
 * this class takes the flows as constructor arguments, so no remote
 * caller can reach the setters. The check runs on the phone, never
 * on the relay (FR-767).
 */
class SettingsPermissionGate(
    private val downloads: Flow<Boolean>,
    private val queue: Flow<Boolean>,
    private val browser: Flow<Boolean>,
) : PermissionGate {

    override suspend fun require(category: McpPermissionCategory) {
        val allowed = when (category) {
            McpPermissionCategory.DOWNLOADS -> downloads.first()
            McpPermissionCategory.QUEUE -> queue.first()
            McpPermissionCategory.BROWSER -> browser.first()
        }
        if (!allowed) {
            throw PermissionDeniedException(
                category,
                "The ${category.displayName} permission is OFF — turn it on in Settings → AI access.",
            )
        }
    }

    private val McpPermissionCategory.displayName: String
        get() = when (this) {
            McpPermissionCategory.DOWNLOADS -> "Downloads"
            McpPermissionCategory.QUEUE -> "Queue"
            McpPermissionCategory.BROWSER -> "Browser"
        }
}

package com.dreamsofts.neodm.neo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.dreamsofts.neodm.data.AuditLogDao
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.data.PairedDeviceEntity
import com.dreamsofts.neodm.mcp.McpServer
import com.dreamsofts.neodm.mcp.PairingManager
import com.neodm.ui.model.AiActivity
import com.neodm.ui.model.AiPermCategory
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.PairedDeviceInfo
import com.neodm.ui.model.PairingOfferInfo
import com.neodm.ui.model.autoOffMinutesFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * AI-control sync: the single entry point that connects the v2 UI
 * ([NeoState] + AiScreen) to the real MCP/pairing backend.
 *
 * Coordinator wiring (in MainActivity, where McpServer, PairingManager,
 * EngineSettings and AuditLogDao already exist as injected fields):
 * ```kotlin
 * AiSync.collectAiState(
 *     scope = lifecycleScope, settings = engineSettings,
 *     server = mcpServer, pairingManager = pairingManager,
 *     auditLogDao = auditLogDao, state = neoState,
 * )
 * neoState.onAiToggle = { enabled ->
 *     lifecycleScope.launch { AiSync.setAiEnabled(engineSettings, mcpServer, enabled, neoState) }
 * }
 * neoState.onAiAutoOffChange = { label ->
 *     lifecycleScope.launch { AiSync.setAutoOff(engineSettings, label, neoState) }
 * }
 * neoState.onAiPermChange = { category, enabled ->
 *     lifecycleScope.launch { AiSync.setAiPerm(engineSettings, category, enabled) }
 * }
 * neoState.onGeneratePairing = {
 *     lifecycleScope.launch { AiSync.generatePairing(pairingManager, neoState) }
 * }
 * neoState.onDisconnectDevice = { id ->
 *     lifecycleScope.launch { pairingManager.disconnect(id) }
 * }
 * neoState.onOpenExtractor = { url ->
 *     navController.navigate(NeoDMDestination.Extractor.createRoute(url))
 * }
 * ```
 * Screen-off auto-off ("Screen off" choice): register the receiver
 * once in MainActivity with [registerScreenOffReceiver] and unregister
 * it in onDestroy. McpServer.onScreenOff() itself is the real stop;
 * this file only owns the receiver that calls it.
 */
object AiSync {

    /**
     * The real tool list shown in AiScreen's "WHAT AI CAN DO": the 7
     * baseline tools from McpToolRegistry plus the 4 browser tools
     * from BrowserTools.TOOL_NAMES. Static names only — the registry
     * itself is the authority at call time.
     */
    val AI_TOOL_NAMES: List<String> = listOf(
        "list_downloads", "add_download",
        "pause_downloads", "resume_downloads",
        "remove_downloads", "start_queue",
        "stop_queue",
        "browser_open", "browser_navigate",
        "browser_extract_links", "browser_extract_media",
    )

    /**
     * Collects every real AI source into [NeoState]. Call once from the
     * coordinator. All writes happen on [scope] (main-safe: NeoState
     * fields are Compose state, written from the main thread when
     * [scope] is lifecycleScope).
     */
    fun collectAiState(
        scope: CoroutineScope,
        settings: EngineSettings,
        server: McpServer,
        pairingManager: PairingManager,
        auditLogDao: AuditLogDao,
        state: NeoState,
    ) {
        scope.launch {
            settings.mcpEnabled.collect { enabled ->
                state.aiEnabled = enabled
            }
        }
        scope.launch {
            settings.mcpAutoOffMinutes.collect { minutes ->
                state.aiAutoOffMinutes = minutes
                if (!state.aiAutoOffScreenOff) {
                    state.aiAutoOff = autoOffLabel(minutes)
                }
            }
        }
        scope.launch {
            settings.aiPermDownloads.collect { state.aiPermDownloads = it }
        }
        scope.launch {
            settings.aiPermQueue.collect { state.aiPermQueue = it }
        }
        scope.launch {
            settings.aiPermBrowser.collect { state.aiPermBrowser = it }
        }
        scope.launch {
            settings.searchEngine.collect { state.searchEngineId = it }
        }
        scope.launch {
            server.status.collect { status ->
                state.pairingEndpoint = status.url
                state.pairingServerRunning = status.state == com.dreamsofts.neodm.mcp.McpServerState.RUNNING
                state.pairingStatusNote = status.reason
            }
        }
        scope.launch {
            pairingManager.pendingOffer.collect { offer ->
                state.pairingOffer = offer?.let {
                    PairingOfferInfo(link = it.link, key = it.key, expiresAtMs = it.expiresAtMs)
                }
            }
        }
        scope.launch {
            pairingManager.observeDevices().collect { devices ->
                state.pairedDevices.clear()
                state.pairedDevices.addAll(devices.map { it.toInfo() })
            }
        }
        scope.launch {
            auditLogDao.observeRecent(20).collect { rows ->
                state.recentActivity.clear()
                state.recentActivity.addAll(
                    rows.map {
                        AiActivity(
                            tool = it.tool,
                            callerId = it.callerId,
                            outcome = it.outcome,
                            atMs = it.ts,
                        )
                    },
                )
            }
        }
    }

    /**
     * The AI toggle: writes the real master switch first, then starts
     * or stops the real server. McpServer.start() itself refuses to
     * bind when mcpEnabled is OFF, so the setting write must come
     * first. Called from [NeoState.onAiToggle].
     */
    suspend fun setAiEnabled(
        settings: EngineSettings,
        server: McpServer,
        enabled: Boolean,
        state: NeoState,
    ) {
        settings.setMcpEnabled(enabled)
        if (enabled) server.start() else server.stop("turned off in AI control")
        state.aiEnabled = enabled
    }

    /**
     * Auto-off choice. "30 min" writes 30; "Never" writes 480 (the
     * setting's maximum — there is no true "never" value, see
     * [autoOffMinutesFor]); "Screen off" keeps the minutes and relies
     * on the screen-off receiver from [registerScreenOffReceiver].
     */
    suspend fun setAutoOff(settings: EngineSettings, label: String, state: NeoState) {
        if (label != "Screen off") {
            settings.setMcpAutoOffMinutes(autoOffMinutesFor(label))
        }
        state.aiAutoOff = label
        state.aiAutoOffMinutes = autoOffMinutesFor(label)
        state.aiAutoOffScreenOff = label == "Screen off"
    }

    /** Writes one AI permission category (EngineSettings aiPerm*). */
    suspend fun setAiPerm(settings: EngineSettings, category: AiPermCategory, enabled: Boolean) {
        when (category) {
            AiPermCategory.Downloads -> settings.setAiPermDownloads(enabled)
            AiPermCategory.Queue -> settings.setAiPermQueue(enabled)
            AiPermCategory.Browser -> settings.setAiPermBrowser(enabled)
        }
    }

    /**
     * Generates a real pairing offer from the live server URL
     * (PairingManager.startPairing). No-op with a toast when the
     * server is down — a key to nowhere is never shown.
     */
    suspend fun generatePairing(pairingManager: PairingManager, state: NeoState) {
        val endpoint = state.pairingEndpoint
        if (endpoint.isNullOrBlank()) {
            state.toast("Server is off — turn on AI control first")
            return
        }
        pairingManager.startPairing(endpoint)
    }

    /**
     * Screen-off receiver: the app's receiver that calls
     * McpServer.onScreenOff() (FR-724). The coordinator registers the
     * returned receiver once and unregisters it in onDestroy.
     */
    fun registerScreenOffReceiver(context: Context, server: McpServer): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) server.onScreenOff()
            }
        }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        return receiver
    }

    /** Label for a stored minutes value. Arbitrary values (5–480) show as "N min". */
    fun autoOffLabel(minutes: Int): String = when (minutes) {
        30 -> "30 min"
        480 -> "Never"
        else -> "$minutes min"
    }

    /** Relative time for audit rows ("just now", "2 min", "1 h", "3 d"). */
    fun relativeTime(atMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        val diffMs = (nowMs - atMs).coerceAtLeast(0)
        val minutes = diffMs / 60_000
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min"
            minutes < 60 * 24 -> "${minutes / 60} h"
            else -> "${minutes / (60 * 24)} d"
        }
    }

    private fun PairedDeviceEntity.toInfo(): PairedDeviceInfo =
        PairedDeviceInfo(id = id, displayName = displayName, transport = transport)
}

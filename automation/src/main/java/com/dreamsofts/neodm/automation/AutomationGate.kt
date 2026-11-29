package com.dreamsofts.neodm.automation

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow

/**
 * Thrown when an external caller reaches the tool layer while the
 * automation gate is OFF.
 */
class AutomationGateClosedException :
    IllegalStateException("automation gate is OFF — enable MCP in Settings to let an AI use downloads")

/**
 * Phase 7.1 (FR-704, D7-13, SC-7.1): the automation gate.
 *
 * A [DownloadCommands] decorator for the EXTERNAL path only — the MCP
 * registry (Chunk 6) wraps its commands in this gate; the UI calls
 * [DownloadCommands] directly and is never gated (UI calls are local
 * and always allowed). The gate reads the same `mcp_enabled` master
 * switch as the server (one switch, not two): OFF by default, and
 * with it OFF every external route into the layer is closed. The
 * switch is read on every call — no caching — so flipping it OFF
 * mid-session stops the next tool call at once.
 *
 * The switch arrives as a plain `Flow<Boolean>` (not the whole
 * settings object): `:automation` owns no settings access (contracts
 * §8.3), and the flow keeps the gate unit-testable without DataStore.
 * The `:mcp` module wires `EngineSettings.mcpEnabled` here.
 */
class AutomationGate(
    private val mcpEnabled: Flow<Boolean>,
    private val commands: DownloadCommands,
) : DownloadCommands {

    private suspend fun requireOpen() {
        if (!mcpEnabled.first()) throw AutomationGateClosedException()
    }

    override fun list(): Flow<List<DownloadSummary>> = flow {
        requireOpen()
        emitAll(commands.list())
    }

    override fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
    ): Flow<List<DownloadEntity>> = flow {
        requireOpen()
        emitAll(commands.observeBranch(statuses, sort, groupByQueue))
    }

    override suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride?,
        ftpCredentialRef: CredentialRef?,
    ): ProbeResult {
        requireOpen()
        return commands.probe(url, proxyOverride, ftpCredentialRef)
    }

    override suspend fun add(request: EnqueueRequest): Long {
        requireOpen()
        return commands.add(request)
    }

    override suspend fun pause(id: Long) {
        requireOpen()
        commands.pause(id)
    }

    override suspend fun resume(id: Long) {
        requireOpen()
        commands.resume(id)
    }

    override suspend fun remove(id: Long, deleteFiles: Boolean) {
        requireOpen()
        commands.remove(id, deleteFiles)
    }

    override suspend fun startQueue(queueId: Long?) {
        requireOpen()
        commands.startQueue(queueId)
    }

    override suspend fun stopQueue(queueId: Long?) {
        requireOpen()
        commands.stopQueue(queueId)
    }
}

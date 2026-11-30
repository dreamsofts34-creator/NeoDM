package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PairedDeviceDao
import com.dreamsofts.neodm.data.PairedDeviceEntity
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Shared fakes for the `:mcp` tests (T053/T054). Each file is
 * self-contained; the fakes live here so both test classes use the
 * same recording commands/gate/audit shapes.
 */
class FakeMcpCommands(
    summaries: List<DownloadSummary> = emptyList(),
) : DownloadCommands {
    val summariesFlow = MutableStateFlow(summaries)
    val added = mutableListOf<EnqueueRequest>()
    val paused = mutableListOf<Long>()
    val resumed = mutableListOf<Long>()
    val removed = mutableListOf<Pair<Long, Boolean>>()
    val startedQueues = mutableListOf<Long?>()
    val stoppedQueues = mutableListOf<Long?>()

    override fun list(): Flow<List<DownloadSummary>> = summariesFlow

    override fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
    ): Flow<List<DownloadEntity>> = emptyFlow()

    override suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride?,
        ftpCredentialRef: CredentialRef?,
    ): ProbeResult = ProbeResult(
        finalUrl = url,
        redirectTrail = emptyList(),
        totalBytes = 1024,
        rangeSupported = true,
        etag = null,
        etagWeak = null,
        lastModified = null,
        fileName = "file.bin",
        mimeType = "application/octet-stream",
        isTrap = false,
        failureReason = null,
    )

    override suspend fun add(request: EnqueueRequest): Long {
        added += request
        return 1L
    }

    override suspend fun pause(id: Long) {
        paused += id
    }

    override suspend fun resume(id: Long) {
        resumed += id
    }

    override suspend fun remove(id: Long, deleteFiles: Boolean) {
        removed += id to deleteFiles
    }

    override suspend fun startQueue(queueId: Long?) {
        startedQueues += queueId
    }

    override suspend fun stopQueue(queueId: Long?) {
        stoppedQueues += queueId
    }
}

class FakePermissionGate(
    var allowed: Boolean = true,
) : PermissionGate {
    val checked = mutableListOf<McpPermissionCategory>()

    override suspend fun require(category: McpPermissionCategory) {
        checked += category
        if (!allowed) {
            throw PermissionDeniedException(category, "permission denied: $category is OFF")
        }
    }
}

class RecordingAuditLogger : AuditLogger {
    val entries = mutableListOf<AuditEntry>()

    override fun log(entry: AuditEntry) {
        entries += entry
    }
}

class FakeMdnsAdvertiser : MdnsAdvertiser {
    data class Registration(val serviceType: String, val serviceName: String, val port: Int)

    val started = mutableListOf<Registration>()
    var stopped = false

    override fun start(serviceType: String, serviceName: String, port: Int) {
        started += Registration(serviceType, serviceName, port)
    }

    override fun stop() {
        stopped = true
    }
}

class FakeSnapshotProvider(
    var snapshot: NetworkSnapshot,
) : NetworkSnapshotProvider {
    override fun current(): NetworkSnapshot = snapshot
}

class FakeLocalNetworkAccess(
    var allowed: Boolean = true,
) : LocalNetworkAccess {
    override fun isAllowed(): Boolean = allowed
}

/** In-memory [PairedDeviceDao] for the `:mcp` tests (shared by [PairingTest] and [McpServerTest]). */
class FakePairedDeviceDao : PairedDeviceDao {
    private val rows = LinkedHashMap<String, PairedDeviceEntity>()
    private val flow = MutableStateFlow<List<PairedDeviceEntity>>(emptyList())

    private fun emit() {
        flow.value = rows.values.sortedBy { it.createdAt }
    }

    override suspend fun get(id: String): PairedDeviceEntity? = rows[id]

    override suspend fun getAll(): List<PairedDeviceEntity> =
        rows.values.sortedBy { it.createdAt }

    override fun observeAll(): Flow<List<PairedDeviceEntity>> = flow

    override suspend fun upsert(entity: PairedDeviceEntity) {
        rows[entity.id] = entity
        emit()
    }

    override suspend fun delete(id: String) {
        rows.remove(id)
        emit()
    }

    override suspend fun revokeAll() {
        rows.clear()
        emit()
    }
}

/** A live summary (rate 512 B/s) for the total-speed legs. */
fun runningSummary(
    id: Long = 1L,
    bytesPerSecond: Long = 512L,
) = DownloadSummary(
    id = id,
    fileName = "a.bin",
    status = DownloadStatus.RUNNING,
    downloadedBytes = 10L,
    totalBytes = 100L,
    bytesPerSecond = bytesPerSecond,
)

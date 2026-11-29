package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.engine.DownloadStateMachine
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Phase 2.8 (T071/T072, US-8.1, FR-802): the remaining-bytes figure
 * the UIDT job reports via `setEstimatedNetworkBytes`. It is the sum
 * of (total − downloaded) over non-terminal downloads — the bytes the
 * one job will still transfer. It is only known after a probe: before
 * any total is known the flow emits 0 and the host schedules the job
 * without an estimate.
 *
 * The engine cannot report the probe result through [com.dreamsofts.neodm.engine.ExecutionHost]
 * (the interface is unchanged by design — plan.md), so the host
 * observes the same Room rows the engine writes. No engine dependency,
 * so no Hilt cycle (engine → optional host → totals → repository).
 */
interface DownloadTotalsSource {
    /** Remaining bytes across non-terminal downloads; 0 when nothing is known yet. Emits on every Room change. */
    fun observeRemainingBytes(): Flow<Long>
}

/** Production [DownloadTotalsSource] over the Room repository. */
class RoomDownloadTotalsSource @Inject constructor(
    private val repository: DownloadRepository,
) : DownloadTotalsSource {
    override fun observeRemainingBytes(): Flow<Long> =
        repository.observeAll().map { rows ->
            rows.filter { !DownloadStateMachine.isTerminal(it.status) }
                .sumOf { row ->
                    val total = row.totalBytes ?: return@sumOf 0L
                    (total - row.downloadedBytes).coerceAtLeast(0L)
                }
        }
}

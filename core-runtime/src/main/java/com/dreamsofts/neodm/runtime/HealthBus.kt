package com.dreamsofts.neodm.runtime

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Module health (contracts/health.md, FR-039). */
enum class Health {
    OK,
    DEGRADED,
    FAILED,
}

data class HealthReport(
    val moduleId: String,
    val health: Health,
    val reason: String?,
    /** Epoch ms. */
    val reportedAt: Long,
)

/**
 * Health channel (contracts/health.md). Reporting never throws; a report
 * for an unknown module id is ignored and logged (an unregistered module
 * reporting health is a bug — the descriptor must be registered at app
 * start first).
 */
interface HealthBus {
    fun report(report: HealthReport)
    fun observe(): StateFlow<Map<String, HealthReport>>
    fun observe(moduleId: String): StateFlow<HealthReport?>
}

class DefaultHealthBus(
    private val registry: ModuleRegistry,
    /** Injected so unit tests never touch `android.util.Log` (a stub on the JVM). */
    private val onLog: (String) -> Unit = {},
    private val now: () -> Long = { System.currentTimeMillis() },
) : HealthBus {
    private val reports = MutableStateFlow<Map<String, HealthReport>>(emptyMap())
    private val perModule = ConcurrentHashMap<String, MutableStateFlow<HealthReport?>>()

    override fun report(report: HealthReport) {
        try {
            if (registry.get(report.moduleId) == null) {
                onLog("HealthBus: ignoring report for unregistered module '${report.moduleId}'")
                return
            }
            val stamped = report.copy(reportedAt = now())
            reports.value = reports.value + (stamped.moduleId to stamped)
            perModule.getOrPut(stamped.moduleId) { MutableStateFlow(null) }.value = stamped
        } catch (_: Exception) {
            // Reporting health never throws.
        }
    }

    override fun observe(): StateFlow<Map<String, HealthReport>> = reports.asStateFlow()

    override fun observe(moduleId: String): StateFlow<HealthReport?> =
        perModule.getOrPut(moduleId) { MutableStateFlow(reports.value[moduleId]) }
            .asStateFlow()
}

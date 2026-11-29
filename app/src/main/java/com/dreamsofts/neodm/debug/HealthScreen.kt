package com.dreamsofts.neodm.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceProfileProvider
import com.dreamsofts.neodm.runtime.Health
import com.dreamsofts.neodm.runtime.HealthBus
import com.dreamsofts.neodm.runtime.HealthReport
import com.dreamsofts.neodm.runtime.ModuleDescriptor
import com.dreamsofts.neodm.runtime.ModuleRegistry

/**
 * One row of the debug Health screen: a registered module, its latest
 * reported health (null = no report yet), and the reason when unhealthy.
 */
data class HealthRow(
    val moduleId: String,
    val health: Health?,
    val reason: String?,
)

/**
 * Pure mapper for the Health screen (unit-tested in HealthScreenTest):
 * one row per registered module, in registry order, carrying the latest
 * report for that module. A module with no report yet shows no health
 * rather than a guessed one.
 */
fun buildHealthRows(
    descriptors: List<ModuleDescriptor>,
    reports: Map<String, HealthReport>,
): List<HealthRow> =
    descriptors.map { descriptor ->
        val report = reports[descriptor.id]
        HealthRow(descriptor.id, report?.health, report?.reason)
    }

/**
 * Debug Health screen (T054, FR-042).
 *
 * Reads [HealthBus.observe()] and shows each registered module + health
 * + reason, plus the device tier. The only consumer of the bus in Phase 1
 * besides the engine itself. Uses the existing NeoDMTheme + tokens; no
 * new UI library.
 */
@Composable
fun HealthScreen(
    healthBus: HealthBus,
    moduleRegistry: ModuleRegistry,
    deviceProfileProvider: DeviceProfileProvider,
    modifier: Modifier = Modifier,
) {
    val reports by healthBus.observe().collectAsState()
    val profile by deviceProfileProvider.current().collectAsState()
    val rows = remember(reports, moduleRegistry) {
        buildHealthRows(moduleRegistry.all(), reports)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Health",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "Engine health, observed only — no repair in Phase 1.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        DeviceTierCard(profile)

        if (rows.isEmpty()) {
            Text(
                text = "No modules registered.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            rows.forEach { row -> HealthRowCard(row) }
        }
    }
}

@Composable
private fun DeviceTierCard(profile: DeviceProfile) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Device tier",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = profile.tier.name,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Checkpoint every ${profile.checkpointIntervalMs} ms",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HealthRowCard(row: HealthRow) {
    val healthColor = when (row.health) {
        Health.OK -> MaterialTheme.colorScheme.secondary
        Health.DEGRADED -> MaterialTheme.colorScheme.primary
        Health.FAILED -> MaterialTheme.colorScheme.error
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = row.moduleId,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = row.health?.name ?: "NO REPORT",
                    style = MaterialTheme.typography.labelLarge,
                    color = healthColor,
                )
            }
            row.reason?.let { reason ->
                Text(
                    text = reason,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

package com.dreamsofts.neodm.debug

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.data.HealLogDao
import com.dreamsofts.neodm.data.HealLogEntity
import com.dreamsofts.neodm.runtime.DiagnosticsExport
import com.dreamsofts.neodm.runtime.HealLogExportEntry
import com.dreamsofts.neodm.runtime.HealthBus
import com.dreamsofts.neodm.runtime.HonestLimits
import com.dreamsofts.neodm.runtime.SafeMode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Self-heal activity screen (Phase 2.12, T094, FR-1209/FR-1210/FR-1211,
 * SC-12.5).
 *
 * Lives in the existing `debug` package (the task text's `ui/debug/`
 * path would have created a second debug package). Shows, newest
 * first, every HealLog entry (the ring buffer keeps the newest 500);
 * surfaces corrupt-DB rebuilds from the Doctor's `DB_REBUILD` entries;
 * offers a redacted diagnostics export (a zip in app-private storage —
 * no cloud upload, the user chooses what to do with it); and states
 * plainly what self-heal cannot fix ([HonestLimits.TEXT]). Uses the
 * existing NeoDMTheme + tokens; no new UI library. Debug-only: the
 * screen is reached from the debug bottom nav, never from a user
 * surface (Phase 3 owns the user-facing surfacing).
 */
@Composable
fun SelfHealActivityScreen(
    healLogDao: HealLogDao,
    safeMode: SafeMode,
    healthBus: HealthBus,
    modifier: Modifier = Modifier,
) {
    val entries by healLogDao.observeRecent(100).collectAsState(initial = emptyList())
    val reports by healthBus.observe().collectAsState()
    var safeModeOn by remember { mutableStateOf(safeMode.isSafeMode()) }
    var exportStatus by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }

    val rebuilds = remember(entries) {
        // The Doctor logs a successful rebuild as
        // `DB_REBUILD / REBUILD_FROM_SNAPSHOT / "RECOVERED: N restored"`.
        entries.filter { it.event == "DB_REBUILD" && (it.outcome ?: "").startsWith("RECOVERED") }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Self-heal activity",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "Every healing step the app took, newest first.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (safeModeOn) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Safe Mode is on",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        text = "The app crashed repeatedly, so only safe modules are running. " +
                            "It turns off after 10 clean minutes.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Button(
                        onClick = {
                            safeMode.exitByUser()
                            safeModeOn = safeMode.isSafeMode()
                        },
                    ) {
                        Text(text = "Exit Safe Mode")
                    }
                }
            }
        }

        rebuilds.forEach { rebuild ->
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
                        text = "Database rebuilt from journal snapshot",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = dateFormat.format(Date(rebuild.ts)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    rebuild.outcome?.let { outcome ->
                        Text(
                            text = outcome,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Diagnostics export",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "A redacted zip of the heal log and module health, saved to " +
                        "app-private storage. No cloud upload.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        scope.launch {
                            val file = withContext(Dispatchers.IO) {
                                val recent = healLogDao.recent(100)
                                val moduleLines = reports.entries.sortedBy { it.key }.map { (id, report) ->
                                    "$id: ${report.health}" +
                                        (report.reason?.let { " ($it)" } ?: "")
                                }
                                val appInfo = "NeoDM (debug), Android API ${Build.VERSION.SDK_INT}"
                                DiagnosticsExport.export(
                                    outputFile = File(
                                        context.filesDir,
                                        "neodm-diagnostics-${System.currentTimeMillis()}.zip",
                                    ),
                                    healEntries = recent.map { entry ->
                                        HealLogExportEntry(
                                            ts = entry.ts,
                                            module = entry.module,
                                            event = entry.event,
                                            action = entry.action,
                                            outcome = entry.outcome,
                                        )
                                    },
                                    moduleLines = moduleLines,
                                    appInfo = appInfo,
                                )
                            }
                            exportStatus = "Saved to ${file.absolutePath}"
                        }
                    },
                ) {
                    Text(text = "Export diagnostics")
                }
                exportStatus?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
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
                Text(
                    text = "What self-heal cannot fix",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = HonestLimits.TEXT,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (entries.isEmpty()) {
            Text(
                text = "No self-heal activity yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            entries.forEach { entry -> HealLogRowCard(entry, dateFormat) }
        }
    }
}

/**
 * CI-fix-31 (UI-6): the event + module line of a heal-entry card.
 * A [Row] with `weight(1f)` on the event did the opposite of what
 * was intended — the event took its full intrinsic width and the
 * module was squeezed to ~18px ("MODULE_STARTfeature-extrac/tor",
 * run 5). A [SubcomposeLayout] measures the module first, so it
 * always keeps its intrinsic width; the event takes the remainder
 * and ellipsizes. The module is capped at 80% of the row so a very
 * long module name can never push the event off the row entirely.
 */
@Composable
private fun EventModuleRow(entry: HealLogEntity) {
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val spacing = 12.dp.roundToPx()
        val maxWidth = constraints.maxWidth
        val moduleCap = (maxWidth * 0.8f).toInt()
        val modulePlaceable = subcompose("module") {
            Text(
                text = entry.module,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // One line, never wrapped mid-word — a module name
                // longer than the space left ellipsizes instead.
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
        }.first().measure(Constraints(maxWidth = moduleCap))
        val moduleWidth = modulePlaceable.width
        val eventWidth = (maxWidth - moduleWidth - spacing).coerceAtLeast(0)
        val eventPlaceable = subcompose("event") {
            Text(
                text = entry.event,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }.first().measure(Constraints(maxWidth = eventWidth))
        val height = maxOf(modulePlaceable.height, eventPlaceable.height)
        layout(maxWidth, height) {
            eventPlaceable.placeRelative(0, (height - eventPlaceable.height) / 2)
            modulePlaceable.placeRelative(maxWidth - moduleWidth, (height - modulePlaceable.height) / 2)
        }
    }
}

@Composable
private fun HealLogRowCard(entry: HealLogEntity, dateFormat: SimpleDateFormat) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            EventModuleRow(entry)
            Text(
                text = dateFormat.format(Date(entry.ts)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val detail = listOfNotNull(entry.action, entry.outcome).joinToString(" — ")
            if (detail.isNotEmpty()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

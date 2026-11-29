package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.downloads.SchedulerEngine
import com.dreamsofts.neodm.downloads.SchedulerEngine.QueueSchedule
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/**
 * Scheduler screen (Phase 3.5, FR-3.5-01–08, contracts §5).
 *
 * One card per queue: window start/stop, once/daily, ticked days, and
 * the data-cap row (N MB / H hours, default OFF, suggestion 200/5).
 * State is hoisted: the screen takes the schedules and reports edits
 * through [onSave]; the ViewModel (lane A T010) owns persistence.
 *
 * Copy rule: the screen promises a window, never an exact minute
 * (`R.string.scheduler_honest_copy`, contracts §5.1/§5.5).
 */
@Composable
fun SchedulerScreen(
    schedules: List<QueueSchedule>,
    onSave: (QueueSchedule) -> Unit,
    onExactAlarmGuide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text(
                text = stringResource(R.string.scheduler_honest_copy),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        items(schedules, key = { it.queueId }) { schedule ->
            SchedulerQueueCard(
                schedule = schedule,
                onSave = onSave,
                onExactAlarmGuide = onExactAlarmGuide,
            )
        }
    }
}

@Composable
private fun SchedulerQueueCard(
    schedule: QueueSchedule,
    onSave: (QueueSchedule) -> Unit,
    onExactAlarmGuide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var startText by remember(schedule.queueId) {
        mutableStateOf(minutesToText(schedule.scheduleStartMinutes ?: 2 * 60))
    }
    var stopText by remember(schedule.queueId) {
        mutableStateOf(minutesToText(schedule.scheduleStopMinutes ?: 6 * 60))
    }
    var capMbText by remember(schedule.queueId) {
        mutableStateOf(
            schedule.capBytes?.let { (it / (1024 * 1024)).toString() }
                ?: SchedulerEngine.SUGGESTED_CAP_MB.toString(),
        )
    }
    var capHoursText by remember(schedule.queueId) {
        mutableStateOf(
            schedule.capHours?.toString() ?: SchedulerEngine.SUGGESTED_CAP_HOURS.toString(),
        )
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = schedule.queueName.ifEmpty { "Queue ${schedule.queueId}" },
                    style = MaterialTheme.typography.titleMedium,
                )
                Switch(
                    checked = schedule.scheduleEnabled,
                    onCheckedChange = { onSave(schedule.copy(scheduleEnabled = it)) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(R.string.scheduler_schedule_desc, schedule.queueName)
                    },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = startText,
                    onValueChange = { value ->
                        startText = value
                        parseMinutes(value)?.let {
                            onSave(schedule.copy(scheduleStartMinutes = it))
                        }
                    },
                    label = { Text(stringResource(R.string.scheduler_start_label)) },
                    placeholder = { Text("02:00") },
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = context.getString(R.string.scheduler_start_desc)
                    },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = stopText,
                    onValueChange = { value ->
                        stopText = value
                        parseMinutes(value)?.let {
                            onSave(schedule.copy(scheduleStopMinutes = it))
                        }
                    },
                    label = { Text(stringResource(R.string.scheduler_stop_label)) },
                    placeholder = { Text("06:00") },
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = context.getString(R.string.scheduler_stop_desc)
                    },
                    singleLine = true,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DayChip("Mon", SchedulerEngine.MON, schedule, onSave)
                DayChip("Tue", SchedulerEngine.TUE, schedule, onSave)
                DayChip("Wed", SchedulerEngine.WED, schedule, onSave)
                DayChip("Thu", SchedulerEngine.THU, schedule, onSave)
                DayChip("Fri", SchedulerEngine.FRI, schedule, onSave)
                DayChip("Sat", SchedulerEngine.SAT, schedule, onSave)
                DayChip("Sun", SchedulerEngine.SUN, schedule, onSave)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = stringResource(R.string.scheduler_data_cap), style = MaterialTheme.typography.titleMedium)
                Switch(
                    checked = schedule.capEnabled,
                    onCheckedChange = { enabled ->
                        onSave(
                            schedule.copy(
                                capEnabled = enabled,
                                capBytes = if (enabled) {
                                    capMbText.toLongOrNull()
                                        ?.times(1024 * 1024)
                                        ?: SchedulerEngine.SUGGESTED_CAP_MB * 1024 * 1024
                                } else {
                                    schedule.capBytes
                                },
                                capHours = if (enabled) {
                                    capHoursText.toLongOrNull()
                                        ?: SchedulerEngine.SUGGESTED_CAP_HOURS
                                } else {
                                    schedule.capHours
                                },
                            ),
                        )
                    },
                    modifier = Modifier.semantics { contentDescription = context.getString(R.string.scheduler_data_cap) },
                )
            }
            if (schedule.capEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = capMbText,
                        onValueChange = { value ->
                            capMbText = value
                            value.toLongOrNull()?.let {
                                onSave(schedule.copy(capBytes = it * 1024 * 1024))
                            }
                        },
                        label = { Text(stringResource(R.string.scheduler_mb_label)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = capHoursText,
                        onValueChange = { value ->
                            capHoursText = value
                            value.toLongOrNull()?.let {
                                onSave(schedule.copy(capHours = it))
                            }
                        },
                        label = { Text(stringResource(R.string.scheduler_hours_label)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun DayChip(
    label: String,
    bit: Int,
    schedule: QueueSchedule,
    onSave: (QueueSchedule) -> Unit,
) {
    val context = LocalContext.current
    val days = schedule.scheduleDays ?: SchedulerEngine.ALL_DAYS
    val selected = days and bit != 0
    val dayDesc = context.getString(R.string.scheduler_day_desc, label)
    FilterChip(
        selected = selected,
        onClick = {
            val next = if (selected) days and bit.inv() else days or bit
            onSave(schedule.copy(scheduleDays = next))
        },
        label = { Text(label) },
        modifier = Modifier.semantics { contentDescription = dayDesc },
    )
}

/** "02:00" → 120; null when the text is not HH:mm. */
private fun parseMinutes(text: String): Int? {
    val parts = text.split(":")
    if (parts.size != 2) return null
    val hour = parts[0].toIntOrNull() ?: return null
    val minute = parts[1].toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour * 60 + minute
}

private fun minutesToText(minutes: Int): String =
    "%02d:%02d".format(minutes / 60, minutes % 60)

package com.dreamsofts.neodm.downloads.ui

import android.os.Build
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.downloads.OemBatteryGuide
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/**
 * Settings → "Help: downloads stop" (Phase 3.9, FR-3.9-04/05,
 * contracts §9.4, T068).
 *
 * The OEM-wise battery guide for this device, a row that opens the
 * system battery-optimization screen (an intent — the exemption is
 * never requested directly), and the honest limit next to it.
 */
@Composable
fun HelpScreen(
    onOpenBatterySettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val steps = OemBatteryGuide.stepsFor(Build.MANUFACTURER ?: "unknown")
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.help_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = stringResource(R.string.help_honest_limit),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        steps.forEachIndexed { index, step ->
            Text(
                text = stringResource(R.string.help_step_n, index + 1, step),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        Button(
            onClick = onOpenBatterySettings,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = context.getString(R.string.help_open_battery)
            },
        ) { Text(stringResource(R.string.help_open_battery)) }
    }
}

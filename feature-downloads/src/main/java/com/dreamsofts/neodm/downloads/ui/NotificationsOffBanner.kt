package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.downloads.R

/**
 * Phase 3.3.2 "notifications off" banner (T030, FR-3.3-07, contracts §3.2).
 *
 * One light banner + a settings link, shown when the notification
 * permission is denied. The banner never blocks a download — it only
 * tells the user the shade is silent. The permission state is passed in
 * (the list screen reads it from `NotificationManagerCompat`); this
 * composable owns no permission logic.
 *
 * Wiring: the call site is the downloads list screen
 * (`DownloadsListScreen.kt`, `showOffBanner` branch) — it renders
 * this banner above the list when notifications are off.
 */
@Composable
fun NotificationsOffBanner(
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.notifications_off),
                fontSize = 14.5.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onOpenSettings) {
                Text(text = stringResource(R.string.notifications_off_open_settings))
            }
        }
    }
}

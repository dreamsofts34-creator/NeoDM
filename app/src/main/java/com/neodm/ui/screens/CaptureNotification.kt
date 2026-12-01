package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.theme.Neo

/**
 * The capture notification (spec 016, §6 — the 1DM journey): when the
 * sniffer catches media on the current page, a notification appears
 * at the TOP-RIGHT corner of the browser screen — the same place 1DM
 * shows it ("show a notification at the right corner of screen").
 * A tap opens the media picker (the panel's Download opens the
 * download editor); the X dismisses it until new media is observed.
 * The "Download media" floating button over the page is gone — this
 * is the one entry.
 */
@Composable
fun CaptureNotification(
    label: String,
    count: Int,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.shadow(8.dp, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp))
            .background(Neo.colors.pri).clickable(onClick = onClick)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ico(NeoIcon.Down, size = 18.dp, tint = Color.White)
        Text(
            label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp),
        )
        if (count > 1) {
            Text(
                "$count", color = Neo.colors.pri, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 8.dp).clip(CircleShape).background(Color.White)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
        Box(
            Modifier.padding(start = 8.dp).size(24.dp).clip(CircleShape)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            Ico(NeoIcon.Close, size = 14.dp, tint = Color.White)
        }
    }
}

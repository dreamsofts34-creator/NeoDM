package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

/**
 * The global site-permissions list (spec 021 B-05): every site with
 * a stored permission decision, its grants, and a per-site Reset.
 * Tapping a permission cycles Ask → Allow → Block (the same cycle as
 * the site-info sheet); Reset puts the site back to Ask, so it
 * leaves the list. The list is the host's stored grants — a site
 * that was never asked does not appear.
 */
@Composable
fun SitePermissionsScreen(state: NeoState) {
    val c = Neo.colors
    val sites = state.sitesWithDecisions()
    Column(
        Modifier.fillMaxSize().background(c.bg)
            .statusBarsPadding().navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(c.pri),
                    contentAlignment = Alignment.Center,
                ) { Ico(NeoIcon.Shield, tint = Color.White, description = "Site permissions") }
                Text(
                    "Site permissions",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (sites.isNotEmpty()) {
                    TextButton(onClick = { state.resetAllSitePermissions() }) {
                        Text("Reset all", color = c.pri, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.size(4.dp))
                }
                IconBtn(NeoIcon.Close, "Close Site permissions", onClick = { state.sitePermissionsOpen = false })
            }
        }
        Spacer(Modifier.height(16.dp))
        if (sites.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Ico(NeoIcon.Shield, size = 48.dp, tint = c.mute, description = null)
                Text(
                    "No site permissions yet",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    "Sites you allow or block will show up here.",
                    fontSize = 14.sp,
                    color = c.mute,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(sites.entries.toList(), key = { it.key }) { (host, grants) ->
                    SitePermissionsCard(state, host, grants)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** One site's card: the host, its permission grants (tap to cycle), and Reset. */
@Composable
private fun SitePermissionsCard(
    state: NeoState,
    host: String,
    grants: Map<SitePermission, PermissionGrant>,
) {
    val c = Neo.colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                host, color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { state.resetSitePermissions(host) }) {
                Text("Reset", color = c.pri, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        for (permission in listOf(
            SitePermission.CAMERA to "Camera",
            SitePermission.MICROPHONE to "Microphone",
            SitePermission.LOCATION to "Location",
            SitePermission.NOTIFICATIONS to "Notifications",
        )) {
            val grant = grants[permission.first] ?: PermissionGrant.ASK
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .clickable {
                        val next = when (grant) {
                            PermissionGrant.ASK -> PermissionGrant.ALLOW
                            PermissionGrant.ALLOW -> PermissionGrant.DENY
                            PermissionGrant.DENY -> PermissionGrant.ASK
                        }
                        state.onSitePermissionChanged?.invoke(host, permission.first, next)
                    }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ico(
                    when (permission.first) {
                        SitePermission.CAMERA -> NeoIcon.Camera
                        SitePermission.MICROPHONE -> NeoIcon.Mic
                        SitePermission.LOCATION -> NeoIcon.Location
                        SitePermission.NOTIFICATIONS -> NeoIcon.Bell
                    },
                    size = 20.dp, tint = c.mute,
                )
                Text(
                    permission.second, color = c.ink, fontSize = 15.sp,
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
                Text(
                    when (grant) {
                        PermissionGrant.ALLOW -> "Allowed"
                        PermissionGrant.DENY -> "Blocked"
                        PermissionGrant.ASK -> "Ask"
                    },
                    color = when (grant) {
                        PermissionGrant.ALLOW -> c.ok
                        PermissionGrant.DENY -> c.pri
                        PermissionGrant.ASK -> c.mute
                    },
                    fontSize = 14.sp, fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

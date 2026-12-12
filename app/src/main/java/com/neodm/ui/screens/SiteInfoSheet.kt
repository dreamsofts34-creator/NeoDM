package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import com.dreamsofts.neodm.fulguris.adblock.PopupHandling
import com.dreamsofts.neodm.fulguris.adblock.PopupPolicy
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.components.NeoSwitch
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

/**
 * The site-info sheet (spec 015, §4 — Chrome's lock-icon sheet):
 * the connection (secure / not secure), the site's settings
 * (JavaScript, images, desktop site, ad block, text size, and the
 * per-site SSL-error ignore), and the site's permission grants
 * (camera, microphone, location, notifications — each cycles
 * Ask → Allow → Block).
 *
 * The settings + grants are the site's own (per-host, from
 * [com.dreamsofts.neodm.neo.BrowserPrefsStore]); changing one
 * persists it and applies it to the live tab (the host's
 * `onSiteSettingsChanged` / `onSitePermissionChanged`).
 */
@Composable
fun SiteInfoSheet(state: NeoState) {
    val c = Neo.colors
    val host = state.siteInfoHost ?: return
    val settings = state.siteInfoSettings
    val permissions = state.siteInfoPermissions
    Column(
        Modifier.fillMaxWidth().background(c.card, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
            .navigationBarsPadding().imePadding()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 18.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ico(
                if (state.siteInfoIsSecure) NeoIcon.Lock else NeoIcon.Shield,
                size = 22.dp,
                tint = if (state.siteInfoIsSecure) c.ok else c.pri,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(host, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (state.siteInfoIsSecure) "Connection is secure" else "Connection is not secure",
                    color = c.mute, fontSize = 13.sp,
                )
            }
            Text(
                "Close",
                color = c.pri, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { state.siteInfoOpen = false }.padding(8.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        // Spec 025 Batch C (§7.5): the blocked counter — how many
        // resources the engine blocked on this page (never a bare
        // "blocked": the count is the notice for subdocuments).
        val blockedCount = state.currentPageBlockedCount
        if (blockedCount > 0) {
            Text(
                "$blockedCount blocked on this page",
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.pri,
            )
            Spacer(Modifier.height(10.dp))
        }
        Text("Site settings", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.mute)
        Spacer(Modifier.height(6.dp))
        if (settings == null) {
            Text("Loading site settings…", color = c.mute, fontSize = 13.5.sp)
        } else {
            // The SiteSettings fields with rows here
            // (BrowserChrome.kt): JavaScript, third-party cookies,
            // desktop mode, text zoom, the ad-blocker exemption, the
            // pop-up exception, the per-site SSL-error ignore, the
            // WebRTC leak guard, and (B20) the video-capture
            // settings + skip-download-editor. "Block ads" is the
            // inverse of adBlockerOff (off = ads are blocked).
            SiteSettingRow(
                label = "JavaScript",
                enabled = settings.javaScriptEnabled,
                onToggle = {
                    state.onSiteSettingsChanged?.invoke(host, settings.copy(javaScriptEnabled = !settings.javaScriptEnabled))
                },
            )
            SiteSettingRow(
                label = "Third-party cookies",
                enabled = settings.thirdPartyCookies,
                onToggle = {
                    state.onSiteSettingsChanged?.invoke(host, settings.copy(thirdPartyCookies = !settings.thirdPartyCookies))
                },
            )
            SiteSettingRow(
                label = "Desktop site",
                enabled = settings.desktopMode,
                onToggle = {
                    state.onSiteSettingsChanged?.invoke(host, settings.copy(desktopMode = !settings.desktopMode))
                },
            )
            SiteSettingRow(
                label = "Block ads",
                enabled = !settings.adBlockerOff,
                onToggle = {
                    state.onSiteSettingsChanged?.invoke(host, settings.copy(adBlockerOff = !settings.adBlockerOff))
                },
            )
            // B17 (CP-BRW-3, P1-BRW-6): the row shows the RESOLVED
            // policy, not the raw boolean — after "Always allow"
            // the tri-state is ALLOW while `popupsAllowed` may
            // already be false, and the old row showed "off" while
            // pop-ups kept opening. Toggling writes the tri-state
            // (ALLOW / BLOCK) through the same seam, so the sheet
            // can never disagree with `popupPolicyFor` again. The
            // DEFAULT-fallback for old boolean exceptions is kept:
            // a stored (DEFAULT, allowed=true) row still shows on
            // (see `PopupPolicy.resolveWithLegacyBoolean`).
            val popupsEffectivelyAllowed =
                PopupPolicy.resolveWithLegacyBoolean(
                    PopupHandling.fromSiteValue(settings.popupHandling),
                    settings.popupsAllowed,
                ) == PopupHandling.ALLOW
            SiteSettingRow(
                label = "Pop-ups",
                enabled = popupsEffectivelyAllowed,
                onToggle = {
                    val next = if (popupsEffectivelyAllowed) {
                        settings.copy(
                            popupsAllowed = false,
                            popupHandling = PopupHandling.BLOCK.siteValue,
                        )
                    } else {
                        settings.copy(
                            popupsAllowed = true,
                            popupHandling = PopupHandling.ALLOW.siteValue,
                        )
                    }
                    state.onSiteSettingsChanged?.invoke(host, next)
                },
            )
            // Spec 025 gap fix (§14, 2026-12-03): the per-site SSL
            // ignore, revocable here. "Always ignore for this site"
            // on the SSL interstitial sets ignoreSSLErrors with no
            // way back until now — the flag stayed set until data
            // was cleared. This row shows the current state and
            // clears it: turning it off means the next SSL error
            // on this site asks again instead of being ignored.
            // Same seam as every other row above (onSiteSettings
            // Changed → host persists + refreshes the live tab).
            SiteSettingRow(
                label = "Ignore SSL errors",
                enabled = settings.ignoreSSLErrors,
                onToggle = {
                    state.onSiteSettingsChanged?.invoke(host, settings.copy(ignoreSSLErrors = !settings.ignoreSSLErrors))
                },
            )
            if (settings.ignoreSSLErrors) {
                Text(
                    "SSL errors are ignored for this site. Turn this off to require valid certificates again.",
                    color = c.mute, fontSize = 12.5.sp, lineHeight = 18.sp,
                )
                Spacer(Modifier.height(4.dp))
            }
            // Gap fix (§15, 2026-12-03, A3/L-5): the WebRTC leak
            // guard toggle. The per-site `blockWebRTCLeak` flag
            // persisted all along but had NO UI row and NO
            // enforcement — a stored-but-unwired flag. Turning
            // this on blocks `RTCPeerConnection` on this site (the
            // document-start guard script reads the flag via the
            // bridge), so the page cannot leak the device's local
            // IPs through ICE candidates. Same seam as every other
            // row above (onSiteSettingsChanged → host persists +
            // refreshes the live tab); the guard takes effect on
            // the next document (a reload re-runs the script).
            SiteSettingRow(
                label = "Block WebRTC leaks",
                enabled = settings.blockWebRTCLeak,
                onToggle = {
                    state.onSiteSettingsChanged?.invoke(host, settings.copy(blockWebRTCLeak = !settings.blockWebRTCLeak))
                },
            )
            if (settings.blockWebRTCLeak) {
                Text(
                    "WebRTC is blocked for this site. Video calls and peer connections on this site will not work.",
                    color = c.mute, fontSize = 12.5.sp, lineHeight = 18.sp,
                )
                Spacer(Modifier.height(4.dp))
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Text size", fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Text("${settings.textZoom}%", fontWeight = FontWeight.SemiBold, color = c.pri)
                Spacer(Modifier.width(12.dp))
                Text(
                    "−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.pri,
                    modifier = Modifier.clickable {
                        val next = (settings.textZoom - 10).coerceAtLeast(50)
                        state.onSiteSettingsChanged?.invoke(host, settings.copy(textZoom = next))
                    }.padding(horizontal = 8.dp, vertical = 4.dp),
                )
                Text(
                    "+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.pri,
                    modifier = Modifier.clickable {
                        val next = (settings.textZoom + 10).coerceAtMost(200)
                        state.onSiteSettingsChanged?.invoke(host, settings.copy(textZoom = next))
                    }.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            // B20 (CP-BRW-4, P2-BRW-1): the per-site video-capture
            // settings. The engine mapping already existed
            // (`siteSettingsToVsCaptureSettings`) and the host
            // applies it live on every change — but no screen wrote
            // these fields, so a site that needed an extra extension
            // captured could not be fixed in-app. Same seam as every
            // row above (onSiteSettingsChanged → host persists +
            // refreshes the live tab). The additional lists only take
            // effect while "Extra media lists" is on (the sniffer's
            // own gate), so the two fields show only then.
            Spacer(Modifier.height(10.dp))
            Text("Video capture", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.mute)
            Spacer(Modifier.height(6.dp))
            SiteSettingRow(
                label = "Capture videos",
                enabled = settings.captureResources,
                onToggle = {
                    state.onSiteSettingsChanged?.invoke(host, settings.copy(captureResources = !settings.captureResources))
                },
            )
            SiteSettingRow(
                label = "Extra media lists",
                enabled = settings.additionalResourceSniffing,
                onToggle = {
                    state.onSiteSettingsChanged?.invoke(host, settings.copy(additionalResourceSniffing = !settings.additionalResourceSniffing))
                },
            )
            if (settings.additionalResourceSniffing) {
                var extText by remember(settings.additionalFileExtensions) {
                    mutableStateOf(settings.additionalFileExtensions)
                }
                var typeText by remember(settings.additionalContentTypes) {
                    mutableStateOf(settings.additionalContentTypes)
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = extText,
                    onValueChange = { extText = it },
                    label = { Text("Extra file extensions") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = typeText,
                    onValueChange = { typeText = it },
                    label = { Text("Extra content types") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Comma-separated. Prefix ! to exclude.",
                    color = c.mute, fontSize = 12.5.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text(
                        "Save lists",
                        color = c.pri, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            state.onSiteSettingsChanged?.invoke(
                                host,
                                settings.copy(
                                    additionalFileExtensions = extText.trim(),
                                    additionalContentTypes = typeText.trim(),
                                ),
                            )
                        }.padding(vertical = 8.dp),
                    )
                }
            }
            SiteSettingRow(
                label = "Skip download editor",
                enabled = settings.skipDownloadEditor,
                onToggle = {
                    state.onSiteSettingsChanged?.invoke(host, settings.copy(skipDownloadEditor = !settings.skipDownloadEditor))
                },
            )
        }
        Spacer(Modifier.height(16.dp))
        Text("Permissions", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.mute)
        Spacer(Modifier.height(6.dp))
        for (permission in listOf(
            SitePermission.CAMERA to "Camera",
            SitePermission.MICROPHONE to "Microphone",
            SitePermission.LOCATION to "Location",
            SitePermission.NOTIFICATIONS to "Notifications",
        )) {
            val grant = permissions[permission.first] ?: PermissionGrant.ASK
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
                    size = 20.dp,
                    tint = c.mute,
                )
                Spacer(Modifier.width(12.dp))
                Text(permission.second, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Text(
                    when (grant) {
                        PermissionGrant.ASK -> "Ask"
                        PermissionGrant.ALLOW -> "Allow"
                        PermissionGrant.DENY -> "Block"
                    },
                    fontWeight = FontWeight.SemiBold,
                    color = when (grant) {
                        PermissionGrant.ASK -> c.mute
                        PermissionGrant.ALLOW -> c.ok
                        PermissionGrant.DENY -> c.pri
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Tap a permission to change it: Ask → Allow → Block.",
            color = c.mute, fontSize = 12.5.sp, lineHeight = 18.sp,
        )
    }
}

@Composable
private fun SiteSettingRow(label: String, enabled: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onToggle).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        NeoSwitch(enabled)
    }
}

package com.dreamsofts.neodm.browser

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Design tokens (design-tokens.md). Restated here; see MediaPanel.kt.
private val TokenCard = Color(0xFFFFFDF8)
private val TokenInk = Color(0xFF15110F)
private val TokenMute = Color(0xFF7C7468)
private val TokenPri = Color(0xFFF2501B)
private val TokenBg = Color(0xFFF5F1EA)

/**
 * Per-site settings, as the chrome sees them (Phase 4.6, T062; FR-442/
 * FR-443). Mirrors data-model §2 `site_settings` (`javaScriptEnabled`,
 * `thirdPartyCookies`, `desktopMode`, `textZoom`, `adBlockerOff`).
 * Defaults match the table: JS on, third-party cookies on (spec 023
 * B-03 — Chrome parity), desktop off, zoom 100, blocker on.
 */
data class SiteSettings(
    val javaScriptEnabled: Boolean = true,
    /**
     * Third-party cookies (spec 023 B-03 — Chrome parity: Chrome
     * allows them by default in normal browsing and blocks them in
     * Incognito). The old default (false) broke cross-origin
     * embedded players — the play.niazitv.pk video iframe in the
     * owner's Beta.4 video stayed a black box. Incognito still
     * blocks them: the call sites pass false for incognito tabs.
     * A per-site toggle can still turn them off for one host.
     */
    val thirdPartyCookies: Boolean = true,
    val desktopMode: Boolean = false,
    /** Text zoom percent (50–200). */
    val textZoom: Int = 100,
    /** Per-site ad-blocker off (the global toggle is the DataStore key). */
    val adBlockerOff: Boolean = false,
    /**
     * Per-site pop-up exception (spec 021 B-09): non-gesture pop-ups
     * from this site are allowed. The Room rows (browser.db, read
     * only by the browser process) do not carry it — they read as
     * false, the safe default.
     */
    val popupsAllowed: Boolean = false,
)

/**
 * Port to the per-site settings store. The production implementation
 * reads/writes `browser.db` `site_settings` (lane 4A, T012); this
 * interface keeps the chrome UI independent of Room. The browser
 * process reads this table directly (it owns `browser.db`); the main
 * process never opens it (contracts §6.5).
 */
interface SiteSettingsStore {
    suspend fun get(host: String): SiteSettings
    suspend fun set(host: String, settings: SiteSettings)
}

/** Room-backed [SiteSettingsStore] (T047/T062): maps `site_settings` rows. */
class RoomSiteSettingsStore(private val dao: SiteSettingsDao) : SiteSettingsStore {
    override suspend fun get(host: String): SiteSettings {
        val row = dao.getByHost(host.lowercase()) ?: return SiteSettings()
        return SiteSettings(
            javaScriptEnabled = row.javaScriptEnabled,
            thirdPartyCookies = row.thirdPartyCookies,
            desktopMode = row.desktopMode,
            textZoom = row.textZoom,
            adBlockerOff = row.adBlockerOff,
        )
    }

    override suspend fun set(host: String, settings: SiteSettings) {
        dao.upsert(
            SiteSettingEntity(
                host = host.lowercase(),
                javaScriptEnabled = settings.javaScriptEnabled,
                thirdPartyCookies = settings.thirdPartyCookies,
                desktopMode = settings.desktopMode,
                textZoom = settings.textZoom,
                adBlockerOff = settings.adBlockerOff,
            ),
        )
    }
}

/** One entry of a tab's back/forward history (from the engine's navigation list). */
data class NavHistoryEntry(val url: String, val title: String)

/**
 * Back/forward long-press history menu (Phase 4.6, T062; FR-439).
 * Choosing an entry loads it ([onEntrySelected]); the engine owns the
 * actual navigation.
 */
@Composable
fun BackForwardMenu(
    entries: List<NavHistoryEntry>,
    currentIndex: Int,
    onEntrySelected: (NavHistoryEntry) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(text = "History", color = TokenInk, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Spacer(modifier = Modifier.height(8.dp))
        LazyColumn {
            items(entries, key = { it.url }) { entry ->
                val index = entries.indexOf(entry)
                TextButton(
                    onClick = { onEntrySelected(entry) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = entry.title.ifEmpty { entry.url },
                        color = if (index == currentIndex) TokenPri else TokenInk,
                        fontSize = 14.sp,
                        fontWeight = if (index == currentIndex) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
        TextButton(onClick = onDismiss) { Text(text = "Close", color = TokenMute) }
    }
}

/**
 * Pull-to-refresh wrapper (Phase 4.6, T062; FR-440). The refresh gesture
 * reloads the current tab ([onRefresh]); the host owns the reload.
 * Swipe-back/forward gestures (FR-441) are left to the platform
 * (predictive back) and page scroll — this wrapper never intercepts
 * horizontal swipes, so it cannot conflict with page scroll.
 * Spec 021 C-02 (DECISION: keep): the spinner is driven by the
 * caller's own pull flag, never by page-load progress — a plain
 * navigation must not show a refresh spinner. The gesture is scoped
 * by nested scroll: the box only sees overscroll the WebView does
 * not consume, so a page with its own pull-to-refresh (touch-based)
 * consumes the gesture first and the wrapper never fires.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserPullToRefresh(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    // Lane-4B fix 2026-11-28 ~04:30 PKT: PullToRefreshBox's content slot
    // is a BoxScope receiver (`@Composable BoxScope.() -> Unit`) — a
    // plain `@Composable () -> Unit` does not match. Callers pass plain
    // lambdas, which adapt to the receiver type.
    content: @Composable BoxScope.() -> Unit,
) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier,
        content = content,
    )
}

/**
 * Per-site zoom / text-size / desktop-mode controls (Phase 4.6, T062;
 * FR-442/FR-443). Reads the current [SiteSettings], writes back through
 * [onSettingsChanged]; persistence is the host's job ([SiteSettingsStore]).
 */
@Composable
fun SiteSettingsControls(
    host: String,
    settings: SiteSettings,
    onSettingsChanged: (SiteSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(
            text = "Settings for $host",
            color = TokenInk,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(text = "Text size", color = TokenInk, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(text = "${settings.textZoom}%", color = TokenMute, fontSize = 14.sp)
        }
        Slider(
            value = settings.textZoom.toFloat(),
            onValueChange = { onSettingsChanged(settings.copy(textZoom = it.toInt().coerceIn(50, 200))) },
            valueRange = 50f..200f,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(text = "Desktop mode", color = TokenInk, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = settings.desktopMode,
                onCheckedChange = { onSettingsChanged(settings.copy(desktopMode = it)) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(text = "JavaScript", color = TokenInk, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = settings.javaScriptEnabled,
                onCheckedChange = { onSettingsChanged(settings.copy(javaScriptEnabled = it)) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(text = "Ad blocker off for this site", color = TokenInk, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = settings.adBlockerOff,
                onCheckedChange = { onSettingsChanged(settings.copy(adBlockerOff = it)) },
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = { onSettingsChanged(SiteSettings()) },
            colors = ButtonDefaults.buttonColors(containerColor = TokenPri),
        ) {
            Text(text = "Reset to defaults", color = TokenBg)
        }
    }
}

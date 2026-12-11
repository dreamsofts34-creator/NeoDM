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
import androidx.compose.material3.OutlinedTextField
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

// Design tokens (design-tokens.md). Restated here.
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
 *
 * Spec 025 Batch A (§21 minimal): the 18 fields 1DM's per-site model
 * needs at P0. Five of them map onto fields that already existed
 * (same meaning, NeoDM's name): `javascript` → [javaScriptEnabled],
 * `blockThirdPartyCookies` → `!`[thirdPartyCookies] (allowed by
 * default), `adblock` → `!`[adBlockerOff] (on by default),
 * `desktopMode` and `textZoom` as-is. The other thirteen are new
 * here, with 1DM-faithful defaults; their consumers land in later
 * batches (B/C/F/G1/H/J) — Batch A wires [blockImages] (step 15)
 * and [useragent] (per-site UA switching) through [DomainSettings].
 * `useragent` is 1DM's 4-bit mode: 0 = follow the tab, 2 = force
 * desktop, 4 = auto-detect from the UA string (see
 * `WebViewSettingsApplier.USER_AGENT_MODE_*`).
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
    // ---- Spec 025 Batch A (§21 minimal) ----
    /** 1DM `blockWebsite`: the site itself is blocked (Batch B §2 step 6). */
    val blockWebsite: Boolean = false,
    /** 1DM `blockImages`: images do not load automatically for this site (step 15). */
    val blockImages: Boolean = false,
    /** 1DM `popupHandling` mode for this site (Batch C/H): 0 = default. */
    val popupHandling: Int = 0,
    /**
     * 1DM AJAX-override mode for this site (spec 025 Batch D §3.1,
     * relay activation 2026-12-03): the bitmask the document-start
     * AJAX script reads via `JsBridge.getAjaxOverrideMode` — bit 1
     * = capture/log, bit 4 = relay (the script creates
     * `window.__ndmWebResourceRelay` and relay-eligible requests go
     * through the native `WebResourceRelay`). Bit 2 is unused by
     * NeoDM's AJAX script (1DM reads it in its script; NeoDM's
     * port does not). Default 1 — capture-only (the AJAX script
     * logs requests; bit 1 = capture/log).
     *
     * 1DM divergence (documented, not silent): 1DM has NO per-site
     * ajax-mode field in `WebsiteSettingsInfo` — its
     * `JSInterface.getAjaxOverrideMode` COMPUTES the mode per URL
     * (a capture gate, a global flag for bit 2, and a
     * relay-eligibility predicate that ORs bit 4). NeoDM stores the
     * mode per site instead: this field IS the setter path that
     * makes bit 4 reachable in production. The per-site UI for it
     * is Batch J (Beta.7); until then the field is set through the
     * store API (`SiteSettingsStore.set`).
     */
    val ajaxOverrideMode: Int = 1,
    /** 1DM `skipDownloadEditor`: browser downloads skip the editor for this site (Batch G1). */
    val skipDownloadEditor: Boolean = false,
    /** 1DM per-site `useragent` mode (Batch A): 0 = follow the tab, 2 = desktop, 4 = auto. */
    val useragent: Int = 0,
    /** 1DM per-site `darkMode`: force dark mode for this site. */
    val darkMode: Boolean = false,
    /** 1DM per-site `cookies`: cookies allowed for this site (on by default). */
    val cookies: Boolean = true,
    /** 1DM per-site `doNotTrack`: send DNT for this site. */
    val doNotTrack: Boolean = false,
    /** 1DM per-site `saveData`: send Save-Data for this site. */
    val saveData: Boolean = false,
    /** 1DM `blockWebRTCLeak`: block WebRTC IP leaks for this site (Batch H §15). */
    val blockWebRTCLeak: Boolean = false,
    /** 1DM `ignoreSSLErrors`: ignore SSL errors for this site (Batch H §14). */
    val ignoreSSLErrors: Boolean = false,
    /** 1DM `httpsEverywhere`: upgrade this site to HTTPS (Batch H §14). */
    val httpsEverywhere: Boolean = false,
    /** 1DM `allowOpenExternalApp`: this site may open external apps (Batch H §15). Default true — the picker asks. */
    val allowOpenExternalApp: Boolean = true,
    /** 1DM `askOpenTab`: ask before this site opens a new tab (Batch H §15). Default false — no confirm. */
    val askOpenTab: Boolean = false,
    // ---- Spec 025 VS compat batch (§21 capture/sniffer, 2026-12-11) ----
    // The Room columns + DataStore keys for these already exist
    // (Batch F §5 rows 22–24 wrote them; they were unread since
    // the sniffer that read them was removed 2026-12-08). This
    // batch wires them to the VS Engine. All eight are mapped in
    // BOTH stores (Room + DataStore) — a partial mapping would
    // wipe the unmapped columns on every write.
    /** 1DM `captureResources`: video capture for this site. Default ON (1DM's `m9076` default captures). */
    val captureResources: Boolean = true,
    /** 1DM `cacheIFrameUrlsEnabled`: iframe URLs are cached for referer upgrades. Default ON. */
    val cacheIFrameUrls: Boolean = true,
    /** 1DM `getAdditionalContentTypesInSniffer`: comma-separated extra content types (`!type` excludes). */
    val additionalContentTypes: String = "",
    /** 1DM `getAdditionalFileExtensionsInSniffer`: comma-separated extra file extensions (`!ext` excludes). */
    val additionalFileExtensions: String = "",
    /** 1DM `getAdditionalFileTypeAndContentTypeInSnifferStr`: the combined string, stored as-is. */
    val additionalFileTypeAndContentType: String = "",
    /** 1DM `getAdditionalResourceSniffing`: the site's additional lists apply (mode 2). Default OFF. */
    val additionalResourceSniffing: Boolean = false,
    /** 1DM `getAdditionalResourceContentTypes`: extra resource content types. Stored; no consumer yet (the resource list does not exist — the Grabber stays removed). */
    val additionalResourceContentTypes: String = "",
    /** 1DM `getAdditionalResourceExtensions`: extra resource extensions. Stored; no consumer yet (see above). */
    val additionalResourceExtensions: String = "",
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
            // `popupsAllowed` is DataStore-only (spec 021 B-09) —
            // Room rows read as false, the safe default.
            blockWebsite = row.blockWebsite,
            blockImages = row.blockImages,
            popupHandling = row.popupHandling,
            skipDownloadEditor = row.skipDownloadEditor,
            useragent = row.useragent,
            darkMode = row.darkMode,
            cookies = row.cookies,
            doNotTrack = row.doNotTrack,
            saveData = row.saveData,
            blockWebRTCLeak = row.blockWebRTCLeak,
            ignoreSSLErrors = row.ignoreSSLErrors,
            httpsEverywhere = row.httpsEverywhere,
            // VS compat batch (§21 capture/sniffer): the columns
            // already exist (Batch F); map them or a write would
            // wipe them.
            captureResources = row.captureResources,
            cacheIFrameUrls = row.cacheIFrameUrls,
            additionalContentTypes = row.additionalContentTypes,
            additionalFileExtensions = row.additionalFileExtensions,
            additionalFileTypeAndContentType = row.additionalFileTypeAndContentType,
            additionalResourceSniffing = row.additionalResourceSniffing,
            additionalResourceContentTypes = row.additionalResourceContentTypes,
            additionalResourceExtensions = row.additionalResourceExtensions,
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
                blockWebsite = settings.blockWebsite,
                blockImages = settings.blockImages,
                popupHandling = settings.popupHandling,
                skipDownloadEditor = settings.skipDownloadEditor,
                useragent = settings.useragent,
                darkMode = settings.darkMode,
                cookies = settings.cookies,
                doNotTrack = settings.doNotTrack,
                saveData = settings.saveData,
                blockWebRTCLeak = settings.blockWebRTCLeak,
                ignoreSSLErrors = settings.ignoreSSLErrors,
                httpsEverywhere = settings.httpsEverywhere,
                captureResources = settings.captureResources,
                cacheIFrameUrls = settings.cacheIFrameUrls,
                additionalContentTypes = settings.additionalContentTypes,
                additionalFileExtensions = settings.additionalFileExtensions,
                additionalFileTypeAndContentType = settings.additionalFileTypeAndContentType,
                additionalResourceSniffing = settings.additionalResourceSniffing,
                additionalResourceContentTypes = settings.additionalResourceContentTypes,
                additionalResourceExtensions = settings.additionalResourceExtensions,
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
        // VS compat batch (§21 capture/sniffer): video capture for
        // this site, the iframe-URL cache, and the additional
        // sniffing lists. Minimal copy, same pattern as the rows
        // above; the lists are comma-separated values.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(text = "Video capture", color = TokenInk, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = settings.captureResources,
                onCheckedChange = { onSettingsChanged(settings.copy(captureResources = it)) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(text = "Cache iframe URLs", color = TokenInk, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = settings.cacheIFrameUrls,
                onCheckedChange = { onSettingsChanged(settings.copy(cacheIFrameUrls = it)) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(text = "Additional resource sniffing", color = TokenInk, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = settings.additionalResourceSniffing,
                onCheckedChange = { onSettingsChanged(settings.copy(additionalResourceSniffing = it)) },
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = settings.additionalFileExtensions,
            onValueChange = { onSettingsChanged(settings.copy(additionalFileExtensions = it)) },
            label = { Text(text = "Additional file extensions", color = TokenMute, fontSize = 14.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = settings.additionalContentTypes,
            onValueChange = { onSettingsChanged(settings.copy(additionalContentTypes = it)) },
            label = { Text(text = "Additional content types", color = TokenMute, fontSize = 14.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = { onSettingsChanged(SiteSettings()) },
            colors = ButtonDefaults.buttonColors(containerColor = TokenPri),
        ) {
            Text(text = "Reset to defaults", color = TokenBg)
        }
    }
}

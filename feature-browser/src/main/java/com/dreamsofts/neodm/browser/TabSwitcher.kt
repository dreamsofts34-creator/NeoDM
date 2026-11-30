package com.dreamsofts.neodm.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier

// Design tokens (design-tokens.md). Restated here; see MediaPanel.kt.
private val TokenBg = Color(0xFFF5F1EA)
private val TokenCard = Color(0xFFFFFDF8)
private val TokenInk = Color(0xFF15110F)
private val TokenMute = Color(0xFF7C7468)
private val TokenPri = Color(0xFFF2501B)
private val TokenPriTint = Color(0xFFFCE4DA)

/**
 * One tab, as the switcher sees it (Phase 4.6, T058).
 *
 * This is the switcher's own plain-data view. Lane 4A's `Tabs.kt`
 * owns the persisted `Tab` (browser.db `tabs` table: url, title,
 * favicon, snapshot, scroll/form state, profile, group, pinned); the
 * host maps `Tab` → [TabInfo] when 4A lands. Nothing here touches
 * `browser.db` or a WebView.
 */
/**
 * The minimum a tab needs for suspension decisions (T059). Both the
 * switcher's [TabInfo] and lane 4A's `TabState` implement it, so the
 * one [TabSuspensionPolicy] serves the UI and the state machine —
 * never two policies that can drift apart.
 */
interface SuspendableTab {
    val id: String
    val pinned: Boolean
    val lastActiveAt: Long
    val suspended: Boolean
}

data class TabInfo(
    override val id: String,
    val url: String,
    val title: String,
    val groupId: String? = null,
    override val pinned: Boolean = false,
    override val lastActiveAt: Long = 0L,
    val scrollX: Int = 0,
    val scrollY: Int = 0,
    /** Serialized form state (JSON), restored with the tab. */
    val formState: String? = null,
    override val suspended: Boolean = false,
) : SuspendableTab

/**
 * Tab suspension policy (Phase 4.6, T059; FR-438/FR-444, contracts §6.2).
 * Pure functions — the enforcement point (save snapshot + state, then
 * suspend) lives in `Tabs.kt` (lane 4A, T019/T020), which calls
 * [selectToSuspend] on every tab open.
 *
 * Live WebViews are capped by `DeviceProfile.browserTabs` (LOW 2 / MID 4 /
 * HIGH 8). Excess tabs suspend LRU-first, pinned last; suspension saves
 * snapshot + scroll/form state FIRST (the state is carried on [TabInfo],
 * so [suspend] never drops it).
 */
object TabSuspensionPolicy {

    /** Live-tab cap for a tier (LOW 2 / MID 4 / HIGH 8). */
    fun liveCap(tier: DeviceTier): Int = DeviceProfile.forTier(tier).browserTabs

    /**
     * Tabs to suspend so the live count fits [liveCap]. LRU-first
     * (oldest `lastActiveAt` first), pinned last; already-suspended tabs
     * are never selected again; [exceptId] is never selected (the tab
     * just restored). Generic over [SuspendableTab] so the state machine
     * (`TabManager`) and the switcher share this one policy.
     */
    fun <T : SuspendableTab> selectToSuspend(
        tabs: List<T>,
        liveCap: Int,
        exceptId: String? = null,
    ): List<T> {
        val live = tabs.filter { !it.suspended && it.id != exceptId }
        val excess = tabs.count { !it.suspended } - liveCap
        if (excess <= 0) return emptyList()
        return live
            .sortedWith(compareBy({ it.pinned }, { it.lastActiveAt }))
            .take(excess)
    }

    /** Marks a tab suspended. URL + scroll + form state are preserved for restore. */
    fun suspend(tab: TabInfo): TabInfo = tab.copy(suspended = true)

    /** Reactivates a suspended tab without losing its saved state. */
    fun restore(tab: TabInfo): TabInfo = tab.copy(suspended = false)
}

/**
 * Tab switcher grid (Phase 4.6, T058; FR-436). Presentational only: all
 * state and actions come from the host. Cards are 22dp per the tokens.
 *
 * - Groups render under their group header; ungrouped tabs first.
 * - Pinned tabs show a PINNED badge and sort first within their group.
 * - Reorder is up/down buttons (no drag library — keeps the module light).
 * - Duplicate / close-others / recently-closed restore are callbacks;
 *   the host owns the data (4A `Tabs.kt` + `browser.db`).
 */
@Composable
fun TabSwitcher(
    tabs: List<TabInfo>,
    recentlyClosed: List<TabInfo>,
    onSelect: (TabInfo) -> Unit,
    onClose: (TabInfo) -> Unit,
    onDuplicate: (TabInfo) -> Unit,
    onCloseOthers: (TabInfo) -> Unit,
    onTogglePin: (TabInfo) -> Unit,
    onMove: (TabInfo, Int) -> Unit,
    onRestoreClosed: (TabInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Text(
            text = "Tabs",
            color = TokenInk,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(12.dp))
        val grouped = tabs.groupBy { it.groupId }
        val ungrouped = grouped[null].orEmpty()
        val groups = grouped.keys.filterNotNull().sorted()
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(ungrouped, key = { it.id }) { tab ->
                TabCard(
                    tab = tab,
                    onSelect = { onSelect(tab) },
                    onClose = { onClose(tab) },
                    onDuplicate = { onDuplicate(tab) },
                    onCloseOthers = { onCloseOthers(tab) },
                    onTogglePin = { onTogglePin(tab) },
                    onMoveUp = { onMove(tab, -1) },
                    onMoveDown = { onMove(tab, 1) },
                )
            }
            for (group in groups) {
                item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(2) }) {
                    Text(
                        text = group,
                        color = TokenMute,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                val members = grouped[group].orEmpty()
                    .sortedWith(compareByDescending<TabInfo> { it.pinned }.thenBy { it.lastActiveAt })
                items(members, key = { it.id }) { tab ->
                    TabCard(
                        tab = tab,
                        onSelect = { onSelect(tab) },
                        onClose = { onClose(tab) },
                        onDuplicate = { onDuplicate(tab) },
                        onCloseOthers = { onCloseOthers(tab) },
                        onTogglePin = { onTogglePin(tab) },
                        onMoveUp = { onMove(tab, -1) },
                        onMoveDown = { onMove(tab, 1) },
                    )
                }
            }
        }
        if (recentlyClosed.isNotEmpty()) {
            Text(
                text = "Recently closed",
                color = TokenInk,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.height(8.dp))
            for (closed in recentlyClosed) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = closed.title.ifEmpty { closed.url },
                        color = TokenMute,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onRestoreClosed(closed) }) {
                        Text(text = "Restore", color = TokenPri)
                    }
                }
            }
        }
    }
}

@Composable
private fun TabCard(
    tab: TabInfo,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onDuplicate: () -> Unit,
    onCloseOthers: () -> Unit,
    onTogglePin: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    Surface(
        color = TokenCard,
        shape = RoundedCornerShape(22.dp),
        onClick = onSelect,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (tab.pinned) {
                    Surface(color = TokenPriTint, shape = RoundedCornerShape(13.dp)) {
                        Text(
                            text = "Pinned",
                            color = TokenPri,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                if (tab.suspended) {
                    Text(text = "Suspended", color = TokenMute, fontSize = 11.sp)
                }
            }
            Text(
                text = tab.title.ifEmpty { tab.url },
                color = TokenInk,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = tab.url,
                color = TokenMute,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onClose) { Text(text = "Close", color = TokenMute) }
                TextButton(onClick = onDuplicate) { Text(text = "Duplicate", color = TokenMute) }
                TextButton(onClick = onTogglePin) {
                    Text(text = if (tab.pinned) "Unpin" else "Pin", color = TokenMute)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onMoveUp) { Text(text = "↑", color = TokenMute) }
                TextButton(onClick = onMoveDown) { Text(text = "↓", color = TokenMute) }
                TextButton(onClick = onCloseOthers) { Text(text = "Close others", color = TokenMute) }
            }
        }
    }
}

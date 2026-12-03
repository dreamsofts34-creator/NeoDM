package com.neodm.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.model.BrowserTab
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

/** Inactivity window (spec 018 §3): a tab not shown in the last 7 days is inactive. */
const val INACTIVE_AFTER_MS: Long = 7L * 24 * 60 * 60 * 1000

/**
 * A tab is inactive when it has not been the shown tab in the last
 * [INACTIVE_AFTER_MS]. A tab never shown (`lastUsedAt` 0 — e.g. opened
 * in the background) counts as just-used, never inactive.
 */
fun isInactiveTab(tab: BrowserTab, now: Long): Boolean {
    val lastUsed = if (tab.lastUsedAt == 0L) now else tab.lastUsedAt
    return now - lastUsed > INACTIVE_AFTER_MS
}

/** Splits [tabs] into (active, inactive) by [isInactiveTab]. */
fun partitionTabs(
    tabs: List<BrowserTab>,
    now: Long,
): Pair<List<BrowserTab>, List<BrowserTab>> {
    val active = ArrayList<BrowserTab>(tabs.size)
    val inactive = ArrayList<BrowserTab>()
    for (tab in tabs) {
        if (isInactiveTab(tab, now)) inactive += tab else active += tab
    }
    return active to inactive
}

/** Filters tabs by title or URL (case-insensitive); a blank query returns the list as-is. */
fun filterTabs(tabs: List<BrowserTab>, query: String): List<BrowserTab> {
    val q = query.trim()
    if (q.isEmpty()) return tabs
    return tabs.filter {
        it.title.contains(q, ignoreCase = true) ||
            (it.url?.contains(q, ignoreCase = true) == true)
    }
}

/**
 * The grid tab switcher (spec 018 §3 / spec 019 §4 — Chrome's grid,
 * screenshot 315749). It replaces the drawer: a full-screen surface
 * over the browser, not an overlay. Header ("+" new tab, tab-count
 * chip with the grid/list toggle, menu), "Search your tabs", the
 * inactive-items group, and a 2-column grid of tab cards with live
 * previews. Back closes it (NeoDmApp's BackHandler sets
 * `tabsOpen = false`). Selecting a card switches to that tab and
 * closes the switcher; the X closes the tab (and its cached
 * preview, via the host).
 */
@Composable
fun TabSwitcherScreen(state: NeoState, modifier: Modifier = Modifier) {
    val c = Neo.colors
    var query by remember { mutableStateOf("") }
    var listView by remember { mutableStateOf(false) }
    var inactiveExpanded by remember { mutableStateOf(false) }
    // Spec 021 A-15: the switcher's own menu (Close all tabs) — the
    // header Dots used to open the browser menu over the switcher,
    // which shows page actions, not tab actions.
    var showMenu by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val (activeTabs, inactiveTabs) = remember(state.tabs.toList(), query, now) {
        partitionTabs(filterTabs(state.tabs, query), now)
    }
    // Group sections (spec 021 A-09): groups with at least one active
    // (filtered) tab render first — a header + the group's cards —
    // then the ungrouped active tabs. A tab whose group no longer
    // exists counts as ungrouped, never lost. Inactive grouped tabs
    // stay in the inactive section below.
    val groupedActive = activeTabs.filter { it.groupId != null }.groupBy { it.groupId!! }
    val groupSections = state.tabGroups.filter { groupedActive.containsKey(it.id) }
    val ungroupedActive = activeTabs.filter { tab ->
        tab.groupId == null || state.tabGroups.none { it.id == tab.groupId }
    }
    // Collapsed group headers (by group id) — a collapsed group shows
    // its header only, not its cards.
    var collapsedGroups by remember { mutableStateOf(setOf<String>()) }

    Column(
        modifier.fillMaxSize().background(c.bg).statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        // Header: "+" (new tab), the count chip + grid/list toggle,
        // the overflow menu — Chrome's switcher header.
        Row(
            Modifier.fillMaxWidth().padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(c.pri)
                    .clickable {
                        state.addTab(announce = true)
                        state.tabsOpen = false
                    },
                contentAlignment = Alignment.Center,
            ) { Ico(NeoIcon.Plus, size = 24.dp, tint = Color.White, description = "Add new tab") }
            Spacer(Modifier.width(12.dp))
            Row(
                Modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).background(c.card)
                    .padding(start = 16.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "${state.tabs.size}", fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                IconBtn(
                    if (listView) NeoIcon.Grid else NeoIcon.List,
                    if (listView) "Grid view" else "List view",
                    onClick = { listView = !listView },
                )
            }
            Spacer(Modifier.weight(1f))
            Box {
                IconBtn(NeoIcon.Dots, "Menu", onClick = { showMenu = true })
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Close all tabs") },
                        onClick = {
                            showMenu = false
                            state.closeAllTabs()
                        },
                    )
                    if (state.tabs.any { it.isIncognito }) {
                        DropdownMenuItem(
                            text = { Text("Close all Incognito tabs") },
                            onClick = {
                                showMenu = false
                                state.closeAllIncognitoTabs()
                            },
                        )
                    }
                }
            }
        }
        // "Search your tabs" — filters the grid live by title or URL.
        Row(
            Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp))
                .background(c.card).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Ico(NeoIcon.Search, size = 20.dp, tint = c.mute)
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text(
                            "Search your tabs", color = c.mute, fontSize = 16.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1,
                        )
                    }
                    inner()
                },
            )
        }
        Spacer(Modifier.height(14.dp))
        if (state.tabs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No tabs open", color = c.mute, fontSize = 15.sp)
            }
            return
        }
        if (listView) {
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                for (group in groupSections) {
                    val groupTabs = groupedActive[group.id]!!
                    item(key = "group-${group.id}") {
                        GroupHeader(
                            state = state,
                            group = group,
                            count = groupTabs.size,
                            expanded = group.id !in collapsedGroups,
                            onToggle = {
                                collapsedGroups = if (group.id in collapsedGroups) {
                                    collapsedGroups - group.id
                                } else {
                                    collapsedGroups + group.id
                                }
                            },
                        )
                    }
                    if (group.id !in collapsedGroups) {
                        items(groupTabs, key = { it.id }) { tab ->
                            TabRow(state, tab)
                        }
                    }
                }
                items(ungroupedActive, key = { it.id }) { tab ->
                    TabRow(state, tab)
                }
                if (inactiveTabs.isNotEmpty()) {
                    item(key = "inactive-row") {
                        InactiveRow(
                            count = inactiveTabs.size,
                            expanded = inactiveExpanded,
                            onToggle = { inactiveExpanded = !inactiveExpanded },
                        )
                    }
                    if (inactiveExpanded) {
                        items(inactiveTabs, key = { it.id }) { tab ->
                            TabRow(state, tab)
                        }
                    }
                }
                // Recently closed (the drawer's section, spec 019 §4).
                if (state.recentlyClosedTabs.isNotEmpty()) {
                    item(key = "recently-closed") {
                        RecentlyClosedSection(state)
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxWidth().weight(1f)
                    .testTag("tab-switcher-grid"),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                for (group in groupSections) {
                    val groupTabs = groupedActive[group.id]!!
                    item(span = { GridItemSpan(2) }, key = "group-${group.id}") {
                        GroupHeader(
                            state = state,
                            group = group,
                            count = groupTabs.size,
                            expanded = group.id !in collapsedGroups,
                            onToggle = {
                                collapsedGroups = if (group.id in collapsedGroups) {
                                    collapsedGroups - group.id
                                } else {
                                    collapsedGroups + group.id
                                }
                            },
                        )
                    }
                    if (group.id !in collapsedGroups) {
                        items(groupTabs, key = { it.id }) { tab ->
                            TabCard(state, tab)
                        }
                    }
                }
                items(ungroupedActive, key = { it.id }) { tab ->
                    TabCard(state, tab)
                }
                if (inactiveTabs.isNotEmpty()) {
                    item(span = { GridItemSpan(2) }, key = "inactive-row") {
                        InactiveRow(
                            count = inactiveTabs.size,
                            expanded = inactiveExpanded,
                            onToggle = { inactiveExpanded = !inactiveExpanded },
                        )
                    }
                    if (inactiveExpanded) {
                        items(inactiveTabs, key = { it.id }) { tab ->
                            TabCard(state, tab)
                        }
                    }
                }
                // Recently closed (the drawer's section, spec 019 §4):
                // the menu's "Recently closed" row opens this
                // switcher, so the list must live here now.
                if (state.recentlyClosedTabs.isNotEmpty()) {
                    item(span = { GridItemSpan(2) }, key = "recently-closed") {
                        RecentlyClosedSection(state)
                    }
                }
            }
        }
    }
}

/** One tab-group section header (spec 021 A-09): the group's colour dot, name, count, collapse chevron, and a remove action (its tabs become ungrouped). Tapping the header collapses/expands the group. */
@Composable
private fun GroupHeader(
    state: NeoState,
    group: com.neodm.ui.model.TabGroup,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val c = Neo.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card)
            .clickable(onClick = onToggle).padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(14.dp).background(Color(group.colorHex), CircleShape))
        Text(
            group.name, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Text("$count", color = c.mute, fontSize = 13.sp)
        Ico(
            if (expanded) NeoIcon.ChevronUp else NeoIcon.Chevron,
            size = 20.dp, tint = c.mute,
        )
        IconBtn(NeoIcon.Trash, "Remove group", onClick = { state.removeTabGroup(group.id) }, tint = c.mute)
    }
}

/** The "(N) inactive items" row — collapsed until tapped, then the inactive tabs show below it. */
@Composable
private fun InactiveRow(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val c = Neo.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card)
            .clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Ico(NeoIcon.Group, size = 22.dp, tint = c.mute)
        Column(Modifier.weight(1f)) {
            Text(
                "($count) inactive items", color = c.ink, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
            Text(
                "Unused or duplicate tabs and groups", color = c.mute, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Ico(
            if (expanded) NeoIcon.ChevronUp else NeoIcon.Chevron,
            size = 20.dp, tint = c.mute,
        )
    }
}

/** One tab card: header (favicon, title, close X) over the live preview bitmap. */
@Composable
private fun TabCard(state: NeoState, tab: BrowserTab) {
    val c = Neo.colors
    val isCurrent = state.currentTabEngineId == tab.engineTabId
    val preview = tab.engineTabId?.let { state.tabThumbnails[it] }
    val favicon = tab.engineTabId?.let { state.tabFavicons[it] }
    // An incognito card (spec 021 A-08) is dark with a Ghost badge —
    // the mode is visible in the grid, not only on the page.
    val cardBg = if (tab.isIncognito) c.panel else c.card
    val titleColor = if (tab.isIncognito) c.onPanel else c.ink
    val iconTint = if (tab.isIncognito) c.onPanel else c.mute
    val cardModifier = Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(20.dp))
        .background(cardBg)
        .then(if (isCurrent) Modifier.border(2.dp, c.pri, RoundedCornerShape(20.dp)) else Modifier)
        // Tap switches to the tab; long-press opens the tab menu
        // (spec 021 A-09: move to group / duplicate / close).
        .combinedClickable(
            onClick = { state.switchTab(tab.id) },
            onLongClick = { tab.engineTabId?.let { state.openGroupPicker(it) } },
        )
    Column(cardModifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (favicon != null) {
                Image(
                    favicon, contentDescription = null,
                    modifier = Modifier.size(20.dp).clip(RoundedCornerShape(5.dp)),
                )
            } else {
                Ico(NeoIcon.Globe, size = 20.dp, tint = iconTint)
            }
            Text(
                tab.title.ifBlank { "New tab" }, color = titleColor, fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (tab.isIncognito) {
                Ico(NeoIcon.Ghost, size = 18.dp, tint = iconTint, description = "Incognito tab")
            }
            IconBtn(NeoIcon.Close, "Close tab", onClick = { state.closeTab(tab.id) }, tint = iconTint)
        }
        if (preview != null) {
            Image(
                preview, contentDescription = null,
                modifier = Modifier.fillMaxWidth().aspectRatio(0.62f)
                    .clip(RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)),
                contentScale = ContentScale.Crop,
            )
        } else {
            // No preview yet — favicon + title on a neutral
            // background, never a fake screenshot.
            Box(
                Modifier.fillMaxWidth().aspectRatio(0.62f)
                    .clip(RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp))
                    .background(c.tone),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (favicon != null) {
                        Image(
                            favicon, contentDescription = null,
                            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)),
                        )
                    } else {
                        Ico(NeoIcon.Globe, size = 36.dp, tint = c.mute)
                    }
                    Text(
                        tab.title.ifBlank { "New tab" }, color = c.mute, fontSize = 13.sp,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    )
                }
            }
        }
    }
}

/** One tab row (list view): favicon, title + URL, close X. */
@Composable
private fun TabRow(state: NeoState, tab: BrowserTab) {    val c = Neo.colors
    val isCurrent = state.currentTabEngineId == tab.engineTabId
    val favicon = tab.engineTabId?.let { state.tabFavicons[it] }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card)
            .then(if (isCurrent) Modifier.border(2.dp, c.pri, RoundedCornerShape(16.dp)) else Modifier)
            // Tap switches to the tab; long-press opens the tab menu
            // (spec 021 A-09: move to group / duplicate / close).
            .combinedClickable(
                onClick = { state.switchTab(tab.id) },
                onLongClick = { tab.engineTabId?.let { state.openGroupPicker(it) } },
            )
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (favicon != null) {
            Image(
                favicon, contentDescription = null,
                modifier = Modifier.size(28.dp).clip(RoundedCornerShape(7.dp)),
            )
        } else {
            Ico(NeoIcon.Globe, size = 24.dp, tint = c.mute)
        }
        Column(Modifier.weight(1f)) {
            Text(
                tab.title.ifBlank { "New tab" }, color = c.ink, fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                tab.url.orEmpty().ifBlank { "New tab" }, color = c.mute, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconBtn(NeoIcon.Close, "Close tab", onClick = { state.closeTab(tab.id) }, tint = c.mute)
    }
}

/**
 * Recently closed (spec 019 §4 — the drawer's section, moved here
 * when the drawer was deleted): the most recent closed tabs, most
 * recent first. Tapping one restores it and closes the switcher so
 * the restored page shows. The host caps the list at 25; the
 * switcher shows the 5 most recent.
 */
/**
 * Recently closed (spec 021 B-03): the FULL list — all entries the
 * host kept (up to 25), not just the 5 most recent. Tapping an entry
 * restores it and closes the switcher.
 */
@Composable
private fun RecentlyClosedSection(state: NeoState) {
    val c = Neo.colors
    val entries = state.recentlyClosedTabs
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card)
            .padding(vertical = 8.dp),
    ) {
        Text(
            "Recently closed (${entries.size})", color = c.mute, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
        )
        for (tab in entries) {
            Row(
                Modifier.fillMaxWidth().clickable {
                    state.restoreClosedTab(tab.engineTabId)
                    state.tabsOpen = false
                }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Ico(NeoIcon.History, size = 20.dp, tint = c.mute)
                Column(Modifier.weight(1f)) {
                    Text(
                        tab.title.ifBlank { "New tab" }, color = c.ink, fontSize = 14.sp,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        tab.url.orEmpty().ifBlank { "New tab" }, color = c.mute, fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

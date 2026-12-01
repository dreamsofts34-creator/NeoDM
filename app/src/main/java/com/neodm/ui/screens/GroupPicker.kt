package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

/**
 * The tab-group picker (spec 013, A5): a bottom sheet opened by
 * long-pressing a tab card in the switcher. It lists the existing
 * groups (tap to move the tab there), "New group" (creates a group
 * and moves the tab into it), and "No group" (takes the tab out of
 * its group). The current group is marked with a check.
 *
 * Groups are NeoDM's own concept: the engine stores the assignment
 * (`TabManager.setGroup`); the name + colour live in `state.tabGroups`.
 */
@Composable
fun GroupPickerSheet(state: NeoState) {
    val c = Neo.colors
    val tabId = state.groupPickerTabId
    val tab = state.tabs.firstOrNull { it.engineTabId == tabId }
    val currentGroupId = tab?.groupId
    Column(
        Modifier.fillMaxWidth().background(c.card, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
            .navigationBarsPadding().imePadding()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Move tab to group",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier.size(36.dp).clip(CircleShape).clickable { state.groupPickerOpen = false },
                contentAlignment = Alignment.Center,
            ) { Ico(NeoIcon.Close, size = 18.dp, tint = c.mute, description = "Close") }
        }
        if (tab != null) {
            Text(
                tab.title,
                fontSize = 14.sp,
                color = c.mute,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
        }
        // New group.
        GroupPickerRow(
            icon = NeoIcon.Plus,
            label = "New group",
            checked = false,
            onClick = {
                if (tabId != null) {
                    // Create the group on the current tab's engine id,
                    // then move this tab into it.
                    val group = state.createGroupForTab(tabId)
                    if (group != null) state.moveTabToGroup(tabId, group.id)
                }
            },
        )
        // Existing groups.
        for (group in state.tabGroups) {
            GroupPickerRow(
                icon = null,
                label = group.name,
                colorHex = group.colorHex,
                checked = group.id == currentGroupId,
                onClick = { if (tabId != null) state.moveTabToGroup(tabId, group.id) },
            )
        }
        // No group (only when the tab is in one).
        if (currentGroupId != null) {
            GroupPickerRow(
                icon = NeoIcon.Close,
                label = "No group",
                checked = false,
                onClick = { if (tabId != null) state.moveTabToGroup(tabId, null) },
            )
        }
        // Duplicate tab (spec 015, §4 — Chrome's tab long-press):
        // a copy of the tab (same URL/title/profile/group).
        GroupPickerRow(
            icon = NeoIcon.Copy,
            label = "Duplicate tab",
            checked = false,
            onClick = {
                if (tabId != null) state.duplicateTab(tabId)
                state.groupPickerOpen = false
            },
        )
        // Close tab (spec 021 A-09 — the long-press tab menu's third
        // action; the card's X already closes, this is the menu path).
        GroupPickerRow(
            icon = NeoIcon.Trash,
            label = "Close tab",
            checked = false,
            onClick = {
                if (tab != null) state.closeTab(tab.id)
                state.groupPickerOpen = false
            },
        )
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun GroupPickerRow(
    icon: NeoIcon?,
    label: String,
    colorHex: Long? = null,
    checked: Boolean,
    onClick: () -> Unit,
) {
    val c = Neo.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (colorHex != null) {
            Box(Modifier.size(14.dp).background(Color(colorHex), CircleShape))
        } else if (icon != null) {
            Ico(icon, size = 20.dp, tint = c.ink)
        }
        Text(
            label,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).padding(start = 12.dp),
        )
        if (checked) Ico(NeoIcon.Check, size = 20.dp, tint = c.pri, description = "Current group")
    }
}

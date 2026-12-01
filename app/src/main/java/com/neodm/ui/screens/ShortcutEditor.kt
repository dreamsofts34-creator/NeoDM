package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.components.PrimaryButton
import com.neodm.ui.components.plainClick
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.isWebLink
import com.neodm.ui.theme.Neo

/**
 * The shortcut editor sheet (spec 013, Phase A) — the real "Add"
 * tile. Name + URL fields; the URL is validated with `isWebLink`
 * (a real http(s) URL, not a guess) and the name must be new. Saving
 * adds the tile to the browser home (persisted by the coordinator via
 * ShortcutStore) and closes the sheet. Custom tiles are listed below
 * with a remove button; built-ins are listed read-only (never
 * removable). Nothing here is a toast-only placeholder.
 */
@Composable
fun ShortcutEditorSheet(state: NeoState, modifier: Modifier = Modifier) {
    if (!state.shortcutEditorOpen) return
    val c = Neo.colors
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(c.card)
            .plainClick {}.navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 26.dp),
    ) {
        androidx.compose.foundation.layout.Box(
            Modifier.align(Alignment.CenterHorizontally).padding(bottom = 16.dp)
                .size(40.dp, 4.dp).background(c.line, CircleShape),
        )
        Text("Add shortcut", fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
        Spacer(Modifier.height(14.dp))
        ShortcutField(
            label = "Name",
            value = name,
            onValueChange = { name = it; error = null },
            placeholder = "e.g. My blog",
        )
        Spacer(Modifier.height(10.dp))
        ShortcutField(
            label = "URL",
            value = url,
            onValueChange = { url = it; error = null },
            placeholder = "https://example.com",
            keyboardType = KeyboardType.Uri,
        )
        if (error != null) {
            Text(
                error!!, color = c.pri, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton(
            "Save shortcut", NeoIcon.Plus,
            onClick = {
                val cleanName = name.trim()
                val cleanUrl = url.trim()
                when {
                    cleanName.isEmpty() -> error = "Enter a name for the shortcut."
                    !isWebLink(cleanUrl) -> error = "Enter a valid link (https://…)."
                    else -> {
                        if (state.addCustomShortcut(cleanName, cleanUrl)) {
                            state.shortcutEditorOpen = false
                        } else {
                            error = "That name is already used."
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        // The user's custom shortcuts (removable) + the built-ins (read-only).
        if (state.customShortcuts.isNotEmpty()) {
            Text(
                "Your shortcuts", fontSize = 16.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 22.dp, bottom = 8.dp),
            )
            for (shortcut in state.customShortcuts) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.size(36.dp).background(c.tone, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            shortcut.name.take(1), color = c.pri,
                            fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(shortcut.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(shortcut.url, color = c.mute, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    androidx.compose.foundation.layout.Box(
                        Modifier.size(36.dp).clip(CircleShape).clickable { state.removeCustomShortcut(shortcut.name) },
                        contentAlignment = Alignment.Center,
                    ) { Ico(NeoIcon.Trash, size = 18.dp, tint = c.mute, description = "Remove shortcut") }
                }
            }
        }
        Text(
            "Built-in shortcuts (Wikipedia, GitHub, …) cannot be removed.",
            color = c.mute, fontSize = 12.sp,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

@Composable
private fun ShortcutField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val c = Neo.colors
    Column {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.mute)
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().height(54.dp)
                .background(c.bg, RoundedCornerShape(16.dp)).padding(start = 16.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = value, onValueChange = onValueChange, singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontWeight = FontWeight.Medium),
                cursorBrush = SolidColor(c.pri),
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                modifier = Modifier.weight(1f),
                decorationBox = { field ->
                    if (value.isEmpty()) Text(placeholder, color = c.mute, maxLines = 1)
                    field()
                },
            )
        }
    }
}

package com.neodm.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.browser.SitePermission
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.model.FileChooserSource
import com.neodm.ui.model.JsDialogKind
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

/**
 * The browser's page-request dialogs (spec 015, §4 — Chrome's prompts).
 * Every dialog answers a real pending WebView request through NeoState
 * (which answers the engine); dismissing a dialog answers "deny" /
 * "cancel" so the page never waits forever. None of these is a toast
 * or a fake — the page's request is genuinely pending until the user
 * answers.
 *
 * Hosted by NeoDmApp (above every screen, so they can appear from any
 * entry point — the same pattern as the warn-before-data / remove
 * confirmations).
 */

/** The site-permission prompt (camera / mic / location) — Chrome's three choices. */
@Composable
fun AddToHomeScreenDialog(state: NeoState) {
    val prefill = state.addToHomeScreenName ?: return
    var name by remember(prefill) { mutableStateOf(prefill) }
    AlertDialog(
        onDismissRequest = { state.cancelAddToHomeScreen() },
        title = { Text("Add to Home screen", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    "A shortcut to this page will be added to your home screen.",
                    fontSize = 14.sp, color = Neo.colors.mute,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { state.confirmAddToHomeScreen(name) },
                enabled = name.trim().isNotBlank(),
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = { state.cancelAddToHomeScreen() }) { Text("Cancel") } },
    )
}

/** The site-permission prompt (camera / mic / location) — Chrome's three choices. */
@Composable
fun BrowserPermissionDialog(state: NeoState) {
    val pending = state.permissionRequest ?: return
    val c = Neo.colors
    val label = when {
        pending.permissions.contains(SitePermission.CAMERA) && pending.permissions.contains(SitePermission.MICROPHONE) ->
            "use your camera and microphone"
        pending.permissions.contains(SitePermission.CAMERA) -> "use your camera"
        pending.permissions.contains(SitePermission.MICROPHONE) -> "use your microphone"
        pending.isGeolocation || pending.permissions.contains(SitePermission.LOCATION) ->
            "know your location"
        else -> "use this feature"
    }
    AlertDialog(
        onDismissRequest = { state.answerPermissionRequest(NeoState.PermissionChoice.NeverAllow) },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val icon = when {
                    pending.permissions.contains(SitePermission.CAMERA) -> NeoIcon.Camera
                    pending.permissions.contains(SitePermission.MICROPHONE) -> NeoIcon.Mic
                    else -> NeoIcon.Location
                }
                Ico(icon, size = 22.dp, tint = c.pri)
                Spacer(Modifier.width(10.dp))
                Text(pending.host, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Text(
                "${pending.host} wants to $label.",
                color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = { state.answerPermissionRequest(NeoState.PermissionChoice.AllowThisTime) }) {
                    Text("Allow this time")
                }
                TextButton(onClick = { state.answerPermissionRequest(NeoState.PermissionChoice.AllowWhileVisiting) }) {
                    Text("Allow while visiting")
                }
                TextButton(onClick = { state.answerPermissionRequest(NeoState.PermissionChoice.NeverAllow) }) {
                    Text("Never allow")
                }
            }
        },
    )
}

/**
 * The tab-creation error (spec 025 H, §12) — tab construction
 * failed, so there is no tab to show. Non-cancelable (no back /
 * tap-outside dismiss — the button is the only way out); the
 * dismiss closes the browser when zero tabs remain.
 */
@Composable
fun TabCreateFailedDialog(state: NeoState) {
    if (!state.tabCreateFailed) return
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Couldn't open tab", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    "The tab couldn't be created. Try again, or close the browser.",
                    color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                )
                // Audit A7: 1DM's dialog content is the error message
                // + the exception class — shown when the failure
                // carried one, so the user (and Debug logs) can tell
                // a broken WebView from a corrupt session.
                state.tabCreateFailedDetail?.let { detail ->
                    Text(
                        detail,
                        color = c.mute, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { state.dismissTabCreateFailed() }) {
                Text("Close")
            }
        },
    )
}

/**
 * Spec 025 H (§15): the ask-before-open-new-tab confirm — the
 * site asked to open a new tab and its per-site `askOpenTab` flag
 * is on. Dismissing is a denial (the held transport is dropped and
 * the tab never opens).
 */
@Composable
fun OpenTabConfirmDialog(state: NeoState) {
    val domain = state.openTabConfirm ?: return
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = { state.dismissOpenTabConfirm() },
        title = { Text("Open new tab?", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "$domain wants to open a new tab.",
                color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = { state.answerOpenTabConfirm(true) }) {
                Text("Allow")
            }
        },
        dismissButton = {
            TextButton(onClick = { state.answerOpenTabConfirm(false) }) {
                Text("Block")
            }
        },
    )
}

/**
 * Spec 025 H (§15): the file-input source choice — the page's input
 * accepts images, so the user picks Camera or Files. Dismissing is
 * a cancel (the file callback is answered with an empty list).
 */
@Composable
fun FileChooserSourceDialog(state: NeoState) {
    val options = state.fileChooserOptions ?: return
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = { state.cancelFileChooser() },
        title = { Text("Choose file", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "Take a photo or pick a file.",
                color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            )
        },
        confirmButton = {
            if (options.offerCamera) {
                TextButton(onClick = { state.answerFileChooserSource(FileChooserSource.CAMERA) }) {
                    Text("Camera")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { state.answerFileChooserSource(FileChooserSource.FILES) }) {
                Text("Files")
            }
        },
    )
}

/**
 * Spec 025 UX-12: no file-picker app is available — the page's file
 * request was already answered empty (it never hangs), and this
 * dialog tells the user how to fix it: enable or install the system
 * Files app. Dismissing just closes the dialog.
 */
@Composable
fun FilePickerUnavailableDialog(state: NeoState) {
    if (!state.filePickerUnavailable) return
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = { state.dismissFilePickerUnavailable() },
        title = { Text("No file picker found", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "No app on this device can pick a file. Enable or install the system Files app, then try again.",
                color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = { state.dismissFilePickerUnavailable() }) {
                Text("OK")
            }
        },
    )
}

/** A page's JS dialog (`alert` / `confirm` / `prompt`) — the native dialog, in NeoDM tokens. */@Composable
fun BrowserJsDialog(state: NeoState) {
    val pending = state.jsDialog ?: return
    val c = Neo.colors
    var promptValue by remember(pending) { mutableStateOf(pending.defaultValue) }
    val title = when (pending.kind) {
        JsDialogKind.Alert -> "Alert"
        JsDialogKind.Confirm -> "Confirm"
        JsDialogKind.Prompt -> "Prompt"
    }
    AlertDialog(
        onDismissRequest = { state.answerJsDialog(null) },
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    pending.message,
                    color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                )
                Text(
                    pending.host,
                    color = c.mute, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (pending.kind == JsDialogKind.Prompt) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = promptValue,
                        onValueChange = { promptValue = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            when (pending.kind) {
                JsDialogKind.Alert -> TextButton(onClick = { state.answerJsDialog("") }) { Text("OK") }
                JsDialogKind.Confirm -> TextButton(onClick = { state.answerJsDialog("") }) { Text("OK") }
                JsDialogKind.Prompt -> TextButton(onClick = { state.answerJsDialog(promptValue) }) { Text("OK") }
            }
        },
        dismissButton = {
            if (pending.kind != JsDialogKind.Alert) {
                TextButton(onClick = { state.answerJsDialog(null) }) { Text("Cancel") }
            }
        },
    )
}

/** A page's HTTP-auth sign-in (a site behind a login wall). */
@Composable
fun BrowserHttpAuthDialog(state: NeoState) {
    val pending = state.httpAuthRequest ?: return
    val c = Neo.colors
    var username by remember(pending) { mutableStateOf("") }
    var password by remember(pending) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { state.answerHttpAuth(null, null) },
        title = { Text("Sign in", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    "${pending.host} requires a username and password.",
                    color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                )
                if (pending.realm.isNotBlank()) {
                    Text(
                        pending.realm,
                        color = c.mute, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { state.answerHttpAuth(username.ifBlank { null }, password.ifBlank { null }) },
            ) { Text("Sign in") }
        },
        dismissButton = {
            TextButton(onClick = { state.answerHttpAuth(null, null) }) { Text("Cancel") }
        },
    )
}

/** A form resubmission (the user went back to a POSTed form). */
@Composable
fun BrowserFormResubmissionDialog(state: NeoState) {
    if (!state.formResubmissionPending) return
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = { state.answerFormResubmission(false) },
        title = { Text("Confirm form resubmission", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "This page needs the form data to be submitted again to show it. " +
                    "Resubmitting may repeat an action (such as a purchase).",
                color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = { state.answerFormResubmission(true) }) { Text("Resubmit") }
        },
        dismissButton = {
            TextButton(onClick = { state.answerFormResubmission(false) }) { Text("Cancel") }
        },
    )
}

/** A non-http(s) URL (an app link) — the user confirms before the external app opens. */
@Composable
fun BrowserExternalUrlDialog(state: NeoState) {
    val url = state.externalUrlRequest ?: return
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = { state.answerExternalUrl(false) },
        title = { Text("Open in another app?", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "This link opens another app:\n$url",
                color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = { state.answerExternalUrl(true) }) { Text("Open") }
        },
        dismissButton = {
            TextButton(onClick = { state.answerExternalUrl(false) }) { Text("Cancel") }
        },
    )
}

/**
 * The back/forward history menu (spec 015, §4 — Chrome's long-press
 * Back/Forward): the tab's history, the current page highlighted;
 * tapping an entry jumps to it.
 */
@Composable
fun BackForwardMenu(state: NeoState) {
    if (!state.backForwardMenuOpen) return
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = { state.backForwardMenuOpen = false },
        title = { Text("History", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp),
            ) {
                state.backForwardEntries.forEachIndexed { index, entry ->
                    val isCurrent = index == state.backForwardCurrentIndex
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .clickable { state.jumpToHistoryEntry(entry.url) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Ico(
                            if (isCurrent) NeoIcon.Check else NeoIcon.Clock,
                            size = 18.dp,
                            tint = if (isCurrent) c.pri else c.mute,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.title?.takeIf { it.isNotBlank() } ?: entry.url,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Text(
                                entry.url,
                                color = c.mute, fontSize = 12.sp,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { state.backForwardMenuOpen = false }) { Text("Close") }
        },
    )
}

@Composable
fun ClearBrowsingDataDialog(state: NeoState) {
    if (!state.clearDataDialogOpen) return
    val c = Neo.colors
    var range by remember { mutableStateOf(NeoState.ClearDataRange.AllTime) }
    var history by remember { mutableStateOf(true) }
    var cookies by remember { mutableStateOf(true) }
    var cache by remember { mutableStateOf(true) }
    var rangeMenuOpen by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { state.clearDataDialogOpen = false },
        title = { Text("Clear browsing data", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text("Time range", color = c.mute, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Box {
                    TextButton(onClick = { rangeMenuOpen = true }) { Text(range.label) }
                    androidx.compose.material3.DropdownMenu(
                        expanded = rangeMenuOpen,
                        onDismissRequest = { rangeMenuOpen = false },
                    ) {
                        NeoState.ClearDataRange.values().forEach { option ->
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(option.label) },
                                onClick = { range = option; rangeMenuOpen = false },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                ClearDataCheckRow("Browsing history", history) { history = it }
                ClearDataCheckRow("Cookies and site data", cookies) { cookies = it }
                ClearDataCheckRow("Cached images and files", cache) { cache = it }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Cookies and cached files are cleared completely. History is cleared for the selected time range.",
                    color = c.mute, fontSize = 12.sp, lineHeight = 17.sp,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = history || cookies || cache,
                onClick = { state.confirmClearBrowsingData(range, history, cookies, cache) },
            ) { Text("Clear data") }
        },
        dismissButton = {
            TextButton(onClick = { state.clearDataDialogOpen = false }) { Text("Cancel") }
        },
    )
}

@Composable
private fun ClearDataCheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
    ) {
        androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 13.sp)
    }
}

/** A link wants to open another app (spec 019 — the core resolved the apps). */
@Composable
fun BrowserAppLaunchDialog(state: NeoState) {
    val options = state.appLaunchOptions ?: return
    val c = Neo.colors
    var remember by remember(options) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { state.answerAppLaunch(null, false) },
        title = { Text("Open in another app?", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    if (options.size == 1) "This link opens ${options[0].label}."
                    else "Choose an app to open this link:",
                    color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                )
                Spacer(Modifier.height(8.dp))
                options.forEachIndexed { index, option ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .clickable { state.answerAppLaunch(index, remember) }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val iconBitmap = remember(option) {
                            option.icon?.let { drawable ->
                                runCatching {
                                    val width = drawable.intrinsicWidth.coerceAtLeast(1)
                                    val height = drawable.intrinsicHeight.coerceAtLeast(1)
                                    val bitmap = android.graphics.Bitmap.createBitmap(
                                        width, height, android.graphics.Bitmap.Config.ARGB_8888,
                                    )
                                    val canvas = android.graphics.Canvas(bitmap)
                                    drawable.setBounds(0, 0, canvas.width, canvas.height)
                                    drawable.draw(canvas)
                                    bitmap.asImageBitmap()
                                }.getOrNull()
                            }
                        }
                        if (iconBitmap != null) {
                            androidx.compose.foundation.Image(
                                bitmap = iconBitmap,
                                contentDescription = null,
                                modifier = Modifier.width(28.dp).height(28.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                        } else {
                            Ico(NeoIcon.ExternalLink, size = 22.dp, tint = c.mute)
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(option.label, fontWeight = FontWeight.Medium)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { remember = !remember }
                        .padding(vertical = 4.dp),
                ) {
                    androidx.compose.material3.Checkbox(
                        checked = remember,
                        onCheckedChange = { remember = it },
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Remember my choice for this site", fontSize = 13.sp)
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { state.answerAppLaunch(null, false) }) { Text("Stay here") }
        },
    )
}

/** A blob download is about to be fetched (spec 019 — BlobHook pre-confirm). */
@Composable
fun BrowserBlobDownloadConfirmDialog(state: NeoState) {
    val pending = state.blobConfirmRequest ?: return
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = { state.answerBlobDownloadConfirm(false) },
        title = { Text("Download file?", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "Download ${pending.filename} (${pending.fileType}, ${pending.size})?",
                color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = { state.answerBlobDownloadConfirm(true) }) { Text("Download") }
        },
        dismissButton = {
            TextButton(onClick = { state.answerBlobDownloadConfirm(false) }) { Text("Cancel") }
        },
    )
}

/** A `file://` URL was blocked (spec 019 — the core asks before loading it). */
@Composable
fun BrowserBlockedLocalFileDialog(state: NeoState) {
    if (!state.blockedLocalFilePending) return
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = { state.answerBlockedLocalFile(false) },
        title = { Text("Open a local file?", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "This page wants to open a file on your device. " +
                    "Only continue if you trust this page.",
                color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = { state.answerBlockedLocalFile(true) }) { Text("Open file") }
        },
        dismissButton = {
            TextButton(onClick = { state.answerBlockedLocalFile(false) }) { Text("Cancel") }
        },
    )
}

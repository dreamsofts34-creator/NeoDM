package com.neodm.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.fulguris.pipeline.InterceptedResource
import com.dreamsofts.neodm.neo.FulgurisBrowserHost
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo
import kotlinx.coroutines.launch
import java.util.Base64

/**
 * The PageResourceList (spec 025 Batch F, §6): every resource the
 * pipeline intercepted on the current tab, in arrival order — URL,
 * method, type hint, and whether the ad-blocker blocked it. A
 * per-row "Preview" fetches the first bytes of the resource
 * (UX-31) and shows them as UTF-8, hex, or base64.
 *
 * OUR design language; the 1DM flow (plain "all resources" list
 * + byte preview), not 1DM's layout.
 */
@Composable
fun PageResourceListScreen(state: NeoState, host: FulgurisBrowserHost) {
    val c = Neo.colors
    val scope = rememberCoroutineScope()
    val resources = host.currentResourceList()
    var previewUrl by remember { mutableStateOf<String?>(null) }
    var previewBytes by remember { mutableStateOf<ByteArray?>(null) }
    var previewEncoding by remember { mutableStateOf(PreviewEncoding.UTF8) }
    var previewLoading by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().background(c.bg)
            .statusBarsPadding().navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.layout.Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(c.pri),
                    contentAlignment = Alignment.Center,
                ) { Ico(NeoIcon.List, tint = Color.White, description = "Page resources") }
                Column(Modifier.padding(start = 12.dp)) {
                    Text("Page resources", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${resources.size} requests on this page",
                        fontSize = 12.sp,
                        color = c.mute,
                    )
                }
            }
            IconBtn(NeoIcon.Close, "Close Page resources", onClick = { state.closePageResources() })
        }
        Spacer(Modifier.height(12.dp))
        if (resources.isEmpty()) {
            Spacer(Modifier.height(24.dp))
            Text(
                "No resources captured on this page yet. Load a page and come back here.",
                color = c.mute,
                fontSize = 14.sp,
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                items(resources, key = { it.url + it.method }) { resource ->
                    PageResourceRow(
                        resource = resource,
                        onPreview = {
                            previewUrl = resource.url
                            previewBytes = null
                            previewLoading = true
                            scope.launch {
                                previewBytes = host.fetchResourcePreview(resource.url, PREVIEW_MAX_BYTES)
                                previewLoading = false
                            }
                        },
                    )
                }
            }
        }
    }

    if (previewUrl != null) {
        BytePreviewDialog(
            url = previewUrl!!,
            bytes = previewBytes,
            loading = previewLoading,
            encoding = previewEncoding,
            onEncodingChange = { previewEncoding = it },
            onDismiss = { previewUrl = null },
        )
    }
}

/** The byte-preview size (UX-31): the first 512 bytes of the resource. */
private const val PREVIEW_MAX_BYTES: Int = 512

private enum class PreviewEncoding(val label: String) {
    UTF8("UTF-8"),
    HEX("Hex"),
    BASE64("Base64"),
}

@Composable
private fun PageResourceRow(
    resource: InterceptedResource,
    onPreview: () -> Unit,
) {
    val c = Neo.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                resource.url,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                buildString {
                    append(resource.method)
                    append(" · ${resource.typeHint.name.lowercase()}")
                    if (resource.isMainFrame) append(" · main frame")
                    if (resource.isSubdocument) append(" · iframe")
                    if (resource.blocked) append(" · blocked${resource.rule?.let { " ($it)" } ?: ""}")
                },
                fontSize = 12.sp,
                color = if (resource.blocked) c.pri else c.mute,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OutlinedButton(onClick = onPreview) {
            Text("Preview", color = c.pri, fontSize = 13.sp)
        }
    }
}

/**
 * The byte preview (UX-31): the first bytes of the resource, as
 * UTF-8 text, hex, or base64. The fetch is a plain GET of at most
 * [PREVIEW_MAX_BYTES] bytes; a failed fetch says so instead of
 * showing stale data.
 */
@Composable
private fun BytePreviewDialog(
    url: String,
    bytes: ByteArray?,
    loading: Boolean,
    encoding: PreviewEncoding,
    onEncodingChange: (PreviewEncoding) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Neo.colors
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Preview", fontSize = 18.sp) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(url, fontSize = 12.sp, color = c.mute, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    PreviewEncoding.entries.forEach { option ->
                        OutlinedButton(
                            onClick = { onEncodingChange(option) },
                            colors = if (encoding == option) {
                                androidx.compose.material3.ButtonDefaults.outlinedButtonColors(containerColor = c.priTint)
                            } else {
                                androidx.compose.material3.ButtonDefaults.outlinedButtonColors()
                            },
                        ) { Text(option.label, color = c.pri, fontSize = 12.sp) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                when {
                    loading -> Text("Fetching…", color = c.mute, fontSize = 14.sp)
                    bytes == null -> Text("Could not fetch this resource.", color = c.pri, fontSize = 14.sp)
                    bytes.isEmpty() -> Text("The resource is empty.", color = c.mute, fontSize = 14.sp)
                    else -> Text(
                        when (encoding) {
                            PreviewEncoding.UTF8 -> String(bytes, Charsets.UTF_8)
                            PreviewEncoding.HEX -> bytes.joinToString("") { "%02x".format(it) }
                            PreviewEncoding.BASE64 -> Base64.getEncoder().encodeToString(bytes)
                        },
                        fontSize = 13.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done", color = c.pri) }
        },
    )
}

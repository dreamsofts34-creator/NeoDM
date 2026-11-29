package com.dreamsofts.neodm.ui.settings

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.R
import com.dreamsofts.neodm.mcp.PairingManager
import com.dreamsofts.neodm.mcp.PairingOffer
import com.google.zxing.BarcodeFormat
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Phase 7.5 (T065, FR-741/FR-743, contracts §10): "Connect to Muse".
 *
 * Generates the single-use pairing key (link + key as text and QR),
 * shows the connected client with Disconnect, and the last-pairing
 * time. The screen takes the narrow state it needs — the
 * [PairingManager], the `mcp_last_pairing_at` flow, and the server
 * base URL (null while the MCP server is down: pairing stays
 * disabled instead of showing a key to nowhere).
 *
 * The QR encodes the pairing link (`<base>/connect?device=<id>&key=
 * <pairing-key>`); the per-device token never appears here (§10.7).
 * Pairing a new device disconnects the current one (FR-746) — the
 * screen says so before the user taps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MuseConnectScreen(
    pairingManager: PairingManager,
    lastPairingAt: Flow<Long?>,
    baseUrl: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val devices by pairingManager.observeDevices().collectAsState(initial = emptyList())
    val lastPaired by lastPairingAt.collectAsState(initial = null)
    val offer by pairingManager.pendingOffer.collectAsState()

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.muse_connect_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.muse_connect_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (devices.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.muse_connect_intro),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Button(
                                onClick = {
                                    val url = baseUrl ?: return@Button
                                    scope.launch { pairingManager.startPairing(url) }
                                },
                                enabled = baseUrl != null,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.muse_connect_generate))
                            }
                            if (baseUrl == null) {
                                Text(
                                    text = stringResource(R.string.muse_connect_server_down),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                offer?.let { current ->
                    item {
                        OfferCard(
                            offer = current,
                            onCopyLink = { clipboard.setText(AnnotatedString(current.link)) },
                            onCopyKey = { clipboard.setText(AnnotatedString(current.key)) },
                            onNewKey = {
                                val url = baseUrl ?: return@OfferCard
                                scope.launch { pairingManager.startPairing(url) }
                            },
                        )
                    }
                }
            } else {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.muse_connect_connected),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            for (device in devices) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column {
                                        Text(
                                            text = device.displayName,
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Text(
                                            text = device.transport,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                pairingManager.disconnect(device.id)
                                            }
                                        },
                                    ) {
                                        Text(stringResource(R.string.muse_connect_disconnect))
                                    }
                                }
                            }
                            lastPaired?.let { at ->
                                Text(
                                    text = stringResource(
                                        R.string.muse_connect_last_paired,
                                        formatDateTime(at),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.muse_connect_pair_new_note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = {
                                    val url = baseUrl ?: return@OutlinedButton
                                    scope.launch { pairingManager.startPairing(url) }
                                },
                                enabled = baseUrl != null,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.muse_connect_pair_new))
                            }
                        }
                    }
                }
                offer?.let { current ->
                    item {
                        OfferCard(
                            offer = current,
                            onCopyLink = { clipboard.setText(AnnotatedString(current.link)) },
                            onCopyKey = { clipboard.setText(AnnotatedString(current.key)) },
                            onNewKey = {
                                val url = baseUrl ?: return@OfferCard
                                scope.launch { pairingManager.startPairing(url) }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfferCard(
    offer: PairingOffer,
    onCopyLink: () -> Unit,
    onCopyKey: () -> Unit,
    onNewKey: () -> Unit,
) {
    val qrBitmap = remember(offer.link) {
        qrBitMatrix(offer.link)?.toImageBitmap()
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.muse_connect_link_label),
                style = MaterialTheme.typography.titleMedium,
            )
            SelectionContainer {
                Text(
                    text = offer.link,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            OutlinedButton(onClick = onCopyLink, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.muse_connect_copy_link))
            }
            Text(
                text = stringResource(R.string.muse_connect_key_label),
                style = MaterialTheme.typography.titleMedium,
            )
            SelectionContainer {
                Text(
                    text = offer.key,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
            }
            OutlinedButton(onClick = onCopyKey, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.muse_connect_copy_key))
            }
            if (qrBitmap != null) {
                Image(
                    bitmap = qrBitmap,
                    contentDescription = stringResource(R.string.muse_connect_qr_desc),
                    modifier = Modifier.size(240.dp).align(Alignment.CenterHorizontally),
                )
            }
            Text(
                text = stringResource(
                    R.string.muse_connect_expires,
                    formatTime(offer.expiresAtMs),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onNewKey, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.muse_connect_new_key))
            }
        }
    }
}

/** QR generation only — pure ZXing, JVM-testable (T063 asserts the link, not the bitmap). */
internal fun qrBitMatrix(content: String, size: Int = 512): BitMatrix? =
    runCatching {
        QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
    }.getOrNull()

internal fun BitMatrix.toImageBitmap(): ImageBitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    for (x in 0 until width) {
        for (y in 0 until height) {
            bitmap.setPixel(
                x,
                y,
                if (get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE,
            )
        }
    }
    return bitmap.asImageBitmap()
}

internal fun formatTime(epochMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.US).format(Date(epochMs))

internal fun formatDateTime(epochMs: Long): String =
    SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(Date(epochMs))

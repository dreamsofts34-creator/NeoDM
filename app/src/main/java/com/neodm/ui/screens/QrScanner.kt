package com.neodm.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.components.plainClick
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.SearchEngines
import com.neodm.ui.model.isWebLink
import com.neodm.ui.theme.Neo

/**
 * The real QR scanner (spec 013, Phase A) — CameraX preview + ML Kit
 * Barcode Scanning, on-device only (no network, no image leaves the
 * device). Opened from the omnibox scan icon. A scanned URL loads in
 * the current tab; any other text searches with the configured engine.
 * The camera permission is requested on first use; a denial shows an
 * honest message (no fake viewfinder). The scanner stops the moment a
 * code is read (one scan = one navigation).
 */
@Composable
fun QrScanner(state: NeoState, modifier: Modifier = Modifier) {
    if (!state.qrScannerOpen) return
    val c = Neo.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var scanned by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        if (!granted) error = "Camera permission is needed to scan QR codes."
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    Box(
        modifier.fillMaxSize().background(Color.Black).plainClick {},
    ) {
        if (hasPermission && error == null) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                        cameraProviderFuture.addListener(
                            {
                                val cameraProvider = cameraProviderFuture.get()
                                val preview = Preview.Builder().build().also {
                                    it.setSurfaceProvider(surfaceProvider)
                                }
                                val scanner = BarcodeScanning.getClient(
                                    BarcodeScannerOptions.Builder()
                                        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                                        .build(),
                                )
                                val analysis = ImageAnalysis.Builder()
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                analysis.setAnalyzer(ContextCompat.getMainExecutor(ctx)) { imageProxy ->
                                    if (!scanned) analyze(imageProxy, scanner) { raw ->
                                        scanned = true
                                        state.qrScannerOpen = false
                                        val text = raw.trim()
                                        val url = when {
                                            isWebLink(text) -> text
                                            SearchEngines.looksLikeUrl(text) ->
                                                SearchEngines.resolveInput(state.searchEngineId, text)
                                            else -> SearchEngines.searchUrl(state.searchEngineId, text)
                                        }
                                        state.openUrl(url)
                                    } else {
                                        imageProxy.close()
                                    }
                                }
                                try {
                                    cameraProvider.unbindAll()
                                    cameraProvider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        analysis,
                                    )
                                } catch (_: Exception) {
                                    error = "The camera could not be started."
                                }
                            },
                            ContextCompat.getMainExecutor(ctx),
                        )
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            // The scan frame (a guide, not a fake viewfinder).
            Box(
                Modifier.align(Alignment.Center).size(240.dp)
                    .border(2.dp, Color.White, RoundedCornerShape(24.dp)),
            )
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "Point at a QR code", color = Color.White, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "A link opens in the browser; other text searches.",
                    color = Color.White.copy(alpha = .7f), fontSize = 13.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        } else if (error != null) {
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    error!!, color = Color.White, fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    "Grant the camera permission in Settings to scan.",
                    color = Color.White.copy(alpha = .7f), fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(top = 16.dp, end = 16.dp)
                .statusBarsPadding(),
        ) {
            IconBtn(
                NeoIcon.Close, "Close scanner",
                onClick = { state.qrScannerOpen = false },
                tint = Color.White,
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose { scanned = false }
    }
}

/** Runs one frame through ML Kit; calls [onResult] with the first QR value found. */
// Spec 022 (L-4): `imageProxy.image` is experimental, but in this
// CameraX version `ExperimentalGetImage` is a plain marker, not a
// `@RequiresOptIn` annotation — `@OptIn` has no effect (the compiler
// warns as much) and marking the API experimental would cascade the
// marker through QrScanner into its callers. The analyzer is ML Kit's
// documented path, so the lint check is suppressed here with cause.
@Suppress("UnsafeOptInUsageError")
private fun analyze(
    imageProxy: ImageProxy,
    scanner: com.google.mlkit.vision.barcode.BarcodeScanner,
    onResult: (String) -> Unit,
) {
    val mediaImage = imageProxy.image
    if (mediaImage == null) {
        imageProxy.close()
        return
    }
    val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
    scanner.process(image)
        .addOnSuccessListener { barcodes ->
            val raw = barcodes.firstOrNull()?.rawValue
            if (raw != null) onResult(raw)
        }
        .addOnCompleteListener { imageProxy.close() }
}

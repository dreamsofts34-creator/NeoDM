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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The testable seam for the scanner lifecycle (build-13 phone crash,
 * 2026-12-11): the guard that stops the analyzer the moment the
 * screen closes, so no frame is ever submitted to a closed ML Kit
 * client and no result ever navigates after close. Pure Kotlin, no
 * CameraX / ML Kit — [QrScanGuardTest] pins it on the JVM.
 *
 * The crash was an NPE inside ML Kit (`ImageAnalysisAbstractAnalyzer`
 * lambda → `com.google.mlkit.vision.barcode.internal.zzg.zzb`)
 * because the old code created the scanner in the `AndroidView`
 * factory, never `close()`d it, never unbound the camera, ran the
 * analyzer on the MAIN executor, and let the async `process()` result
 * navigate after the screen had closed. The documented pattern
 * (CameraX + ML Kit docs; react-native-qr-camera-pro performance
 * doc): create the client once, `close()` it on dispose, `unbindAll()`
 * on dispose, run the analyzer on a single background executor, and
 * close the `ImageProxy` on every path.
 */
class QrScanGuard {
    private val closed = AtomicBoolean(false)
    private val delivered = AtomicBoolean(false)

    /** True once [close] ran — no frame or result may proceed. */
    fun isClosed(): Boolean = closed.get()

    /**
     * True for a frame accepted while the scanner is open and no
     * result has been delivered yet. Frames arriving after close —
     * or after a result — are rejected (the caller closes the
     * `ImageProxy` at once).
     */
    fun tryAcceptFrame(): Boolean = !closed.get() && !delivered.get()

    /**
     * True exactly once, for the first result delivered while the
     * scanner is open. A late `process()` completion (after close,
     * or a second code in flight) returns false and must not
     * navigate.
     */
    fun tryDeliver(): Boolean = !closed.get() && delivered.compareAndSet(false, true)

    /** Idempotent: marks the session closed; safe to call twice. */
    fun close() {
        closed.set(true)
    }
}

/**
 * The real QR scanner (spec 013, Phase A) — CameraX preview + ML Kit
 * Barcode Scanning, on-device only (no network, no image leaves the
 * device). Opened from the omnibox scan icon. A scanned URL loads in
 * the current tab; any other text searches with the configured engine.
 * The camera permission is requested on first use; a denial shows an
 * honest message (no fake viewfinder). The scanner stops the moment a
 * code is read (one scan = one navigation).
 *
 * Lifecycle (build-13 crash fix): the ML Kit client is created once
 * per composition and `close()`d in `DisposableEffect.onDispose`,
 * together with `cameraProvider.unbindAll()` and the analyzer
 * executor shutdown — the analyzer can never outlive the screen.
 * The provider-future listener re-checks the guard before binding,
 * so a late future completion after dispose binds nothing.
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
    var error by remember { mutableStateOf<String?>(null) }

    // Build-13 crash fix: one client per composition (created here,
    // not in the AndroidView factory, so onDispose can close it), one
    // guard, one analyzer executor. The guard is the single source of
    // truth for "the screen is still open".
    val guard = remember { QrScanGuard() }
    val scanner = remember {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build(),
        )
    }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val mainExecutor = remember { ContextCompat.getMainExecutor(context) }
    // The bound provider, so onDispose can unbind it. Read at dispose
    // time (the State object is captured, `.value` is read on call).
    val cameraProviderRef = remember { mutableStateOf<ProcessCameraProvider?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        if (!granted) error = "Camera permission is needed to scan QR codes."
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    // Build-13 crash fix: the whole camera session ends here — guard
    // closes first (no new frame / result can pass from this point),
    // then the camera unbinds (the analyzer stops), then the ML Kit
    // client closes, then the analyzer executor shuts down. The
    // order matters: closing the guard first is what keeps a frame
    // already in flight from navigating after the client is gone.
    DisposableEffect(Unit) {
        onDispose {
            guard.close()
            runCatching { cameraProviderRef.value?.unbindAll() }
            runCatching { scanner.close() }
            cameraExecutor.shutdown()
        }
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
                                // The future can complete after the
                                // screen closed — bind nothing then.
                                if (guard.isClosed()) return@addListener
                                val cameraProvider = cameraProviderFuture.get()
                                val preview = Preview.Builder().build().also {
                                    it.setSurfaceProvider(surfaceProvider)
                                }
                                val analysis = ImageAnalysis.Builder()
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                // The analyzer runs on the background
                                // executor, never the main executor
                                // (the old main-executor analyzer is
                                // what put the ML Kit crash on the
                                // main thread). ML Kit callbacks arrive
                                // on this executor; the navigation
                                // below re-posts to Main.
                                analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                    if (!guard.tryAcceptFrame()) {
                                        imageProxy.close()
                                        return@setAnalyzer
                                    }
                                    analyze(imageProxy, scanner) { raw ->
                                        mainExecutor.execute {
                                            if (!guard.tryDeliver()) return@execute
                                            state.qrScannerOpen = false
                                            val text = raw.trim()
                                            val url = when {
                                                isWebLink(text) -> text
                                                SearchEngines.looksLikeUrl(text) ->
                                                    SearchEngines.resolveInput(state.searchEngineId, text)
                                                else -> SearchEngines.searchUrl(state.searchEngineId, text)
                                            }
                                            state.openUrl(url)
                                        }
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
                                    cameraProviderRef.value = cameraProvider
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
    // Build-13 crash fix: `process()` on a closed client throws
    // synchronously — without this catch the ImageProxy would leak
    // (no Task exists to complete-listener it) and the analyzer
    // would die. The guard normally prevents this; the catch is the
    // backstop for the close/submit race.
    val task = try {
        scanner.process(image)
    } catch (_: Exception) {
        imageProxy.close()
        return
    }
    task
        .addOnSuccessListener { barcodes ->
            val raw = barcodes.firstOrNull()?.rawValue
            if (raw != null) onResult(raw)
        }
        .addOnCompleteListener { imageProxy.close() }
}

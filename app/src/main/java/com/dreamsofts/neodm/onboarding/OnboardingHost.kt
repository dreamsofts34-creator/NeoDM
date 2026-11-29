package com.dreamsofts.neodm.onboarding

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.downloads.ui.OnboardingScreen
import com.dreamsofts.neodm.downloads.ui.OnboardingStep
import com.dreamsofts.neodm.downloads.ui.OnboardingSteps
import kotlinx.coroutines.launch

/**
 * Onboarding host (Phase 3.9, FR-3.9-01/02/03, T065): owns the
 * current step and the finish/skip path; the screen renders the step.
 *
 * - Finish (Get started on the last step) or Skip (any step) marks
 *   the flow completed in [OnboardingStore] and calls [onFinished] —
 *   the caller then shows Downloads. Skipping never blocks Downloads.
 * - The notification permission is requested only from the
 *   NOTIFICATIONS step's button, after its context — never before,
 *   never automatically.
 * - NIA defaults OFF (the toggle writes [EngineSettings.niaEnabled]
 *   only when the user turns it on); crash reporting defaults OFF;
 *   analytics is never offered and stays OFF.
 */
@Composable
fun OnboardingHost(
    store: OnboardingStore,
    settings: EngineSettings,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stepIndex by remember { mutableStateOf(0) }
    val step = OnboardingSteps.ALL[stepIndex]
    val niaEnabled by settings.niaEnabled.collectAsState(initial = false)
    val crashOptIn by settings.crashReportingOptIn.collectAsState(initial = false)

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* result is informational; the flow continues either way */ }

    fun finish() {
        scope.launch {
            store.setOnboardingCompleted()
            onFinished()
        }
    }

    fun next() {
        if (stepIndex >= OnboardingSteps.ALL.lastIndex) finish()
        else stepIndex++
    }

    OnboardingScreen(
        step = step,
        niaEnabled = niaEnabled,
        onNiaChange = { scope.launch { settings.setNiaEnabled(it) } },
        crashOptIn = crashOptIn,
        onCrashOptInChange = { scope.launch { settings.setCrashReportingOptIn(it) } },
        onRequestNotificationPermission = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        onPrivacyPolicy = {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_POLICY_URL)),
            )
        },
        onNext = ::next,
        onSkip = ::finish,
        modifier = modifier,
    )
}

/**
 * Privacy-policy URL placeholder (FR-3.9-02): the real URL is an
 * owner decision — this `.example` link is not a real site and must
 * be replaced before release. Recorded as an open item in the
 * Phase 3 lane-C final report.
 */
private const val PRIVACY_POLICY_URL: String = "https://dreamsofts.example/privacy"

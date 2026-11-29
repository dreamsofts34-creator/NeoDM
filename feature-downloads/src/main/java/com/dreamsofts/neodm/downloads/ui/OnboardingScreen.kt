package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/**
 * Onboarding steps (Phase 3.9, FR-3.9-01/02/03, contracts §9.1/9.2/9.3).
 *
 * At most 4 steps, shown once. The order is the contract: the
 * notification permission is asked only after its context appears
 * (the NOTIFICATIONS step explains why, then offers the request) —
 * no permission is requested before its context. NIA is offered
 * default OFF; crash reporting is opt-in (Play vitals only);
 * analytics stays OFF.
 */
enum class OnboardingStep {
    WELCOME,
    NOTIFICATIONS,
    PRIVACY,
    DONE,
}

object OnboardingSteps {
    /** The whole flow, in order — at most 4 steps (contracts §9.1). */
    val ALL: List<OnboardingStep> = listOf(
        OnboardingStep.WELCOME,
        OnboardingStep.NOTIFICATIONS,
        OnboardingStep.PRIVACY,
        OnboardingStep.DONE,
    )

    /** The notification-permission step comes after the welcome context. */
    val NOTIFICATION_STEP_INDEX: Int = ALL.indexOf(OnboardingStep.NOTIFICATIONS)
}

/**
 * One onboarding step. State is hoisted: the host owns the current
 * step, the NIA/crash toggles, and the permission request — this
 * screen never requests a permission itself.
 */
@Composable
fun OnboardingScreen(
    step: OnboardingStep,
    niaEnabled: Boolean,
    onNiaChange: (Boolean) -> Unit,
    crashOptIn: Boolean,
    onCrashOptInChange: (Boolean) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onPrivacyPolicy: () -> Unit,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (step) {
            OnboardingStep.WELCOME -> {
                Text(stringResource(R.string.onboarding_welcome), style = MaterialTheme.typography.headlineMedium)
                Text(
                    stringResource(R.string.onboarding_welcome_body),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    "Downloads are yours — NeoDM never uploads your files anywhere.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OnboardingStep.NOTIFICATIONS -> {
                Text(stringResource(R.string.onboarding_stay_informed), style = MaterialTheme.typography.headlineMedium)
                Text(
                    stringResource(R.string.onboarding_notifications_body),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Button(
                    onClick = onRequestNotificationPermission,
                    modifier = Modifier.semantics { contentDescription = context.getString(R.string.onboarding_allow_notifications) },
                ) { Text(stringResource(R.string.onboarding_allow_notifications)) }
            }
            OnboardingStep.PRIVACY -> {
                Text(stringResource(R.string.onboarding_privacy), style = MaterialTheme.typography.headlineMedium)
                TextButton(onClick = onPrivacyPolicy) { Text(stringResource(R.string.onboarding_privacy_policy)) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.onboarding_nia))
                    Switch(
                        checked = niaEnabled,
                        onCheckedChange = onNiaChange,
                        modifier = Modifier.semantics { contentDescription = context.getString(R.string.onboarding_nia_desc) },
                    )
                }
                Text(
                    "Off by default. When on, NeoDM adapts to your network " +
                        "and device, on-device only.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.onboarding_crash_reporting))
                    Switch(
                        checked = crashOptIn,
                        onCheckedChange = onCrashOptInChange,
                        modifier = Modifier.semantics { contentDescription = context.getString(R.string.onboarding_crash_reporting) },
                    )
                }
                Text(
                    "Off by default. When on, only Play vitals crash reports " +
                        "are shared. Analytics stays off.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OnboardingStep.DONE -> {
                Text(stringResource(R.string.postprocess_ready), style = MaterialTheme.typography.headlineMedium)
                Text(
                    "You're set. Add a link to start your first download.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(onClick = onSkip) { Text(stringResource(R.string.common_skip)) }
            Button(onClick = onNext) {
                Text(if (step == OnboardingStep.DONE) "Get started" else "Next")
            }
        }
    }
}

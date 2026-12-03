package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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

/** The step's hero icon — a library icon (material-icons-core), never an invented asset. */
private fun OnboardingStep.heroIcon(): ImageVector =
    when (this) {
        OnboardingStep.WELCOME -> Icons.Filled.Home
        OnboardingStep.NOTIFICATIONS -> Icons.Filled.Notifications
        OnboardingStep.PRIVACY -> Icons.Filled.Lock
        OnboardingStep.DONE -> Icons.Filled.CheckCircle
    }

/**
 * One onboarding step. State is hoisted: the host owns the current
 * step, the crash toggle, and the permission request — this screen
 * never requests a permission itself.
 *
 * Layout (E2E run 2, UI-3): the standard value-carousel slide
 * pattern read on Mobbin (Appetite UI, "Mobile onboarding screen
 * patterns": a Welcome slide is one illustration, a headline, a
 * line of copy, pager dots, and Get started / Skip for now) — a
 * centred hero badge, headline + copy, a pager-dot indicator with
 * a step count, and Skip / Next pinned at the bottom. No
 * illustration asset is invented: the hero is the step's library
 * icon in a token-tinted circle (xiry, "How to Design Better
 * Onboarding": use iconography as the visual cue; show a progress
 * indicator for multi-step flows). All copy and behaviour are
 * unchanged; only the balance changed.
 */
@Composable
fun OnboardingScreen(
    step: OnboardingStep,
    crashOptIn: Boolean,
    onCrashOptInChange: (Boolean) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onPrivacyPolicy: () -> Unit,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val stepIndex = OnboardingSteps.ALL.indexOf(step)
    val totalSteps = OnboardingSteps.ALL.size
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
    ) {
        // Hero zone — takes the free height, so the content no
        // longer crowds the top third while the bottom sits empty.
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(160.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = step.heroIcon(),
                    // Decorative: the headline below carries the meaning.
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (step) {
                OnboardingStep.WELCOME -> {
                    Text(
                        stringResource(R.string.onboarding_welcome),
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        stringResource(R.string.onboarding_welcome_body),
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "Downloads are yours — NeoDM never uploads your files anywhere.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                OnboardingStep.NOTIFICATIONS -> {
                    Text(
                        stringResource(R.string.onboarding_stay_informed),
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        stringResource(R.string.onboarding_notifications_body),
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                    Button(
                        onClick = onRequestNotificationPermission,
                        modifier = Modifier.semantics { contentDescription = context.getString(R.string.onboarding_allow_notifications) },
                    ) { Text(stringResource(R.string.onboarding_allow_notifications)) }
                }
                OnboardingStep.PRIVACY -> {
                    Text(
                        stringResource(R.string.onboarding_privacy),
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center,
                    )
                    TextButton(onClick = onPrivacyPolicy) { Text(stringResource(R.string.onboarding_privacy_policy)) }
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
                        textAlign = TextAlign.Center,
                    )
                }
                OnboardingStep.DONE -> {
                    Text(
                        stringResource(R.string.postprocess_ready),
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "You're set. Add a link to start your first download.",
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        // Step indicator — the active dot is a wide pill, the rest
        // are small dots (the carousel pattern's standard), plus a
        // step count so the position is readable without colour.
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Step ${stepIndex + 1} of $totalSteps",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (i in 0 until totalSteps) {
                    Box(
                        modifier = Modifier
                            .width(if (i == stepIndex) 22.dp else 7.dp)
                            .height(7.dp)
                            .clip(CircleShape)
                            .background(
                                if (i == stepIndex) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                                },
                            ),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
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

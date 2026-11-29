package com.dreamsofts.neodm.privacy

import android.content.Context
import androidx.compose.ui.res.stringResource
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import com.dreamsofts.neodm.R
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * App-lock gate (Phase 3.13, FR-3.13-07/08, contracts §13.5, T092).
 *
 * Opt-in (`app_lock_enabled` setting, default OFF). When on, the app
 * locks the moment it goes to the background, and the lock stays
 * pending until the user unlocks — foreground alone never clears it.
 * Unlock is the device credential (PIN/pattern/password) or a strong
 * biometric; the app never stores a PIN of its own.
 */
object AppLockGate {
    fun shouldLock(
        appLockEnabled: Boolean,
        wasBackgrounded: Boolean,
        lockPending: Boolean = wasBackgrounded,
    ): Boolean {
        if (!appLockEnabled) return false
        return wasBackgrounded || lockPending
    }
}

/**
 * The biometric prompt itself. [FragmentActivity] is required by
 * [BiometricPrompt] — MainActivity extends it for exactly this reason.
 * `BIOMETRIC_STRONG or DEVICE_CREDENTIAL` is the authenticator set:
 * a strong biometric, falling back to the device credential.
 */
class AppLock(private val activity: FragmentActivity) {
    fun prompt(onUnlocked: () -> Unit, onFailed: () -> Unit) {
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult,
                ) {
                    onUnlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onFailed()
                }

                override fun onAuthenticationFailed() {
                    // Wrong biometric: stays locked, the user retries.
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock NeoDM")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            .build()
        prompt.authenticate(info)
    }

    companion object {
        fun canAuthenticate(context: Context): Boolean {
            return BiometricManager.from(context).canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            ) == BiometricManager.BIOMETRIC_SUCCESS
        }
    }
}

/**
 * The lock screen: a full-screen cover that asks for the biometric /
 * device credential on appearance, with a retry button. Shown while
 * the app is locked (backgrounded with the lock on); unlocking calls
 * [onUnlocked] and the caller clears the lock.
 */
@Composable
fun AppLockScreen(
    onRequestUnlock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { onRequestUnlock() }
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.applock_locked_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = stringResource(R.string.applock_locked_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onRequestUnlock) { Text(stringResource(R.string.applock_unlock)) }
    }
}

/**
 * Lock-screen notification titles (Phase 3.13, FR-3.13-08, T092).
 *
 * With `hide_filenames_on_lockscreen` on, no notification ever shows
 * a filename — the title is the generic "NeoDM download running".
 * The downloads channel is also `VISIBILITY_PRIVATE` (set where the
 * channel is created, DownloadService) so the lock screen shows the
 * notification without its content.
 */
object NotificationTitles {
    const val GENERIC_TITLE: String = "NeoDM download running"

    fun completedTitle(fileName: String, hideFilenames: Boolean): String =
        if (hideFilenames) GENERIC_TITLE else fileName

    fun progressTitle(fileName: String, hideFilenames: Boolean): String =
        if (hideFilenames) GENERIC_TITLE else fileName
}

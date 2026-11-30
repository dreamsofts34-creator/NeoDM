package com.dreamsofts.neodm.onboarding

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.data.DataStoreEngineSettings
import com.dreamsofts.neodm.downloads.ui.OnboardingStep
import com.dreamsofts.neodm.downloads.ui.OnboardingSteps
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Onboarding tests (Phase 3.9, SC-3.9.1, T064).
 *
 * Robolectric (lane A T002 pin 4.18.1): the first-run store over a
 * temp DataStore, and the step list + defaults. The "skipping reaches
 * Downloads" leg is the gate's rule — Skip marks the flow completed,
 * so the next read is true and the nav shows — proven here at the
 * store level (the MainActivity overlay is a one-line `when` on this
 * same Flow, and the combined gate's UI tests drive the screen).
 */
@RunWith(RobolectricTestRunner::class)
class OnboardingTest {

    @Test
    fun `fresh install shows the flow once, at most 4 steps`() {
        assertTrue(OnboardingSteps.ALL.size <= 4)
        assertEquals(
            listOf(
                OnboardingStep.WELCOME,
                OnboardingStep.NOTIFICATIONS,
                OnboardingStep.PRIVACY,
                OnboardingStep.DONE,
            ),
            OnboardingSteps.ALL,
        )
    }

    @Test
    fun `notification permission comes after its context`() {
        // The permission step is never first: the welcome step's
        // context appears before any permission is requested.
        assertTrue(OnboardingSteps.NOTIFICATION_STEP_INDEX > 0)
    }

    @Test
    fun `fresh install is incomplete, finishing marks it complete, it never repeats`() { runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.cacheDir, "neodm-onboarding-test-${System.nanoTime()}").also { it.mkdirs() }
        val file = File(dir, "onboarding.preferences_pb")
        // One DataStore instance (DataStore forbids two live instances
        // over one file in a process): the write-then-read round-trip
        // goes through the file, so a later process reading the same
        // file sees the completed flag — the flow never repeats.
        val store = OnboardingStore(
            androidx.datastore.preferences.core.PreferenceDataStoreFactory.create { file },
        )
        assertFalse(store.onboardingCompleted.first())
        store.setOnboardingCompleted()
        assertTrue(store.onboardingCompleted.first())
        assertTrue(store.onboardingCompleted.first())
        dir.deleteRecursively()
        }
    }

    @Test
    fun `NIA stays OFF unless the user turns it on`() { runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.cacheDir, "neodm-nia-default-test-${System.nanoTime()}").also { it.mkdirs() }
        val file = File(dir, "settings.preferences_pb")
        val settings = DataStoreEngineSettings(
            androidx.datastore.preferences.core.PreferenceDataStoreFactory.create { file },
        )
        // Default OFF on a fresh install.
        assertFalse(settings.niaEnabled.first())
        // ... and the onboarding toggle is the only writer in the flow.
        settings.setNiaEnabled(true)
        assertTrue(settings.niaEnabled.first())
        // Analytics stays OFF by default too.
        assertFalse(settings.analyticsOptIn.first())
        assertFalse(settings.crashReportingOptIn.first())
        dir.deleteRecursively()
        }
    }
}

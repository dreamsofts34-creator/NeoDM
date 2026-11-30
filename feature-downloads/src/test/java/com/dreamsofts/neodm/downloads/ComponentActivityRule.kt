package com.dreamsofts.neodm.downloads

import android.content.ComponentName
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.robolectric.Shadows

/**
 * Registers `ComponentActivity` in Robolectric's PackageManager before a
 * Compose test rule launches it (gate fix 2026-11-28, round 5). Same
 * mechanism and reasoning as :app's copy of this rule (see that file):
 * Robolectric 4.18 + AGP 9.5.3 load no usable manifest for unit tests
 * in this project, so the PackageManager knows no activities and
 * `createComposeRule()` fails with "Unable to resolve activity". The
 * registration is per test method (RuleChain outer rule) because
 * Robolectric resets static shadow state between test methods. The
 * component uses the runtime package so it matches the intent
 * ActivityScenario builds. Test-only; nothing here ships. (Duplicated
 * per module because test sources cannot see each other.)
 */
class ComponentActivityRule : TestWatcher() {
    override fun starting(description: Description) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Shadows.shadowOf(context.packageManager).addActivityIfNotPresent(
            ComponentName(context.packageName, ComponentActivity::class.java.name),
        )
    }
}

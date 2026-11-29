package com.dreamsofts.neodm

import android.content.ComponentName
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.robolectric.Shadows

/**
 * Registers `ComponentActivity` in Robolectric's PackageManager before a
 * Compose test rule launches it (gate fix 2026-11-28, round 5).
 *
 * Why this exists instead of a manifest: Robolectric 4.18 + AGP 9.5.3
 * load NO usable manifest for unit tests in this project — AGP never
 * generates test_config.properties (no GenerateTestConfig task is
 * created), the source manifest carries no `package` attribute so
 * default discovery falls back to a default empty manifest
 * (package org.robolectric.default, SDK 24, no activities, no
 * permissions), the `android_merged_manifest` sysprop and the
 * test_config.properties / @Config(manifest=...) routes were all proven
 * dead here (a manifest value IS consulted — a nonexistent one errors —
 * but a valid one never applies its package). So the PackageManager
 * knows no activities and `createComposeRule()` fails with "Unable to
 * resolve activity". This rule registers the activity directly, per
 * test method — it must be per-method (RuleChain outer rule), because
 * Robolectric resets static shadow state between test methods, so a
 * @BeforeClass registration would be wiped before the first test runs.
 * The component uses the runtime package (whatever Robolectric reports
 * as the application package), so it matches the intent
 * ActivityScenario builds. The registered ActivityInfo is exported
 * (`addActivityIfNotPresent` sets FLAG_EXPORTED). Test-only; nothing
 * here ships.
 */
class ComponentActivityRule : TestWatcher() {
    override fun starting(description: Description) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Shadows.shadowOf(context.packageManager).addActivityIfNotPresent(
            ComponentName(context.packageName, ComponentActivity::class.java.name),
        )
    }
}

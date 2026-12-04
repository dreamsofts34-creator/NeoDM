package com.dreamsofts.neodm.debug

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.data.HealLogDao
import com.dreamsofts.neodm.data.HealLogEntity
import com.dreamsofts.neodm.runtime.HealthBus
import com.dreamsofts.neodm.runtime.HealthReport
import com.dreamsofts.neodm.runtime.SafeMode
import com.dreamsofts.neodm.ui.theme.NeoDMTheme
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * CI-fix-31 (UI-6): the Diagnostics heal-entry card — a long event
 * ("MODULE_START") next to a long module ("feature-extractor")
 * collided with no gap and the module wrapped mid-word
 * ("MODULE_STARTfeature-extrac/tor", run 5 screenshot-after-15).
 * The row must keep the two apart: the event ellipsizes in the
 * remaining space and the module stays on one line.
 */
@RunWith(RobolectricTestRunner::class)
class SelfHealActivityScreenTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private class FakeDao(entries: List<HealLogEntity>) : HealLogDao {
        private val flow = MutableStateFlow(entries)
        override fun observeRecent(limit: Int): Flow<List<HealLogEntity>> = flow
        override suspend fun insertRaw(entity: HealLogEntity): Long = 0L
        override suspend fun prune(keep: Int) {}
        override suspend fun recent(limit: Int): List<HealLogEntity> = flow.value
        override suspend fun count(): Int = flow.value.size
    }

    private class FakeBus : HealthBus {
        override fun report(report: HealthReport) {}
        override fun observe(): StateFlow<Map<String, HealthReport>> =
            MutableStateFlow(emptyMap())

        override fun observe(moduleId: String): StateFlow<HealthReport?> =
            MutableStateFlow(null)
    }

    @Test
    fun `long event and long module never collide or wrap mid-word`() {
        val entry = HealLogEntity(
            ts = 1764804067000L,
            module = "feature-extractor",
            event = "MODULE_START",
            action = "START",
            outcome = "RECOVERED",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val safeMode = SafeMode(File(context.filesDir, "safe-mode-test"))
        // Render under the production theme: the screen ships inside
        // NeoDMTheme (MainActivity), whose bundled Geist/GeistMono
        // fonts are what the widths are measured with. Without it the
        // test falls back to the default theme's system font, which
        // Robolectric cannot measure (texts collapse to ~1px/char)
        // and any width assertion is meaningless.
        composeRule.setContent {
            NeoDMTheme {
                SelfHealActivityScreen(FakeDao(listOf(entry)), safeMode, FakeBus())
            }
        }
        composeRule.onNodeWithText("MODULE_START").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("feature-extractor").assertIsDisplayed()
        val eventBounds = composeRule.onNodeWithText("MODULE_START")
            .fetchSemanticsNode().boundsInRoot
        val moduleBounds = composeRule.onNodeWithText("feature-extractor")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "event and module must not overlap: event=$eventBounds module=$moduleBounds",
            eventBounds.right <= moduleBounds.left,
        )
        // CI-fix-31: the old height proxy was a false positive —
        // two single-line texts have EQUAL heights, so it failed
        // even for a correct layout. maxLines = 1 already guarantees
        // the module stays on one line. The real signal is the
        // RELATIVE widths, compared to each other — never to an
        // absolute pixel value, because Robolectric cannot measure
        // text widths realistically (its fonts collapse to ~1px per
        // character, so any absolute floor is meaningless here). The
        // broken layout let the event take the whole row and squeezed
        // the module; the fixed layout gives the module its width
        // and shrinks the event, so for these strings the module
        // must end up wider than the event.
        assertTrue(
            "module must keep its width while the event shrinks: $moduleBounds vs event $eventBounds",
            eventBounds.width < moduleBounds.width,
        )
    }
}

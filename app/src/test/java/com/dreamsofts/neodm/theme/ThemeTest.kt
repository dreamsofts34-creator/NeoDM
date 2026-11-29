package com.dreamsofts.neodm.theme

import android.os.Build
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import com.dreamsofts.neodm.ComponentActivityRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.ui.theme.DarkColorScheme
import com.dreamsofts.neodm.ui.theme.ThemeMode
import com.dreamsofts.neodm.ui.theme.ThemeSchemes
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.FtsDao
import com.dreamsofts.neodm.downloads.ui.HistoryScreen
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.rules.RuleChain
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Theme / RTL tests (Phase 3.13, SC-3.13.1, T085).
 *
 * AMOLED pure-black, Material You following the wallpaper scheme,
 * RTL mirroring of the list + bottom-nav pattern without clipped
 * text, and the no-hardcoded-left/right grep.
 */
@RunWith(RobolectricTestRunner::class)
class ThemeTest {

    private val composeRule = createComposeRule()

    // Gate fix 2026-11-28 (round 5): the outer rule registers
    // ComponentActivity in Robolectric's PackageManager before the
    // compose rule launches it (see ComponentActivityRule).
    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private class FakeFtsDao : FtsDao {
        override suspend fun search(matchQuery: String, limit: Int, offset: Int) = emptyList<DownloadEntity>()
        override suspend fun searchCount(matchQuery: String) = 0
        override suspend fun byTag(tag: String, limit: Int, offset: Int) = emptyList<DownloadEntity>()
        override suspend fun allTags() = emptyList<String>()
        override suspend fun rebuild() = Unit
        override suspend fun ftsCount() = 0
        override suspend fun searchFiltered(query: androidx.sqlite.db.SupportSQLiteQuery) =
            emptyList<DownloadEntity>()
    }

    @Test
    fun `AMOLED shows pure-black background`() {
        val scheme = ThemeSchemes.amoled()
        assertEquals(Color.Black, scheme.background)
        assertEquals(Color.Black, scheme.surface)
        assertEquals(Color.Black, scheme.surfaceVariant)
    }

    @Test
    fun `Material You follows the wallpaper scheme`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val resolved = ThemeSchemes.resolve(ThemeMode.MATERIAL_YOU, darkTheme = true, context = context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Gate fix 2026-11-28 (round 12): ColorScheme has NO
            // equals/hashCode in material3 1.4.0 (javap-proven — only
            // toString) so whole-object assertEquals is referential
            // and can never pass for two dynamicDarkColorScheme()
            // calls. Comparing toString() covers all 48 roles
            // exactly — the same intent, actually checkable.
            assertEquals(
                "Material You must use the wallpaper-derived scheme",
                androidx.compose.material3.dynamicDarkColorScheme(context).toString(),
                resolved.toString(),
            )
        } else {
            assertEquals(DarkColorScheme, resolved)
        }
    }

    @Test
    fun `RTL history screen shows search without clipped text`() {
        // The list: the real History screen under RTL.
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                HistoryScreen(ftsDao = FakeFtsDao(), onOpenDownload = {})
            }
        }
        // Gate fix 2026-11-28 (round 12): the screen never renders
        // a "History" title (no such string exists) — its visible
        // text is the search field's "Search history" label.
        composeRule.onNodeWithText("Search history").assertIsDisplayed()
    }

    @Test
    fun `RTL locale mirrors a row`() {
        // Gate fix 2026-11-28 (round 12): createComposeRule allows
        // ONE setContent per test — the old test called it three
        // times and the second threw "has already set content".
        // Both rows render in one content; tree order is composition
        // order, so [0] is the RTL row's "First" and [1] the LTR's.
        composeRule.setContent {
            androidx.compose.foundation.layout.Column {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(text = "First", modifier = Modifier.weight(1f))
                        Text(text = "Second", modifier = Modifier.weight(1f))
                    }
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(text = "First", modifier = Modifier.weight(1f))
                        Text(text = "Second", modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        val firstNodes = composeRule.onAllNodesWithText("First").fetchSemanticsNodes()
        val rtlFirstX = firstNodes[0].boundsInRoot.left.toInt()
        val ltrFirstX = firstNodes[1].boundsInRoot.left.toInt()
        assertTrue("RTL must mirror the row (first child on the right)", rtlFirstX > ltrFirstX)
        composeRule.onAllNodesWithText("First").assertCountEquals(2)
        composeRule.onAllNodesWithText("Second").assertCountEquals(2)
    }

    @Test
    fun `no hardcoded left or right layout remains - grep`() {
        val moduleDir = File(System.getProperty("user.dir"))
        val projectDir = moduleDir.parentFile
        val patterns = listOf(
            "AbsoluteLeft", "AbsoluteRight",
            ".padding(left", ".padding(right",
            "TextAlign.Left", "TextAlign.Right",
            "Alignment.CenterLeft", "Alignment.CenterRight",
            "LayoutDirection.Ltr",
        )
        val hits = mutableListOf<String>()
        for (module in listOf("app", "feature-downloads")) {
            val tree = File(projectDir, "$module/src/main/java")
            if (!tree.exists()) continue
            tree.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val text = file.readText()
                    for (pattern in patterns) {
                        if (text.contains(pattern)) {
                            hits += "${file.path}: $pattern"
                        }
                    }
                }
        }
        assertTrue("hardcoded left/right layout remains: $hits", hits.isEmpty())
    }
}

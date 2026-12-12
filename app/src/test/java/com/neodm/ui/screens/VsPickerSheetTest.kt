package com.neodm.ui.screens

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.vsengine.VsFormat
import com.dreamsofts.neodm.vsengine.VsStream
import com.dreamsofts.neodm.vsengine.VsVideo
import com.neodm.ui.model.NeoState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * B18 (CP-VS-7): the picker shows per-video values — the poster's
 * image in the 40 dp tile when one is known (Play icon otherwise)
 * and "Live" in the meta line for a live broadcast.
 *
 * Before this fix every row rendered the same Play-icon tile even
 * though the model carried the poster URL end-to-end, and a live
 * HLS window was presented with the same meta line as a finished
 * VOD file. The poster bitmap is seeded directly into
 * `state.vsPosterBitmaps` — no network in tests; the hook that
 * loads it in production (`onRequestVsPoster`) is unset here, so
 * the tile's lazy request is a no-op.
 *
 * Two platform facts shape this test (gate-proven, B18): the
 * picker's rows are `clickable`, which merges descendants — so a
 * tile `testTag` is invisible in the merged tree and every tag
 * lookup here uses `useUnmergedTree = true` — and
 * `ImageBitmap(2, 2)` throws under Robolectric's legacy graphics
 * (`Bitmap.createBitmap` returns null), so the class runs with
 * native graphics.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VsPickerSheetTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private fun video(
        groupKey: String,
        title: String,
        thumbnailUrl: String? = null,
        isLive: Boolean = false,
    ) = VsVideo(
        groupKey = groupKey,
        title = title,
        format = VsFormat.HLS,
        variants = listOf(
            VsStream(
                url = groupKey,
                title = title,
                qualityLabel = "1080P",
                format = VsFormat.HLS,
                thumbnailUrl = thumbnailUrl,
                isLive = isLive,
            ),
        ),
    )

    @Test
    fun `poster shows in the tile when loaded, Play fallback when not (B18 P2-VS-2)`() {
        val state = NeoState()
        val withPoster = video(
            "https://cdn.example.com/a.m3u8",
            "Clip A",
            thumbnailUrl = "https://cdn.example.com/a.jpg",
        )
        val withoutPoster = video("https://cdn.example.com/b.m3u8", "Clip B")
        state.setVsVideos(listOf(withPoster, withoutPoster))
        state.vsPosterBitmaps["https://cdn.example.com/a.jpg"] = ImageBitmap(2, 2)
        composeRule.setContent { VsPickerSheet(state) }

        composeRule.onNodeWithTag("vs-poster-image", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("vs-poster-fallback", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Clip A").assertIsDisplayed()
        composeRule.onNodeWithText("Clip B").assertIsDisplayed()
    }

    @Test
    fun `no poster URL anywhere means every row shows the Play fallback (B18 P2-VS-2)`() {
        val state = NeoState()
        state.setVsVideos(
            listOf(
                video("https://cdn.example.com/a.m3u8", "Clip A"),
                video("https://cdn.example.com/b.m3u8", "Clip B"),
            ),
        )
        composeRule.setContent { VsPickerSheet(state) }

        composeRule.onNodeWithTag("vs-poster-image", useUnmergedTree = true).assertDoesNotExist()
        // Two rows → two fallback tiles. A single-node lookup
        // fails on the count, and the `isDisplayed()` matcher
        // re-resolves the selector to one node, so index into the
        // collection and assert each tile displayed.
        val fallbacks = composeRule.onAllNodesWithTag("vs-poster-fallback", useUnmergedTree = true)
            .assertCountEquals(2)
        fallbacks[0].assertIsDisplayed()
        fallbacks[1].assertIsDisplayed()
    }

    @Test
    fun `live video shows Live in its meta line, VOD does not (B18 P2-VS-3)`() {
        val state = NeoState()
        val live = video("https://cdn.example.com/live.m3u8", "Live Event", isLive = true)
        val vod = video("https://cdn.example.com/vod.m3u8", "Recorded Clip")
        state.setVsVideos(listOf(live, vod))
        composeRule.setContent { VsPickerSheet(state) }

        // The live row's meta is "HLS · Live · 1080P"; the VOD
        // row's is "HLS · 1080P". The substring form is safe here:
        // "HLS · Live · 1080P" does not contain "HLS · 1080P" as a
        // contiguous substring, so each lookup matches one row.
        composeRule.onNodeWithText("HLS · Live · 1080P", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("HLS · 1080P", substring = true).assertIsDisplayed()
    }
}

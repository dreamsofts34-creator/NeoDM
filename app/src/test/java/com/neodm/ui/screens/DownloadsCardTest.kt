package com.neodm.ui.screens

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.Download
import com.neodm.ui.model.NeoEngine
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * B24 (owner-approved preview round 3): the Downloads card states —
 * HLS segment count + tick strip, queued position + Start, failed
 * Retry, done Conversion pending — and the fixed action rail that
 * never moves between states.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h1400dp")
class DownloadsCardTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private class RecordingEngine : NeoEngine {
        val resumed = mutableListOf<Long>()
        val forceStarted = mutableListOf<Long>()
        override fun start(url: String) {}
        override fun pause(id: Long) {}
        override fun resume(id: Long) {
            resumed += id
        }
        override fun forceStart(id: Long) {
            forceStarted += id
        }
    }

    private fun stateWith(vararg rows: Download): Pair<NeoState, RecordingEngine> {
        val engine = RecordingEngine()
        val state = NeoState(engine = engine)
        state.downloads.clear()
        state.downloads.addAll(rows)
        state.batteryPromptDismissed = true
        return state to engine
    }

    @Test
    fun `HLS row shows exact segment count and tick strip`() {
        val (state, _) = stateWith(
            Download(
                7, "Ertugrul S1E1.mp4", "MP4", 209f, 90f, DlStatus.Running,
                speed = 4.2f,
                downloadedBytes = 187_000_000L,
                totalBytes = null,
                engineStatus = DownloadStatus.RUNNING,
                transferKind = TransferKind.PLAYLIST,
                playlistSegmentsDone = 386,
                playlistSegmentsTotal = 431,
                host = "cdn.example.com",
            ),
        )
        composeRule.setContent { DownloadsScreen(state) }
        composeRule.onNodeWithText("Ertugrul S1E1.mp4").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("386/431 seg", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("cdn.example.com").assertIsDisplayed()
        composeRule.onNodeWithTag("download-segment-ticks", useUnmergedTree = true)
            .assertIsDisplayed()
        // Segment-based percentage: 386/431 = 90%.
        composeRule.onNodeWithText("90%", substring = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Pause").assertIsDisplayed()
    }

    @Test
    fun `queued row shows position and Start force-starts it`() {
        val (state, engine) = stateWith(
            Download(
                8, "movie.mkv", "MKV", 1400f, 0f, DlStatus.Waiting,
                downloadedBytes = 0L,
                totalBytes = 1_400_000_000L,
                engineStatus = DownloadStatus.QUEUED,
                transferKind = TransferKind.RANGE,
                queuePosition = 2,
            ),
        )
        composeRule.setContent { DownloadsScreen(state) }
        composeRule.onNodeWithText("movie.mkv").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Waiting · #2", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("QUEUED").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Start").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(8L), engine.forceStarted)
    }

    @Test
    fun `failed row Retry resumes the same row`() {
        val (state, engine) = stateWith(
            Download(
                9, "episode.mp4", "MP4", 209f, 99f, DlStatus.Paused,
                downloadedBytes = 207_000_000L,
                totalBytes = null,
                isFailed = true,
                errorReason = "TLS_ERROR",
                engineStatus = DownloadStatus.FAILED,
                transferKind = TransferKind.PLAYLIST,
                playlistSegmentsDone = 430,
                playlistSegmentsTotal = 431,
            ),
        )
        composeRule.setContent { DownloadsScreen(state) }
        composeRule.onNodeWithText("episode.mp4").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("FAILED").assertIsDisplayed()
        composeRule.onNodeWithText("430/431 seg", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("finished segments kept", substring = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Retry").performClick()
        composeRule.waitForIdle()
        // B21: same-row resume, never a fresh enqueue.
        assertEquals(listOf(9L), engine.resumed)
    }

    @Test
    fun `done row shows Conversion pending and Open`() {
        val (state, _) = stateWith(
            Download(
                10, "episode.ts", "TS", 209f, 100f, DlStatus.Done,
                downloadedBytes = 209_000_000L,
                totalBytes = 209_000_000L,
                engineStatus = DownloadStatus.COMPLETED,
                transferKind = TransferKind.PLAYLIST,
                playlistSegmentsDone = 431,
                playlistSegmentsTotal = 431,
                conversionNeeded = true,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        composeRule.setContent { DownloadsScreen(state) }
        composeRule.onNodeWithText("episode.ts").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("DONE").assertIsDisplayed()
        composeRule.onNodeWithText("Conversion pending", substring = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Open").assertIsDisplayed()
    }

    @Test
    fun `action rail exists in every state`() {
        val (state, _) = stateWith(
            Download(
                11, "a.zip", "ZIP", 100f, 50f, DlStatus.Running,
                downloadedBytes = 50_000_000L, totalBytes = 100_000_000L,
                engineStatus = DownloadStatus.RUNNING,
                transferKind = TransferKind.RANGE,
                partProgress = listOf(1f, 1f, 0.5f, 0f),
            ),
            Download(
                12, "b.zip", "ZIP", 100f, 50f, DlStatus.Paused,
                downloadedBytes = 50_000_000L, totalBytes = 100_000_000L,
                engineStatus = DownloadStatus.PAUSED,
                transferKind = TransferKind.RANGE,
                partProgress = listOf(1f, 0.5f, 0f, 0f),
            ),
        )
        composeRule.setContent { DownloadsScreen(state) }
        composeRule.onNodeWithText("a.zip").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("download-card-11", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("download-card-12", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("PAUSED").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Resume").assertIsDisplayed()
        // Durable parts survive pause: 4 parts named in both metas.
        composeRule.onAllNodesWithText("4 parts", substring = true).assertCountEquals(2)
    }
}

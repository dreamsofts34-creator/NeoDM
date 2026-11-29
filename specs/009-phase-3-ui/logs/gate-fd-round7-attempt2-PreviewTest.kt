package com.dreamsofts.neodm.downloads

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.downloads.ui.PreviewScreen
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.rules.RuleChain
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Preview tests (Phase 3.11, SC-3.11.2, T077).
 *
 * Robolectric + createComposeRule (lane A T002 pins): the gate rules
 * plus the player controls driven through the real screen with a fake
 * [Player] (a dynamic proxy — the interface is too big to hand-fake).
 * The fake records play/pause/seekTo and reports a fixed duration.
 */
@RunWith(RobolectricTestRunner::class)
class PreviewTest {

    private val composeRule = createComposeRule()

    // Gate fix 2026-11-28 (round 5): the outer rule registers
    // ComponentActivity in Robolectric's PackageManager before the
    // compose rule launches it (see ComponentActivityRule).
    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private class FakePlayerState {
        var playing: Boolean = false
        var positionMs: Long = 0
        var durationMs: Long = 120_000
        val calls = mutableListOf<String>()
    }

    private fun fakePlayer(state: FakePlayerState): Player {
        val handler = InvocationHandler { _, method, args ->
            when (method.name) {
                "play" -> { state.playing = true; state.calls += "play"; null }
                "pause" -> { state.playing = false; state.calls += "pause"; null }
                "seekTo" -> {
                    val ms = when (args?.size) {
                        1 -> args[0] as Long
                        2 -> args[1] as Long
                        else -> 0L
                    }
                    state.positionMs = ms
                    state.calls += "seekTo:$ms"
                    null
                }
                "release" -> null
                "isPlaying", "getIsPlaying" -> state.playing
                "getCurrentPosition" -> state.positionMs
                "getDuration" -> state.durationMs
                "getPlaybackState" -> Player.STATE_READY
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    Void.TYPE -> null
                    else -> null
                }
            }
        }
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Player::class.java),
            handler,
        ) as Player
    }

    @Test
    fun `finished MP4 previews with play pause seek`() {
        val state = FakePlayerState()
        val decision = PreviewGate.decide(
            status = DownloadStatus.COMPLETED,
            sequential = false,
            publishedUri = "content://media/external/downloads/7",
            destination = null,
            partPath = "/tmp/movie.mp4.part",
        )
        assertTrue(decision is PreviewDecision.Allowed)
        assertEquals("content://media/external/downloads/7", (decision as PreviewDecision.Allowed).uri)
        composeRule.setContent {
            PreviewScreen(
                fileName = "movie.mp4",
                decision = decision,
                playerProvider = { fakePlayer(state) },
            )
        }
        composeRule.onNodeWithContentDescription("Play").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Play").performClick()
        // Gate fix 2026-11-28 (round 7): PreviewScreen.PlayerControls polls
        // player.isPlaying in a LaunchedEffect loop with delay(500) — pump
        // the clock past one poll so the Pause control appears.
        composeRule.mainClock.advanceTimeBy(600)
        assertTrue("play must be called", "play" in state.calls)
        composeRule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Pause").performClick()
        assertTrue("pause must be called", "pause" in state.calls)
        composeRule.onNodeWithContentDescription("Seek").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Seek")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) {
                it(60_000f)
            }
        assertTrue("seekTo must be called", state.calls.any { it.startsWith("seekTo:") })
    }

    @Test
    fun `50 percent downloaded MP4 in sequential mode plays from the start while downloading`() {
        val total = 100L * 1024 * 1024
        val half = total / 2
        val segments = listOf(
            SegmentEntity(downloadId = 1, segmentIndex = 0, startByte = 0, endByte = half - 1, downloadedBytes = half, state = SegmentState.DONE),
            SegmentEntity(downloadId = 1, segmentIndex = 1, startByte = half, endByte = total - 1, downloadedBytes = 0, state = SegmentState.PENDING),
        )
        assertEquals(half, PreviewGate.contiguousPrefixBytes(segments))
        val decision = PreviewGate.decide(
            status = DownloadStatus.RUNNING,
            sequential = true,
            publishedUri = null,
            destination = null,
            partPath = "/tmp/movie.mp4.part",
        )
        assertTrue(decision is PreviewDecision.AllowedPrefix)
        // The prefix snapshot is a copy of the first 50% — the player
        // never opens the .part directly.
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = File(context.cacheDir, "neodm-preview-test-${System.nanoTime()}").also { it.mkdirs() }
        try {
            val part = File(dir, "movie.mp4.part")
            val bytes = ByteArray(half.toInt()) { (it % 251).toByte() }
            part.writeBytes(bytes)
            val snapshot = PreviewGate.prefixSnapshot(part, segments, File(dir, "tmp"))
            assertTrue(snapshot != null)
            assertEquals(half, snapshot!!.length())
            // Gate fix 2026-11-28 (round 6): compare the bytes without
            // boxing — bytes.toList() / readBytes().toList() box all
            // 50 MiB into List<Byte> (~1 GB) and OOM the test JVM.
            // contentEquals compares the two 50 MiB arrays in place.
            assertTrue("snapshot bytes must equal the first 50%", bytes.contentEquals(snapshot.readBytes()))
            // The snapshot plays: the screen gets its URI, not the .part's.
            val state = FakePlayerState()
            composeRule.setContent {
                PreviewScreen(
                    fileName = "movie.mp4",
                    decision = decision,
                    prefixSnapshotUri = Uri.fromFile(snapshot),
                    playerProvider = { fakePlayer(state) },
                )
            }
            composeRule.onNodeWithContentDescription("Play").assertIsDisplayed()
        } finally {
            dir.deleteRecursively()
        }
    }

    // Gate fix 2026-11-28 (round 6): one test per status, not a loop.
    // createComposeRule() reuses one activity per test method and the
    // activity's setContent may only be called once per method — the
    // old loop called setContent twice (VERIFYING, then PUBLISHING) and
    // the second call threw "has already set content".
    @Test
    fun `preview of VERIFYING is blocked with the reason`() {
        previewBlockedWithReason(DownloadStatus.VERIFYING)
    }

    @Test
    fun `preview of PUBLISHING is blocked with the reason`() {
        previewBlockedWithReason(DownloadStatus.PUBLISHING)
    }

    private fun previewBlockedWithReason(status: DownloadStatus) {
        val decision = PreviewGate.decide(status, false, null, "/tmp/f.mp4", "/tmp/f.mp4.part")
        assertTrue(decision is PreviewDecision.Blocked)
        val reason = (decision as PreviewDecision.Blocked).reason
        assertTrue(reason.isNotBlank())
        composeRule.setContent {
            PreviewScreen(fileName = "f.mp4", decision = decision)
        }
        composeRule.onNodeWithText(reason).assertIsDisplayed()
    }

    @Test
    fun `preview never reads a part file directly`() {
        // COMPLETED: the playable URI is the published file, never a .part.
        val done = PreviewGate.decide(
            DownloadStatus.COMPLETED, false,
            "content://media/external/downloads/9", "/downloads/f.mp4", "/tmp/f.mp4.part",
        )
        assertTrue(done is PreviewDecision.Allowed)
        assertTrue("the playable URI must not be a .part", !(done as PreviewDecision.Allowed).uri.endsWith(".part"))
        // RUNNING sequential: the decision is a prefix instruction, not
        // a playable URI — the screen can only play a snapshot copy.
        val running = PreviewGate.decide(
            DownloadStatus.RUNNING, true, null, null, "/tmp/f.mp4.part",
        )
        assertTrue(running is PreviewDecision.AllowedPrefix)
        // RUNNING non-sequential: blocked (holes).
        val holes = PreviewGate.decide(
            DownloadStatus.RUNNING, false, null, null, "/tmp/f.mp4.part",
        )
        assertTrue(holes is PreviewDecision.Blocked)
        // The contiguous prefix stops at the first gap.
        val segments = listOf(
            SegmentEntity(downloadId = 1, segmentIndex = 0, startByte = 0, endByte = 99, downloadedBytes = 100, state = SegmentState.DONE),
            SegmentEntity(downloadId = 1, segmentIndex = 1, startByte = 100, endByte = 199, downloadedBytes = 50, state = SegmentState.RUNNING),
            SegmentEntity(downloadId = 1, segmentIndex = 2, startByte = 200, endByte = 299, downloadedBytes = 100, state = SegmentState.DONE),
        )
        assertEquals(100L, PreviewGate.contiguousPrefixBytes(segments))
        assertNull(PreviewGate.prefixSnapshot(File("/nonexistent"), emptyList(), File("/tmp")))
    }
}

package com.neodm.ui.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B17 (CP-BRW-3, P2-BRW-4): flipping the Wi-Fi-only rule confirms
 * what happened to the rows.
 *
 * Before this fix the flip parked running rows on cellular (and
 * re-drove parked rows on OFF) with no toast, no count, nothing —
 * the user could not tell whether the flip did anything. The
 * confirmation is a toast with the count: "Paused N downloads" /
 * "Resuming N downloads". Only cellular carries a park, so on
 * Wi-Fi the ON flip says "Wi-Fi only on" instead of naming a
 * count that never happened.
 *
 * The silent setter [NeoState.applyPauseOnMobile] is what the
 * settings sync calls on every load — it must never toast, and the
 * last test pins that.
 */
class PauseOnMobileToastTest {

    private fun runningState(count: Int, cellular: Boolean = true): NeoState {
        val state = NeoState()
        state.downloads.clear()
        repeat(count) { i ->
            state.downloads.add(
                Download(i.toLong() + 1, "f$i.mp4", "MP4", 100f, 50f, DlStatus.Running, 1f),
            )
        }
        state.activeIsWifi = !cellular
        state.cellularAvailable = cellular
        return state
    }

    private fun parkedState(count: Int): NeoState {
        val state = NeoState()
        state.downloads.clear()
        repeat(count) { i ->
            state.downloads.add(
                Download(
                    i.toLong() + 1, "f$i.mp4", "MP4", 100f, 50f, DlStatus.Waiting, 0f,
                    errorReason = "WIFI_ONLY",
                ),
            )
        }
        return state
    }

    @Test
    fun `flipping on while on cellular with a running row pauses it by count`() {
        val state = runningState(count = 1)
        state.flipPauseOnMobile(true)
        assertTrue(state.pauseOnMobile)
        assertEquals("Paused 1 download", state.toastMessage)
    }

    @Test
    fun `flipping on counts several running rows`() {
        val state = runningState(count = 3)
        state.flipPauseOnMobile(true)
        assertEquals("Paused 3 downloads", state.toastMessage)
    }

    @Test
    fun `flipping on while on Wi-Fi parks nothing, so the toast says so`() {
        val state = runningState(count = 1, cellular = false)
        state.flipPauseOnMobile(true)
        assertEquals("Wi-Fi only on", state.toastMessage)
    }

    @Test
    fun `flipping on with no running rows confirms the rule only`() {
        val state = runningState(count = 0)
        state.flipPauseOnMobile(true)
        assertEquals("Wi-Fi only on", state.toastMessage)
    }

    @Test
    fun `flipping off with a parked row resumes it by count`() {
        val state = parkedState(count = 1)
        state.flipPauseOnMobile(false)
        assertTrue(!state.pauseOnMobile)
        assertEquals("Resuming 1 download", state.toastMessage)
    }

    @Test
    fun `flipping off counts several parked rows`() {
        val state = parkedState(count = 2)
        state.flipPauseOnMobile(false)
        assertEquals("Resuming 2 downloads", state.toastMessage)
    }

    @Test
    fun `flipping off with no Wi-Fi-parked rows confirms the rule only`() {
        val state = NeoState()
        state.downloads.clear()
        // A Waiting row for another reason is not a Wi-Fi park.
        state.downloads.add(
            Download(1, "f.mp4", "MP4", 100f, 50f, DlStatus.Waiting, 0f, errorReason = "ROAMING"),
        )
        state.flipPauseOnMobile(false)
        assertEquals("Wi-Fi only off", state.toastMessage)
    }

    @Test
    fun `the silent setter never toasts - the sync path stays quiet`() {
        val state = runningState(count = 2)
        state.applyPauseOnMobile(true)
        assertNull(state.toastMessage)
        state.applyPauseOnMobile(false)
        assertNull(state.toastMessage)
    }
}

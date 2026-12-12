package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** State-machine unit tests (T014): every valid pair allowed, every invalid pair rejected. */
class DownloadStateMachineTest {

    @Test
    fun `all 14 states exist in the table`() {
        assertEquals(14, DownloadStatus.entries.size)
        assertEquals(14, DownloadStateMachine.allowed.size)
    }

    @Test
    fun `every valid pair is allowed`() {
        val expected = mapOf(
            DownloadStatus.QUEUED to setOf(
                DownloadStatus.PROBING, DownloadStatus.PAUSED,
                // B-3 (2026-12-08): the pre-RUNNING network-gate park.
                DownloadStatus.WAITING_NETWORK,
                DownloadStatus.CANCELLED, DownloadStatus.FAILED,
            ),
            DownloadStatus.PROBING to setOf(
                DownloadStatus.RUNNING, DownloadStatus.FAILED, DownloadStatus.CANCELLED,
            ),
            DownloadStatus.RUNNING to setOf(
                DownloadStatus.PAUSED, DownloadStatus.ERROR, DownloadStatus.VERIFYING,
                DownloadStatus.WAITING_NETWORK, DownloadStatus.WAITING_LIMIT,
                DownloadStatus.REFRESHING_LINK, DownloadStatus.FAILED,
                DownloadStatus.CANCELLED,
            ),
            DownloadStatus.PAUSED to setOf(
                // B-3 (2026-12-08): the pre-RUNNING network-gate park
                // of a manually resumed row.
                DownloadStatus.RUNNING, DownloadStatus.WAITING_NETWORK,
                DownloadStatus.CANCELLED, DownloadStatus.FAILED,
            ),
            DownloadStatus.ERROR to setOf(
                // B21: ERROR → PAUSED is the manual-retry hold for a
                // row stranded in ERROR with no worker.
                DownloadStatus.RETRY_WAIT, DownloadStatus.PAUSED,
                DownloadStatus.FAILED,
            ),
            DownloadStatus.RETRY_WAIT to setOf(
                // B-3 (2026-12-08): the pre-RUNNING network-gate park.
                DownloadStatus.RUNNING, DownloadStatus.WAITING_NETWORK,
                DownloadStatus.PAUSED,
                DownloadStatus.CANCELLED, DownloadStatus.FAILED,
            ),
            DownloadStatus.VERIFYING to setOf(
                DownloadStatus.PUBLISHING, DownloadStatus.FAILED, DownloadStatus.CANCELLED,
            ),
            DownloadStatus.PUBLISHING to setOf(
                DownloadStatus.COMPLETED, DownloadStatus.FAILED, DownloadStatus.CANCELLED,
            ),
            DownloadStatus.WAITING_NETWORK to setOf(
                DownloadStatus.RUNNING, DownloadStatus.PAUSED,
                DownloadStatus.CANCELLED, DownloadStatus.FAILED,
            ),
            DownloadStatus.WAITING_LIMIT to setOf(
                DownloadStatus.RUNNING, DownloadStatus.QUEUED,
                DownloadStatus.PAUSED, DownloadStatus.CANCELLED,
                DownloadStatus.FAILED,
            ),
            DownloadStatus.REFRESHING_LINK to setOf(
                DownloadStatus.RUNNING, DownloadStatus.FAILED, DownloadStatus.CANCELLED,
            ),
            DownloadStatus.COMPLETED to emptySet(),
            DownloadStatus.FAILED to setOf(
                // B21: the sole outgoing edge — the manual-retry hold.
                DownloadStatus.PAUSED,
            ),
            DownloadStatus.CANCELLED to emptySet(),
        )
        assertEquals(expected, DownloadStateMachine.allowed)
        for ((from, tos) in expected) {
            for (to in tos) {
                assertTrue("$from -> $to must be allowed", DownloadStateMachine.canTransition(from, to))
                assertEquals(to, DownloadStateMachine.transition(from, to))
            }
        }
    }

    @Test
    fun `every invalid pair is rejected`() {
        for (from in DownloadStatus.entries) {
            for (to in DownloadStatus.entries) {
                if (from == to) continue
                val allowed = DownloadStateMachine.allowed[from]?.contains(to) == true
                if (!allowed) {
                    assertFalse(
                        "$from -> $to must be rejected",
                        DownloadStateMachine.canTransition(from, to),
                    )
                    assertNull(
                        "$from -> $to must return null",
                        DownloadStateMachine.transition(from, to),
                    )
                }
            }
        }
    }

    @Test
    fun `no PROBING to PAUSED transition exists`() {
        assertFalse(
            DownloadStateMachine.canTransition(DownloadStatus.PROBING, DownloadStatus.PAUSED),
        )
    }

    // ---- Phase 3.1 (T006/Q2): the "Start later" hold ----

    @Test
    fun `phase 3-1 - QUEUED to PAUSED is the Start-later hold`() {
        // A "Later" add rests PAUSED after the probe and is never
        // auto-promoted (promotion only reads QUEUED rows) until the
        // user starts it. PROBING → PAUSED is still forbidden —
        // pausing a download that is not RUNNING is a no-op.
        assertTrue(
            DownloadStateMachine.canTransition(DownloadStatus.QUEUED, DownloadStatus.PAUSED),
        )
        assertEquals(
            DownloadStatus.PAUSED,
            DownloadStateMachine.transition(DownloadStatus.QUEUED, DownloadStatus.PAUSED),
        )
        assertFalse(
            DownloadStateMachine.canTransition(DownloadStatus.PROBING, DownloadStatus.PAUSED),
        )
    }

    @Test
    fun `FAILED retries only through the PAUSED manual-retry hold`() {
        // B21: a manual retry rests the same row at PAUSED (failure
        // state cleared by the engine), then the normal resume path
        // starts it. No direct edge back into the queue or a worker,
        // and FAILED stays terminal for automatic flows.
        assertTrue(
            DownloadStateMachine.canTransition(DownloadStatus.FAILED, DownloadStatus.PAUSED),
        )
        assertEquals(
            DownloadStatus.PAUSED,
            DownloadStateMachine.transition(DownloadStatus.FAILED, DownloadStatus.PAUSED),
        )
        assertFalse(
            DownloadStateMachine.canTransition(DownloadStatus.FAILED, DownloadStatus.QUEUED),
        )
        assertFalse(
            DownloadStateMachine.canTransition(DownloadStatus.FAILED, DownloadStatus.RUNNING),
        )
        assertTrue(DownloadStateMachine.isTerminal(DownloadStatus.FAILED))
        assertTrue(DownloadStateMachine.isTerminal(DownloadStatus.COMPLETED))
        assertTrue(DownloadStateMachine.isTerminal(DownloadStatus.CANCELLED))
        assertFalse(DownloadStateMachine.isTerminal(DownloadStatus.RUNNING))
        // COMPLETED and CANCELLED have no outgoing edge at all.
        for (to in DownloadStatus.entries) {
            assertFalse(DownloadStateMachine.canTransition(DownloadStatus.COMPLETED, to))
            assertFalse(DownloadStateMachine.canTransition(DownloadStatus.CANCELLED, to))
        }
    }

    @Test
    fun `waiting and refreshing states exist in the table`() {
        // Formerly pinned as `dormantStates` (Phase 1); all three are live
        // now — REFRESHING_LINK since 2.4, WAITING_NETWORK since 2.11,
        // WAITING_LIMIT since 3.5 (T044: the next period resumes it to
        // QUEUED) — so the dormant set was removed (gate 2026-11-27).
        // What the table still guarantees: each is a reachable state.
        for (live in setOf(
            DownloadStatus.WAITING_NETWORK,
            DownloadStatus.WAITING_LIMIT,
            DownloadStatus.REFRESHING_LINK,
        )) {
            assertTrue(DownloadStateMachine.allowed.containsKey(live))
        }
    }

    // ---- Phase 2.4 (T009): REFRESHING_LINK transitions (no table change) ----

    @Test
    fun `phase 2-4 - RUNNING to REFRESHING_LINK and back to RUNNING FAILED CANCELLED`() {
        assertTrue(
            DownloadStateMachine.canTransition(DownloadStatus.RUNNING, DownloadStatus.REFRESHING_LINK),
        )
        assertTrue(
            DownloadStateMachine.canTransition(DownloadStatus.REFRESHING_LINK, DownloadStatus.RUNNING),
        )
        assertTrue(
            DownloadStateMachine.canTransition(DownloadStatus.REFRESHING_LINK, DownloadStatus.FAILED),
        )
        assertTrue(
            DownloadStateMachine.canTransition(DownloadStatus.REFRESHING_LINK, DownloadStatus.CANCELLED),
        )
        assertEquals(
            DownloadStatus.RUNNING,
            DownloadStateMachine.transition(DownloadStatus.REFRESHING_LINK, DownloadStatus.RUNNING),
        )
    }

    @Test
    fun `phase 2-4 - REFRESHING_LINK never goes to PAUSED QUEUED or RETRY_WAIT`() {
        assertFalse(
            DownloadStateMachine.canTransition(DownloadStatus.REFRESHING_LINK, DownloadStatus.PAUSED),
        )
        assertFalse(
            DownloadStateMachine.canTransition(DownloadStatus.REFRESHING_LINK, DownloadStatus.QUEUED),
        )
        assertFalse(
            DownloadStateMachine.canTransition(DownloadStatus.REFRESHING_LINK, DownloadStatus.RETRY_WAIT),
        )
        assertFalse(
            DownloadStateMachine.canTransition(DownloadStatus.RUNNING, DownloadStatus.QUEUED),
        )
    }
}

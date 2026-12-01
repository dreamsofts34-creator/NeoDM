package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 8.1 (US-8.2, T011 + T015): the per-download tick coordinator.
 *
 * Each leg asserts its own behaviour and FAILS against the uncoordinated
 * code (one force + one transaction per segment per tick): the batched
 * leg expects one transaction carrying every active segment's offset,
 * the coalesced leg expects one force per file per tick, the no-op leg
 * expects zero force/commit for a segment with no new bytes. Against
 * the uncoordinated code these counts are N (one per segment), so the
 * legs fail there by construction.
 *
 * Compile-checked only during the build; the suite runs in the combined
 * 8–9 verification gate.
 */
class CheckpointCoordinatorTest {

    /** Recording force + commit, with an ordered event log for the ordering leg. */
    private class RecordingSink {
        var forceCalls = 0
        val transactions = mutableListOf<Map<Long, Long>>()
        val events = mutableListOf<String>()

        fun force() {
            forceCalls++
            events.add("force")
        }

        suspend fun commit(checkpoints: Map<Long, Long>, now: Long) {
            transactions.add(checkpoints.toMap())
            events.add("commit")
        }
    }

    private fun coordinator(
        sink: RecordingSink,
        intervalMs: Long = 2_000L,
        bytesThreshold: Long = 4L * 1024 * 1024,
        tuning: CheckpointTuning = CheckpointTuning.DEFAULT,
    ) = CheckpointCoordinator(
        downloadId = 1L,
        intervalMs = intervalMs,
        bytesThreshold = bytesThreshold,
        tuning = tuning,
        force = { sink.force() },
        commitSegments = { _, checkpoints, _ -> sink.commit(checkpoints, 0L) },
    )

    @Test
    fun `batched Room commit - one transaction per tick carrying every active segment offset`() = runTest {
        val sink = RecordingSink()
        val c = coordinator(sink)
        // First tick flushes (first flush is always due).
        assertTrue(c.checkpoint(0L, 1_000L, now = 1_000L))
        assertEquals(1, sink.transactions.size)
        // Two more segments tick inside the same interval window: they
        // record, they do not flush yet.
        assertTrue(c.checkpoint(1L, 2_000L, now = 1_500L))
        assertTrue(c.checkpoint(2L, 3_000L, now = 1_600L))
        assertEquals("no second transaction before the tick is due", 1, sink.transactions.size)
        // The next tick (interval elapsed) flushes once, carrying every
        // pending segment's offset — not one transaction per segment.
        assertTrue(c.checkpoint(0L, 5_000L, now = 3_000L))
        assertEquals(2, sink.transactions.size)
        assertEquals(
            "the second transaction carries all three segments",
            mapOf(1L to 2_000L, 2L to 3_000L, 0L to 5_000L),
            sink.transactions[1],
        )
    }

    @Test
    fun `coalesced fsync - one force per file per tick, not one per segment`() = runTest {
        val sink = RecordingSink()
        val c = coordinator(sink)
        assertTrue(c.checkpoint(0L, 1_000L, now = 1_000L))
        assertTrue(c.checkpoint(1L, 2_000L, now = 1_500L))
        assertTrue(c.checkpoint(2L, 3_000L, now = 1_600L))
        assertTrue(c.checkpoint(0L, 5_000L, now = 3_000L))
        // Four checkpoint calls, two flushes (two ticks) — one force per
        // flush. The uncoordinated code forces four times (once per
        // segment per tick).
        assertEquals(2, sink.forceCalls)
        assertEquals(2, sink.transactions.size)
    }

    @Test
    fun `per-segment ordering - an offset is committed only after the force covering its bytes`() = runTest {
        val sink = RecordingSink()
        val c = coordinator(sink)
        assertTrue(c.checkpoint(0L, 1_000L, now = 1_000L))
        assertTrue(c.checkpoint(1L, 2_000L, now = 1_500L))
        assertTrue(c.checkpoint(0L, 5_000L, now = 3_000L))
        // Every commit is immediately preceded by its force; no commit
        // ever precedes a force.
        assertEquals(listOf("force", "commit", "force", "commit"), sink.events)
    }

    @Test
    fun `no-op skip - a segment that wrote zero bytes performs no force and no commit`() = runTest {
        val sink = RecordingSink()
        val c = coordinator(sink)
        assertTrue(c.checkpoint(0L, 1_000L, now = 1_000L))
        assertEquals(1, sink.forceCalls)
        assertEquals(1, sink.transactions.size)
        // Same offset again (no new bytes since the last commit): a
        // no-op — no force, no commit, no flush trigger.
        assertTrue(c.checkpoint(0L, 1_000L, now = 3_000L))
        assertEquals("no-op must not force", 1, sink.forceCalls)
        assertEquals("no-op must not commit", 1, sink.transactions.size)
        // A no-op from every segment still flushes nothing.
        assertTrue(c.checkpoint(0L, 1_000L, now = 5_000L))
        assertEquals(1, sink.forceCalls)
        assertEquals(1, sink.transactions.size)
        // New bytes after the no-ops still checkpoint normally.
        assertTrue(c.checkpoint(0L, 2_000L, now = 7_000L))
        assertEquals(2, sink.forceCalls)
        assertEquals(2, sink.transactions.size)
    }

    @Test
    fun `uncoordinated tuning - every segment forces and commits on its own tick`() = runTest {
        val sink = RecordingSink()
        val c = coordinator(sink, tuning = CheckpointTuning.ALL_OFF)
        assertTrue(c.checkpoint(0L, 1_000L, now = 1_000L))
        assertTrue(c.checkpoint(1L, 2_000L, now = 1_500L))
        assertTrue(c.checkpoint(2L, 3_000L, now = 1_600L))
        // All-off: no batching, no coalescing — one force + one
        // transaction per segment call.
        assertEquals(3, sink.forceCalls)
        assertEquals(3, sink.transactions.size)
        assertEquals(mapOf(0L to 1_000L), sink.transactions[0])
        assertEquals(mapOf(1L to 2_000L), sink.transactions[1])
        assertEquals(mapOf(2L to 3_000L), sink.transactions[2])
    }

    @Test
    fun `bytes threshold - a fast download flushes on bytes, not only on the interval`() = runTest {
        val sink = RecordingSink()
        val c = coordinator(sink, bytesThreshold = 4L * 1024 * 1024)
        assertTrue(c.checkpoint(0L, 1_000L, now = 1_000L))
        // 5 MiB of new bytes inside the interval window: the bytes
        // threshold fires the flush even though the interval has not.
        assertTrue(c.checkpoint(0L, 1_000L + 5L * 1024 * 1024, now = 1_500L))
        assertEquals(2, sink.transactions.size)
        assertEquals(2, sink.forceCalls)
    }

    // ---- T015: forbidden-moves guard (FR-808) ----

    @Test
    fun `forbidden moves - the checkpoint interval is unchanged for every tier`() {
        assertEquals("LOW interval must stay 3000 ms", 3_000L, DeviceProfile.forTier(DeviceTier.LOW).checkpointIntervalMs)
        assertEquals("MID interval must stay 2000 ms", 2_000L, DeviceProfile.forTier(DeviceTier.MID).checkpointIntervalMs)
        assertEquals("HIGH interval must stay 1000 ms", 1_000L, DeviceProfile.forTier(DeviceTier.HIGH).checkpointIntervalMs)
    }

    @Test
    fun `forbidden moves - force is still called on every non-skipped tick`() = runTest {
        val sink = RecordingSink()
        val c = coordinator(sink)
        // Every tick with new bytes forces exactly once per flush.
        assertTrue(c.checkpoint(0L, 1_000L, now = 1_000L))
        assertTrue(c.checkpoint(0L, 2_000L, now = 3_000L))
        assertTrue(c.checkpoint(0L, 3_000L, now = 5_000L))
        assertEquals("force must fire on every non-skipped tick", 3, sink.forceCalls)
        assertEquals(3, sink.transactions.size)
        // The tuning has no way to turn force off: the only force
        // control is the per-segment no-op skip (zero new bytes), which
        // never skips a segment that wrote bytes. A future change that
        // drops force() fails the count above.
        //
        // The third forbidden move, `PRAGMA synchronous = FULL`, lives
        // in core-data (DataModule.synchronousFullCallback, internal)
        // and is asserted there by DataModuleTest
        // (`onOpen executes PRAGMA synchronous equals FULL`). This
        // module cannot reference that internal; the two legs above
        // (interval + force) are the coordinator's share of the
        // FR-808 guard, and the PRAGMA leg is the core-data share.
        // The force-before-commit order this coordinator enforces is
        // meaningless without synchronous = FULL (the no-fsync variant
        // proves it in the bound test).
    }

    // ---- CI-13: noteCommitted — direct commits survive a sibling flush ----

    /**
     * The stale-flush clobber (SpeedLimiter 16 KiB gap / HostLimits
     * SEGMENT_INCOMPLETE): several engine paths commit a segment's
     * offset DIRECTLY to Room, bypassing the coordinator — the clip
     * checkpoint (`checkpointSegment`), completion (`completeSegment`),
     * and reset (`resetSegment`). The coordinator never learned about
     * those commits, so a pending offset recorded at an earlier tick
     * was flushed LATER by a sibling segment's tick and overwrote the
     * newer durable value — moving a DONE segment's downloadedBytes
     * BACKWARD. [noteCommitted] (called by the engine BEFORE the
     * direct Room write) drops the pending entry and records the
     * committed value, so the later flush has nothing stale to write.
     * Both legs FAIL against the coordinator without `noteCommitted`
     * (the flush writes 8176 / 8208 over the durable 8192).
     */
    @Test
    fun `direct commit then sibling flush must not move the segment backward`() = runTest {
        // Room simulation: segmentId -> downloadedBytes.
        val room = mutableMapOf<Long, Long>(0L to 0L, 1L to 0L)
        val c = CheckpointCoordinator(
            downloadId = 1L,
            intervalMs = 2_000L,
            bytesThreshold = 4L * 1024 * 1024,
            force = {},
            commitSegments = { _, checkpoints, _ ->
                for ((id, bytes) in checkpoints) room[id] = bytes
            },
        )
        // t=1000: seg 0 ticks at 4096 -> first flush (always due) commits it.
        c.checkpoint(0L, 4_096L, now = 1_000L)
        assertEquals(4_096L, room[0L])
        // t=1500: seg 0 ticks at 8176 -> recorded, NOT flushed (interval not due).
        c.checkpoint(0L, 8_176L, now = 1_500L)
        assertEquals(4_096L, room[0L])
        // Direct commit bypassing the coordinator (completeSegment /
        // clip checkpoint): seg 0 is now durably 8192. The engine calls
        // noteCommitted BEFORE the direct write (the fix under test).
        c.noteCommitted(0L, 8_192L)
        room[0L] = 8_192L
        // t=3000: seg 1 ticks -> flush due -> commits pending {0:8176, 1:1000}.
        c.checkpoint(1L, 1_000L, now = 3_000L)
        // The flush must NOT move seg 0 backward to 8176.
        assertEquals(
            "direct-committed 8192 must survive the sibling flush",
            8_192L,
            room[0L],
        )
    }

    @Test
    fun `overshoot pending must not move a clipped segment forward past the clip`() = runTest {
        // The mirror case: the worker ticked with `downloaded` past the
        // clip (a chunk written before the clip was set), then the clip
        // checkpoint committed the clip length directly. A later flush
        // must not write the overshoot past the clip.
        val room = mutableMapOf<Long, Long>(0L to 0L, 1L to 0L)
        val c = CheckpointCoordinator(
            downloadId = 1L,
            intervalMs = 2_000L,
            bytesThreshold = 4L * 1024 * 1024,
            force = {},
            commitSegments = { _, checkpoints, _ ->
                for ((id, bytes) in checkpoints) room[id] = bytes
            },
        )
        c.checkpoint(0L, 4_096L, now = 1_000L)
        // Worker ticked at 8208 (16 KiB past the 8192 clip) before the clip landed.
        c.checkpoint(0L, 8_208L, now = 1_500L)
        // Direct clip checkpoint commits the clip length 8192. The engine
        // calls noteCommitted BEFORE the direct write (the fix under test).
        c.noteCommitted(0L, 8_192L)
        room[0L] = 8_192L
        c.checkpoint(1L, 1_000L, now = 3_000L)
        assertEquals(
            "clip-committed 8192 must survive the sibling flush (no overshoot)",
            8_192L,
            room[0L],
        )
    }
}

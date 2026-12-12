package com.dreamsofts.neodm.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Planner unit tests (T018) + randomized simulation tests (T019).
 *
 * SC-001: for every scenario the segment table is contiguous,
 * non-overlapping, and covers the file exactly once, including after
 * random worker failures and restarts.
 */
class SegmentPlannerTest {

    private val mib = 1024L * 1024

    // ---- T018: exact split rule ----

    @Test
    fun `first N-1 segments are floor(total N), last takes the remainder`() {
        val total = 10_000_000L
        val segments = SegmentPlanner.plan(total, 3)
        assertEquals(3, segments.size)
        assertEquals(0L, segments[0].startByte)
        assertEquals(3_333_333L, segments[0].endByteExclusive)
        assertEquals(3_333_333L, segments[1].startByte)
        assertEquals(6_666_666L, segments[1].endByteExclusive)
        assertEquals(6_666_666L, segments[2].startByte)
        assertEquals(total, segments[2].endByteExclusive)
        // Last segment takes the remainder: 3_333_334 bytes, not 3_333_333.
        assertEquals(3_333_334L, segments[2].lengthBytes)
        assertEquals(3_333_333L, segments[0].lengthBytes)
        assertEquals(3_333_333L, segments[1].lengthBytes)
    }

    @Test
    fun `even split divides exactly`() {
        val segments = SegmentPlanner.plan(8 * mib, 8)
        assertEquals(8, segments.size)
        for (i in segments.indices) {
            assertEquals(i, segments[i].segmentIndex)
            assertEquals(i * mib, segments[i].startByte)
            assertEquals((i + 1) * mib, segments[i].endByteExclusive)
            assertEquals(mib, segments[i].lengthBytes)
        }
    }

    @Test
    fun `plan returns emptyList below 2 MiB`() {
        assertTrue(SegmentPlanner.plan(2 * mib - 1, 8).isEmpty())
        assertTrue(SegmentPlanner.plan(mib, 8).isEmpty())
        assertTrue(SegmentPlanner.plan(1L, 8).isEmpty())
    }

    @Test
    fun `exactly 2 MiB splits into two 1 MiB segments`() {
        val segments = SegmentPlanner.plan(2 * mib, 8)
        assertEquals(2, segments.size)
        assertEquals(0L, segments[0].startByte)
        assertEquals(mib, segments[0].endByteExclusive)
        assertEquals(mib, segments[1].startByte)
        assertEquals(2 * mib, segments[1].endByteExclusive)
    }

    @Test
    fun `effective count is min requested floor total per 1 MiB`() {
        // 5 MiB can form at most 5 segments of >= 1 MiB.
        assertEquals(5, SegmentPlanner.plan(5 * mib, 8).size)
        // 100 MiB with 8 requested -> 8 segments.
        assertEquals(8, SegmentPlanner.plan(100 * mib, 8).size)
        // 3 MiB with 32 requested -> 3 segments (floor caps it).
        assertEquals(3, SegmentPlanner.plan(3 * mib, 32).size)
    }

    @Test
    fun `effective 1 returns emptyList never a 1-segment table`() {
        // requested == 1: STREAM, never a 1-segment table.
        assertTrue(SegmentPlanner.plan(100 * mib, 1).isEmpty())
        // 1 MiB floor caps it at 1 even with many requested.
        assertTrue(SegmentPlanner.plan(2 * mib, 1).isEmpty())
        // A returned table always has >= 2 segments.
        for (total in listOf(2 * mib, 3 * mib, 10 * mib, 64 * mib)) {
            for (requested in listOf(2, 3, 8, 32, 128)) {
                val table = SegmentPlanner.plan(total, requested)
                assertTrue("table for total=$total requested=$requested", table.isEmpty() || table.size >= 2)
            }
        }
    }

    @Test
    fun `plan throws for totalBytes at most 0 or requestedConnections below 1`() {
        assertThrows(IllegalArgumentException::class.java) { SegmentPlanner.plan(0L, 8) }
        assertThrows(IllegalArgumentException::class.java) { SegmentPlanner.plan(-1L, 8) }
        assertThrows(IllegalArgumentException::class.java) { SegmentPlanner.plan(10 * mib, 0) }
        assertThrows(IllegalArgumentException::class.java) { SegmentPlanner.plan(10 * mib, -3) }
    }

    // ---- T018: validate ----

    @Test
    fun `validate empty list - false for splittable file, true below 2 MiB`() {
        assertFalse(SegmentPlanner.validate(emptyList(), 2 * mib))
        assertFalse(SegmentPlanner.validate(emptyList(), 10 * mib))
        assertTrue(SegmentPlanner.validate(emptyList(), mib))
        assertTrue(SegmentPlanner.validate(emptyList(), 2 * mib - 1))
    }

    @Test
    fun `validate is scoped to RANGE plans via expectedStream`() {
        // Effective == 1 STREAM is valid: empty list + expectedStream true.
        assertTrue(SegmentPlanner.validate(emptyList(), 10 * mib, expectedStream = true))
        // Missing table is a bug when STREAM was not expected.
        assertFalse(SegmentPlanner.validate(emptyList(), 10 * mib, expectedStream = false))
        // A non-empty table is invalid when STREAM was expected.
        val table = SegmentPlanner.plan(10 * mib, 4)
        assertFalse(SegmentPlanner.validate(table, 10 * mib, expectedStream = true))
        assertTrue(SegmentPlanner.validate(table, 10 * mib, expectedStream = false))
        // By-size STREAM is valid in both modes.
        assertTrue(SegmentPlanner.validate(emptyList(), mib, expectedStream = true))
        assertTrue(SegmentPlanner.validate(emptyList(), mib, expectedStream = false))
    }

    @Test
    fun `validate accepts every table plan produces`() {
        for (total in listOf(2 * mib, 3 * mib, 5 * mib, 10 * mib, 64 * mib, 100 * mib)) {
            for (requested in listOf(1, 2, 3, 8, 16, 32, 128)) {
                val table = SegmentPlanner.plan(total, requested)
                val expectedStream = requested == 1
                assertTrue(
                    "validate(total=$total, requested=$requested)",
                    SegmentPlanner.validate(table, total, expectedStream = expectedStream),
                )
            }
        }
    }

    @Test
    fun `validate rejects broken tables`() {
        val total = 10 * mib
        val good = SegmentPlanner.plan(total, 4)
        // Gap: second segment starts late.
        val gap = good.toMutableList()
        gap[1] = gap[1].copy(startByte = gap[1].startByte + 1)
        assertFalse(SegmentPlanner.validate(gap, total))
        // Overlap: second segment starts early.
        val overlap = good.toMutableList()
        overlap[1] = overlap[1].copy(startByte = overlap[1].startByte - 1)
        assertFalse(SegmentPlanner.validate(overlap, total))
        // Wrong end: last segment ends short.
        val short = good.toMutableList()
        short[3] = short[3].copy(endByteExclusive = total - 1)
        assertFalse(SegmentPlanner.validate(short, total))
        // 1-segment table is never valid.
        val one = listOf(PlannedSegment(0, 0L, total))
        assertFalse(SegmentPlanner.validate(one, total))
        // Segment below the 1 MiB floor.
        val tiny = listOf(
            PlannedSegment(0, 0L, 512L * 1024),
            PlannedSegment(1, 512L * 1024, total),
        )
        assertFalse(SegmentPlanner.validate(tiny, total))
        // First segment must start at 0.
        val late = good.toMutableList()
        late[0] = late[0].copy(startByte = 1L)
        assertFalse(SegmentPlanner.validate(late, total))
    }

    @Test
    fun `stored endByte is endByteExclusive minus 1`() {
        val total = 10 * mib
        val segments = SegmentPlanner.plan(total, 4)
        for (segment in segments) {
            // data-model.md note, spec FR-003: the stored inclusive endByte
            // is endByteExclusive - 1; the last segment stores totalBytes - 1.
            val storedEndByte = segment.endByteExclusive - 1
            assertTrue(storedEndByte >= segment.startByte)
        }
        assertEquals(total - 1, segments.last().endByteExclusive - 1)
        // Contiguity in stored form: next start == previous stored end + 1.
        for (i in 1 until segments.size) {
            assertEquals(segments[i - 1].endByteExclusive, segments[i].startByte)
        }
    }

    // ---- T002 (Phase 2.2): splitFirstHalfBytes ----

    @Test
    fun `splitFirstHalfBytes returns floor of remaining over 2 for splittable remainders`() {
        assertEquals(1 * mib, SegmentPlanner.splitFirstHalfBytes(2 * mib))
        assertEquals(2 * mib, SegmentPlanner.splitFirstHalfBytes(4 * mib))
        assertEquals(8 * mib, SegmentPlanner.splitFirstHalfBytes(16 * mib))
    }

    @Test
    fun `splitFirstHalfBytes returns null below 2 MiB`() {
        assertEquals(null, SegmentPlanner.splitFirstHalfBytes(2 * mib - 1))
        assertEquals(null, SegmentPlanner.splitFirstHalfBytes(mib))
        assertEquals(null, SegmentPlanner.splitFirstHalfBytes(0L))
    }

    @Test
    fun `splitFirstHalfBytes gives the extra byte to the second half on odd remainders`() {
        // remaining 5 MiB + 1 byte: first half floor((5 MiB + 1) / 2), second half floor + 1.
        val remaining = 5 * mib + 1
        val firstHalf = SegmentPlanner.splitFirstHalfBytes(remaining)!!
        assertEquals(remaining / 2, firstHalf)
        assertEquals(firstHalf + 1, remaining - firstHalf)
        // Odd remainder just above the gate: 2 MiB + 1 byte -> 1 MiB / (1 MiB + 1).
        val justOver = 2 * mib + 1
        assertEquals(mib, SegmentPlanner.splitFirstHalfBytes(justOver))
        assertEquals(mib + 1, justOver - SegmentPlanner.splitFirstHalfBytes(justOver)!!)
    }

    // ---- T002 (Phase 2.2): pickVictim ----

    private fun candidate(
        id: Long,
        startByte: Long,
        endByteExclusive: Long,
        liveDownloadedBytes: Long = 0,
    ) = SplitCandidate(
        id = id,
        segmentIndex = id.toInt(),
        startByte = startByte,
        endByteExclusive = endByteExclusive,
        liveDownloadedBytes = liveDownloadedBytes,
    )

    @Test
    fun `pickVictim picks the largest remaining range`() {
        val victim = SegmentPlanner.pickVictim(
            listOf(
                candidate(id = 1, startByte = 0, endByteExclusive = 4 * mib),
                candidate(id = 2, startByte = 4 * mib, endByteExclusive = 16 * mib),
                candidate(id = 3, startByte = 16 * mib, endByteExclusive = 20 * mib),
            ),
        )
        assertEquals(2L, victim?.id)
    }

    @Test
    fun `pickVictim breaks ties by lowest Room id`() {
        val victim = SegmentPlanner.pickVictim(
            listOf(
                candidate(id = 7, startByte = 8 * mib, endByteExclusive = 12 * mib),
                candidate(id = 3, startByte = 0, endByteExclusive = 4 * mib),
                candidate(id = 5, startByte = 4 * mib, endByteExclusive = 8 * mib),
            ),
        )
        assertEquals(3L, victim?.id)
    }

    @Test
    fun `pickVictim uses live progress - a nearly finished large segment loses`() {
        // Segment 1 is 16 MiB long but has 15 MiB live-downloaded (1 MiB
        // remaining); segment 2 is 4 MiB untouched and wins.
        val victim = SegmentPlanner.pickVictim(
            listOf(
                candidate(id = 1, startByte = 0, endByteExclusive = 16 * mib, liveDownloadedBytes = 15 * mib),
                candidate(id = 2, startByte = 16 * mib, endByteExclusive = 20 * mib),
            ),
        )
        assertEquals(2L, victim?.id)
    }

    @Test
    fun `pickVictim never picks a candidate below 2 MiB remaining`() {
        assertEquals(
            null,
            SegmentPlanner.pickVictim(
                listOf(
                    candidate(id = 1, startByte = 0, endByteExclusive = 2 * mib - 1),
                    candidate(id = 2, startByte = 2 * mib - 1, endByteExclusive = 4 * mib - 2),
                ),
            ),
        )
        // One eligible candidate among ineligible ones still wins.
        assertEquals(
            2L,
            SegmentPlanner.pickVictim(
                listOf(
                    candidate(id = 1, startByte = 0, endByteExclusive = mib),
                    candidate(id = 2, startByte = mib, endByteExclusive = 3 * mib),
                ),
            )?.id,
        )
    }

    @Test
    fun `pickVictim returns null for empty or all-ineligible lists`() {
        assertEquals(null, SegmentPlanner.pickVictim(emptyList()))
        assertEquals(
            null,
            SegmentPlanner.pickVictim(listOf(candidate(id = 1, startByte = 0, endByteExclusive = mib))),
        )
    }

    // ---- T002 (Phase 2.2): validateSplitTable ----

    @Test
    fun `validateSplitTable accepts a split table whose index order differs from byte order`() {
        val total = 10 * mib
        // Stolen half (index 4) sits in the middle by bytes.
        val table = listOf(
            PlannedSegment(0, 0L, 4 * mib),
            PlannedSegment(4, 4 * mib, 5 * mib),
            PlannedSegment(1, 5 * mib, total),
        )
        assertTrue(SegmentPlanner.validateSplitTable(table, total))
    }

    @Test
    fun `validateSplitTable rejects a gap an overlap a tiny segment and duplicate indices`() {
        val total = 10 * mib
        val good = listOf(
            PlannedSegment(0, 0L, 5 * mib),
            PlannedSegment(1, 5 * mib, total),
        )
        assertTrue(SegmentPlanner.validateSplitTable(good, total))
        // Gap.
        assertFalse(
            SegmentPlanner.validateSplitTable(
                listOf(
                    PlannedSegment(0, 0L, 5 * mib),
                    PlannedSegment(1, 5 * mib + 1, total),
                ),
                total,
            ),
        )
        // Overlap.
        assertFalse(
            SegmentPlanner.validateSplitTable(
                listOf(
                    PlannedSegment(0, 0L, 5 * mib),
                    PlannedSegment(1, 5 * mib - 1, total),
                ),
                total,
            ),
        )
        // Segment below the 1 MiB floor.
        assertFalse(
            SegmentPlanner.validateSplitTable(
                listOf(
                    PlannedSegment(0, 0L, 512L * 1024),
                    PlannedSegment(1, 512L * 1024, total),
                ),
                total,
            ),
        )
        // Duplicate indices.
        assertFalse(
            SegmentPlanner.validateSplitTable(
                listOf(
                    PlannedSegment(0, 0L, 5 * mib),
                    PlannedSegment(0, 5 * mib, total),
                ),
                total,
            ),
        )
        // Does not start at 0 / does not end at total.
        assertFalse(
            SegmentPlanner.validateSplitTable(
                listOf(
                    PlannedSegment(0, 1L, 5 * mib),
                    PlannedSegment(1, 5 * mib, total),
                ),
                total,
            ),
        )
        assertFalse(
            SegmentPlanner.validateSplitTable(
                listOf(
                    PlannedSegment(0, 0L, 5 * mib),
                    PlannedSegment(1, 5 * mib, total - 1),
                ),
                total,
            ),
        )
    }

    // ---- T003 (Phase 2.2): randomized split simulation (SC-003) ----

    /**
     * In-memory model of one download's segment table as the engine's
     * steal sequence sees it: each row carries its live downloaded bytes
     * and whether a worker is currently assigned (live handle). A row
     * with no live handle is PENDING (e.g. never launched) and is
     * never a steal candidate (FR-001 eligibility, contract §2.2).
     * B19: a segment parked in retry backoff KEEPS its live handle and
     * IS a candidate — backoff is not PENDING, so the simulation's
     * "park" step below models a handle loss (never launched), not a
     * backoff.
     */
    private data class SimSegment(
        var segment: PlannedSegment,
        var liveDownloaded: Long = 0,
        var live: Boolean = true,
        var done: Boolean = false,
    ) {
        val remaining: Long get() = segment.lengthBytes - liveDownloaded
    }

    private fun simTable(totalBytes: Long, connections: Int): MutableList<SimSegment> =
        SegmentPlanner.plan(totalBytes, connections).map { SimSegment(it) }.toMutableList()

    /** One steal step against the model: pick → clip → record → thief. Returns true if a steal happened. */
    private fun simSteal(table: MutableList<SimSegment>): Boolean {
        val candidates = table.filter { it.live && !it.done }
            .map {
                SplitCandidate(
                    id = it.segment.segmentIndex.toLong() + 1, // Room ids start at 1
                    segmentIndex = it.segment.segmentIndex,
                    startByte = it.segment.startByte,
                    endByteExclusive = it.segment.endByteExclusive,
                    liveDownloadedBytes = it.liveDownloaded,
                )
            }
        val victim = SegmentPlanner.pickVictim(candidates) ?: return false
        val victimRow = table.first { it.segment.segmentIndex == victim.segmentIndex }
        val firstHalf = SegmentPlanner.splitFirstHalfBytes(victim.remainingBytes)
            ?: return false
        // The simulation never picks a victim whose remaining is < 2 MiB
        // and never produces a half < 1 MiB.
        assertTrue("victim remaining must be >= 2 MiB", victim.remainingBytes >= 2 * mib)
        assertTrue("first half must be >= 1 MiB", firstHalf >= mib)
        assertTrue("second half must be >= 1 MiB", victim.remainingBytes - firstHalf >= mib)
        val splitPoint = victim.startByte + victim.liveDownloadedBytes + firstHalf
        val oldEnd = victim.endByteExclusive
        // Clip: the victim keeps [start, splitPoint); the thief takes [splitPoint, oldEnd).
        victimRow.segment = victimRow.segment.copy(endByteExclusive = splitPoint)
        val newIndex = table.maxOf { it.segment.segmentIndex } + 1
        table.add(
            SimSegment(
                segment = PlannedSegment(newIndex, splitPoint, oldEnd),
                liveDownloaded = 0,
                live = true,
            ),
        )
        return true
    }

    @Test
    fun `simulation - random sizes connections and slow workers keep the coverage invariant`() {
        val random = Random(20261126L)
        repeat(200) { scenario ->
            val totalBytes = when (random.nextInt(4)) {
                0 -> random.nextLong(2 * mib, 16 * mib)
                1 -> random.nextLong(16 * mib, 64 * mib)
                2 -> random.nextLong(64 * mib, 128 * mib)
                else -> random.nextLong(128 * mib, 256 * mib)
            }
            val requested = random.nextInt(1, 33)
            val table = simTable(totalBytes, requested)
            if (table.isEmpty()) return@repeat // STREAM: no segments, no steals.
            val steps = random.nextInt(1, 61)
            repeat(steps) { step ->
                // Randomly advance a live worker, complete one, or park
                // one in retry backoff (PENDING, no live handle).
                val liveRows = table.filter { it.live && !it.done }
                when (random.nextInt(4)) {
                    0 -> {
                        // Progress: a live worker downloads a random chunk.
                        val row = liveRows.randomOrNull(random) ?: return@repeat
                        val advance = random.nextLong(0L, row.remaining + 1)
                        row.liveDownloaded = (row.liveDownloaded + advance).coerceAtMost(row.segment.lengthBytes)
                    }
                    1 -> {
                        // Completion: a live worker finishes; a free slot steals.
                        val row = liveRows.randomOrNull(random) ?: return@repeat
                        row.liveDownloaded = row.segment.lengthBytes
                        row.done = true
                        row.live = false
                        if (simSteal(table)) {
                            assertTrue(
                                "scenario $scenario step $step: validateSplitTable after steal",
                                SegmentPlanner.validateSplitTable(table.map { it.segment }, totalBytes),
                            )
                        }
                    }
                    2 -> {
                        // Handle loss: a live worker's handle goes away
                        // (e.g. never launched); its row is PENDING and
                        // must never be a candidate. B19: this is NOT a
                        // retry backoff — a backoff-parked segment keeps
                        // its handle and IS a steal candidate.
                        val row = liveRows.randomOrNull(random) ?: return@repeat
                        row.live = false
                    }
                    else -> {
                        // A PENDING row's worker returns (new attempt).
                        val pending = table.filter { !it.live && !it.done }.randomOrNull(random)
                        if (pending != null) pending.live = true
                    }
                }
                assertTrue(
                    "scenario $scenario step $step: validateSplitTable",
                    SegmentPlanner.validateSplitTable(table.map { it.segment }, totalBytes),
                )
                // No segment may be split below the 1 MiB floor.
                for (row in table) {
                    assertTrue(
                        "scenario $scenario step $step: segment ${row.segment.segmentIndex} >= 1 MiB",
                        row.segment.lengthBytes >= mib,
                    )
                }
            }
        }
    }

    @Test
    fun `simulation - a PENDING segment is never a steal candidate even when largest`() {
        val total = 64 * mib
        val table = simTable(total, 4)
        // Segment 3 (last, 16 MiB untouched) is PENDING — no live handle.
        val pending = table[3]
        pending.live = false
        // The live segments have small remainders: only segment 0 (16 MiB)
        // is eligible; the PENDING 16 MiB segment must not be picked.
        table[0].liveDownloaded = 0
        table[1].liveDownloaded = 15 * mib
        table[2].liveDownloaded = 15 * mib
        val candidates = table.filter { it.live && !it.done }
            .map {
                SplitCandidate(
                    id = it.segment.segmentIndex.toLong() + 1,
                    segmentIndex = it.segment.segmentIndex,
                    startByte = it.segment.startByte,
                    endByteExclusive = it.segment.endByteExclusive,
                    liveDownloadedBytes = it.liveDownloaded,
                )
            }
        // The PENDING segment is not in the candidate list at all.
        assertTrue("PENDING segment must not be a candidate", candidates.none { it.segmentIndex == 3 })
        val victim = SegmentPlanner.pickVictim(candidates)
        assertEquals(0, victim?.segmentIndex)
        // And if every live segment is ineligible, no steal happens even
        // though the PENDING segment holds the largest remaining range.
        table[0].liveDownloaded = 15 * mib
        val noVictim = SegmentPlanner.pickVictim(
            table.filter { it.live && !it.done }.map {
                SplitCandidate(
                    id = it.segment.segmentIndex.toLong() + 1,
                    segmentIndex = it.segment.segmentIndex,
                    startByte = it.segment.startByte,
                    endByteExclusive = it.segment.endByteExclusive,
                    liveDownloadedBytes = it.liveDownloaded,
                )
            },
        )
        assertEquals(null, noVictim)
    }

    @Test
    fun `simulation - two completions in sequence re-evaluate against the post-split table (FR-017)`() {
        val total = 64 * mib
        val table = simTable(total, 4)
        // Segments 1 and 2 are nearly done (1 MiB remaining each —
        // below the 2 MiB gate), so segment 3 (untouched, 16 MiB
        // remaining) is the only eligible victim for the first steal.
        table[1].liveDownloaded = 15 * mib
        table[2].liveDownloaded = 15 * mib
        // First completion: segment 0 finishes; steal from segment 3.
        table[0].liveDownloaded = table[0].segment.lengthBytes
        table[0].done = true
        table[0].live = false
        assertTrue(simSteal(table))
        assertTrue(SegmentPlanner.validateSplitTable(table.map { it.segment }, total))
        // After the first steal, segment 3 is [48 MiB, 56 MiB) (8 MiB)
        // and the thief holds [56 MiB, 64 MiB) (8 MiB). Both have 8 MiB
        // remaining — a tie the next steal would break by lowest id.
        val victimAfterFirst = table.first { it.segment.segmentIndex == 3 }
        assertEquals(48 * mib, victimAfterFirst.segment.startByte)
        assertEquals(56 * mib, victimAfterFirst.segment.endByteExclusive)
        val thiefAfterFirst = table.first { it.segment.segmentIndex == 4 }
        assertEquals(56 * mib, thiefAfterFirst.segment.startByte)
        assertEquals(64 * mib, thiefAfterFirst.segment.endByteExclusive)
        // The slow worker on segment 3 keeps going (7 MiB of its 8 MiB
        // downloaded), so its remaining drops to 1 MiB — ineligible.
        // Second completion: segment 1 finishes; the second steal MUST
        // re-evaluate against the post-split table — the largest remaining
        // is now the thief's 8 MiB (index 4), not segment 3's 1 MiB
        // (and not the pre-split table's largest, segment 3 untouched).
        victimAfterFirst.liveDownloaded = 7 * mib
        table[1].liveDownloaded = table[1].segment.lengthBytes
        table[1].done = true
        table[1].live = false
        val candidates = table.filter { it.live && !it.done }
            .map {
                SplitCandidate(
                    id = it.segment.segmentIndex.toLong() + 1,
                    segmentIndex = it.segment.segmentIndex,
                    startByte = it.segment.startByte,
                    endByteExclusive = it.segment.endByteExclusive,
                    liveDownloadedBytes = it.liveDownloaded,
                )
            }
        val secondVictim = SegmentPlanner.pickVictim(candidates)
        assertEquals("second steal must target the post-split largest segment", 4, secondVictim?.segmentIndex)
        assertTrue(simSteal(table))
        assertTrue(SegmentPlanner.validateSplitTable(table.map { it.segment }, total))
        assertEquals("two steals add two rows", 6, table.size)
    }


    @Test
    fun `simulation - random scenarios keep the coverage invariant`() {
        val random = Random(20261126L)
        repeat(200) { scenario ->
            val totalBytes = when (random.nextInt(4)) {
                0 -> random.nextLong(1L, 2 * mib) // below split threshold: STREAM
                1 -> 2 * mib + random.nextLong(0L, mib) // just over the threshold
                2 -> random.nextLong(2 * mib, 64 * mib)
                else -> random.nextLong(64 * mib, 256 * mib)
            }
            val requested = random.nextInt(1, 41)
            val table = SegmentPlanner.plan(totalBytes, requested)
            // Effective connection count is 1 exactly when the download
            // stays single-stream: requested == 1, or below the threshold.
            val expectedStream = requested == 1 || totalBytes < SegmentPlanner.MIN_SPLIT_BYTES
            assertTrue(
                "scenario $scenario: validate(total=$totalBytes, requested=$requested)",
                SegmentPlanner.validate(table, totalBytes, expectedStream = expectedStream),
            )
            simulateWorkerLifecycle(random, table, totalBytes, expectedStream, scenario)
        }
    }

    /**
     * Simulates workers being assigned to segments, completing, failing
     * (segment restarts from its durable offset — same range, new worker),
     * pausing and resuming. After every step the table must still validate
     * and no range may be assigned to two workers at once.
     */
    private fun simulateWorkerLifecycle(
        random: Random,
        table: List<PlannedSegment>,
        totalBytes: Long,
        expectedStream: Boolean,
        scenario: Int,
    ) {
        if (table.isEmpty()) return // STREAM: no segments, no workers.
        // segmentIndex -> workerId (null = unassigned).
        val assignment = mutableMapOf<Int, Int>()
        val done = mutableSetOf<Int>()
        var nextWorkerId = 0
        val steps = random.nextInt(1, 51)
        repeat(steps) { step ->
            val segment = table[random.nextInt(table.size)]
            when (random.nextInt(5)) {
                0 -> {
                    // Assign a worker (only if unassigned and not done).
                    if (segment.segmentIndex !in assignment && segment.segmentIndex !in done) {
                        assignment[segment.segmentIndex] = nextWorkerId++
                    }
                }
                1 -> {
                    // Worker completes its segment.
                    if (segment.segmentIndex in assignment) {
                        assignment.remove(segment.segmentIndex)
                        done.add(segment.segmentIndex)
                    }
                }
                2 -> {
                    // Worker fails: segment restarts, range freed for a new worker.
                    assignment.remove(segment.segmentIndex)
                }
                3 -> {
                    // Pause then resume: assignment is kept, nothing changes.
                }
                4 -> {
                    // Failed worker's segment is re-assigned to a new worker.
                    if (segment.segmentIndex !in assignment && segment.segmentIndex !in done) {
                        assignment[segment.segmentIndex] = nextWorkerId++
                    }
                }
            }
            // Invariant after every step: the table still validates.
            assertTrue(
                "scenario $scenario step $step: validate",
                SegmentPlanner.validate(table, totalBytes, expectedStream = expectedStream),
            )
            // No range assigned to two workers at once: one worker per
            // segment, and assigned ranges are pairwise disjoint.
            val assigned = assignment.entries.toList()
            assertEquals(
                "scenario $scenario step $step: one worker per segment",
                assigned.size,
                assigned.map { it.key }.toSet().size,
            )
            assertEquals(
                "scenario $scenario step $step: worker ids are unique",
                assigned.size,
                assigned.map { it.value }.toSet().size,
            )
            for (i in assigned.indices) {
                for (j in i + 1 until assigned.size) {
                    val a = table[assigned[i].key]
                    val b = table[assigned[j].key]
                    assertTrue(
                        "scenario $scenario step $step: ranges ${a.startByte}-${a.endByteExclusive} and " +
                            "${b.startByte}-${b.endByteExclusive} overlap",
                        a.endByteExclusive <= b.startByte || b.endByteExclusive <= a.startByte,
                    )
                }
            }
        }
    }
}

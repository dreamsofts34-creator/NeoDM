package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 8.1 (US-8.1, T008, FR-802): the checkpoint-path microbenchmark.
 * One tick's `force()` cost and one tick's Room-commit cost, measured
 * separately, isolated, repeated, medians reported.
 *
 * - `force()` share: a REAL SegmentWriter on a REAL temp file, real
 *   fsync (`channel.force(false)`), 50 timed iterations, median. This
 *   is the honest fsync cost — the dominant share.
 * - Room-commit share: `repository.checkpointSegments` carrying all 8
 *   segments' offsets (the batched form), 50 timed iterations, median.
 *   HONEST LIMIT: the engine test kit's repository is the in-memory
 *   repository, not a real Room/SQLite database (the JVM Room bridge
 *   lives in core-data's test tree and cannot be reused here), so this
 *   share is the repository-layer cost, NOT the real SQLite commit cost.
 *   The real SQLite commit cost is the residual in the 1 GiB harness
 *   cost (total checkpoint cost − force share), reported by
 *   CheckpointCostHarnessTest. The split's job is to say which share
 *   dominates — the force() number is the real one, and it is the
 *   share the coalesced-fsync candidate (b) targets.
 *
 * No harness needed; runs on the plain JVM. Compile-checked only during
 * the build; the suite runs in the combined 8–9 verification gate.
 */
class CheckpointMicrobenchmark {

    companion object {
        const val ITERATIONS = 50
        const val SEGMENTS = 8
    }

    private fun median(samples: List<Long>): Long {
        val sorted = samples.sorted()
        return sorted[sorted.size / 2]
    }

    @Test
    fun `one tick force cost and one tick Room-commit cost are measured separately`() = runBlocking {
        // ---- force() share: real writer, real file, real fsync ----
        val partFile = File.createTempFile("neodm-micro-force", ".part")
        val writer = SegmentWriter(partFile, fsyncEnabled = true)
        writer.open()
        try {
            val chunk = ByteArray(1024 * 1024) { (it % 251).toByte() }
            var offset = 0L
            val forceSamples = mutableListOf<Long>()
            repeat(ITERATIONS) {
                writer.write(chunk, chunk.size, offset)
                offset += chunk.size
                val start = System.nanoTime()
                writer.force()
                forceSamples.add(System.nanoTime() - start)
            }
            val forceMedianNs = median(forceSamples)
            val forceMedianUs = forceMedianNs / 1_000.0

            // ---- Room-commit share: batched checkpointSegments, 8 segments ----
            val kit = EngineTestKit(FakeHarness())
            try {
                val downloadId = kit.repository.insert(
                    DownloadEntity(
                        url = "https://example.invalid/microbenchmark",
                        fileName = "microbenchmark.bin",
                        status = DownloadStatus.RUNNING,
                        totalBytes = 1L * 1024 * 1024 * 1024,
                        partPath = "",
                        createdAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                val segmentIds = (0 until SEGMENTS).map { index ->
                    kit.repository.insertSegment(
                        SegmentEntity(
                            downloadId = downloadId,
                            segmentIndex = index,
                            startByte = index * 128L * 1024 * 1024,
                            endByte = (index + 1) * 128L * 1024 * 1024 - 1,
                            state = SegmentState.RUNNING,
                        ),
                    )
                }
                val commitSamples = mutableListOf<Long>()
                var tickBytes = 0L
                repeat(ITERATIONS) {
                    tickBytes += 1L * 1024 * 1024
                    val checkpoints = segmentIds.associateWith { tickBytes }
                    val start = System.nanoTime()
                    kit.repository.checkpointSegments(downloadId, checkpoints, System.currentTimeMillis())
                    commitSamples.add(System.nanoTime() - start)
                }
                val commitMedianNs = median(commitSamples)
                val commitMedianUs = commitMedianNs / 1_000.0

                // ---- report: the two shares separately, never blended ----
                val totalUs = forceMedianUs + commitMedianUs
                val forceSharePct = if (totalUs > 0) forceMedianUs / totalUs * 100 else 0.0
                println("MICRO force() per tick: median=${"%.1f".format(forceMedianUs)}us (n=$ITERATIONS, min=${forceSamples.min() / 1_000}us, max=${forceSamples.max() / 1_000}us)")
                println("MICRO Room-commit per tick (8 segments, in-memory repository layer): median=${"%.1f".format(commitMedianUs)}us (n=$ITERATIONS, min=${commitSamples.min() / 1_000}us, max=${commitSamples.max() / 1_000}us)")
                println("MICRO checkpoint tick total (microbenchmark): ${"%.1f".format(totalUs)}us, force share=${"%.1f".format(forceSharePct)}%")
                println("MICRO note: the Room-commit share above is the in-memory repository layer; the real SQLite commit cost is the 1 GiB harness residual (total checkpoint cost - force share).")

                // The two shares are real, separately measured costs.
                assertTrue("force() must cost real time (median ${forceMedianUs}us)", forceMedianNs > 0)
                assertTrue("Room-commit must cost real time (median ${commitMedianUs}us)", commitMedianNs > 0)
                // Beta fix plan (2026-11-30): NO dominance assertion.
                // The old "force() must dominate the tick" premise is
                // false on fast disks — on the VPS, force() measured
                // 0.7 us against a 1.5 us Room-commit (force share
                // 31.8%), so the assertion failed on a correct run.
                // Which share dominates is disk-dependent; both shares
                // are printed above, and both being real (> 0) is the
                // property this test pins. The 1 GiB harness residual
                // (total checkpoint cost minus the force share) is what
                // judges the real SQLite cost, not this microbenchmark.
            } finally {
                kit.close()
            }
        } finally {
            writer.close()
            partFile.delete()
        }
    }
}

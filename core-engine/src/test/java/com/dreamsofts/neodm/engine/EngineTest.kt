package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DatabaseHealth
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.engine.di.EngineModule
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.Health
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class EngineTest {
    @Test
    fun engineModuleLivesInItsOwnPackage() {
        assertEquals(
            "com.dreamsofts.neodm.engine.di",
            EngineModule::class.java.packageName,
        )
    }

    @Test
    fun engineImplLivesInItsOwnPackage() {
        assertEquals(
            "com.dreamsofts.neodm.engine",
            EngineImpl::class.java.packageName,
        )
    }

    // ---- Phase 2.1 US1 (T027, T032a) ----

    private fun rangeProbe(totalBytes: Long) = ProbeResult(
        finalUrl = "http://127.0.0.1/range-ok/file.bin",
        redirectTrail = emptyList(),
        totalBytes = totalBytes,
        rangeSupported = true,
        etag = "\"$totalBytes-1\"",
        etagWeak = null,
        lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
        fileName = "file.bin",
        mimeType = "application/octet-stream",
        isTrap = false,
        failureReason = null,
    )

    @Test
    fun `128 segment workers actually run concurrently on the dedicated worker dispatcher`() = runBlocking {
        // Fakes, not a real 128-segment file (T027): the probe reports a
        // 128 MiB range-supporting file and the fake factory serves
        // deterministic slices. On Dispatchers.IO (64-thread ceiling) at
        // most 64 workers could overlap; the dedicated cached pool must
        // let all 128 overlap.
        // Hold is 1000 ms, not 200 ms: launching 128 workers takes a
        // measurable ramp on a cold JVM, and with a 200 ms hold the
        // earliest workers finished before the latest launched — the
        // Phase 2 gate observed a peak of 104/128 in a single-class
        // run (128/128 in the warm 9-class group run). A 1 s hold
        // makes the overlap deterministic without touching the
        // assertion itself (still exactly 128).
        val totalBytes = 128L * 1024 * 1024
        val factory = DeterministicCallFactory(totalBytes, holdMs = 1000)
        val server = FakeHarness()
        val kit = EngineTestKit(
            server,
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            engineSettings = FakeEngineSettings(true),
            probeClientOverride = FakeProbeClient(rangeProbe(totalBytes)),
            downloadClientOverride = factory,
        )
        try {
            val id = kit.engine.enqueue(
                EnqueueRequest(server.url("range-ok"), requestedConnections = 128),
            )
            // 300 s, not 120 s: on a loaded CI runner the 128-worker
            // ramp + 128 MiB deterministic build + hash can exceed 120 s
            // (locally ~5 s; CI timed out at 120 s). The bound only
            // guards against a genuine stall; the 128-overlap assertion
            // below is unchanged.
            withTimeout(300_000) {
                while (kit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            val row = kit.repository.get(id)!!
            assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
            assertEquals(totalBytes, row.downloadedBytes)
            val segments = kit.repository.getSegments(id)
            assertEquals("expected 128 segment rows", 128, segments.size)
            assertTrue("all segments must be DONE", segments.all { it.state == SegmentState.DONE })
            assertEquals(
                "all 128 workers must have overlapped (dedicated dispatcher, not Dispatchers.IO)",
                128,
                factory.maxObserved.get(),
            )
        } finally {
            kit.close()
            server.close()
        }
    }

    @Test
    fun `no progress event is emitted between checkpoints during a fast single-stream transfer`() = runBlocking {
        // 1 MiB file, MID tier (500 ms progress tick, FR-1304): the whole
        // transfer takes far less than one tick, so the only progress
        // event must be the final one.
        // CI-36: the transfer is driven by a DeterministicCallFactory
        // with a 100 ms hold (not the bare FakeHarness): on a fast or
        // loaded machine the harness-served 1 MiB transfer can finish
        // before the post-enqueue collector subscribes, and the final
        // Progress — emitted on the replay=0 event flow — is lost, so
        // the test spuriously sees 0 events (flaky under load). A 100 ms
        // hold makes the transfer ~100 ms on any machine: the collector
        // (UNDISPATCHED) is subscribed in ~ms, the transfer still spans
        // far less than one 500 ms tick, and exactly the final event
        // fires. Same pattern as the FR-1304 test's 500 ms hold.
        // Assertions unchanged.
        val totalBytes = 1L * 1024 * 1024
        val factory = DeterministicCallFactory(totalBytes, holdMs = 100)
        val server = FakeHarness()
        val kit = EngineTestKit(
            server,
            probeClientOverride = FakeProbeClient(rangeProbe(totalBytes)),
            downloadClientOverride = factory,
        )
        try {
            val seenProgress = mutableListOf<DownloadEvent.Progress>()
            val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
            val collectJob = kit.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                kit.engine.observe(id).collect { event ->
                    if (event is DownloadEvent.Progress) seenProgress.add(event)
                }
            }
            try {
                withTimeout(60_000) {
                    while (kit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
                }
            } finally {
                collectJob.cancel()
            }
            assertEquals("exactly one progress event (the final one)", 1, seenProgress.size)
            assertEquals(totalBytes, seenProgress[0].downloadedBytes)
        } finally {
            kit.close()
            server.close()
        }
    }

    @Test
    fun `enqueue tags the incognito bit on the row and the summary (spec 022 S-4)`() = runBlocking {
        val server = FakeHarness()
        val kit = EngineTestKit(server)
        try {
            // The row insert is synchronous in enqueue — no transfer
            // needs to run for the flag to land.
            val privateId = kit.engine.enqueue(EnqueueRequest(server.url("range-ok"), incognito = true))
            val normalId = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
            assertEquals(true, kit.repository.get(privateId)?.incognito)
            assertEquals(false, kit.repository.get(normalId)?.incognito)
            val summaries = kit.engine.observeAll().first()
            assertEquals(true, summaries.first { it.id == privateId }.incognito)
            assertEquals(false, summaries.first { it.id == normalId }.incognito)
        } finally {
            kit.close()
            server.close()
        }
    }

    @Test
    fun `enqueue maps resume support and parallelism onto the summary (build 14 verdict improvements)`() = runBlocking {
        // 64 MiB: the planner only splits at >= 2 MiB, so the
        // default 1 MiB harness would plan every file STREAM.
        val server = FakeHarness(size = 64L * 1024 * 1024)
        val kit = EngineTestKit(server)
        try {
            // `range-ok` probes rangeSupported=true with a 64 MiB
            // file — the planner splits it (RANGE, >= 2 segments).
            // `range-ignored` probes rangeSupported=false — the
            // planner keeps it single-stream (STREAM).
            val parallelId = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
            val singleId = kit.engine.enqueue(EnqueueRequest(server.url("range-ignored")))
            val rowParallel = kit.repository.get(parallelId)
            val rowSingle = kit.repository.get(singleId)
            assertEquals(true, rowParallel?.acceptRanges)
            assertEquals(false, rowSingle?.acceptRanges)
            assertEquals(TransferKind.RANGE, rowParallel?.transferKind)
            assertEquals(TransferKind.STREAM, rowSingle?.transferKind)
            val summaries = kit.engine.observeAll().first()
            val parallel = summaries.first { it.id == parallelId }
            val single = summaries.first { it.id == singleId }
            assertEquals(true, parallel.resumeSupported)
            assertEquals(true, parallel.isParallel)
            assertEquals(false, single.resumeSupported)
            assertEquals(false, single.isParallel)
        } finally {
            kit.close()
            server.close()
        }
    }

    @Test
    fun `parallel progress events are throttled to the HIGH tier tick (FR-1304)`() = runBlocking {
        // Phase 2.13 (FR-1304): the conflated progress interval is the
        // tier progress tick, not the checkpoint cadence — HIGH is 4 Hz
        // (250 ms). The Phase 1 form of this test pinned "exactly one
        // event" on the 1 s checkpoint interval; that premise died with
        // FR-1304. A 4 MiB parallel transfer on a cold JVM takes well
        // over one tick (measured 1.869 s in the Phase 2 gate), so a
        // mid-transfer event is CORRECT — what the tick guarantees is
        // spacing: no two non-final events closer than one tick, bytes
        // strictly increasing, and the final event carrying totalBytes.
        val totalBytes = 4L * 1024 * 1024
        // holdMs 500, not 50: the transfer must span several HIGH ticks
        // (250 ms) for the throttling assertions to have anything to
        // check, and the collector must be subscribed before the first
        // emit. On a warm/fast JVM the 50 ms hold finished the whole
        // transfer in ~170 ms — under one tick, so no periodic emit
        // ever fired and the final emit raced the collector's subscribe
        // (observe() reads the row before subscribing to the
        // non-replaying event flow). A 500 ms hold makes the transfer
        // ~600 ms on any machine: the collector (UNDISPATCHED) is
        // subscribed in ~ms, periodic emits fire at the tick, and the
        // final emit is observed. Assertions unchanged.
        val factory = DeterministicCallFactory(totalBytes, holdMs = 500)
        val server = FakeHarness()
        val kit = EngineTestKit(
            server,
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            engineSettings = FakeEngineSettings(true),
            probeClientOverride = FakeProbeClient(rangeProbe(totalBytes)),
            downloadClientOverride = factory,
        )
        try {
            val seenProgress = mutableListOf<Pair<Long, DownloadEvent.Progress>>()
            val id = kit.engine.enqueue(
                EnqueueRequest(server.url("range-ok"), requestedConnections = 2),
            )
            val collectJob = kit.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                kit.engine.observe(id).collect { event ->
                    if (event is DownloadEvent.Progress) {
                        seenProgress.add(System.currentTimeMillis() to event)
                    }
                }
            }
            try {
                withTimeout(60_000) {
                    while (kit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
                }
            } finally {
                collectJob.cancel()
            }
            val row = kit.repository.get(id)!!
            assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
            assertTrue("at least the final progress event", seenProgress.isNotEmpty())
            // Final event carries the whole file.
            assertEquals(totalBytes, seenProgress.last().second.downloadedBytes)
            // Bytes strictly increase across events.
            val bytes = seenProgress.map { it.second.downloadedBytes }
            for (i in 1 until bytes.size) {
                assertTrue("progress bytes strictly increase", bytes[i] > bytes[i - 1])
            }
            // Non-final events are spaced by the tick: the emitter
            // refuses any emit inside 250 ms of the last one, so two
            // non-final events can never be closer than the tick on
            // the emit side. The collector observes them through a
            // flow, so allow 100 ms of delivery jitter — a 150 ms
            // floor still proves throttling (an unthrottled emitter
            // would fire per 128 KiB chunk, ~ms apart). The final
            // emit is unconditional, so it is excluded from the gap
            // check. Every non-final event is mid-transfer.
            val tickMs = 250L
            val nonFinal = seenProgress.dropLast(1)
            for ((_, event) in nonFinal) {
                assertTrue("non-final event is mid-transfer", event.downloadedBytes < totalBytes)
            }
            for (i in 1 until nonFinal.size) {
                val gap = nonFinal[i].first - nonFinal[i - 1].first
                assertTrue(
                    "non-final progress events spaced by the HIGH tick " +
                        "(>= ${tickMs - 100} ms observed, was $gap ms)",
                    gap >= tickMs - 100,
                )
            }
        } finally {
            kit.close()
            server.close()
        }
    }

    // ---- Phase 2.1 US5 (T044a) ----

    @Test
    fun `enqueue caps 64 requested connections at the 32 MID advanced ceiling`() = runBlocking {
        // T044a (Repair round 2): the T020 pure-policy test does not
        // prove the engine uses the policy — this test enqueues with
        // requestedConnections = 64 on a MID-tier profile with the
        // toggle on and asserts the persisted segment table holds
        // exactly the capped effective count (32), and at most 32
        // workers actually ran.
        val totalBytes = 64L * 1024 * 1024
        val factory = DeterministicCallFactory(totalBytes, holdMs = 200)
        val server = FakeHarness()
        val kit = EngineTestKit(
            server,
            deviceProfile = DeviceProfile(DeviceTier.MID, 2_000),
            engineSettings = FakeEngineSettings(true),
            probeClientOverride = FakeProbeClient(rangeProbe(totalBytes)),
            downloadClientOverride = factory,
            // Phase 2.2: this test asserts the planner's capped segment
            // count (32); a steal would add legitimate extra rows.
            resplittingEnabled = false,
        )
        try {
            val id = kit.engine.enqueue(
                EnqueueRequest(server.url("range-ok"), requestedConnections = 64),
            )
            withTimeout(120_000) {
                while (kit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            val row = kit.repository.get(id)!!
            assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
            assertEquals(totalBytes, row.downloadedBytes)
            val segments = kit.repository.getSegments(id)
            assertEquals("segment count must match the capped effective count (32)", 32, segments.size)
            assertTrue("all segments must be DONE", segments.all { it.state == SegmentState.DONE })
            assertTrue(
                "at most 32 workers may run, got ${factory.maxObserved.get()}",
                factory.maxObserved.get() <= 32,
            )
        } finally {
            kit.close()
            server.close()
        }
    }

    @Test
    fun `enqueue on LOW tier with default settings plans at most 4 workers`() = runBlocking {
        // T044a: LOW-tier profile, toggle off (default settings),
        // requestedConnections null (policy default) — the LOW default
        // is 4, so the persisted segment table must hold exactly 4
        // rows and at most 4 workers may actually run.
        val totalBytes = 64L * 1024 * 1024
        val factory = DeterministicCallFactory(totalBytes, holdMs = 200)
        val server = FakeHarness()
        val kit = EngineTestKit(
            server,
            deviceProfile = DeviceProfile(DeviceTier.LOW, 3_000),
            engineSettings = FakeEngineSettings(),
            probeClientOverride = FakeProbeClient(rangeProbe(totalBytes)),
            downloadClientOverride = factory,
            // Phase 2.2: this test asserts the planner's LOW segment
            // count (4); a steal would add legitimate extra rows.
            resplittingEnabled = false,
        )
        try {
            val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
            withTimeout(120_000) {
                while (kit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            val row = kit.repository.get(id)!!
            assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
            assertEquals(totalBytes, row.downloadedBytes)
            val segments = kit.repository.getSegments(id)
            assertEquals("segment count must match the LOW default (4)", 4, segments.size)
            assertTrue("all segments must be DONE", segments.all { it.state == SegmentState.DONE })
            assertTrue(
                "at most 4 workers may run, got ${factory.maxObserved.get()}",
                factory.maxObserved.get() <= 4,
            )
        } finally {
            kit.close()
            server.close()
        }
    }

    @Test
    fun `re-splitting is enabled by default and never read from Settings or UI`() = runBlocking {
        // Phase 2.2 (FR-002/FR-017): the engine's resplitting seam defaults
        // to true; there is no Settings key and no UI toggle for it — the
        // constructor default is the whole mechanism.
        val server = FakeHarness()
        val kit = EngineTestKit(server)
        try {
            assertTrue("the default-constructed engine must have re-splitting on", kit.engine.resplittingEnabled)
            val offKit = EngineTestKit(server, resplittingEnabled = false)
            try {
                assertTrue("the seam must be flippable off by tests only", !offKit.engine.resplittingEnabled)
            } finally {
                offKit.close()
            }
        } finally {
            kit.close()
            server.close()
        }
    }

    // ---- Phase 2.3 US5 (T026): fail-safe mode ----

    @Test
    fun `corrupt database gate rejects mutations with DB_CORRUPT and leaves reads untouched`() = runBlocking {
        val server = FakeHarness()
        val kit = EngineTestKit(server)
        try {
            // The kit builds its own engine eagerly, and that engine's
            // startup reconcile runs concurrently with this test. Await
            // it while the database is still empty — otherwise its
            // reconcile can land after the rows below are seeded and
            // convert the RUNNING leftover to PAUSED (T048 option B),
            // which is exactly what this test asserts the corrupt
            // engine must NOT do. The Phase 2 gate caught this race
            // (1 failure in 4 runs). pause() on a missing id awaits
            // ready and returns without touching any row.
            kit.engine.pause(-1L)
            // Seed every row shape BEFORE the engine is constructed:
            // its ready runs the gate at construction, and reconcile
            // must be skipped entirely on a corrupt report.
            val now = System.currentTimeMillis()
            val total = server.fileSize()
            val url = server.url("range-ok")
            val runningId = kit.repository.insert(
                DownloadEntity(
                    url = url, finalUrl = url, fileName = "file.bin",
                    mimeType = "application/octet-stream", totalBytes = total,
                    etag = "\"$total-1\"", lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                    transferKind = TransferKind.RANGE, status = DownloadStatus.RUNNING,
                    partPath = "", downloadedBytes = 256 * 1024L,
                    createdAt = now, updatedAt = now,
                ),
            )
            val runningPart = File(kit.partDir, "$runningId.part")
            runningPart.writeBytes(FakeHarness.deterministicBytes(total, 1).copyOf(256 * 1024))
            kit.repository.update(kit.repository.get(runningId)!!.copy(partPath = runningPart.absolutePath))
            kit.repository.insertSegment(
                SegmentEntity(
                    downloadId = runningId, segmentIndex = 0, startByte = 0, endByte = total - 1,
                    downloadedBytes = 256 * 1024L, state = SegmentState.RUNNING,
                ),
            )
            val pausedId = kit.repository.insert(
                DownloadEntity(
                    url = url, finalUrl = url, fileName = "file.bin",
                    mimeType = "application/octet-stream", totalBytes = total,
                    etag = "\"$total-1\"", lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                    transferKind = TransferKind.RANGE, status = DownloadStatus.PAUSED,
                    partPath = "", downloadedBytes = 128 * 1024L,
                    createdAt = now, updatedAt = now,
                ),
            )
            // A complete VERIFYING row: if the gate were ignored, ready
            // would republish it via startWorker. It must stay untouched.
            val verifyingId = kit.repository.insert(
                DownloadEntity(
                    url = url, finalUrl = url, fileName = "file.bin",
                    mimeType = "application/octet-stream", totalBytes = total,
                    etag = "\"$total-1\"", lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                    transferKind = TransferKind.RANGE, status = DownloadStatus.VERIFYING,
                    partPath = "", downloadedBytes = total,
                    createdAt = now, updatedAt = now,
                ),
            )
            val verifyingPart = File(kit.partDir, "$verifyingId.part")
            verifyingPart.writeBytes(FakeHarness.deterministicBytes(total, 1))
            kit.repository.update(kit.repository.get(verifyingId)!!.copy(partPath = verifyingPart.absolutePath))
            kit.repository.insertSegment(
                SegmentEntity(
                    downloadId = verifyingId, segmentIndex = 0, startByte = 0, endByte = total - 1,
                    downloadedBytes = total, state = SegmentState.DONE,
                ),
            )
            val rowCountBefore = listOf(runningId, pausedId, verifyingId)
                .count { kit.repository.get(it) != null }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val engine = EngineImpl(
                repository = kit.repository,
                probeClient = kit.probeClient,
                downloadClient = kit.downloadClient,
                partDir = kit.partDir,
                deviceProfile = kit.deviceProfile,
                healthBus = kit.healthBus,
                healLog = kit.healLog,
                spacePreflight = kit.spacePreflight,
                publisher = kit.publisher,
                recovery = Recovery(kit.repository, kit.partDir, deletePending = { uri -> kit.publisher.deletePending(uri) }),
                linkRefresher = null,
                executionHost = null,
                faultHooks = null,
                scope = scope,
                delayMs = { delay(it) },
                healthCheck = { DatabaseHealth.Corrupt("test corrupt") },
                engineSettings = kit.engineSettings,
                workerDispatcher = kit.workerDispatcher,
            )
            try {
                // enqueue awaits ready (the gate runs), then rejects.
                try {
                    engine.enqueue(EnqueueRequest(server.url("range-ok")))
                    fail("enqueue must reject with DB_CORRUPT")
                } catch (e: IllegalStateException) {
                    assertEquals("DB_CORRUPT", e.message)
                }
                try {
                    engine.resume(runningId)
                    fail("resume must reject with DB_CORRUPT")
                } catch (e: IllegalStateException) {
                    assertEquals("DB_CORRUPT", e.message)
                }
                try {
                    engine.pause(pausedId)
                    fail("pause must reject with DB_CORRUPT")
                } catch (e: IllegalStateException) {
                    assertEquals("DB_CORRUPT", e.message)
                }
                assertTrue("the gate must leave the engine unhealthy", !engine.databaseHealthy)
                // Reconcile skipped entirely: the RUNNING leftover is
                // still RUNNING (not converted, not resurrected), the
                // VERIFYING row was not republished (startWorker never
                // ran — it is private, so the republish path proves its
                // guard), and no row was added or rebuilt.
                assertEquals(DownloadStatus.RUNNING, kit.repository.get(runningId)?.status)
                assertEquals(DownloadStatus.VERIFYING, kit.repository.get(verifyingId)?.status)
                assertNull("no republish may happen while unhealthy", kit.repository.get(verifyingId)?.publishedUri)
                assertEquals(
                    "no row may be added or rebuilt from untrusted data",
                    rowCountBefore,
                    listOf(runningId, pausedId, verifyingId).count { kit.repository.get(it) != null },
                )
                assertEquals(Health.FAILED, kit.healthBus.observe("core-engine").value?.health)
                assertEquals("DB_CORRUPT", kit.healthBus.observe("core-engine").value?.reason)
                // Read-only observation is untouched by fail-safe mode.
                val observed = engine.observeAll().first()
                assertEquals(3, observed.size)
                assertTrue(observed.any { it.id == runningId })
            } finally {
                scope.cancel()
            }
        } finally {
            kit.close()
            server.close()
        }
    }

    // ---- Phase 2.3 US2 (T037): no-fsync seam ----

    @Test
    fun `fsync seam defaults on and production wiring never flips it`() = runBlocking {
        // The constructor default is the whole mechanism (same shape as
        // the resplitting seam above): there is no Settings key and no UI
        // toggle for it. EngineModule.provideDownloadEngine passes no
        // fsync flag at all — verified by reading the call site — so the
        // production engine always gets the default.
        val server = FakeHarness()
        val kit = EngineTestKit(server)
        try {
            assertTrue("the default-constructed engine must have fsync on", kit.engine.fsyncEnabled)
            val explicitKit = EngineTestKit(server, fsyncEnabled = true)
            try {
                assertTrue("an explicit default must also be on", explicitKit.engine.fsyncEnabled)
            } finally {
                explicitKit.close()
            }
        } finally {
            kit.close()
            server.close()
        }
    }

    @Test
    fun `no-fsync variant still checkpoints and completes while force is a no-op`() = runBlocking {
        val server = FakeHarness()
        val events = mutableListOf<String>()
        val kit = EngineTestKit(server, fsyncEnabled = false)
        try {
            assertTrue("the variant engine must report fsync off", !kit.engine.fsyncEnabled)
            val engine = kit.engineWithRecordingWriter(events)
            val id = engine.enqueue(EnqueueRequest(server.url("slow")))
            // Checkpoints still commit while force() is a no-op: the
            // durable offset advances mid-download (the slow scenario
            // takes ~4 s, so the poll below observes it before completion).
            withTimeout(60_000) {
                while (true) {
                    val row = kit.repository.get(id)
                    if (row?.status == DownloadStatus.RUNNING && row.downloadedBytes > 0) break
                    delay(50)
                }
            }
            assertTrue(
                "the durable offset must advance mid-download even with force() disabled",
                kit.repository.get(id)!!.downloadedBytes > 0,
            )
            withTimeout(60_000) {
                while (kit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            val row = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            assertTrue(kit.repository.getSegments(id).all { it.state == SegmentState.DONE })
            // The checkpoint path still CALLS force() — the no-op lives
            // inside SegmentWriter.force() when the flag is off (the
            // variant's failure to survive power loss is proven by T038).
            assertTrue("checkpoints must still call force()", events.contains("force"))
            // Unit-level: a disabled writer's force() is a harmless no-op
            // over written bytes.
            val probeFile = File(kit.partDir, "force-probe.part")
            val writer = SegmentWriter(probeFile, fsyncEnabled = false)
            writer.open()
            writer.write("abc".toByteArray(), 3, 0)
            writer.force()
            writer.close()
            assertEquals("abc", probeFile.readText())
        } finally {
            kit.close()
            server.close()
        }
    }
}

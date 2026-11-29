package com.dreamsofts.neodm.execution

import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.WorkInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.8 (T074, US-8.2, FR-805/FR-806): `WorkChunkHost` unit tests.
 *
 * - WorkManager `Data` carries only download IDs — never a record
 *   (contract §4.4): the test asserts the built `Data` holds exactly
 *   one key, the id array, and that the chunk is network-constrained.
 * - A refused chunk (Doze/quota — the work stays ENQUEUED past its
 *   window) produces a tap-to-resume notification, never silence:
 *   once per stall, cleared when the chunk runs again.
 * - Boot re-schedules exactly the last scheduled chunk (ids persisted
 *   in the store), and nothing when none was ever scheduled.
 *
 * The chunk-boundary behaviour itself (stop with a checkpoint, resume
 * from it) lives in [ChunkRunnerTest] — the runner is the unit that
 * does it; the worker is thin glue over the runner.
 * Written now; executed in the combined Phase 2 gate.
 */
class WorkChunkHostTest {

    private class FakeWorkEnqueuer : WorkEnqueuer {
        data class Call(
            val data: Data,
            val constraints: Constraints,
            val policy: ExistingWorkPolicy,
        )

        val calls = mutableListOf<Call>()
        var cancels = 0

        override fun enqueueUniqueChunk(
            data: Data,
            constraints: Constraints,
            policy: ExistingWorkPolicy,
        ) {
            calls.add(Call(data, constraints, policy))
        }

        override fun cancelUniqueChunk() {
            cancels++
        }
    }

    private class FakeChunkIdStore(initial: List<Long> = emptyList()) : ChunkIdStore {
        private val state = MutableStateFlow(initial)
        override val lastChunkIds: Flow<List<Long>> = state
        override suspend fun setLastChunkIds(ids: List<Long>) {
            state.value = ids
        }
    }

    private class FakeResumeNotifier : ResumeNotifier {
        var tapToResume = 0
        var bootResume = 0
        override fun postTapToResume() {
            tapToResume++
        }

        override fun postBootResume() {
            bootResume++
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun host(
        enqueuer: FakeWorkEnqueuer = FakeWorkEnqueuer(),
        notifier: FakeResumeNotifier = FakeResumeNotifier(),
        store: FakeChunkIdStore = FakeChunkIdStore(),
        workStates: Flow<ChunkWorkState>? = null,
        nowMs: () -> Long = { 0L },
        stallWindowMs: Long = 100L,
    ): WorkChunkHost = WorkChunkHost(
        enqueuer = enqueuer,
        notifier = notifier,
        chunkIdStore = store,
        workStates = workStates,
        nowMs = nowMs,
        stallWindowMs = stallWindowMs,
        scope = scope,
    )

    private suspend fun awaitTrue(timeoutMs: Long = 5_000, check: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!check()) delay(20)
        }
    }

    @Test
    fun `scheduleChunk puts only download IDs in WorkManager Data`() = runBlocking {
        val enqueuer = FakeWorkEnqueuer()
        val store = FakeChunkIdStore()
        val host = host(enqueuer = enqueuer, store = store)
        host.scheduleChunk(listOf(7L, 8L))
        assertEquals(1, enqueuer.calls.size)
        val call = enqueuer.calls[0]
        // Exactly one key — the id array. No record, no row, no URL.
        assertEquals(setOf(WorkChunkHost.KEY_DOWNLOAD_IDS), call.data.keyValueMap.keys)
        assertTrue(call.data.getLongArray(WorkChunkHost.KEY_DOWNLOAD_IDS) contentEquals longArrayOf(7L, 8L))
        assertEquals(NetworkType.CONNECTED, call.constraints.requiredNetworkType)
        assertEquals(ExistingWorkPolicy.REPLACE, call.policy)
        // The ids are persisted for the boot re-schedule.
        assertEquals(listOf(7L, 8L), store.lastChunkIds.let { (it as MutableStateFlow).value })
    }

    @Test
    fun `a refused chunk posts tap-to-resume exactly once per stall`() = runBlocking {
        val enqueuer = FakeWorkEnqueuer()
        val notifier = FakeResumeNotifier()
        val states = MutableSharedFlow<ChunkWorkState>()
        var now = 0L
        val host = host(
            enqueuer = enqueuer,
            notifier = notifier,
            workStates = states,
            nowMs = { now },
            stallWindowMs = 100L,
        )
        host.scheduleChunk(listOf(7L))
        states.emit(ChunkWorkState.ENQUEUED)
        // The platform refuses the chunk: it stays ENQUEUED. Move the
        // clock past the window; the armed stall check must notify.
        now = 500L
        awaitTrue { notifier.tapToResume == 1 }
        // A second check inside the same stall stays silent.
        host.checkStalled(now)
        assertEquals(1, notifier.tapToResume)
        // The chunk runs: the flag clears, so a later stall may notify
        // again instead of being swallowed by the first one.
        host.onWorkStateChanged(ChunkWorkState.RUNNING, now)
        host.onWorkStateChanged(ChunkWorkState.ENQUEUED, now + 200L)
        assertEquals(2, notifier.tapToResume)
    }

    @Test
    fun `an ENQUEUED state past the window notifies without the delayed job`() {
        val notifier = FakeResumeNotifier()
        // A huge window, so the armed delayed job cannot fire during
        // this test — the notification must come from the state path.
        val host = host(notifier = notifier, stallWindowMs = Long.MAX_VALUE / 2)
        runBlocking { host.scheduleChunk(listOf(7L)) }
        host.onWorkStateChanged(ChunkWorkState.ENQUEUED, Long.MAX_VALUE / 2 + 1L)
        assertEquals(1, notifier.tapToResume)
    }

    @Test
    fun `rescheduleAfterBoot re-enqueues the last chunk and nothing when none was scheduled`() =
        runBlocking {
            val enqueuer = FakeWorkEnqueuer()
            val store = FakeChunkIdStore(listOf(3L, 4L))
            val host = host(enqueuer = enqueuer, store = store)
            host.rescheduleAfterBoot()
            assertEquals(1, enqueuer.calls.size)
            assertEquals(ExistingWorkPolicy.KEEP, enqueuer.calls[0].policy)
            assertTrue(
                enqueuer.calls[0].data.getLongArray(WorkChunkHost.KEY_DOWNLOAD_IDS)
                    contentEquals longArrayOf(3L, 4L),
            )

            val emptyEnqueuer = FakeWorkEnqueuer()
            val emptyHost = host(enqueuer = emptyEnqueuer, store = FakeChunkIdStore())
            emptyHost.rescheduleAfterBoot()
            assertTrue(emptyEnqueuer.calls.isEmpty())
        }

    @Test
    fun `start reschedules the last chunk and stop cancels it`() = runBlocking {
        val enqueuer = FakeWorkEnqueuer()
        val store = FakeChunkIdStore(listOf(5L))
        val host = host(enqueuer = enqueuer, store = store)
        host.start()
        awaitTrue { enqueuer.calls.size == 1 }
        assertEquals(ExistingWorkPolicy.KEEP, enqueuer.calls[0].policy)
        host.stop()
        awaitTrue { enqueuer.cancels == 1 }
        assertEquals(emptyList<Long>(), (store.lastChunkIds as MutableStateFlow).value)
    }

    @Test
    fun `mapStates folds WorkInfo states`() {
        assertEquals(ChunkWorkState.IDLE, WorkChunkHost.mapStates(emptyList()))
        assertEquals(
            ChunkWorkState.ENQUEUED,
            WorkChunkHost.mapStates(listOf(WorkInfo.State.ENQUEUED)),
        )
        assertEquals(
            ChunkWorkState.RUNNING,
            WorkChunkHost.mapStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING)),
        )
        assertEquals(
            ChunkWorkState.SUCCEEDED,
            WorkChunkHost.mapStates(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.SUCCEEDED)),
        )
        assertEquals(
            ChunkWorkState.BLOCKED,
            WorkChunkHost.mapStates(listOf(WorkInfo.State.BLOCKED)),
        )
        assertEquals(
            ChunkWorkState.FAILED,
            WorkChunkHost.mapStates(listOf(WorkInfo.State.FAILED)),
        )
        assertEquals(
            ChunkWorkState.CANCELLED,
            WorkChunkHost.mapStates(listOf(WorkInfo.State.CANCELLED)),
        )
    }
}

package com.dreamsofts.neodm.execution

import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.8 (T079, US-8.4, FR-809/FR-810): `BootHandler` unit tests.
 *
 * - Boot re-schedules the last scheduled chunk (the host's `start()`
 *   re-enqueues it with KEEP) and posts a resume notification.
 * - Boot never starts a download with no seam wired: the handler
 *   holds no engine reference at all — by construction it cannot
 *   start one — and the re-schedule only ever continues work the
 *   user previously scheduled (an empty store schedules nothing).
 *   The recovery side of the same rule (rows survive, nothing
 *   auto-starts) is pinned in `RecoveryTest` (T078).
 * - Spec 025 G2 (§11): with the smart-download seam wired and the
 *   pref on, the boot DOES resume — through the seam only (the
 *   engine's `awaitReady`), never directly. With the pref off the
 *   seam never runs.
 *
 * Written now; executed in the combined Phase 2 gate.
 */
class BootHandlerTest {

    private class FakeWorkEnqueuer : WorkEnqueuer {
        val policies = mutableListOf<ExistingWorkPolicy>()
        override fun enqueueUniqueChunk(
            data: Data,
            constraints: Constraints,
            policy: ExistingWorkPolicy,
        ) {
            policies.add(policy)
        }

        override fun cancelUniqueChunk() = Unit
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

    private suspend fun awaitTrue(timeoutMs: Long = 5_000, check: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!check()) delay(20)
        }
    }

    @Test
    fun `boot re-schedules the last chunk and posts a resume notification`() = runBlocking {
        val enqueuer = FakeWorkEnqueuer()
        val notifier = FakeResumeNotifier()
        val host = WorkChunkHost(
            enqueuer = enqueuer,
            notifier = notifier,
            chunkIdStore = FakeChunkIdStore(listOf(3L, 4L)),
            scope = scope,
        )
        val handler = BootHandler(chunkHost = host, notifier = notifier, scope = scope)
        var done = false
        handler.onBoot { done = true }
        awaitTrue { done }
        awaitTrue { enqueuer.policies.size == 1 }
        assertEquals(ExistingWorkPolicy.KEEP, enqueuer.policies[0])
        assertEquals(1, notifier.bootResume)
        assertEquals(0, notifier.tapToResume)
    }

    @Test
    fun `boot with no scheduled chunk posts only the notification`() = runBlocking {
        val enqueuer = FakeWorkEnqueuer()
        val notifier = FakeResumeNotifier()
        val host = WorkChunkHost(
            enqueuer = enqueuer,
            notifier = notifier,
            chunkIdStore = FakeChunkIdStore(),
            scope = scope,
        )
        val handler = BootHandler(chunkHost = host, notifier = notifier, scope = scope)
        var done = false
        handler.onBoot { done = true }
        awaitTrue { done }
        delay(100)
        assertTrue(enqueuer.policies.isEmpty())
        assertEquals(1, notifier.bootResume)
    }

    @Test
    fun `smart download on resumes through the seam and still posts the notification`() = runBlocking {
        val enqueuer = FakeWorkEnqueuer()
        val notifier = FakeResumeNotifier()
        val host = WorkChunkHost(
            enqueuer = enqueuer,
            notifier = notifier,
            chunkIdStore = FakeChunkIdStore(),
            scope = scope,
        )
        var resumed = 0
        val handler = BootHandler(
            chunkHost = host,
            notifier = notifier,
            scope = scope,
            smartResume = { resumed++ },
            smartDownloadEnabled = { true },
        )
        var done = false
        handler.onBoot { done = true }
        awaitTrue { done }
        assertEquals(1, resumed)
        assertEquals(1, notifier.bootResume)
    }

    @Test
    fun `smart download off never calls the seam`() = runBlocking {
        val enqueuer = FakeWorkEnqueuer()
        val notifier = FakeResumeNotifier()
        val host = WorkChunkHost(
            enqueuer = enqueuer,
            notifier = notifier,
            chunkIdStore = FakeChunkIdStore(),
            scope = scope,
        )
        var resumed = 0
        val handler = BootHandler(
            chunkHost = host,
            notifier = notifier,
            scope = scope,
            smartResume = { resumed++ },
            smartDownloadEnabled = { false },
        )
        var done = false
        handler.onBoot { done = true }
        awaitTrue { done }
        assertEquals(0, resumed)
        assertEquals(1, notifier.bootResume)
    }

    @Test
    fun `a failing smart resume still posts the notification`() = runBlocking {
        val enqueuer = FakeWorkEnqueuer()
        val notifier = FakeResumeNotifier()
        val host = WorkChunkHost(
            enqueuer = enqueuer,
            notifier = notifier,
            chunkIdStore = FakeChunkIdStore(),
            scope = scope,
        )
        val handler = BootHandler(
            chunkHost = host,
            notifier = notifier,
            scope = scope,
            smartResume = { error("engine not ready") },
            smartDownloadEnabled = { true },
        )
        var done = false
        handler.onBoot { done = true }
        awaitTrue { done }
        assertEquals(1, notifier.bootResume)
    }
}

package com.dreamsofts.neodm.fulguris.browser

import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import java.util.Collections
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/**
 * Serializes + coalesces tab-session file writes (CI-fix-31, Lane A
 * — the parent decision of 2026-12-04).
 *
 * The race it closes: [TabsManager.saveCurrentSession] used to launch
 * each session write on `Dispatchers.IO` (a 64-thread pool), so two
 * overlapping saves ran concurrently against the SAME temp/backup
 * filenames — interleaved temp writes, renames racing each other —
 * and the only copy of the session file could be deleted or left
 * half-written (the CI-fix-30 comment on the old tracking set named
 * the race; this is the product fix).
 *
 * Discipline: ONE drain job at a time on a single-thread dispatcher,
 * so writes execute strictly in submit order and never overlap. A
 * submit that arrives while the drain is running does not queue
 * another write — it replaces the pending snapshot, so a burst of
 * saves costs at most two writes (the running one + one coalesced
 * follow-up carrying the newest snapshot). Every snapshot is a
 * complete session, so dropping an intermediate one loses nothing:
 * the last write always carries the latest tabs.
 *
 * A throwing [write] is logged, never fatal: one bad write must not
 * strand the queue (a stuck queue would lose every later save).
 *
 * The snapshot type is generic ([T]) so the queue discipline is
 * unit-testable on the plain JVM (production passes a [Bundle]).
 */
class SessionSaveQueue<T>(
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()

    /** True while the drain job is alive (running or between writes). */
    private var drainRunning = false

    /**
     * Newest submit received while the drain was running (null = none).
     * The write lambda travels WITH its snapshot: a pending submit's
     * write is its own — the drain must not run an earlier submit's
     * lambda against a newer snapshot (that dropped the pending write
     * and re-ran the stale one, e.g. re-throwing a failed write).
     */
    private var pending: PendingWrite<T>? = null

    /** Drain jobs in flight, for [awaitIdle]. */
    private val activeJobs = Collections.synchronizedSet(mutableSetOf<Job>())

    private data class PendingWrite<T>(
        val snapshot: T,
        val name: String,
        val write: (T, String) -> Unit,
    )

    /**
     * Submits a session snapshot for writing. The [write] runs on the
     * queue's single thread, in submit order, never concurrently with
     * another write. Returns immediately — the write is fire-and-forget
     * (await it with [awaitIdle]).
     */
    fun submit(snapshot: T, name: String, write: (T, String) -> Unit) {
        synchronized(lock) {
            if (drainRunning) {
                // Coalesce: the newest submit wins, write included;
                // the drain picks it up when the running write finishes.
                pending = PendingWrite(snapshot, name, write)
                return
            }
            drainRunning = true
        }
        val job = scope.launch {
            var currentSnap = snapshot
            var currentName = name
            var currentWrite = write
            while (true) {
                try {
                    currentWrite(currentSnap, currentName)
                } catch (e: Exception) {
                    FulgurisLog.e(e, "Session save failed for $currentName")
                }
                synchronized(lock) {
                    val next = pending
                    pending = null
                    if (next == null) {
                        drainRunning = false
                        break
                    }
                    currentSnap = next.snapshot
                    currentName = next.name
                    currentWrite = next.write
                }
            }
        }
        activeJobs.add(job)
        job.invokeOnCompletion { activeJobs.remove(job) }
    }

    /**
     * Suspends until no session write is running or pending. Loops
     * because a submit racing this check starts a drain the first
     * read missed. Returns immediately when the queue is idle.
     */
    suspend fun awaitIdle() {
        while (true) {
            val jobs = synchronized(activeJobs) { activeJobs.toList() }
            if (jobs.isEmpty()) {
                val running = synchronized(lock) { drainRunning }
                if (!running) return
                // A drain started but its job is not tracked yet
                // (submit's launch/add gap) — yield so the add lands,
                // then re-read on the next round (never a busy loop).
                yield()
            } else {
                jobs.forEach { it.join() }
            }
        }
    }
}

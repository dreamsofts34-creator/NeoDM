package com.dreamsofts.neodm.runtime

/**
 * Debug-only fault-injection hooks (FR-039, SC-008). The implementation
 * lives in the `debug` source set only; release builds contain no injector
 * code and the engine runs with `null` hooks. Each flag makes one failure
 * happen on demand: fail `.part` open, fail DB open, throw inside the worker.
 */
interface FaultHooks {
    val failPartOpen: Boolean
    val failDbOpen: Boolean
    val throwInWorker: Boolean

    /**
     * Phase 2.2 (T007a / SC-005a): throw inside `splitSegmentTx` AFTER
     * the victim row is shortened but BEFORE the stolen half is inserted,
     * so a mid-transaction failure against the real Room database is
     * provable. Default off; never armed outside tests.
     */
    val failSplitAfterVictimShorten: Boolean get() = false

    /**
     * Phase 2.2 (T020b): fail the victim's checkpoint-at-the-clip once it
     * is reached — the victim must still report Split, and the supervisor
     * must relaunch the original (shortened) segment (T020a). Default off;
     * never armed outside tests.
     */
    val failCheckpointAtClip: Boolean get() = false

    /**
     * Phase 2.3 (T005): throw inside `completeSegmentTx` AFTER the
     * segment row is set DONE but BEFORE the download total is recomputed,
     * so a mid-transaction failure against the real Room database is
     * provable. Default off; never armed outside tests. Same family as
     * [failSplitAfterVictimShorten] (2.2); the contract's "no new flag"
     * rule covers chaos inputs, this is a transaction-atomicity proof
     * hook like its 2.2 sibling.
     */
    val failCompleteAfterSegmentWrite: Boolean get() = false

    // ---- Phase 2.12 chaos set (T095, contracts §8.10) ----
    // Every flag is default-off, armed only from a debug build or a
    // test. The engine consumes the one-shot flags once per download
    // run (a per-run guard on the worker handle), so a chaos test is
    // deterministic: the fault fires exactly once, the heal runs, and
    // the download either recovers or fails honestly — never an
    // infinite fault loop.

    /**
     * Stall the segment/single-stream read loop once per run: no bytes
     * arrive, the stall watchdog fires, and the stall ladder runs.
     * The engine stalls only the first stalled attempt of the run;
     * later attempts read normally (the stall was the fault, not the
     * server).
     */
    val stallReads: Boolean get() = false

    /**
     * Kill one worker mid-read once per run: the attempt fails with an
     * injected IOException and the supervisor re-attempts the segment
     * from its durable offset — no data loss, bounded recovery.
     */
    val killWorker: Boolean get() = false

    /**
     * Delete the `.part` file at worker start once per run (simulates
     * external damage while the app was dead, caught by the Doctor's
     * startup reconcile). One-shot per run.
     */
    val deletePart: Boolean get() = false

    /**
     * Truncate the `.part` file to half its length at worker start
     * once per run (same family as [deletePart]). One-shot per run.
     */
    val truncatePart: Boolean get() = false

    /**
     * Fail the next transfer with an injected ENOSPC once per run:
     * the download pauses with `OUT_OF_SPACE`, and the disk-full
     * auto-resume can be driven from there.
     */
    val diskFull: Boolean get() = false

    /**
     * Fail the next connection open with an injected transient
     * IOException once per run (a network flap). The normal retry
     * machinery handles it; the ladder does not run (no stall was
     * detected — a flap is not a stall).
     */
    val flapNetwork: Boolean get() = false

    /**
     * Force the Doctor's startup health check to report CORRUPT once
     * per start (the rebuild path runs against the real snapshot).
     * The Doctor runs once per process start, so the effect is one
     * rebuild attempt per armed start; clear the flag after the run
     * (`FaultInjector.reset`). Read by the engine's Doctor wiring
     * (`buildDoctor`), not by the health gate — the gate itself is
     * never faked. Default off; never armed outside tests/debug.
     */
    val corruptDb: Boolean get() = false

    /**
     * Throw from a module's `start()` once per start attempt (the
     * Supervisor chaos leg). Read by the test's starter, not by the
     * engine — the engine has no module `start()` to hook.
     */
    val throwInModuleStart: Boolean get() = false
}

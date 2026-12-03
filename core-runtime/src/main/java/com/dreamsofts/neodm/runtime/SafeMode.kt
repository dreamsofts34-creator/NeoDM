package com.dreamsofts.neodm.runtime

import java.io.File

/**
 * Crash-loop guard + Safe Mode (Phase 2.12, T089, contracts §8.6,
 * research Decision 2.12-3, FR-1207, SC-12.3).
 *
 * A "starting" marker file is written at process start and deleted on
 * clean startup; finding the marker at the next start means the
 * previous start crashed. Crash instants are appended to a history
 * file (one epoch-ms line each); ≥3 crashes inside the 10-minute
 * sliding window puts the next start in Safe Mode (only
 * `safeModeEligible` modules run, a banner shows, diagnostics export
 * is offered). 10 clean minutes — or a user action — exits Safe Mode.
 *
 * A marker file is the only crash detector that survives the crash
 * itself: an in-memory counter would die with the process, and a Room
 * write at startup cannot run if the database is what crashed.
 *
 * Files (app-private files dir, never user-visible, no secrets):
 * - `neodm_starting.marker` — present while a start is in flight.
 * - `neodm_crash_history.txt` — one crash epoch-ms per line.
 * - `neodm_safe_mode.txt` — present while Safe Mode is active; holds
 *   the entry epoch-ms (one line) so the 10-clean-minutes exit can be
 *   judged across restarts.
 *
 * Pure file IO on the calling thread: the app calls [onProcessStart]
 * from `Application.onCreate` before any module starts, and
 * [markCleanStartup] once startup has completed. All decisions are
 * pure functions of the files + the injected clock, so the unit tests
 * drive them with a fake clock and a temp dir.
 */
class SafeMode(
    private val filesDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        /** ≥3 crashes in the window → Safe Mode (architecture §13.5). */
        const val CRASH_THRESHOLD: Int = 3

        /** Sliding window for the crash count (adopted, contracts §8.6). */
        const val CRASH_WINDOW_MS: Long = 10 * 60 * 1000L

        /** Clean run that exits Safe Mode (contracts §8.6). */
        const val CLEAN_EXIT_MS: Long = 10 * 60 * 1000L

        const val MARKER_FILE_NAME: String = "neodm_starting.marker"
        const val CRASH_HISTORY_FILE_NAME: String = "neodm_crash_history.txt"
        const val SAFE_MODE_FILE_NAME: String = "neodm_safe_mode.txt"
    }

    private val markerFile: File get() = File(filesDir, MARKER_FILE_NAME)
    private val historyFile: File get() = File(filesDir, CRASH_HISTORY_FILE_NAME)
    private val safeModeFile: File get() = File(filesDir, SAFE_MODE_FILE_NAME)

    /**
     * The outcome of one process start. `crashedLastStart` is true when
     * the previous start left its marker behind; `crashesInWindow` is
     * the sliding-window count after recording that crash (0 when the
     * previous start was clean); `safeMode` is true when this start
     * must run in Safe Mode.
     */
    data class StartOutcome(
        val crashedLastStart: Boolean,
        val crashesInWindow: Int,
        val safeMode: Boolean,
    )

    /**
     * True when the previous process start crashed — i.e. its
     * "starting" marker was still present when [onProcessStart] ran
     * (crash fix, spec 025 §13). The browser host reads this at
     * startup: on a crash-flagged start the tab that was current
     * when the process died is dropped from the restored session
     * instead of being re-loaded, so a crashing URL can never loop
     * the app on open. Set by [onProcessStart] only; a clean start
     * (marker deleted by [markCleanStartup]) reads false.
     */
    @Volatile
    var lastStartCrashed: Boolean = false
        private set

    /**
     * Called once per process start, before any module starts. If the
     * marker from the previous start is still present, that start
     * crashed: its instant is recorded. When the window count reaches
     * the threshold, Safe Mode is entered (the file is written) and
     * this start runs in Safe Mode. A fresh marker is then written for
     * this start.
     *
     * A start that is already in Safe Mode stays in Safe Mode until
     * [maybeExitAfterCleanRun] or [exitByUser] clears it — a crash
     * while in Safe Mode still counts (the loop must not be able to
     * hide inside Safe Mode), and a clean Safe Mode start does not
     * by itself exit it (exit needs 10 clean minutes).
     */
    fun onProcessStart(): StartOutcome {
        val now = clockMs()
        val crashedLastStart = markerFile.exists()
        lastStartCrashed = crashedLastStart
        if (crashedLastStart) {
            recordCrash(now)
        }
        val crashesInWindow = crashesInWindow(now)
        var safeMode = safeModeFile.exists()
        if (!safeMode && crashesInWindow >= CRASH_THRESHOLD) {
            runCatching {
                filesDir.mkdirs()
                safeModeFile.writeText(now.toString())
            }
            safeMode = safeModeFile.exists()
        }
        // A fresh marker for this start (best effort — a missing marker
        // only means the next start cannot tell this one crashed).
        runCatching { markerFile.writeText(now.toString()) }
        return StartOutcome(crashedLastStart, crashesInWindow, safeMode)
    }

    /**
     * Called once startup has completed cleanly (after the Doctor and
     * the first engine ready): deletes the "starting" marker, so the
     * next start knows this one did not crash. A process that dies
     * before this call leaves the marker behind — by design.
     *
     * The browser host calls this on EVERY page finish of the
     * current tab, not just the first (see [rearmMarker]): a start
     * is clean only once its latest load has finished.
     */
    fun markCleanStartup() {
        runCatching { markerFile.delete() }
    }

    /**
     * Re-arms the "starting" marker for a new main-frame navigation
     * (spec 025 re-audit R1, §13): the marker is written at process
     * start ([onProcessStart]) and cleared on every page finish
     * ([markCleanStartup]); a navigation that starts after a finish
     * must write it again, or a process death mid-load leaves the
     * next start reading clean and restores the crashing URL — the
     * crash loop the one-shot marker could not catch. The file
     * format is unchanged (one epoch-ms line, the same write
     * [onProcessStart] makes); best effort, like the other writes.
     * Idempotent — re-arming an already-present marker rewrites it.
     */
    fun rearmMarker() {
        runCatching { markerFile.writeText(clockMs().toString()) }
    }

    /** True while Safe Mode is active (the file exists). */
    fun isSafeMode(): Boolean = safeModeFile.exists()

    /** Epoch ms Safe Mode was entered, or null when not in Safe Mode. */
    fun safeModeEnteredAtMs(): Long? =
        runCatching { safeModeFile.readText().trim().toLongOrNull() }.getOrNull()

    /**
     * Exits Safe Mode after 10 clean minutes: true (and the file is
     * deleted) when Safe Mode is active, no crash has been recorded
     * since entry, and [CLEAN_EXIT_MS] have passed since entry. False
     * otherwise — including when a crash happened after entry (the
     * clean clock restarts at the last crash).
     *
     * The "since entry" count is strictly after the entry instant:
     * the crash that *triggered* Safe Mode is recorded at the same
     * millisecond the entry file is written, and counting it would
     * make this exit unreachable forever (the entry crash stays in
     * `[enteredAt, now]` for every later `now`).
     */
    fun maybeExitAfterCleanRun(): Boolean {
        val enteredAt = safeModeEnteredAtMs() ?: return false
        val now = clockMs()
        if (now - enteredAt < CLEAN_EXIT_MS) return false
        if (crashesSince(enteredAt + 1, now) > 0) return false
        runCatching { safeModeFile.delete() }
        return true
    }

    /**
     * The user exits Safe Mode explicitly (the banner / Self-heal
     * screen action). Always clears the file when present.
     */
    fun exitByUser(): Boolean {
        if (!safeModeFile.exists()) return false
        runCatching { safeModeFile.delete() }
        return true
    }

    /** Crashes in the 10-minute window ending at [nowMs] (test seam). */
    fun crashesInWindow(nowMs: Long): Int = crashesSince(nowMs - CRASH_WINDOW_MS, nowMs)

    private fun recordCrash(now: Long) {
        runCatching {
            filesDir.mkdirs()
            historyFile.appendText("$now\n")
        }
    }

    private fun crashesSince(sinceMs: Long, nowMs: Long): Int {
        if (!historyFile.exists()) return 0
        return runCatching {
            historyFile.readLines()
                .mapNotNull { it.trim().toLongOrNull() }
                .count { it in sinceMs..nowMs }
        }.getOrDefault(0)
    }
}

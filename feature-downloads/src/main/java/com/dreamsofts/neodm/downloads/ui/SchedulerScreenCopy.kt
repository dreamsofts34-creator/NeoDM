package com.dreamsofts.neodm.downloads.ui

/**
 * Scheduler screen copy (Phase 3.5, FR-3.5-02, T044).
 *
 * The honest promise: the screen promises a window, never an exact
 * minute. The single source for the copy — the string in
 * `res/values/strings.xml` (`scheduler_honest_copy`) carries the same
 * text for the UI; this constant is what SchedulerRunnerTest asserts
 * against (it contains "window", never an exact time like "02:00:00"
 * and never the words "exact start").
 */
object SchedulerScreenCopy {
    const val HONEST_COPY = "Downloads run in a window, not at an exact minute."
}

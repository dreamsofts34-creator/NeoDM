package com.dreamsofts.neodm.logging

/**
 * Default uncaught-exception handler (spec 025, phone verdict #3 §D).
 *
 * The owner's full Debug-logs export had 7 lines and zero crash
 * info: there was no uncaught-exception handler anywhere in the
 * app, so a crash during tab loading left nothing behind. This
 * handler closes that gap — the next crash writes its stack trace
 * into the NeoLog buffer + rotating file, which the Debug logs
 * screen already exports.
 *
 * Rules, by design:
 * - Synchronous only: [NeoLog.log] appends to the buffer and the
 *   rotating file under a lock on the calling thread. No coroutine,
 *   no Room/HealLog — the process may die mid-write and a `suspend`
 *   sink cannot flush on a dying thread.
 * - Chained, never swallowing: after logging, the previous default
 *   handler runs, so the process still dies normally (no silent
 *   swallow, no restart loop).
 * - Defensive: the whole handler body is guarded, so a failure in
 *   formatting or logging can never throw out of the handler itself.
 *   The timestamp comes from the NeoLog entry itself.
 */
object CrashHandler {

    /** Pure formatter (tested): first line + full stack trace. */
    fun formatCrash(thread: Thread, throwable: Throwable): String = buildString {
        append("CRASH thread=${thread.name} ${throwable.javaClass.name}: ${throwable.message}")
        val trace = throwable.stackTraceToString()
        if (trace.isNotBlank()) {
            appendLine()
            append(trace)
        }
    }

    /**
     * Installs the handler as the default. The [writer] is the
     * NeoLog sink by default; tests pass a throwing writer to prove
     * the handler never throws.
     */
    fun install(writer: (String) -> Unit = { NeoLog.e(LogTags.CRASH, it) }) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { writer(formatCrash(thread, throwable)) }
            runCatching { previous?.uncaughtException(thread, throwable) }
        }
    }
}

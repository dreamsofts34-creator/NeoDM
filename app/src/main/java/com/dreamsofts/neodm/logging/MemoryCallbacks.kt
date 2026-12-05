package com.dreamsofts.neodm.logging

import android.content.ComponentCallbacks2
import android.content.res.Configuration

/**
 * Application-level low-memory callbacks (phone verdict #3, Bug A
 * diagnostics, Lane C). Registered by NeoDMApplication in onCreate,
 * right after CrashHandler.install(), so trim-memory warnings are
 * in the log from cold start.
 *
 * Why this exists: a native WebView/renderer crash and an LMK kill
 * leave different evidence. A renderer crash fires
 * onRenderProcessGone (Lane A); an LMK kill fires nothing
 * in-process — the only in-process trace is the trim-memory
 * warnings that precede it. One NeoLog line per callback, nothing
 * else: no behaviour change, no UI change, no new permission.
 * Every write is runCatching-guarded — a logging failure must
 * never break the app lifecycle.
 */
class MemoryCallbacks : ComponentCallbacks2 {

    override fun onTrimMemory(level: Int) {
        runCatching {
            NeoLog.w(LogTags.MEMORY, "onTrimMemory level=$level (${TrimMemoryLevels.name(level)})")
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        // No-op: the callback contract requires the override; memory
        // pressure is the only thing this class reports.
    }

    override fun onLowMemory() {
        runCatching {
            NeoLog.w(LogTags.MEMORY, "onLowMemory")
        }
    }
}

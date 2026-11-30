package com.dreamsofts.neodm.execution

import android.content.Context
import android.content.Intent
import com.dreamsofts.neodm.engine.ExecutionHost
import com.dreamsofts.neodm.service.DownloadService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phase 2.8 (T072, US-8.1, FR-801/FR-803): rung 1 on API 29–33 — the
 * dataSync foreground service ([DownloadService]) for the whole
 * engine. This is the Phase 1 `ServiceExecutionHost`, moved into the
 * execution package and renamed: same start/stop contract, same
 * background-start-denial tolerance (a denied start never crashes the
 * engine — the download proceeds without the service, and Room state
 * stays durable either way).
 *
 * The Android 15 6h/24h dataSync budget is honoured in
 * [DownloadService.onTimeout]: it checkpoints through the engine
 * (pauses every RUNNING download — a pause commits its fsync +
 * checkpoint first, FR-024) and stops cleanly, never pretending the
 * budget does not exist (contract §4.3).
 */
@Singleton
class FgsHost @Inject constructor(
    @ApplicationContext private val context: Context,
) : ExecutionHost {

    override fun start() {
        try {
            context.startForegroundService(Intent(context, DownloadService::class.java))
        } catch (_: Exception) {
            // Foreground-service start denied (e.g. backgrounded on
            // Android 12+): the download proceeds without the service.
            // Engine state stays durable in Room either way.
        }
    }

    override fun stop() {
        try {
            context.stopService(Intent(context, DownloadService::class.java))
        } catch (_: Exception) {
            // Already stopped — nothing to do.
        }
    }
}

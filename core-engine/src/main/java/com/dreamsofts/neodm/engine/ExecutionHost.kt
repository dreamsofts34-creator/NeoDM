package com.dreamsofts.neodm.engine

/**
 * Execution host (UIDT / FGS / WorkManager, contracts/download-engine.md).
 * Phase 1 binds the dataSync foreground service only (provided by `:app`).
 */
interface ExecutionHost {
    fun start()
    fun stop()
}

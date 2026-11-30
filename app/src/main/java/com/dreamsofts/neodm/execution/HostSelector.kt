package com.dreamsofts.neodm.execution

import android.os.Build
import com.dreamsofts.neodm.engine.ExecutionHost

/**
 * Phase 2.8 (T073, US-8.1, FR-801/FR-803): rung-1 host selection —
 * the UIDT job on API 34+, the dataSync foreground service on
 * API 29–33. Pure function over the SDK level so the wiring is
 * unit-testable on the plain JVM (where `Build.VERSION.SDK_INT` is 0);
 * production passes the device level in `AppModule`.
 */
object HostSelector {
    fun select(sdkInt: Int, uidtHost: ExecutionHost, fgsHost: ExecutionHost): ExecutionHost =
        if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) uidtHost else fgsHost
}

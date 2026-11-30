package com.dreamsofts.neodm.execution

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Phase 2.8 (T077, US-8.3, FR-807): the exact alarm's receiver. Thin
 * glue: the alarm fires, the receiver asks the [ExactAlarmHost] to
 * start the rung (the FGS start from the exemption). The host's fire
 * action runs at most once, so a duplicated delivery is harmless.
 * The window's downloads themselves are wired by the Phase 3.5
 * scheduler — this rung only opens the execution window.
 */
class ExactAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val host = EntryPointAccessors.fromApplication(
            context,
            ExactAlarmEntryPoint::class.java,
        ).exactAlarmHost()
        host.start()
    }
}

/** Hilt entry point for [ExactAlarmReceiver]. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ExactAlarmEntryPoint {
    fun exactAlarmHost(): ExactAlarmHost
}

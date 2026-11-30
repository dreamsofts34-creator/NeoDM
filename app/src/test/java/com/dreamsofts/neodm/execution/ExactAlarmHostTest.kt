package com.dreamsofts.neodm.execution

import android.provider.Settings
import com.dreamsofts.neodm.engine.ExecutionHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.8 (T076, US-8.3, FR-807/FR-808): `ExactAlarmHost` unit
 * tests, driven by a fake alarm source.
 *
 * - Alarm fires with the grant → the FGS start is allowed (once).
 * - Without the grant → no exact start is attempted; the caller-supplied
 *   fallback (chunks / tap-to-resume) runs instead.
 * - `stop()` cancels the pending alarm and disarms the fire action.
 *
 * The guide itself is pinned by its action constants: the exact-alarm
 * page and the battery-optimization list are system settings pages,
 * never direct requests. The global absence of the two forbidden
 * requests is asserted by [ForbiddenPermissionsTest].
 * Written now; executed in the combined Phase 2 gate.
 */
class ExactAlarmHostTest {

    private class FakeAlarmSource(var canSchedule: Boolean = true) : AlarmSource {
        val setExactCalls = mutableListOf<Long>()
        var cancels = 0

        override fun canScheduleExactAlarms(): Boolean = canSchedule

        override fun setExact(triggerAtMs: Long) {
            setExactCalls.add(triggerAtMs)
        }

        override fun cancel() {
            cancels++
        }
    }

    private class FakeFgsHost : ExecutionHost {
        var starts = 0
        var stops = 0
        override fun start() {
            starts++
        }

        override fun stop() {
            stops++
        }
    }

    private fun host(
        alarms: FakeAlarmSource = FakeAlarmSource(),
        fgsHost: FakeFgsHost = FakeFgsHost(),
        fireHolder: ExactAlarmFireHolder = ExactAlarmFireHolder(),
    ): ExactAlarmHost = ExactAlarmHost(alarms, fgsHost, fireHolder)

    @Test
    fun `alarm fires with the grant — FGS start allowed once`() {
        val alarms = FakeAlarmSource(canSchedule = true)
        val fgsHost = FakeFgsHost()
        val fireHolder = ExactAlarmFireHolder()
        val host = host(alarms = alarms, fgsHost = fgsHost, fireHolder = fireHolder)
        var fallbackCalled = false
        assertTrue(host.scheduleExact(1_000L) { fallbackCalled = true })
        assertFalse(fallbackCalled)
        assertEquals(listOf(1_000L), alarms.setExactCalls)
        assertTrue(fireHolder.isArmed())
        // The alarm fires: the receiver calls start(), the FGS starts
        // from the exemption — exactly once.
        host.start()
        assertEquals(1, fgsHost.starts)
        assertFalse(fireHolder.isArmed())
        host.start()
        assertEquals(1, fgsHost.starts)
    }

    @Test
    fun `without the grant no exact start is attempted — fallback runs`() {
        val alarms = FakeAlarmSource(canSchedule = false)
        val fgsHost = FakeFgsHost()
        val fireHolder = ExactAlarmFireHolder()
        val host = host(alarms = alarms, fgsHost = fgsHost, fireHolder = fireHolder)
        var fallbackCalled = false
        assertFalse(host.scheduleExact(1_000L) { fallbackCalled = true })
        assertTrue(fallbackCalled)
        assertTrue(alarms.setExactCalls.isEmpty())
        assertFalse(fireHolder.isArmed())
        host.start()
        assertEquals(0, fgsHost.starts)
    }

    @Test
    fun `stop cancels the alarm and disarms the fire action`() {
        val alarms = FakeAlarmSource(canSchedule = true)
        val fgsHost = FakeFgsHost()
        val fireHolder = ExactAlarmFireHolder()
        val host = host(alarms = alarms, fgsHost = fgsHost, fireHolder = fireHolder)
        host.scheduleExact(1_000L) {}
        host.stop()
        assertEquals(1, alarms.cancels)
        assertFalse(fireHolder.isArmed())
        host.start()
        assertEquals(0, fgsHost.starts)
    }

    @Test
    fun `the guide points at system settings pages, never direct requests`() {
        assertEquals(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            ExactAlarmGuide.EXACT_ALARM_SETTINGS_ACTION,
        )
        assertEquals(
            Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
            ExactAlarmGuide.BATTERY_SETTINGS_ACTION,
        )
    }
}

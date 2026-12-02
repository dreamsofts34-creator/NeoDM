package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.DownloadScheduleEntity
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 G2 (§11): the per-download scheduler evaluator — window
 * boundaries (incl. the overnight wrap), Wi-Fi-only gating, speed
 * limit, and retry count. Pure unit tests (no Room, no engine).
 */
class DownloadScheduleEvaluatorTest {

    private fun schedule(
        enabled: Boolean = true,
        startMinutes: Int? = 120, // 02:00
        stopMinutes: Int? = 300, // 05:00
        wifi: Boolean = false,
        speedLimitEnabled: Boolean = false,
        downLimit: Long? = null,
        retryCount: Int = 0,
    ) = DownloadScheduleEntity(
        downloadId = 7,
        enabled = enabled,
        startMinutes = startMinutes,
        stopMinutes = stopMinutes,
        wifi = wifi,
        speedLimitEnabled = speedLimitEnabled,
        downLimit = downLimit,
        retryCount = retryCount,
        updatedAt = 1_700_000_000_000L,
    )

    /** Epoch ms for a local time on 2025-06-02 (a Monday). */
    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(2025, 6, 2, hour, minute)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun `window open inside the range, closed outside it`() {
        val s = schedule()
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(s, at(1, 59)))
        assertTrue(DownloadScheduleEvaluator.isWindowOpen(s, at(2, 0)))
        assertTrue(DownloadScheduleEvaluator.isWindowOpen(s, at(4, 59)))
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(s, at(5, 0)))
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(s, at(12, 0)))
    }

    @Test
    fun `overnight window wraps past midnight`() {
        val s = schedule(startMinutes = 1320, stopMinutes = 120) // 22:00 -> 02:00
        assertTrue(DownloadScheduleEvaluator.isWindowOpen(s, at(22, 0)))
        assertTrue(DownloadScheduleEvaluator.isWindowOpen(s, at(23, 59)))
        assertTrue(DownloadScheduleEvaluator.isWindowOpen(s, at(0, 30)))
        assertTrue(DownloadScheduleEvaluator.isWindowOpen(s, at(1, 59)))
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(s, at(2, 0)))
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(s, at(12, 0)))
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(s, at(21, 59)))
    }

    @Test
    fun `disabled schedule and missing bounds are never open`() {
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(schedule(enabled = false), at(3, 0)))
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(schedule(startMinutes = null), at(3, 0)))
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(schedule(stopMinutes = null), at(3, 0)))
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(null, at(3, 0)))
    }

    @Test
    fun `next window start is today when ahead, tomorrow when passed`() {
        val s = schedule()
        assertEquals(at(2, 0), DownloadScheduleEvaluator.nextWindowStart(s, at(1, 0)))
        assertEquals(at(2, 0), DownloadScheduleEvaluator.nextWindowStart(s, at(2, 0)))
        assertEquals(at(2, 0) + 24 * 60 * 60_000L, DownloadScheduleEvaluator.nextWindowStart(s, at(2, 1)))
        assertNull(DownloadScheduleEvaluator.nextWindowStart(schedule(enabled = false), at(1, 0)))
        assertNull(DownloadScheduleEvaluator.nextWindowStart(null, at(1, 0)))
    }

    @Test
    fun `wifi-only gating blocks mobile data and allows wifi`() {
        val s = schedule(wifi = true)
        assertFalse(DownloadScheduleEvaluator.mayRunOnNetwork(s, isWifi = false))
        assertTrue(DownloadScheduleEvaluator.mayRunOnNetwork(s, isWifi = true))
        assertTrue(DownloadScheduleEvaluator.mayRunOnNetwork(schedule(wifi = false), isWifi = false))
        assertTrue(DownloadScheduleEvaluator.mayRunOnNetwork(null, isWifi = false))
        assertTrue(DownloadScheduleEvaluator.mayRunOnNetwork(schedule(enabled = false, wifi = true), isWifi = false))
    }

    @Test
    fun `effective speed limit needs the flag and a value`() {
        assertEquals(512_000L, DownloadScheduleEvaluator.effectiveSpeedLimit(
            schedule(speedLimitEnabled = true, downLimit = 512_000L),
        ))
        assertNull(DownloadScheduleEvaluator.effectiveSpeedLimit(
            schedule(speedLimitEnabled = true, downLimit = null),
        ))
        assertNull(DownloadScheduleEvaluator.effectiveSpeedLimit(
            schedule(speedLimitEnabled = false, downLimit = 512_000L),
        ))
        assertNull(DownloadScheduleEvaluator.effectiveSpeedLimit(null))
    }

    @Test
    fun `retry count comes from the schedule, never negative`() {
        assertEquals(3, DownloadScheduleEvaluator.retryCount(schedule(retryCount = 3)))
        assertEquals(0, DownloadScheduleEvaluator.retryCount(schedule(retryCount = -2)))
        assertEquals(0, DownloadScheduleEvaluator.retryCount(null))
        assertEquals(0, DownloadScheduleEvaluator.retryCount(schedule(enabled = false, retryCount = 3)))
    }

    @Test
    fun `own schedule wins over the global one, disabled own means off`() {
        val global = schedule(startMinutes = 0, stopMinutes = 60)
        val own = schedule(startMinutes = 120, stopMinutes = 300)
        assertEquals(own, DownloadScheduleEvaluator.effectiveSchedule(own, global))
        assertEquals(global, DownloadScheduleEvaluator.effectiveSchedule(null, global))
        assertNull(DownloadScheduleEvaluator.effectiveSchedule(null, null))
        val disabledOwn = schedule(enabled = false)
        assertEquals(disabledOwn, DownloadScheduleEvaluator.effectiveSchedule(disabledOwn, global))
        assertFalse(DownloadScheduleEvaluator.isWindowOpen(
            DownloadScheduleEvaluator.effectiveSchedule(disabledOwn, global), at(0, 30),
        ))
    }
}

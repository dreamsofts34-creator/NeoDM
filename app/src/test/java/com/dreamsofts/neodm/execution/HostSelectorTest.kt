package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.engine.ExecutionHost
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Phase 2.8 (T073, US-8.1, FR-801/FR-803): rung-1 host selection —
 * the UIDT job on API 34+, the dataSync foreground service below.
 * Written now; executed in the combined Phase 2 gate.
 */
class HostSelectorTest {

    private val uidtHost = object : ExecutionHost {
        override fun start() = Unit
        override fun stop() = Unit
    }
    private val fgsHost = object : ExecutionHost {
        override fun start() = Unit
        override fun stop() = Unit
    }

    @Test
    fun `API 34 selects the UIDT host`() {
        assertSame(uidtHost, HostSelector.select(34, uidtHost, fgsHost))
    }

    @Test
    fun `API 35 selects the UIDT host`() {
        assertSame(uidtHost, HostSelector.select(35, uidtHost, fgsHost))
    }

    @Test
    fun `API 33 selects the dataSync FGS host`() {
        assertSame(fgsHost, HostSelector.select(33, uidtHost, fgsHost))
    }

    @Test
    fun `API 29 selects the dataSync FGS host`() {
        assertSame(fgsHost, HostSelector.select(29, uidtHost, fgsHost))
    }
}

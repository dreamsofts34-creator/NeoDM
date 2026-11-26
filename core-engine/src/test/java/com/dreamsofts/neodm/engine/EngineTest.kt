package com.dreamsofts.neodm.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineTest {
    @Test
    fun moduleNameIsCoreEngine() {
        assertEquals("core-engine", Engine.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.engine", Engine::class.java.packageName)
    }
}

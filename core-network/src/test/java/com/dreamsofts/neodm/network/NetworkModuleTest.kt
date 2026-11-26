package com.dreamsofts.neodm.network

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkModuleTest {
    @Test
    fun moduleNameIsCoreNetwork() {
        assertEquals("core-network", NetworkModule.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.network", NetworkModule::class.java.packageName)
    }
}

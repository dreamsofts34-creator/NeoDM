package com.dreamsofts.neodm.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DataModuleTest {
    @Test
    fun moduleNameIsCoreData() {
        assertEquals("core-data", DataModule.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.data", DataModule::class.java.packageName)
    }
}

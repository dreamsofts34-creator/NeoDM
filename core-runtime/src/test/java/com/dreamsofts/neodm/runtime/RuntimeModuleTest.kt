package com.dreamsofts.neodm.runtime

import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimeModuleTest {
    @Test
    fun moduleNameIsCoreRuntime() {
        assertEquals("core-runtime", RuntimeModule.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.runtime", RuntimeModule::class.java.packageName)
    }
}

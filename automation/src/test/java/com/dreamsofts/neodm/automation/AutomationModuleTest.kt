package com.dreamsofts.neodm.automation

import org.junit.Assert.assertEquals
import org.junit.Test

class AutomationModuleTest {
    @Test
    fun moduleNameIsAutomation() {
        assertEquals("automation", AutomationModule.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.automation", AutomationModule::class.java.packageName)
    }
}

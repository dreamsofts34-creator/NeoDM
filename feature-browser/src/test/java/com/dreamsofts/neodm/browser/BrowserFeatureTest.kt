package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserFeatureTest {
    @Test
    fun moduleNameIsFeatureBrowser() {
        assertEquals("feature-browser", BrowserFeature.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.browser", BrowserFeature::class.java.packageName)
    }
}

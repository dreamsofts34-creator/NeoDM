package com.dreamsofts.neodm.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadsFeatureTest {
    @Test
    fun moduleNameIsFeatureDownloads() {
        assertEquals("feature-downloads", DownloadsFeature.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.downloads", DownloadsFeature::class.java.packageName)
    }
}

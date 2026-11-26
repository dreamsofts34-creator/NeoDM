package com.dreamsofts.neodm.extractor

import org.junit.Assert.assertEquals
import org.junit.Test

class ExtractorFeatureTest {
    @Test
    fun moduleNameIsFeatureExtractor() {
        assertEquals("feature-extractor", ExtractorFeature.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.extractor", ExtractorFeature::class.java.packageName)
    }
}

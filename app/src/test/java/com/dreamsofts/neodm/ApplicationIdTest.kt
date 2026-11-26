package com.dreamsofts.neodm

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * FR-016: the applicationId is `com.dreamsofts.neodm`.
 * Reads the generated BuildConfig (buildConfig is explicitly enabled in
 * the application convention plugin) — not a literal in this test file.
 */
class ApplicationIdTest {
    @Test
    fun applicationIdIsComDreamsoftsNeodm() {
        assertEquals("com.dreamsofts.neodm", BuildConfig.APPLICATION_ID)
    }
}

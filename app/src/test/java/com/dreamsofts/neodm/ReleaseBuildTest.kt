package com.dreamsofts.neodm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * US-8.10 (FR-825, FR-826, FR-827) — the release build is signed,
 * versioned, and small.
 *
 * Reads the generated BuildConfig (buildConfig is explicitly enabled in
 * the application convention plugin) — not literals in this test file,
 * except for the scheme constants, which ARE the contract (spec 012,
 * Decision 8.4-1): versionCode = major × 1,000,000 + minor × 10,000
 * + patch × 100 + build; versionName = the train name
 * (`1.0.0-alpha.N` for Alpha builds).
 *
 * The R8 mapping-file leg uses assumeTrue: the mapping file only
 * exists after `assembleRelease` runs, and the combined 8–9 gate runs
 * this suite after the release build — before that, the leg is skipped
 * (not failed). Compile-checked only in this build.
 */
class ReleaseBuildTest {

    // The release train (spec 012, Decision 8.4-1). The first real
    // version is assigned at the Alpha gate — if the gate bumps these
    // numbers, this test is bumped with them (the scheme, not the
    // numbers, is the contract). Beta: build 14, "1.0.0-beta.6"
    // (the Beta.6 build; build-logic releaseBuild = 14).
    private val major = 1
    private val minor = 0
    private val patch = 0
    private val build = 14

    @Test
    fun versionCodeMatchesScheme() {
        val expected = major * 1_000_000 + minor * 10_000 + patch * 100 + build
        assertEquals(expected, BuildConfig.VERSION_CODE)
    }

    @Test
    fun versionCodeIsNotThePlaceholder() {
        // The placeholder was versionCode = 1. The scheme's first real
        // code (1.0.0 build 1) is 1,000,001 — any value at or below the
        // placeholder means the scheme was never applied.
        assertTrue(BuildConfig.VERSION_CODE > 1)
    }

    @Test
    fun versionNameMatchesTrainName() {
        assertEquals("1.0.0-beta.6", BuildConfig.VERSION_NAME)
    }

    @Test
    fun versionNameIsNotThePlaceholder() {
        // The placeholder versionName was "0.1.0-alpha" — it never ships.
        assertNotEquals("0.1.0-alpha", BuildConfig.VERSION_NAME)
    }

    @Test
    fun r8MappingFileExistsPerRelease() {
        // Standard AGP output path, relative to the :app module dir
        // (the unit-test working directory). Only meaningful after
        // assembleRelease — skipped before that (assumeTrue).
        val mapping = File("build/outputs/mapping/release/mapping.txt")
        assumeTrue("mapping file absent — run assembleRelease first", mapping.exists())
        assertTrue(mapping.length() > 0)
    }
}

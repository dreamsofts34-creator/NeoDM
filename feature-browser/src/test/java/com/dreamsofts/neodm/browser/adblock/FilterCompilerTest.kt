package com.dreamsofts.neodm.browser.adblock

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the filter compiler (spec 025 Batch C, §7): the
 * text→compiled parse, the binary round-trip (our own NDMF format,
 * staging file + file lock), and the generation counters.
 */
class FilterCompilerTest {

    private val sample = """
        ! comment
        ||doubleclick.net^
        ||ads.example.com^${'$'}script,third-party
        *advertisement*${'$'}image,third-party
        /ads\/banner[0-9]+\.js/
        @@||example.com^
        example.com##.ad-banner
        ##.ad-container
        tracker.example.org
        *://tracker.example.com/out*${'$'}loadurl=https://example.com
        ||bad.example.com^${'$'}badfilter
        example.com#${'$'}#abort-on-property-read
    """.trimIndent()

    @Test
    fun `compile groups every rule type`() {
        val compiled = FilterCompiler.compile(sample, "sample")
        // 3 domain rules: doubleclick, ads ($script,third-party),
        // and the @@ exception — the $badfilter line is a
        // BadFilterMarker, not a domain rule.
        assertEquals(3, compiled.domainRules.size)
        assertEquals(1, compiled.urlRules.size)
        assertEquals(1, compiled.regexRules.size)
        assertEquals(2, compiled.cosmeticRules.size)
        assertEquals(setOf("tracker.example.org"), compiled.hosts)
        assertEquals(1, compiled.loadUrlRules.size)
        assertTrue(compiled.badFilters.contains("||bad.example.com^\$badfilter"))
        assertEquals(1, compiled.unsupportedLines)
        assertTrue(compiled.ruleCount >= 8)
    }

    @Test
    fun `binary round-trip is lossless`() {
        val compiled = FilterCompiler.compile(sample, "sample")
        val dir = Files.createTempDirectory("neodm-filter-test").toFile()
        try {
            val file = File(dir, "compiled.ndmf")
            FilterCompiler.writeBinary(compiled, file)
            assertTrue(file.exists())
            val read = FilterCompiler.readBinary(file)
            assertNotNull(read)
            assertEquals(compiled.domainRules.map { it.sourceText }.sorted(), read!!.domainRules.map { it.sourceText }.sorted())
            assertEquals(compiled.urlRules.map { it.sourceText }, read.urlRules.map { it.sourceText })
            assertEquals(compiled.regexRules.map { it.sourceText }, read.regexRules.map { it.sourceText })
            assertEquals(compiled.cosmeticRules.map { it.sourceText }.sorted(), read.cosmeticRules.map { it.sourceText }.sorted())
            assertEquals(compiled.hosts, read.hosts)
            assertEquals(compiled.loadUrlRules.map { it.sourceText }, read.loadUrlRules.map { it.sourceText })
            assertEquals(compiled.badFilters, read.badFilters)
            assertEquals(compiled.unsupportedLines, read.unsupportedLines)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `binary read returns null for a missing or corrupt file`() {
        val dir = Files.createTempDirectory("neodm-filter-test").toFile()
        try {
            assertNull(FilterCompiler.readBinary(File(dir, "missing.ndmf")))
            val corrupt = File(dir, "corrupt.ndmf")
            corrupt.writeText("not a filter binary")
            assertNull(FilterCompiler.readBinary(corrupt))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `store generations advance only on completed compiles`() {
        val store = CompiledFilterStore("test")
        try {
            assertEquals(-1, store.completedGenerationValue)
            val gen = store.compileNow(listOf("a" to "||ads.example.com^"))
            assertEquals(gen, store.completedGenerationValue)
            assertEquals(1, store.current().domainRules.size)
            assertEquals(gen, store.requestedGeneration)
        } finally {
            store.shutdown()
        }
    }
}

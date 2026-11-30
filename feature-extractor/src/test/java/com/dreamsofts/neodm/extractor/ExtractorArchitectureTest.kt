package com.dreamsofts.neodm.extractor

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.Test

/**
 * Architecture test for the extractor seam (Phase 5.1, FR-501,
 * contracts §9.1): no feature code calls a parser directly — every
 * extraction goes through [Extractor].
 *
 * Only an [Extractor] implementation (any class whose name ends in
 * `Extractor`, including its inner classes) or the [ExtractorRegistry]
 * may depend on a parser (`HlsParser` / `DashParser`). Everything
 * else in `com.dreamsofts.neodm.extractor` — the quality picker, the
 * media-flow helper, the link-refresh flow, the site gates — must
 * reach parsing only through [Extractor.extract].
 *
 * The rule matches parser classes BY NAME, so it compiles and passes
 * vacuously before Chunk 1 lands the parsers — and starts biting the
 * moment they exist. Parser classes themselves (and their inner
 * classes) are exempt: an inner class's `this$0` reference to its own
 * outer parser is not a feature-code call. Cross-parser dependencies
 * (one parser calling the other) are therefore not caught by this
 * rule; parsers are independent by design and reviewed in code.
 */
class ExtractorArchitectureTest {

    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("com.dreamsofts.neodm.extractor")

    private val allowedCaller = object : DescribedPredicate<JavaClass>(
        "an Extractor implementation, the ExtractorRegistry, or a parser (incl. inner classes)",
    ) {
        override fun test(input: JavaClass): Boolean {
            val name = input.name
            return name.endsWith("Extractor") ||
                name.contains("Extractor\$") ||
                name == "com.dreamsofts.neodm.extractor.ExtractorRegistry" ||
                name.startsWith("com.dreamsofts.neodm.extractor.ExtractorRegistry\$") ||
                name.contains("HlsParser") ||
                name.contains("DashParser")
        }
    }

    private val isParser = object : DescribedPredicate<JavaClass>(
        "an HLS or DASH parser",
    ) {
        override fun test(input: JavaClass): Boolean =
            input.name.endsWith("HlsParser") || input.name.endsWith("DashParser")
    }

    /**
     * Parser unit tests call the parsers directly by design — they are
     * the parser's own tests, not feature code bypassing [Extractor].
     * `DO_NOT_INCLUDE_TESTS` cannot exclude them: Android unit-test
     * classes live in a `debugUnitTest` output dir, which that import
     * option does not recognise as a test location (gate 2026-11-28).
     */
    private val isNotTestClass = object : DescribedPredicate<JavaClass>(
        "not a test class",
    ) {
        override fun test(input: JavaClass): Boolean =
            !input.simpleName.endsWith("Test")
    }

    @Test
    fun noFeatureCodeCallsAParserDirectly() {
        noClasses()
            .that(allowedCaller.negate())
            .and(isNotTestClass)
            .and().resideInAPackage("..extractor..")
            .should().dependOnClassesThat(isParser)
            .because("all extraction goes through Extractor (contracts §9.1, FR-501)")
            .check(classes)
    }
}

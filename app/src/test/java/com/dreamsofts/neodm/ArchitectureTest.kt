package com.dreamsofts.neodm

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOptions
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.Test

/**
 * ArchUnit tests enforcing the layered module graph (spec FR-010,
 * architecture.md §Module Layout, Constitution P2).
 *
 * - `:app` may depend on everything; it contains no business logic.
 * - `feature-*` may depend on `core-*` only — never on another `feature-*`.
 * - `core-*` may not depend on any `feature-*` or on `:app`.
 * - `core-*` may not depend on each other except as the module table
 *   allows (`core-engine` on `core-data`/`core-network`/`core-runtime`).
 *
 * The scan imports every production class under `com.dreamsofts.neodm`
 * (all modules are on :app's test classpath) and excludes test classes.
 * A violation fails the build — fix the dependency, never weaken a rule.
 */
class ArchitectureTest {

    private val classes = ClassFileImporter()
        .withImportOption(ImportOptions.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("com.dreamsofts.neodm")

    private val featurePackages = arrayOf(
        "..downloads..",
        "..browser..",
        "..extractor..",
        "..torrent..",
        "..automation..",
    )

    @Test
    fun featuresMayNotDependOnOtherFeatures() {
        for (feature in featurePackages) {
            val others = featurePackages.filter { it != feature }.toTypedArray()
            noClasses()
                .that().resideInAPackage(feature)
                .should().dependOnClassesThat().resideInAnyPackage(*others)
                .because("feature modules must not depend on each other")
                .check(classes)
        }
    }

    @Test
    fun coreMayNotDependOnFeaturesOrApp() {
        val forbidden = featurePackages + "com.dreamsofts.neodm"
        for (core in arrayOf("..runtime..", "..data..", "..network..", "..engine..")) {
            noClasses()
                .that().resideInAPackage(core)
                .should().dependOnClassesThat().resideInAnyPackage(*forbidden)
                .because("core modules must not depend on feature modules or :app")
                .check(classes)
        }
    }

    @Test
    fun coreDataMayNotDependOnNetworkOrEngine() {
        noClasses()
            .that().resideInAPackage("..data..")
            .should().dependOnClassesThat().resideInAnyPackage("..network..", "..engine..")
            .because("core-data must not depend on core-network or core-engine")
            .check(classes)
    }

    @Test
    fun coreNetworkMayNotDependOnDataOrEngine() {
        noClasses()
            .that().resideInAPackage("..network..")
            .should().dependOnClassesThat().resideInAnyPackage("..data..", "..engine..")
            .because("core-network must not depend on core-data or core-engine")
            .check(classes)
    }

    @Test
    fun coreRuntimeMayNotDependOnOtherCoreModules() {
        noClasses()
            .that().resideInAPackage("..runtime..")
            .should().dependOnClassesThat().resideInAnyPackage("..data..", "..network..", "..engine..")
            .because("core-runtime must not depend on other core modules")
            .check(classes)
    }
}

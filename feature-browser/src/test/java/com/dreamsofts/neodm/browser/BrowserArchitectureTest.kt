package com.dreamsofts.neodm.browser

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.Test

/**
 * Architecture test for the browser engine seam (Phase 4.1, FR-401,
 * contracts §1.1) — Fulguris-core edition (spec 019). All browser
 * behaviour goes through the forked Fulguris core (`:fulguris-core` —
 * `TabsManager` + `WebPageTab` + `WebViewEx`), which owns every
 * `android.webkit` / `androidx.webkit` touch in the browser; the old
 * `SystemWebViewEngine` is deleted (spec 019, T07). Inside
 * `com.dreamsofts.neodm.browser` the only file that may still touch
 * webkit is `IncognitoManager` (the profile machinery — `ProfileStore`
 * / `WebViewCompat.setProfile` — which is engine-layer work, not UI).
 * Every other class in `com.dreamsofts.neodm.browser` must depend on
 * neither `android.webkit` nor `androidx.webkit` nor
 * `org.mozilla.geckoview`.
 * (`android.webkit.MimeTypeMap` in `:app`'s DownloadNotifications is
 * a MIME utility, not a browser engine, and lives outside this
 * package — it is out of this rule's scope.)
 */
class BrowserArchitectureTest {

    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("com.dreamsofts.neodm.browser")

    /**
     * True for every browser class except the engine-implementation
     * file — including its anonymous/lambda classes (`...$1`, ...),
     * which ArchUnit reports as separate classes with their own
     * dependencies.
     */
    private val notEngineImplementation = object : DescribedPredicate<JavaClass>(
        "not the engine implementation (IncognitoManager, incl. inner classes)",
    ) {
        override fun test(input: JavaClass): Boolean {
            val name = input.name
            val incognito = name == "com.dreamsofts.neodm.browser.IncognitoManager" ||
                name.startsWith("com.dreamsofts.neodm.browser.IncognitoManager\$")
            return !incognito
        }
    }

    @Test
    fun noFileOutsideTheEngineImplementationReferencesWebView() {
        noClasses()
            .that(notEngineImplementation)
            .and().resideInAPackage("..browser..")
            .should().dependOnClassesThat().resideInAPackage("android.webkit")
            .because("only IncognitoManager may touch android.webkit in :feature-browser (the engine is :fulguris-core now, spec 019)")
            .check(classes)
    }

    @Test
    fun noFileOutsideTheEngineImplementationReferencesAndroidxWebkit() {
        noClasses()
            .that(notEngineImplementation)
            .and().resideInAPackage("..browser..")
            .should().dependOnClassesThat().resideInAPackage("androidx.webkit")
            .because("only IncognitoManager may touch androidx.webkit in :feature-browser (the engine is :fulguris-core now, spec 019)")
            .check(classes)
    }

    @Test
    fun noFileReferencesGeckoView() {
        noClasses()
            .that().resideInAPackage("..browser..")
            .should().dependOnClassesThat().resideInAPackage("org.mozilla.geckoview")
            .because("GeckoView is gone — the owner chose the native System WebView (spec 015)")
            .check(classes)
    }
}

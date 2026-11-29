package com.dreamsofts.neodm.browser

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.Test

/**
 * Architecture test for the browser engine seam (Phase 4.1, FR-401,
 * contracts §1.1): all browser behaviour goes through [BrowserEngine];
 * no file outside the engine implementation references a `WebView` class.
 *
 * The engine implementation is exactly two files: `SystemWebViewEngine`
 * (the [BrowserEngine] implementation — all WebView access lives there)
 * and `BrowserProcess` (the `:browser` process setup, whose one WebView
 * touch is the `WebView.setDataDirectorySuffix(":browser")` call that
 * must run before any WebView is created). Every other class in
 * `com.dreamsofts.neodm.browser` must not depend on any class in
 * `android.webkit`. `androidx.webkit` (`WebViewFeature`, `Profile`) is
 * deliberately NOT covered by this rule — `Incognito.kt` uses it by
 * design (contracts §1.6); it contains no `WebView` class.
 */
class BrowserArchitectureTest {

    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("com.dreamsofts.neodm.browser")

    /**
     * True for every browser class except the two engine-implementation
     * files — including their anonymous/lambda classes (`...$1`,
     * `$createWebView$1`, ...), which ArchUnit reports as separate
     * classes with their own dependencies (gate fix 2026-11-28: the
     * old exact-name match flagged the engine's own WebViewClient /
     * WebChromeClient anonymous classes — 22 false violations — while
     * the real rule (no OTHER file touches android.webkit) was never
     * violated).
     */
    private val notEngineImplementation = object : DescribedPredicate<JavaClass>(
        "not the engine implementation (SystemWebViewEngine / BrowserProcess, incl. inner classes)",
    ) {
        override fun test(input: JavaClass): Boolean {
            val name = input.name
            val engine = name == "com.dreamsofts.neodm.browser.SystemWebViewEngine" ||
                name.startsWith("com.dreamsofts.neodm.browser.SystemWebViewEngine\$")
            val process = name == "com.dreamsofts.neodm.browser.BrowserProcess" ||
                name.startsWith("com.dreamsofts.neodm.browser.BrowserProcess\$")
            return !engine && !process
        }
    }

    @Test
    fun noFileOutsideTheEngineImplementationReferencesWebView() {
        noClasses()
            .that(notEngineImplementation)
            .and().resideInAPackage("..browser..")
            .should().dependOnClassesThat().resideInAPackage("android.webkit")
            .because("only SystemWebViewEngine / BrowserProcess may touch android.webkit (contracts §1.1, FR-401)")
            .check(classes)
    }
}

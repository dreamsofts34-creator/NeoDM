// Fault-injection harness (:harness) — JVM dev tool, never compiled into
// the app (FR-013/FR-016). No app module may depend on :harness; the
// boundary is enforced by a CI step in .github/workflows/ci.yml.
plugins {
    // Bare id, no alias(): the Kotlin Gradle Plugin is already on the
    // classpath via the root build.gradle.kts buildscript pin
    // (classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21") — the
    // sanctioned AGP 9 mechanism), but with an "unknown" version, so
    // Gradle refuses alias(libs.plugins.kotlin.jvm) here ("already on the
    // classpath with an unknown version, so compatibility cannot be
    // checked"). The bare id applies the classpath plugin as-is.
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("com.dreamsofts.neodm.harness.MainKt")
}

dependencies {
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.network.tls.certificates)
    implementation(libs.coroutines.core)
    implementation(libs.clikt)

    // Direct Netty deps for the raw-Netty HTTP/2-only listener
    // (H2OnlyServer.kt — the research.md Decision 3 fallback). Versions are
    // managed by netty-bom 4.2.17.Final, the exact Netty Ktor 3.6.0 bundles.
    implementation(platform(libs.netty.bom))
    implementation(libs.netty.transport)
    implementation(libs.netty.codec.http)
    implementation(libs.netty.codec.http2)
    implementation(libs.netty.handler)
    implementation(libs.netty.buffer)

    // tcnative (BoringSSL) for ALPN / HTTP-2 over TLS. OS-detected
    // classifier, per the Ktor HTTP/2 docs; version follows Ktor's Netty
    // via netty-bom — no explicit pin (pin only if CI shows a mismatch).
    val osName = System.getProperty("os.name").lowercase()
    val osArch = System.getProperty("os.arch").lowercase()
    val tcnativeClassifier = when {
        osName.contains("linux") && osArch.contains("aarch64") -> "linux-aarch_64"
        osName.contains("linux") -> "linux-x86_64"
        osName.contains("mac") && (osArch.contains("aarch64") || osArch.contains("arm")) -> "osx-aarch_64"
        osName.contains("mac") -> "osx-x86_64"
        osName.contains("windows") && osArch.contains("aarch64") -> "windows-aarch_64"
        osName.contains("windows") -> "windows-x86_64"
        else -> null
    }
    if (tcnativeClassifier != null) {
        implementation(variantOf(libs.netty.tcnative.boringssl.static) { classifier(tcnativeClassifier) })
    } else {
        implementation(libs.netty.tcnative.boringssl.static)
    }

    testImplementation(platform(libs.okhttp.bom))
    testImplementation(libs.okhttp)
    testImplementation(libs.junit)
}

plugins {
    id("neodm.android.library")
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.dreamsofts.neodm.mcp"
}

dependencies {
    implementation(project(":automation"))
    implementation(project(":core-data"))
    implementation(project(":core-engine"))
    // Phase 7.6 (T084): the browser tools drive `:feature-browser`'s
    // `BrowserEngine`. No cycle: `:feature-browser` does not depend
    // on `:mcp` (FR-046 bans the reverse direction only).
    implementation(project(":feature-browser"))
    // Phase 7.5 (T064/T066, Lane 7B): PairingManager stores tokens via
    // CredentialStore (core-runtime). The dep was missing even though
    // McpTestFakes already imports CredentialRef — without it :mcp
    // never compiles.
    implementation(project(":core-runtime"))
    // Phase 7.5 (T064/T066, Lane 7B): PairingManager takes a
    // NeoDMDatabase — Room's supertype must be on :mcp's classpath.
    // :core-data declares room-runtime as `implementation`, so it is
    // not visible transitively; declare it here (same artifact).
    implementation(libs.room.runtime)
    implementation(libs.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    // Phase 7.4 (T079): the relay WS client is OkHttp `newWebSocket`
    // (zero new deps — the BOM + artifact are already in the catalog).
    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)
    // Phase 7.3 (T056, T002 spike — SDK 0.16.0 MIT, Ktor Netty 3.6.0):
    // the official Kotlin MCP SDK serves Streamable HTTP on /mcp.
    // Netty, not CIO: CIO cannot serve TLS (gate fix, spec 011 —
    // "CIO Engine does not currently support HTTPS" failed every
    // McpServerTest leg once the OOM mask lifted). Netty is already
    // catalogued (ktor-server-netty 3.6.0) and proven by the harness.
    implementation(libs.mcp.sdk)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.sse)
    implementation(libs.ktor.network.tls.certificates)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // Phase 7.3 (T053): FakeMcpCommands.probe() returns ProbeResult,
    // which lives in :core-network — only the tests need it (the main
    // source never touches ProbeResult).
    testImplementation(project(":core-network"))
    testImplementation(platform(libs.okhttp.bom))
    testImplementation(libs.okhttp)
}

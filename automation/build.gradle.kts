plugins {
    id("neodm.android.library")
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    // Phase 7.1 (T049): the tool arg DTOs are @Serializable and the
    // JSON Schemas are generated from their serial descriptors.
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.dreamsofts.neodm.automation"
}

dependencies {
    implementation(project(":core-engine"))
    implementation(project(":core-data"))
    implementation(project(":core-runtime"))
    // Lane 4A compile unblock (2026-11-28 ~02:50 PKT): DownloadCommands
    // imports `com.dreamsofts.neodm.network.ProbeResult`, but this module
    // had no `:core-network` dependency, so `:automation` did not compile
    // ("Unresolved reference 'network'" / "Cannot access class
    // 'ProbeResult'"). One line, no behaviour change. Phase 3 lane:
    // please review.
    implementation(project(":core-network"))
    implementation(libs.coroutines.core)
    // Phase 7.1 (T049): kotlinx-serialization-json for the @Serializable
    // tool arg DTOs + descriptor-generated JSON Schemas (core-runtime
    // precedent: the 2.12 journal snapshot uses the same artifact).
    // Pinned 1.9.0 in the catalog; the T002 spike proved the MCP SDK
    // (Chunk 6) lifts the resolved version to 1.11.0 — the descriptor
    // API used here is stable across both, and journal compat is
    // proven at the T056/T061 gate, not assumed.
    implementation(libs.kotlinx.serialization.json)
    // Phase 3 (T010): the Hilt module for DownloadCommands lives here
    // (DownloadCommandsModule); the plugin + compiler follow the
    // core-data / core-engine precedent.
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}

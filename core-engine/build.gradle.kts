plugins {
    id("neodm.android.library")
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.dreamsofts.neodm.engine"
}

dependencies {
    implementation(project(":core-data"))
    implementation(project(":core-network"))
    implementation(project(":core-runtime"))
    implementation(libs.coroutines.core)
    implementation(libs.hilt.android)
    // Phase 2.6: EngineModule calls db.hostHistoryDao() to wire the
    // Room-backed HostHistory; resolving that accessor needs Room's
    // RoomDatabase supertype on this module's compile classpath.
    // core-data declares room-runtime as implementation, so it is not
    // inherited — this module declares it directly. No Room API is used
    // anywhere else in core-engine.
    implementation(libs.room.runtime)
    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)
    // Phase 6.4 (T043): the periodic dead-link health-check worker
    // (HealthCheckWorker) lives in this module, so WorkManager is a
    // main dependency here — not only in :app (DownloadChunkWorker).
    implementation(libs.work.runtime)

    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // Phase 5.3 (T113): PlaylistHarnessTest drives the extraction
    // through GenericManifestExtractor / MediaFlow. feature-extractor
    // is a main dependency of no engine module, so the test source
    // set declares it directly (the T052 datastore precedent).
    testImplementation(project(":feature-extractor"))
    // Phase 3.6 (lane C, T052): FtpCredentialStoreTest builds a temp
    // DataStore for the production KeystoreTinkCredentialStore. core-data
    // declares datastore-preferences as implementation, so it is not
    // inherited — this module declares it for its tests directly.
    testImplementation(libs.datastore.preferences)
}

// Forward the real-harness coordinates to the test JVMs: the sandbox
// recipe does not forward environment variables into the container, so
// harness runs pass them as Gradle system properties instead
// (-Dneodm.harness.baseUrl=... -Dneodm.harness.fileSize=...), and
// HarnessEnv reads them as a fallback to NEODM_HARNESS_BASE_URL /
// NEODM_HARNESS_FILE_SIZE.
tasks.withType<Test> {
    systemProperty("neodm.harness.baseUrl", System.getProperty("neodm.harness.baseUrl", ""))
    systemProperty("neodm.harness.fileSize", System.getProperty("neodm.harness.fileSize", ""))
    systemProperty("neodm.harness.certPem", System.getProperty("neodm.harness.certPem", ""))
    // Phase 2.6 (T031): the real harness's --connection-limit (default
    // 2); HostLimitsHarnessTest reads it as a fallback to
    // NEODM_HARNESS_CONNECTION_LIMIT.
    systemProperty("neodm.harness.connectionLimit", System.getProperty("neodm.harness.connectionLimit", ""))
    // Phase 2.10 (T055): the real harness's proxy ports (defaults
    // 18031 / 18032 / 18033 / 18034); ProxyHarnessTest reads them as
    // a fallback to NEODM_HARNESS_HTTP_PROXY_PORT (etc.).
    systemProperty("neodm.harness.httpProxyPort", System.getProperty("neodm.harness.httpProxyPort", ""))
    systemProperty("neodm.harness.httpProxyPort2", System.getProperty("neodm.harness.httpProxyPort2", ""))
    systemProperty("neodm.harness.httpProxyAuthPort", System.getProperty("neodm.harness.httpProxyAuthPort", ""))
    systemProperty("neodm.harness.socksProxyPort", System.getProperty("neodm.harness.socksProxyPort", ""))
}

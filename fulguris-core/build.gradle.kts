plugins {
    id("neodm.android.library")
}

android {
    namespace = "com.dreamsofts.neodm.fulguris"
}

dependencies {
    // Annotation-only DI deps (spec 019): the fork's classes are
    // @Inject-constructed; the Hilt @Module that binds the core's
    // interfaces lives in :app, which knows NeoDM's own settings and
    // engine. javax.inject + dagger (for @Reusable) are the two small
    // cached artifacts — hilt-android itself is NOT used here because
    // its transitive androidx.core:core:1.16.0 is not in the local
    // cache and the sandbox proxy cannot fetch it (TLS MITM cert
    // failure; verified 2026-12-01).
    implementation(libs.javax.inject)
    implementation(libs.dagger)
    implementation(libs.coroutines.core)
    implementation(libs.coroutines.android)
    implementation(libs.core.ktx)
    implementation(libs.webkit)

    // Same cache reason as above: core-ktx 1.16.0 declares
    // androidx.core:core:1.16.0, which is not cached (:app's wider
    // graph resolves core to 1.18.0+). Pin the AndroidX transitives
    // to the versions :app already resolves (all cached) so this
    // module resolves without a network fetch.
    constraints {
        implementation("androidx.core:core:1.18.0")
        // core-ktx 1.16.0's AAR itself is not cached (only its POM was
        // ever fetched, for :app's version resolution — :app resolves
        // core-ktx to 1.18.0). 1.18.0 is proven against compileSdk 36
        // by :app's own build.
        implementation("androidx.core:core-ktx:1.18.0")
        implementation("androidx.annotation:annotation:1.9.1")
        implementation("androidx.annotation:annotation-jvm:1.9.1")
        implementation("androidx.annotation:annotation-experimental:1.4.1")
        implementation("androidx.collection:collection:1.5.0")
        implementation("androidx.collection:collection-jvm:1.5.0")
        implementation("androidx.collection:collection-ktx:1.5.0")
        implementation("androidx.tracing:tracing:2.0.1")
        implementation("androidx.tracing:tracing-android:2.0.1")
    }

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
}

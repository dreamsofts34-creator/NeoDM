plugins {
    alias(libs.plugins.android.test)
    // NOTE: no `androidx.benchmark` Gradle plugin here. In benchmark
    // 1.5.0 the plugin supports only `com.android.library` modules and
    // refuses `com.android.test` ("to run macrobenchmarks, this plugin
    // is not required"). The rule + metrics come from the
    // `benchmark-macro-junit4` library below; the Baseline Profile is
    // collected by `BaselineProfileRule` under `connectedCheck` and the
    // generated file is copied into `app/src/main/` by the gate run.
}

android {
    namespace = "com.dreamsofts.neodm.benchmark"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The app under measurement.
    targetProjectPath = ":app"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Macrobenchmark harness (benchmark 1.5.0): the rule, the metrics,
    // and the baseline-profile collector. The benchmark code lives in
    // this module's `src/main` (a `com.android.test` module), so the
    // dependencies are `implementation`, not `androidTestImplementation`.
    implementation(libs.benchmark.macro.junit4)
    implementation(libs.test.ext.junit)
    implementation(libs.test.runner)
    implementation(libs.test.uiautomator)
}

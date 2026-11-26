plugins {
    id("neodm.android.library")
}

android {
    namespace = "com.dreamsofts.neodm.runtime"
}

dependencies {
    implementation(libs.coroutines.core)

    testImplementation(libs.junit)
}

plugins {
    id("neodm.android.library")
}

android {
    namespace = "com.dreamsofts.neodm.vsengine"
}

dependencies {
    implementation(libs.coroutines.core)
    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}

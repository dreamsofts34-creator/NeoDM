plugins {
    id("neodm.android.library")
}

android {
    namespace = "com.dreamsofts.neodm.network"
}

dependencies {
    implementation(project(":core-runtime"))
    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)

    testImplementation(libs.junit)
}

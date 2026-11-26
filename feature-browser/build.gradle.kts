plugins {
    id("neodm.android.library")
    id("neodm.compose")
}

android {
    namespace = "com.dreamsofts.neodm.browser"
}

dependencies {
    implementation(project(":core-engine"))
    implementation(project(":core-network"))
    implementation(project(":core-runtime"))

    testImplementation(libs.junit)
}

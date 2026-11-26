plugins {
    id("neodm.android.library")
    id("neodm.compose")
}

android {
    namespace = "com.dreamsofts.neodm.downloads"
}

dependencies {
    implementation(project(":core-engine"))
    implementation(project(":core-data"))
    implementation(project(":core-runtime"))

    testImplementation(libs.junit)
}

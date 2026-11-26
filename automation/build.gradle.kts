plugins {
    id("neodm.android.library")
}

android {
    namespace = "com.dreamsofts.neodm.automation"
}

dependencies {
    implementation(project(":core-engine"))
    implementation(project(":core-data"))
    implementation(project(":core-runtime"))
    implementation(libs.coroutines.core)

    testImplementation(libs.junit)
}

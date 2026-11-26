plugins {
    id("neodm.android.library")
}

android {
    namespace = "com.dreamsofts.neodm.extractor"
}

dependencies {
    implementation(project(":core-engine"))
    implementation(project(":core-network"))
    implementation(project(":core-runtime"))
    implementation(libs.coroutines.core)

    testImplementation(libs.junit)
}

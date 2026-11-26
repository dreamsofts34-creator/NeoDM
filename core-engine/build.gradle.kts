plugins {
    id("neodm.android.library")
}

android {
    namespace = "com.dreamsofts.neodm.engine"
}

dependencies {
    implementation(project(":core-data"))
    implementation(project(":core-network"))
    implementation(project(":core-runtime"))
    implementation(libs.coroutines.core)

    testImplementation(libs.junit)
}

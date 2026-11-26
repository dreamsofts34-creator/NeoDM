plugins {
    id("neodm.android.library")
}

android {
    namespace = "com.dreamsofts.neodm.data"
}

dependencies {
    implementation(project(":core-runtime"))
    implementation(libs.room.runtime)
    implementation(libs.datastore.preferences)

    testImplementation(libs.junit)
}

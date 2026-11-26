// Convention plugin for modules with Compose code. Applies the Compose
// compiler plugin and adds the Compose BOM platform, the `compose` bundle,
// activity-compose and lifecycle-runtime-compose.
plugins {
    alias(libs.plugins.kotlin.compose)
}

dependencies {
    add("implementation", platform(libs.findLibrary("compose-bom").get()))
    add("implementation", libs.findBundle("compose").get())
    add("implementation", libs.findLibrary("activity-compose").get())
    add("implementation", libs.findLibrary("lifecycle-runtime-compose").get())
}

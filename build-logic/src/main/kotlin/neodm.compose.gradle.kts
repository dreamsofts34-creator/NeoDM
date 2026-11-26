// Convention plugin for modules with Compose code. Applies the Compose
// compiler plugin and adds the Compose BOM platform, the `compose` bundle,
// activity-compose and lifecycle-runtime-compose.
import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    // Bare id, no alias(): the `libs` catalog accessor does not exist in the
    // plugins block of a precompiled script plugin (compilePluginsBlocks
    // compiles it in isolation — alias(libs.plugins...) fails the build
    // with "Unresolved reference 'libs'"). The version resolves from the
    // [plugins] section of gradle/libs.versions.toml.
    id("org.jetbrains.kotlin.plugin.compose")
}

// The `libs` type-safe accessor is NOT available in precompiled script
// plugins either (Gradle docs, Version Catalogs: "In precompiled script
// plugins ... the version catalog can be accessed using
// extensions.getByType(VersionCatalogsExtension)"). Same catalog, same
// aliases — no version literals (contract C-3).
val libs = extensions.getByType(VersionCatalogsExtension::class.java).named("libs")

dependencies {
    add("implementation", platform(libs.findLibrary("compose-bom").get()))
    add("implementation", libs.findBundle("compose").get())
    add("implementation", libs.findLibrary("activity-compose").get())
    add("implementation", libs.findLibrary("lifecycle-runtime-compose").get())
}

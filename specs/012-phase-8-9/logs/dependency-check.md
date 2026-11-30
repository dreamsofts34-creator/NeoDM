# Dependency check (Phase 8.1, T004)

Checked 2026-11-30, Lane 8.1. Greps over the version catalog, `settings.gradle.kts`, build-logic, manifests, and all `*/src/main/` trees.

## Result: NONE of the following exists yet

- NO jlibtorrent / libtorrent (no `jlibtorrent` in the version catalog, no torrent dependency in any `build.gradle.kts`).
- NO NDK config (no `ndkVersion`, no `externalNativeBuild`, no CMake/NDK blocks).
- NO signing config (no `signingConfigs` in any build file).
- NO R8 / minification config (no `isMinifyEnabled`, no `isShrinkResources`, no ProGuard/R8 rules files referenced by a build).

## What this means

- The 9.1 decision gate adds the FIRST torrent dependency (deferred by owner order 2026-11-30 09:24 PKT — revisit after Alpha).
- Phase 8.4 adds the FIRST signing/R8 config (release config lane; T022 signing needs the owner-held release key, still open).
- This lane (8.1) adds no dependency. The only build-file touch is a test-only addition: `testImplementation(libs.sqlite.bundled)` in `core-engine/build.gradle.kts` is NOT added — the microbenchmark (T008) measures the Room-commit share on the in-memory repository layer instead (see `logs/checkpoint-method.md` for the honest limit); no new dependency was needed.

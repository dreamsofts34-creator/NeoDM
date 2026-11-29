# NeoDM — Neo Download Manager

Android-only native Kotlin download manager by Dreamsofts
(`com.dreamsofts.neodm`). Clean-room reimplementation inspired by
Mister Download Manager (blueprint only — no code port, no GPL).

**No YouTube downloader, no NewPipe, no yt-dlp** — by owner decision.

## Build

```sh
./gradlew assembleDebug          # debug APK
./gradlew testDebugUnitTest      # unit tests (incl. architecture tests)
./gradlew lint                   # Android Lint (non-blocking)
```

Requires JDK 17 and Android SDK API 36. The Gradle wrapper pins
Gradle 9.9.2 (verified `distributionSha256Sum` in
`gradle/wrapper/gradle-wrapper.properties`). CI runs the same commands on
GitHub Actions (`.github/workflows/ci.yml`).

## Modules

| Module | Package | Depends on |
| --- | --- | --- |
| `:app` | `com.dreamsofts.neodm` | all modules + Hilt |
| `:core-runtime` | `com.dreamsofts.neodm.runtime` | — |
| `:core-data` | `com.dreamsofts.neodm.data` | `:core-runtime` |
| `:core-network` | `com.dreamsofts.neodm.network` | `:core-runtime` |
| `:core-engine` | `com.dreamsofts.neodm.engine` | `:core-data`, `:core-network`, `:core-runtime` |
| `:feature-downloads` | `com.dreamsofts.neodm.downloads` | `:core-engine`, `:core-data`, `:core-runtime` |
| `:feature-browser` | `com.dreamsofts.neodm.browser` | `:core-engine`, `:core-network`, `:core-runtime` |
| `:feature-extractor` | `com.dreamsofts.neodm.extractor` | `:core-engine`, `:core-network`, `:core-runtime` |
| `:feature-torrent` | `com.dreamsofts.neodm.torrent` | — (placeholder; real engine in Phase 9) |
| `:automation` | `com.dreamsofts.neodm.automation` | `:core-engine`, `:core-data`, `:core-runtime` |
| `:mcp` | `com.dreamsofts.neodm.mcp` | `:automation`, `:core-data`, `:core-engine`, `:core-runtime`, `:feature-browser` |

`build-logic` holds the convention plugins (`neodm.android.library`,
`neodm.android.application`, `neodm.compose`); it is not a product module.

## Architecture rules

The layered module graph above is enforced by ArchUnit tests in
`app/src/test/...` (T035–T037) — they fail the build on any violation:

- `:app` may depend on everything; it contains no business logic.
- `feature-*` may depend on `core-*` only — never on another `feature-*`.
- `core-data`, `core-network`, `core-engine` may not depend on any
  `feature-*` or on `:app`.
- `core-*` modules may not depend on each other except as listed above
  (e.g. `core-data` never imports `core-network`).
- UI code lives only in `:app` and `feature-*` modules.

**Forbidden dependencies (Constitution P7):** no YouTube / NewPipe /
yt-dlp; no `com.android.support`; no `@Parcelize` / `Serializable` in the
Room boundary.

## Adding a new module

1. Create the directory with `build.gradle.kts`, `src/main/AndroidManifest.xml`,
   a placeholder Kotlin object, and a placeholder unit test.
2. Apply `neodm.android.library` (plus `neodm.compose` if the module has UI).
3. Declare `android { namespace = "com.dreamsofts.neodm.<name>" }` — the
   namespace must match the Kotlin package.
4. Declare only the dependencies the module's layer allows (see the table).
5. `include(":<name>")` it in `settings.gradle.kts`.
6. Add `implementation(project(":<name>"))` to `:app`'s `build.gradle.kts`.
7. Run `./gradlew testDebugUnitTest` — the architecture tests will fail if
   the new module breaks the layering.

## Toolchain (pinned)

Gradle 9.9.2 · AGP 9.5.3 · Kotlin 2.4.21 · KSP 2.3.12 · Compose BOM
2026.04.01 (Compose 1.11.0) · compileSdk / targetSdk 36 · minSdk 29 ·
Hilt 2.60.1 · Room 2.8.5 · DataStore 1.3.0 · OkHttp BOM 5.4.0 ·
coroutines 1.11.0 · Navigation 2.10.2 · ArchUnit 1.5.1 · JUnit 4.13.2.

All versions live in `gradle/libs.versions.toml` (contract C-3). The only
exceptions are the Gradle wrapper version and the Kotlin Gradle Plugin pin
in the root `build.gradle.kts` (AGP 9 requirement — the `kotlin-android`
plugin must never be applied).

## Design

Warm cream UI (`#F5F1EA`), primary orange `#F2501B`, Geist / Geist Mono
(SIL OFL 1.1 — license in `app/src/main/assets/fonts/OFL-Geist.txt`). Tokens:
`design-tokens.md`. Full plan: `docs/plan.md`, `docs/architecture.md`,
`docs/features.md`, `docs/review.md`. Feature spec: `specs/001-project-scaffolding/`.

# Tasks: Project Scaffolding

**Input**: Design documents from `/specs/001-project-scaffolding/`

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md
**No data-model.md** — this feature has no data entities. **No contracts/** — the only
contracts are the module-boundary rules (plan.md §Contracts C-1/C-2/C-3).
**No quickstart.md** — validation is the plan's §Verification checklist.

**Tests**: Tests ARE requested — spec FR-013 (one unit test per module), FR-014
(architecture tests), and User Story 5 require them. Test tasks are included.

**Organization**: Tasks are grouped by user story to enable independent implementation
and testing of each story. All paths are relative to `~/workspace/project-neo/`
(the project root; the Android project lives at the root, not in a subfolder).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (e.g., US1, US2, US3)
- Include exact file paths in descriptions

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Project initialization and basic structure

- [ ] T001 Create `settings.gradle.kts` — includes `build-logic` as an included build only (no app modules yet; `:app` is added in T020, the other 9 modules in T031); `pluginManagement` + `dependencyResolutionManagement` point at the version catalog `gradle/libs.versions.toml` and repositories Google / Maven Central / Gradle Plugin Portal
- [ ] T002 [P] Create root `build.gradle.kts` — plugin aliases with `apply false` (from `gradle/libs.versions.toml`) + `buildscript` block pinning `classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")`; do NOT apply `org.jetbrains.kotlin.android` anywhere
- [ ] T003 [P] Create `gradle.properties` — `android.useAndroidX=true`, `android.nonTransitiveRClass=true`, `org.gradle.parallel=true`, `org.gradle.caching=true`, `org.gradle.configuration-cache=true` (verify in T049; disable + record if it breaks), `org.gradle.jvmargs=-Xmx4g -XX:+UseParallelGC`
- [ ] T004 [P] Create `gradle/libs.versions.toml` — the complete version catalog from plan.md §Project Structure (Gradle 9.9.2 wrapper, AGP 9.5.3, Kotlin 2.4.21, KSP 2.3.12, Compose BOM 2026.04.01, Hilt 2.60.1, Room 2.8.5, DataStore 1.3.0, OkHttp BOM 5.4.0, coroutines 1.11.0, Navigation 2.10.2, activity 1.13.0, lifecycle 2.10.0, ArchUnit 1.5.1, JUnit 4.13.2; all plugins, libraries and the `compose` bundle)
- [ ] T005 [P] Create Gradle wrapper 9.9.2 — `gradle/wrapper/gradle-wrapper.properties` with distribution URL + sha256 `971fcd7150ca4ba04852c0b2ca0d2d0ab9468e14b03473eab19528809914c76b`, plus `gradlew` / `gradlew.bat`; the build runs only through `./gradlew`, never a system Gradle
- [ ] T006 [P] Create `.gitignore` — Android/Gradle ignores (`.gradle/`, `local.properties`, `build/`, `*.iml`, `.idea/` as appropriate)
- [ ] T007 Verify settings evaluate with no app modules yet: run `./gradlew help` from the project root — it MUST complete with zero errors

**Checkpoint**: Root build files exist; `./gradlew help` evaluates clean.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Convention plugins that MUST be complete before ANY module can be built

**⚠️ CRITICAL**: No user story work can begin until this phase is complete

- [ ] T008 Create `build-logic/settings.gradle.kts` — included-build settings (no extra plugins)
- [ ] T009 Create `build-logic/build.gradle.kts` — applies the `kotlin-dsl` plugin
- [ ] T010 Create `build-logic/src/main/kotlin/neodm.android.library.gradle.kts` — convention plugin for library modules, written against the AGP 9 new DSL (`com.android.build.api.dsl.*`, no legacy `android.kotlinOptions`, no deprecated variant API): applies `com.android.library`, shared Android block with namespace supplied per module, compileSdk 36, minSdk 29, `kotlin.compilerOptions { jvmTarget = JVM_17 }`, JVM toolchain 17, `testOptions.unitTests.isReturnDefaultValues = false`, minimal lint
- [ ] T011 Create `build-logic/src/main/kotlin/neodm.android.application.gradle.kts` — convention plugin for `:app`: library config from T010 + applicationId `com.dreamsofts.neodm`, targetSdk 36, versionCode 1, versionName `0.1.0-alpha` (placeholder; versioning is owned by the release train, not this feature)
- [ ] T012 Create `build-logic/src/main/kotlin/neodm.compose.gradle.kts` — convention plugin for modules with Compose code: applies `org.jetbrains.kotlin.plugin.compose`, adds `compose-bom` platform + `compose` bundle, `activity-compose`, `lifecycle-runtime-compose`
- [ ] T013 Verify convention plugins compile: run `./gradlew :build-logic:build` (or equivalent) — MUST be green before any module lands; if the AGP 9 DSL is used the old way this is the first thing that breaks

**Checkpoint**: Foundation ready - user story implementation can now begin in parallel

---

## Phase 3: User Story 1 - A clean project that builds with one command (Priority: P1) 🎯 MVP

**Goal**: An empty Android app that builds with `./gradlew assembleDebug`, installs, and launches without crashing.

**Independent Test**: From a fresh checkout, `./gradlew assembleDebug` completes with zero errors and produces an installable APK; the APK installs and launches on an API 29 device/emulator (empty shell, no crash).

- [ ] T014 [US1] Create `app/build.gradle.kts` — applies the `neodm.android.application`, `neodm.compose` and Hilt plugins; declares Hilt (`hilt-android`, KSP `hilt-compiler`) and Compose dependencies from the catalog; declares NO feature-module project dependencies yet (they are added in T031 once the modules exist)
- [ ] T015 [P] [US1] Create `app/src/main/AndroidManifest.xml` — `android:name=".NeoDMApplication"`, `MainActivity` as launcher activity (exported), `android:allowBackup="false"`, `android:dataExtractionRules="@xml/backup_rules"` (API 31+) and `android:fullBackupContent="@xml/backup_rules"`, `android:networkSecurityConfig="@xml/network_security_config"`; no permissions, no services, no other activities
- [ ] T016 [P] [US1] Create `app/src/main/java/com/dreamsofts/neodm/NeoDMApplication.kt` — `class NeoDMApplication : Application()` annotated `@HiltAndroidApp`, empty body; no modules, no bindings (nothing to bind yet)
- [ ] T017 [P] [US1] Create `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt` — `ComponentActivity` annotated `@AndroidEntryPoint` with an empty `setContent { }` (the NeoDM theme is wired in T044 once `Theme.kt` exists; do NOT reference `NeoDMTheme` here yet or the US1 build breaks)
- [ ] T018 [P] [US1] Create `app/src/main/res/xml/network_security_config.xml` — `<base-config cleartextTrafficPermitted="true">` (FR-007: a download manager must accept `http://` links); no per-domain overrides
- [ ] T019 [P] [US1] Create `app/src/main/res/xml/backup_rules.xml` — `<full-backup-content>` excluding database and datastore/shared-preferences paths (Room DB + secret references must never reach cloud backup)
- [ ] T020 [US1] Add `include(":app")` to `settings.gradle.kts` (the first app-module include; the other 9 are added in T031)
- [ ] T021 [US1] Verify the first green build: run `./gradlew assembleDebug` — MUST complete with zero errors; install the APK on an API 29 device/emulator and confirm it launches without crashing (empty shell)

**Checkpoint**: At this point, User Story 1 should be fully functional and testable independently

---

## Phase 4: User Story 2 - The module map exists as real modules (Priority: P1)

**Goal**: All ten modules from `docs/architecture.md` §1 exist as real, separate, building Gradle modules with only their assigned responsibility.

**Independent Test**: List the project modules — all ten exist, each builds on its own; the README documents the same map; `:feature-torrent` builds while empty.

Each module task below creates: `build.gradle.kts` (convention plugin + declared dependencies from the plan's module table), `src/main/AndroidManifest.xml` (library manifest, package only), one placeholder source file under `src/main/java/<package>/`, and one unit test under `src/test/java/<package>/` that asserts something true and non-trivial about its module (no `assertTrue(true)` tests).

- [ ] T022 [P] [US2] Create `:core-runtime` module — `core-runtime/build.gradle.kts` (library plugin, no project dependencies, `coroutines-core`); `core-runtime/src/main/AndroidManifest.xml`; `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/RuntimeModule.kt` (placeholder; DeviceProfile/HealthBus/Supervisor/Doctor arrive in Phase 1.6); `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/RuntimeModuleTest.kt` (≥1 passing test)
- [ ] T023 [P] [US2] Create `:core-data` module — `core-data/build.gradle.kts` (library plugin, depends on `:core-runtime`, `room-runtime`, `datastore-preferences`); `core-data/src/main/AndroidManifest.xml`; `core-data/src/main/java/com/dreamsofts/neodm/data/DataModule.kt` (placeholder; Room arrives in Phase 1.2); `core-data/src/test/java/com/dreamsofts/neodm/data/DataModuleTest.kt` (≥1 passing test)
- [ ] T024 [P] [US2] Create `:core-network` module — `core-network/build.gradle.kts` (library plugin, depends on `:core-runtime`, `okhttp-bom` platform + `okhttp`); `core-network/src/main/AndroidManifest.xml`; `core-network/src/main/java/com/dreamsofts/neodm/network/NetworkModule.kt` (placeholder; probe/client arrive in Phase 1.1); `core-network/src/test/java/com/dreamsofts/neodm/network/NetworkModuleTest.kt` (≥1 passing test)
- [ ] T025 [P] [US2] Create `:core-engine` module — `core-engine/build.gradle.kts` (library plugin, depends on `:core-data`, `:core-network`, `:core-runtime`, `coroutines-core`); `core-engine/src/main/AndroidManifest.xml`; `core-engine/src/main/java/com/dreamsofts/neodm/engine/Engine.kt` (empty placeholder object/class; the real `DownloadEngine` interface arrives in Phase 1); `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineTest.kt` (≥1 passing test)
- [ ] T026 [P] [US2] Create `:feature-downloads` module — `feature-downloads/build.gradle.kts` (library + compose plugins, depends on `:core-engine`, `:core-data`, `:core-runtime`, Compose BOM + `activity-compose`); `feature-downloads/src/main/AndroidManifest.xml`; `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/DownloadsFeature.kt` (package marker placeholder — NO screen file; screens arrive in Phase 3); `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadsFeatureTest.kt` (≥1 passing test)
- [ ] T027 [P] [US2] Create `:feature-browser` module — `feature-browser/build.gradle.kts` (library + compose plugins, depends on `:core-engine`, `:core-network`, `:core-runtime`, Compose BOM + `activity-compose`); `feature-browser/src/main/AndroidManifest.xml`; `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BrowserFeature.kt` (package marker placeholder — NO screen file); `feature-browser/src/test/java/com/dreamsofts/neodm/browser/BrowserFeatureTest.kt` (≥1 passing test)
- [ ] T028 [P] [US2] Create `:feature-extractor` module — `feature-extractor/build.gradle.kts` (library plugin, depends on `:core-engine`, `:core-network`, `:core-runtime`, `coroutines-core`); `feature-extractor/src/main/AndroidManifest.xml`; `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/ExtractorFeature.kt` (package marker placeholder); `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorFeatureTest.kt` (≥1 passing test)
- [ ] T029 [P] [US2] Create `:feature-torrent` module as an empty placeholder — `feature-torrent/build.gradle.kts` (library plugin, NO project dependencies, NO declared libraries) + `feature-torrent/src/main/AndroidManifest.xml` only, NO source file; `feature-torrent/src/test/java/com/dreamsofts/neodm/torrent/TorrentPlaceholderTest.kt` asserting the module ships empty (no production classes under `com.dreamsofts.neodm.torrent` — package scan, or the module's BuildConfig namespace if a scan is impractical in the unit-test classpath; document the approach in the test)
- [ ] T030 [P] [US2] Create `:automation` module — `automation/build.gradle.kts` (library plugin, depends on `:core-engine`, `:core-data`, `:core-runtime`, `coroutines-core`); `automation/src/main/AndroidManifest.xml`; `automation/src/main/java/com/dreamsofts/neodm/automation/AutomationModule.kt` (placeholder; tool layer arrives in Phase 7); `automation/src/test/java/com/dreamsofts/neodm/automation/AutomationModuleTest.kt` (≥1 passing test)
- [ ] T031 [US2] Wire the modules in: add `include(":core-engine", ":core-data", ":core-network", ":core-runtime", ":feature-downloads", ":feature-browser", ":feature-extractor", ":feature-torrent", ":automation")` to `settings.gradle.kts`, and add the feature-module project dependencies (`:feature-downloads`, `:feature-browser`, `:feature-extractor`, `:feature-torrent`, `:automation`) plus `:core-runtime` to `app/build.gradle.kts` (depends on T022–T030; settings evaluation fails if an included module directory does not exist)
- [ ] T032 [US2] Verify all ten modules build together: run `./gradlew assembleDebug` (zero errors) and `./gradlew testDebugUnitTest` (all passing, ≥1 test per module created so far)
- [ ] T033 [P] [US2] Create `README.md` at the project root documenting the module map — all ten modules with each module's responsibility, matching `docs/architecture.md` §1 (FR-012)

**Checkpoint**: At this point, User Stories 1 AND 2 should both work independently

---

## Phase 5: User Story 3 - Module boundaries are enforced, not just documented (Priority: P2)

**Goal**: Architecture tests fail the build on any forbidden dependency (UI imports in engine modules, feature-to-feature dependencies, upward dependencies).

**Independent Test**: Introduce a forbidden dependency and confirm the architecture check fails; remove it and confirm it passes.

- [ ] T034 [US3] Add architecture-test dependencies to `app/build.gradle.kts` — `testImplementation` on `archunit-junit4` from the catalog, plus `testImplementation` dependencies on every module (`:core-engine`, `:core-data`, `:core-network`, `:core-runtime`, `:feature-downloads`, `:feature-browser`, `:feature-extractor`, `:feature-torrent`, `:automation`) so ArchUnit can import their classes
- [ ] T035 [US3] Create `app/src/test/java/com/dreamsofts/neodm/ArchitectureTest.kt` — ArchUnit rules enforcing plan.md contract C-1: (a) no class in `com.dreamsofts.neodm.engine`, `.data`, `.network`, `.runtime` depends on `androidx.compose.*` or `android.view.*` (FR-005); (b) no feature package depends on another feature package (FR-004); (c) no core package depends on a feature package; (d) no module depends on `:app`; (e) dependency arrows point only downward along the allowed edges in C-1
- [ ] T036 [US3] Negative verification: temporarily add a forbidden import (e.g. an `androidx.compose.*` import in the `:core-engine` placeholder), run the architecture tests and confirm they FAIL, revert the import, run again and confirm they PASS; record the fail-then-pass evidence
- [ ] T037 [US3] Verify: run `./gradlew :app:testDebugUnitTest` — all tests pass including the architecture tests

**Checkpoint**: At this point, User Stories 1, 2 AND 3 should all work independently

---

## Phase 6: User Story 4 - The NeoDM theme shell shows the real design tokens (Priority: P2)

**Goal**: A Compose theme shell in `:app` that implements `design-tokens.md` exactly — colors, typography, shapes, fonts — so no screen is ever built with invented styling.

**Independent Test**: Read the theme definition against `design-tokens.md` — every color, type size and radius matches; the bundled fonts render in a preview.

- [ ] T038 [US4] Confirm the Geist TTF filenames in the `vercel/geist-font` release asset (plan open point 1 / research.md Decision 13) and download the static TTFs into `app/src/main/res/font/` — Geist Regular 400, Medium 500, SemiBold 600, Bold 700, ExtraBold 800; Geist Mono Medium 500, SemiBold 600, Bold 700; if the release asset has no TTFs, fall back to the repo's `fonts/` directory and record which source was used
- [ ] T039 [P] [US4] Create `app/src/main/assets/fonts/OFL-Geist.txt` — the SIL OFL 1.1 license text from the `vercel/geist-font` repo, shipped in the APK beside the fonts (FR-011) — moved from res/font/ because AAPT rejects non-font files there
- [ ] T040 [P] [US4] Create `app/src/main/java/com/dreamsofts/neodm/ui/theme/Color.kt` — `NeoDM LightColorScheme` / `DarkColorScheme` from the exact tokens: light bg `#F5F1EA`, card `#FFFDF8`, ink `#15110F`, mute `#7C7468`, line `#E4DDD0`, pri `#F2501B`, pri-tint `#FCE4DA`, ok `#1E8E5A`, tone `#F8E3DA`, tone2 `#F1CDBF`; dark bg `#12100E`, card `#1D1915`, ink `#F5F1EA`, mute `#A0978A`, line `#322C25`, pri-tint `#3E2217`, tone `#2B1E19`, tone2 `#43291F`, panel `#2A241E`; slot mapping (`primary` = pri, `background` = bg, `surface` = card, `onBackground`/`onSurface` = ink, `surfaceVariant` = tone, `outline` = line, `tertiary` = ok) is the Implement team's call per plan open point 5 — values are fixed, only slot assignment is free
- [ ] T041 [US4] Create `app/src/main/java/com/dreamsofts/neodm/ui/theme/Type.kt` — `Geist` FontFamily (Regular 400, Medium 500, SemiBold 600, Bold 700, ExtraBold 800) and `GeistMono` FontFamily (Medium 500, SemiBold 600, Bold 700) from the `res/font/` files (depends on T038), plus the type scale: displayLarge 32sp/700/−1.2 (h1), headlineMedium 25sp/500/−0.8, bodyLarge 14.5sp, bodyMedium 13.5sp, labelMedium 12.5sp, and mono styles (46sp/700/−3 for the speed readout, 11.5sp/500 for meta rows) as named `TextStyle`s
- [ ] T042 [P] [US4] Create `app/src/main/java/com/dreamsofts/neodm/ui/theme/Shape.kt` — Shapes: extraLarge 28dp (cards), large 22dp (tab cards), medium 16dp (buttons), small 13dp (ext badge); note in the file that the 31dp search pill is a component-level radius, not a Shapes slot
- [ ] T043 [US4] Create `app/src/main/java/com/dreamsofts/neodm/ui/theme/Theme.kt` — `NeoDMTheme(darkTheme = isSystemInDarkTheme(), content)` picking the light/dark scheme and applying `MaterialTheme(colorScheme, typography, shapes)`; system Auto by default (Light/Dark override comes with Settings in Phase 3) (depends on T040–T042)
- [ ] T044 [US4] Wire the theme at the root: update `MainActivity.kt` (`app/src/main/java/com/dreamsofts/neodm/MainActivity.kt`) so `setContent` calls `NeoDMTheme { }` (depends on T043)
- [ ] T045 [US4] Create `app/src/test/java/com/dreamsofts/neodm/ui/theme/ThemeTest.kt` — asserts every theme color value against the hex values in `design-tokens.md` and asserts the Geist / Geist Mono font resources and the OFL license file are present in the project
- [ ] T046 [US4] Verify: run `./gradlew :app:testDebugUnitTest` (theme test passes) and `./gradlew assembleDebug` (zero errors)

**Checkpoint**: At this point, User Stories 1–4 should all work independently

---

## Phase 7: User Story 5 - Every module proves itself with a test (Priority: P2)

**Goal**: The full unit-test suite passes with at least one passing test per module, and CI runs build + tests + architecture tests on every push.

**Independent Test**: Run the unit tests — every module reports at least one passing test; push a change and CI reports the build + test + architecture result.

- [ ] T047 [US5] Verify test coverage across modules: run `./gradlew testDebugUnitTest` and confirm every module reports ≥1 passing test (≥10 tests total); record the per-module test counts as evidence
- [ ] T048 [P] [US5] Create `.github/workflows/ci.yml` — GitHub Actions workflow on every push: `setup-java` (Temurin 17) → `setup-android` (or sdkmanager) → `./gradlew assembleDebug testDebugUnitTest` (use `actions/setup-java@v4` and `android-actions/setup-android@v3` or the maintained equivalent at implementation time; CI host is assumed GitHub per research.md Decision 12 — if the owner hosts elsewhere, swap this file for that host's equivalent with the same three commands; the first real CI run is recorded once the remote repo exists)
- [ ] T049 [US5] Resolve the plan's open points and record the outcomes: run `./gradlew buildEnvironment` to confirm AGP 9.5.3's bundled KGP version (record it — the `buildscript` pin in T002 covers either outcome), and verify `org.gradle.configuration-cache=true` survives the Hilt/KSP build — if configuration-cache errors occur, disable it in `gradle.properties` and record that it was disabled and why
- [ ] T050 [US5] Hilt trio fallback (CONDITIONAL — only if the build fails): if Hilt 2.60.1 + KSP 2.3.12 + Kotlin 2.4.21 fail to compile together, fall back to Hilt 2.57.2 in `gradle/libs.versions.toml` (runtime, compiler and Gradle plugin — all three, same version) and record the outcome; do NOT downgrade Kotlin (research.md Decision 4)
- [ ] T051 [US5] Final verification (spec SC-001..SC-006): from a fresh checkout run `./gradlew assembleDebug` (zero errors), install the APK on an API 29 device/emulator (launches, empty shell, no crash), run `./gradlew testDebugUnitTest` (≥10 passing, ≥1 per module) and confirm the architecture tests pass; record the evidence (build log excerpt + per-module test counts) in `specs/001-project-scaffolding/`
- [ ] T052 [US5] Verify the applicationId (FR-016): add a unit test in `app/src/test/java/com/dreamsofts/neodm/` asserting `BuildConfig.APPLICATION_ID` equals `com.dreamsofts.neodm`; enable `buildFeatures.buildConfig` in the application convention plugin if AGP 9.5.3 does not generate `BuildConfig` for `:app` by default; run `./gradlew :app:testDebugUnitTest` — the test MUST pass
- [ ] T053 [US5] Add an automated module-set check (FR-017): add a CI step (or Gradle verification task — Implement team's call) asserting `settings.gradle.kts` includes exactly the ten modules from FR-002 and `README.md` lists the same ten; the check MUST fail if a module is added without updating the README; record the mechanism in the README
- [ ] T054 [US5] Close the FR-017 architecture-test clause (Analyze gate round 2, non-blocking note — no dedicated task existed): the automated module-set check (T053 / `ModuleSetTest`) MUST also prove the architecture test covers every module — add an assertion that every feature package present on `:app`'s test classpath appears in `ArchitectureTest.featurePackages` (or derive that list from the same source as `ModuleSetTest.expectedPackages`); the check MUST fail if a module exists that the ArchUnit rules do not cover; record the mechanism in the README alongside T053's

**Checkpoint**: All user stories should now be independently functional

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: No dependencies - can start immediately
- **Foundational (Phase 2)**: Depends on Setup completion - BLOCKS all user stories
- **User Stories (Phase 3+)**: All depend on Foundational phase completion
  - User stories can then proceed in parallel (if staffed)
  - Or sequentially in priority order (P1 → P2 → P3)
- **Polish (Phase 7 / US5)**: Depends on all desired user stories being complete

### User Story Dependencies

- **User Story 1 (P1)**: Can start after Foundational (Phase 2) - No dependencies on other stories
- **User Story 2 (P1)**: Can start after Foundational (Phase 2) - Builds on US1's `:app` skeleton (T031 wires `:app` to the new modules); independently testable via `./gradlew assembleDebug`
- **User Story 3 (P2)**: Can start after User Story 2 - Needs all ten modules present to test the dependency rules
- **User Story 4 (P2)**: Can start after User Story 1 - Needs only `:app`; can run in parallel with User Story 2 (different files: `app/src/main/java/com/dreamsofts/neodm/ui/theme/` vs the other module directories)
- **User Story 5 (P2)**: Can start after User Stories 1–4 - Verifies the whole scaffold

### Dependency order (one line)

T001–T007 (root) → T008–T013 (build-logic) → T014–T021 (US1 :app skeleton, first green build) → T022–T033 (US2 modules, in parallel [P] where marked) → T034–T037 (US3 architecture tests) → T038–T046 (US4 theme shell; may run in parallel with US2 after US1) → T047–T054 (US5 tests + CI + final verification, incl. FR-016 applicationId check T052, FR-017 module-set check T053, and FR-017 architecture-test coverage T054).

### Within Each User Story

- Tests (where requested) are written alongside the code they prove (module placeholder + its unit test in the same task); the architecture negative test (T036) is written to FAIL before the revert
- Modules before wiring (T022–T030 before T031)
- Core implementation before integration (T031 wiring before T032 verification)
- Story complete before moving to next priority

### Parallel Opportunities

- All Setup tasks marked [P] can run in parallel (T002–T006)
- Foundational tasks T008–T012 are sequential by file dependency (each plugin file is independent — T010, T011, T012 may be written in parallel once T008–T009 exist)
- Module creation tasks T022–T030 marked [P] can run in parallel (different directories, no dependencies)
- T033 (README) can run in parallel with T022–T030
- US4 (T038–T046) can run in parallel with US2 (T022–T033) after US1 completes
- T048 (CI workflow) can run in parallel with T047

---

## Parallel Example: User Story 2

```bash
# Launch all module creation tasks for User Story 2 together:
Task: "Create :core-runtime module - core-runtime/build.gradle.kts + manifest + RuntimeModule.kt + test"
Task: "Create :core-data module - core-data/build.gradle.kts + manifest + DataModule.kt + test"
Task: "Create :core-network module - core-network/build.gradle.kts + manifest + NetworkModule.kt + test"
Task: "Create :core-engine module - core-engine/build.gradle.kts + manifest + Engine.kt + test"
Task: "Create :feature-downloads module - feature-downloads/build.gradle.kts + manifest + DownloadsFeature.kt + test"
Task: "Create :feature-browser module - feature-browser/build.gradle.kts + manifest + BrowserFeature.kt + test"
Task: "Create :feature-extractor module - feature-extractor/build.gradle.kts + manifest + ExtractorFeature.kt + test"
Task: "Create :feature-torrent module - feature-torrent/build.gradle.kts + manifest only + placeholder test"
Task: "Create :automation module - automation/build.gradle.kts + manifest + AutomationModule.kt + test"
# Then, only after ALL of the above exist:
Task: "Wire the modules in - settings.gradle.kts includes + app/build.gradle.kts dependencies"
```

---

## Implementation Strategy

### MVP First (User Story 1 Only)

1. Complete Phase 1: Setup
2. Complete Phase 2: Foundational (CRITICAL - blocks all stories)
3. Complete Phase 3: User Story 1
4. **STOP and VALIDATE**: Test User Story 1 independently (`./gradlew assembleDebug`, install + launch on API 29)
5. Deploy/demo if ready (an empty shell — the proof is the green build, not a screen)

### Incremental Delivery

1. Complete Setup + Foundational → Foundation ready
2. Add User Story 1 → Test independently → MVP: a building, launching empty app
3. Add User Story 2 → Test independently → all ten modules exist and build
4. Add User Story 3 → Test independently → boundaries enforced by failing checks
5. Add User Story 4 → Test independently → the real NeoDM look is in the theme
6. Add User Story 5 → Test independently → every module tested, CI running
7. Each story adds value without breaking previous stories

### Parallel Team Strategy

With multiple developers:

1. Team completes Setup + Foundational together
2. Once Foundational is done:
   - Developer A: User Story 1 (:app skeleton)
   - Developer B: User Story 2 (modules) — after US1's settings include exists
   - Developer C: User Story 4 (theme shell) — after US1, in parallel with B
3. Developer A or B: User Story 3 (architecture tests) once US2 lands
4. Whole team: User Story 5 (verification + CI)

---

## Notes

- [P] tasks = different files, no dependencies
- [Story] label maps task to specific user story for traceability
- Each user story should be independently completable and testable
- Verify tests fail before implementing (T036 negative verification)
- Commit after each task or logical group
- Stop at any checkpoint to validate story independently
- Avoid: vague tasks, same file conflicts, cross-story dependencies that break independence
- No version literal outside `gradle/libs.versions.toml` (except the Gradle wrapper version in `gradle-wrapper.properties` and the KGP buildscript pin in the root `build.gradle.kts`) — plan.md contract C-3
- `kapt` is forbidden — KSP only; no `kotlin-android` plugin — AGP 9 built-in Kotlin only
- Exactly ten modules (FR-002); no `:core-ui` module — the theme lives in `:app` (plan.md §Theme shell)
- The plan's open points are covered as tasks, not assumptions: Geist filenames (T038), bundled KGP version (T049), configuration-cache survival (T049), CI host (T048), ColorScheme slot mapping (T040)
- Out of scope (do not build in this feature): engine logic, Room, screens, services, network code, `:core-runtime` behavior, torrent code, MCP/remote, harness (Phase 0.4), Play Console (Phase 0.5), Android 17 / targetSdk 37

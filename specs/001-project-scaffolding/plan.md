# Implementation Plan: Project Scaffolding

**Branch**: `001-project-scaffolding` | **Date**: 2026-11-26 | **Spec**: [spec.md](spec.md) | **Research**: [research.md](research.md)

**Input**: Feature specification from `specs/001-project-scaffolding/spec.md`
(Phase 0.3 — project scaffolding + module structure; applicationId
`com.dreamsofts.neodm` fixed by the owner, FR-016).

## Summary

Build an empty, clean-building Android project with Gradle + version catalog:
ten flat top-level modules per the architecture's module map, Hilt DI wired
but empty, a Compose theme shell implementing the NeoDM design tokens exactly,
platform baseline minSdk 29 / targetSdk 36 / compileSdk 36, cleartext HTTP
allowed, backups disabled with rules, one unit test per module, ArchUnit
architecture tests enforcing the module boundaries, and a GitHub Actions CI
running build + tests on every push. No engine logic, no database, no screens,
no services — scaffold only. Toolchain: Gradle 9.9.2, AGP 9.5.3 (built-in
Kotlin — no `kotlin-android` plugin), Kotlin 2.4.21, KSP 2.3.12, Compose BOM
2026.04.01. All versions verified 2026-11-26; see research.md (BOM re-pinned
by the Repair Team, 2026-11-26 — see Repair log).

## Technical Context

**Language/Version**: Kotlin 2.4.21, JVM toolchain 17, Gradle 9.9.2

**Primary Dependencies**: AGP 9.5.3 · Compose BOM 2026.04.01 (Compose 1.11.0;
Material 3 as pinned by the BOM) · Hilt 2.60.1 · Room 2.8.5 · DataStore 1.3.0 · OkHttp BOM
5.4.0 · kotlinx-coroutines 1.11.0 · Navigation 2.10.2 · ArchUnit 1.5.1
(test) · JUnit 4.13.2 (test). Full catalog in §Project Structure.

**Storage**: N/A in this feature — no database, no DataStore instance, no
files are created. (Backup rules are configuration only.)

**Testing**: JVM unit tests (`testDebugUnitTest`) in every module + ArchUnit
rules in `:app`'s unit tests + CI. No instrumented tests in this feature.

**Target Platform**: Android only. minSdk 29 (Android 10), targetSdk 36
(Android 16), compileSdk 36. App must install and launch on API 29.

**Project Type**: Android multi-module app (10 modules), Gradle + version
catalog + convention plugins.

**Performance Goals**: N/A for the scaffold (no runtime behavior). Build
must complete on the build machine (4 CPU / ~7 GB RAM) without OOM:
Gradle daemon with `-Xmx4g` max, parallel builds on, configuration cache on
(verify; disable if it breaks the build and record it).

**Constraints**: AGP 9 new DSL only (no legacy `android.kotlinOptions`,
no deprecated variant API). No `kotlin-android` plugin (built-in Kotlin).
kapt is forbidden — KSP only. Exactly ten modules (FR-002); no `:core-ui`
module — the theme lives in `:app` (see §Architecture). No GPL dependency;
Geist fonts ship with their OFL license file.

**Scale/Scope**: 10 modules, ~40 new files, zero features. One command
(`./gradlew assembleDebug`) proves the whole thing.

## Constitution Check

*GATE: passed before research; re-checked after design — no violations.*

| Principle | Check |
|---|---|
| I. Android-only, native Kotlin | Android-only stack; official Navigation; Material 3 via BOM; no Cupertino, no KMP. PASS. |
| II. Clean-room, 100% own code | No Mister code; no YouTube/NewPipe/yt-dlp; every dependency is Apache-2.0 / OFL (Geist) — license-checked in research.md. PASS. |
| III. Research first, never guess | All versions verified against official sources 2026-11-26; unverified items are listed as open points, not assumed. PASS. |
| IV. Preview design is the law | Theme shell implements design-tokens.md exactly (see §Theme shell); no invented styling. PASS. |
| V. Modular architecture | Ten modules, downward-only dependencies, enforced by ArchUnit tests (FR-004/FR-005). PASS. |
| VI. Engine truth | N/A — no engine code in this feature; nothing to misreport. PASS. |
| VII. Low-end first | N/A — no runtime behavior; the scaffold adds no weight (no ffmpeg/yt-dlp, no extra processes). PASS. |
| VIII. Self-heal from day one | N/A — `:core-runtime` is a shell only; behavior arrives in Phase 1.6. PASS. |
| IX. Privacy and Play compliance | `allowBackup=false` + backup rules; cleartext config is explicit (not a leak); no secrets exist yet. PASS. |
| X. Verify before delivery | Acceptance is evidence-based: clean build + 10 passing module tests + passing architecture tests + CI run. PASS. |

No complexity-tracking entries: no constitutional violation needs justifying.

## Project Structure

### Documentation (this feature)

```text
specs/001-project-scaffolding/
├── plan.md              # This file
├── research.md          # Phase 0 output — versions, decisions, alternatives
├── spec.md              # Feature specification
└── checklists/
    └── requirements.md  # Spec Team's validation checklist
```

Note: no separate `data-model.md` (this feature has **no data entities** —
no Room tables, no settings keys, no state), no `contracts/` directory (the
only contracts are the module-boundary rules, documented in §Contracts
below), and no separate `quickstart.md` (validation is the §Verification
checklist at the end of this plan — the feature's entire proof is its build
and tests).

### Source Code (repository root — the Android project)

All paths relative to `~/workspace/project-neo/` (the project root; the
Android project lives at the root, not in a subfolder).

```text
project-neo/
├── settings.gradle.kts          # includes build-logic + 10 modules
├── build.gradle.kts             # root: plugin aliases (apply false) + KGP buildscript pin
├── gradle.properties            # AndroidX, R class, Gradle perf flags
├── gradle/
│   ├── libs.versions.toml       # THE version catalog — every version pinned
│   └── wrapper/
│       └── gradle-wrapper.properties   # Gradle 9.9.2 + sha256
├── gradlew / gradlew.bat        # wrapper scripts
├── .gitignore
├── README.md                    # module map with responsibilities
├── .github/workflows/ci.yml     # CI: assembleDebug + testDebugUnitTest on push
├── build-logic/
│   ├── settings.gradle.kts      # (included build: no extra plugins)
│   ├── build.gradle.kts         # kotlin-dsl plugin
│   └── src/main/kotlin/
│       ├── neodm.android.application.gradle.kts
│       ├── neodm.android.library.gradle.kts
│       └── neodm.compose.gradle.kts
├── app/                         # :app — glue only
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml  # applicationId, allowBackup=false, configs
│       ├── java/com/dreamsofts/neodm/
│       │   ├── NeoDMApplication.kt        # @HiltAndroidApp, empty
│       │   ├── MainActivity.kt            # ComponentActivity, empty content
│       │   └── ui/theme/
│       │       ├── Color.kt               # light + dark palettes (exact tokens)
│       │       ├── Type.kt                # Geist / Geist Mono FontFamily + scale
│       │       ├── Shape.kt               # radii (28/31/22/16/13dp)
│       │       └── Theme.kt               # NeoDMTheme (system Auto; light/dark)
│       └── res/
│           ├── font/                      # Geist + Geist Mono TTFs (static weights)
│           ├── assets/fonts/OFL-Geist.txt # SIL OFL 1.1 license (ships in APK; AAPT rejects .txt in res/font/)
│           ├── xml/network_security_config.xml   # cleartext permitted
│           └── xml/backup_rules.xml              # DB/secrets excluded
├── core-engine/ core-data/ core-network/ core-runtime/
├── feature-downloads/ feature-browser/ feature-extractor/
├── feature-torrent/ automation/
│   └── each: build.gradle.kts + src/main/java/<package>/ + src/test/java/<package>/
└── (each module: one placeholder .kt file + one unit test)
```

**Structure Decision**: ten **flat top-level** Gradle modules (confirmed from
the spec's Assumption — the architecture diagram is a dependency diagram, not
Gradle nesting). `build-logic` is an included build for convention plugins,
not an eleventh feature module.

### Module table (exact names, packages, dependencies)

| Module | Package | Gradle plugin | Depends on | Declares (shell only) |
|---|---|---|---|---|
| `:app` | `com.dreamsofts.neodm` | application + hilt + compose | all feature modules + `:core-runtime` (for future wiring) | Hilt app, theme, activity, configs |
| `:core-engine` | `com.dreamsofts.neodm.engine` | library | `:core-data`, `:core-network`, `:core-runtime` | kotlinx-coroutines-core |
| `:core-data` | `com.dreamsofts.neodm.data` | library | `:core-runtime` | room-runtime, datastore-preferences |
| `:core-network` | `com.dreamsofts.neodm.network` | library | `:core-runtime` | okhttp-bom + okhttp |
| `:core-runtime` | `com.dreamsofts.neodm.runtime` | library | — (none) | kotlinx-coroutines-core |
| `:feature-downloads` | `com.dreamsofts.neodm.downloads` | library + compose | `:core-engine`, `:core-data`, `:core-runtime` | compose BOM, activity-compose |
| `:feature-browser` | `com.dreamsofts.neodm.browser` | library + compose | `:core-engine`, `:core-network`, `:core-runtime` | compose BOM, activity-compose |
| `:feature-extractor` | `com.dreamsofts.neodm.extractor` | library | `:core-engine`, `:core-network`, `:core-runtime` | kotlinx-coroutines-core |
| `:feature-torrent` | `com.dreamsofts.neodm.torrent` | library | — (none) | nothing (empty placeholder) |
| `:automation` | `com.dreamsofts.neodm.automation` | library | `:core-engine`, `:core-data`, `:core-runtime` | kotlinx-coroutines-core |

Notes:
- `:core-runtime` is a leaf: every module may depend on it, it depends on
  nothing (health/device signals must never pull a feature in).
- `:feature-torrent` depends on nothing and contains no code — an empty
  placeholder that must still build (FR-002, User Story 2).
- Feature modules never depend on each other and never on `:app`.

### Version catalog (gradle/libs.versions.toml — complete)

```toml
[versions]
gradle = "9.9.2"            # wrapper version (not a catalog entry; in wrapper properties)
agp = "9.5.3"
kotlin = "2.4.21"
ksp = "2.3.12"
composeBom = "2026.04.01"
hilt = "2.60.1"
room = "2.8.5"
datastore = "1.3.0"
okhttp = "5.4.0"
coroutines = "1.11.0"
navigation = "2.10.2"
activity = "1.13.0"
lifecycle = "2.10.0"
archunit = "1.5.1"
junit = "4.13.2"

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
android-library = { id = "com.android.library", version.ref = "agp" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
hilt = { id = "com.google.dagger.hilt.android", version.ref = "hilt" }

[libraries]
# Compose (versions come from the BOM; no version.ref on BOM-managed artifacts)
compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
compose-ui = { group = "androidx.compose.ui", name = "ui" }
compose-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
compose-material3 = { group = "androidx.compose.material3", name = "material3" }
compose-ui-test-junit4 = { group = "androidx.compose.ui", name = "ui-test-junit4" }
compose-ui-tooling = { group = "androidx.compose.ui", name = "ui-tooling" }
activity-compose = { group = "androidx.activity", name = "activity-compose", version.ref = "activity" }
lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version.ref = "lifecycle" }
navigation-compose = { group = "androidx.navigation", name = "navigation-compose", version.ref = "navigation" }
# Hilt
hilt-android = { group = "com.google.dagger", name = "hilt-android", version.ref = "hilt" }
hilt-compiler = { group = "com.google.dagger", name = "hilt-android-compiler", version.ref = "hilt" }
# Room + DataStore
room-runtime = { group = "androidx.room", name = "room-runtime", version.ref = "room" }
room-compiler = { group = "androidx.room", name = "room-compiler", version.ref = "room" }
datastore-preferences = { group = "androidx.datastore", name = "datastore-preferences", version.ref = "datastore" }
# Network
okhttp-bom = { group = "com.squareup.okhttp3", name = "okhttp-bom", version.ref = "okhttp" }
okhttp = { group = "com.squareup.okhttp3", name = "okhttp" }
# Coroutines
coroutines-core = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-core", version.ref = "coroutines" }
coroutines-android = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-android", version.ref = "coroutines" }
coroutines-test = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-test", version.ref = "coroutines" }
# Tests
junit = { group = "junit", name = "junit", version.ref = "junit" }
archunit-junit4 = { group = "com.tngtech.archunit", name = "archunit-junit4", version.ref = "archunit" }

[bundles]
compose = ["compose-ui", "compose-ui-tooling-preview", "compose-material3"]
```

Root `build.gradle.kts` also declares the KGP pin (see Decision 1 in
research.md): a `buildscript` block with
`classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")`. No module
applies `kotlin-android`.

## Architecture

### Build system shape

- **Settings**: `settings.gradle.kts` includes `build-logic` as an included
  build, then the ten modules. `pluginManagement` + `dependencyResolutionManagement`
  point at the version catalog (`gradle/libs.versions.toml`) and Google /
  Maven Central (+ Gradle Plugin Portal for plugins).
- **Convention plugins** (`build-logic/src/main/kotlin/`):
  - `neodm.android.library`: `com.android.library` + shared Android block
    (namespace supplied per module, compileSdk 36, minSdk 29,
    `kotlin.compilerOptions { jvmTarget = JVM_17 }`, JVM toolchain 17,
    `testOptions.unitTests.isReturnDefaultValues = false`, lint minimal).
  - `neodm.android.application`: library config + applicationId
    `com.dreamsofts.neodm`, targetSdk 36, versionCode 1 / versionName
    `0.1.0-alpha` (placeholder; versioning is owned by the release train,
    not this feature).
  - `neodm.compose`: applies the Compose compiler plugin
    (`org.jetbrains.kotlin.plugin.compose`), adds `compose-bom` platform +
    `compose` bundle, `activity-compose`, `lifecycle-runtime-compose`.
  - Written against **AGP 9.5's new DSL** (`com.android.build.api.dsl.*`);
    no legacy DSL, no deprecated variant API (research.md Decision 11).
- **Gradle properties**: `android.useAndroidX=true`,
  `android.nonTransitiveRClass=true`, `org.gradle.parallel=true`,
  `org.gradle.caching=true`, `org.gradle.configuration-cache=true`
  (verify — disable and record if it breaks the build),
  `org.gradle.jvmargs=-Xmx4g -XX:+UseParallelGC`.
- **Wrapper**: Gradle 9.9.2 distribution with the sha256 from gradle.org
  (research.md). The build runs only through the wrapper
  (`./gradlew`) — never a system Gradle.

### Theme shell (the one design decision that needed making)

**Decision**: the theme lives in **`:app`** (`ui/theme/`), not in a new
`:core-ui` module and not in a feature module.
- **Rationale**: FR-002 fixes exactly ten modules — an eleventh `:core-ui`
  module would violate the spec. Feature modules cannot host it either:
  `:feature-browser` would have to depend on `:feature-downloads` (or vice
  versa), which FR-004 forbids. `:app` is the only module every screen is
  rendered under, and Compose theming is ambient: `:app` applies
  `NeoDMTheme` at the root (`MainActivity.setContent`), and feature screens
  consume `MaterialTheme.colorScheme / typography / shapes` with no compile
  dependency on the theme definitions. This is the standard Compose pattern.
- **Rejected alternative**: an 11th `:core-ui` module — violates FR-002.
- **Rejected alternative**: duplicating tokens per feature module — violates
  constitution IV (single source of truth) and guarantees drift.

**Contents** (`app/src/main/java/com/dreamsofts/neodm/ui/theme/`):
- `Color.kt` — `NeoDM LightColorScheme` / `DarkColorScheme` built from the
  exact tokens: light bg `#F5F1EA`, card `#FFFDF8`, ink `#15110F`, mute
  `#7C7468`, line `#E4DDD0`, pri `#F2501B`, pri-tint `#FCE4DA`, ok
  `#1E8E5A`, tone `#F8E3DA`, tone2 `#F1CDBF`; dark bg `#12100E`, card
  `#1D1915`, ink `#F5F1EA`, mute `#A0978A`, line `#322C25`, pri-tint
  `#3E2217`, tone `#2B1E19`, tone2 `#43291F`, panel `#2A241E`.
  Mapping: `primary` = pri, `background` = bg, `surface` = card,
  `onBackground`/`onSurface` = ink, `surfaceVariant` = tone,
  `outline` = line, `tertiary` = ok. (Exact slot mapping is the Implement
  team's call; values must match the tokens file.)
- `Type.kt` — `Geist` FontFamily (Regular 400, Medium 500, SemiBold 600,
  Bold 700, ExtraBold 800) and `GeistMono` FontFamily (Medium 500, SemiBold
  600, Bold 700), plus the type scale: displayLarge 32sp/700/−1.2 (h1),
  headlineMedium 25sp/500/−0.8, bodyLarge 14.5sp, bodyMedium 13.5sp,
  labelMedium 12.5sp, and mono styles (46sp/700/−3 for the speed readout,
  11.5sp/500 for meta rows) as named `TextStyle`s in the theme file.
- `Shape.kt` — Shapes: extraLarge 28dp (cards), large 22dp (tab cards),
  medium 16dp (buttons), small 13dp (ext badge); the 31dp search pill is a
  component-level radius, not a Shapes slot — note it in the file.
- `Theme.kt` — `NeoDMTheme(darkTheme = isSystemInDarkTheme(), content)`:
  picks the light/dark scheme, applies `MaterialTheme(colorScheme,
  typography, shapes)`. System Auto by default (Light/Dark override comes
  with Settings in Phase 3).
- **Fonts**: static TTFs in `app/src/main/res/font/` — Geist Regular,
  Medium, SemiBold, Bold, ExtraBold; Geist Mono Medium, SemiBold, Bold —
  from `vercel/geist-font` releases, with `OFL-Geist.txt` (SIL OFL 1.1)
  in `app/src/main/assets/fonts/` beside them. (Exact release filenames to be confirmed at implementation;
  research.md Decision 13.)
- **Verification**: a unit test in `:app` asserts the theme's color values
  against the hex values in `design-tokens.md` (read the theme definition,
  compare constants) — this is the spec's User Story 4 independent test.

### Hilt foundation (wiring only)

- `NeoDMApplication : Application()` annotated `@HiltAndroidApp`; manifest
  `android:name=".NeoDMApplication"`. No modules, no bindings — there is
  nothing to bind yet. `MainActivity : ComponentActivity()` with
  `@AndroidEntryPoint` and an empty `setContent { NeoDMTheme { } }` (no
  screens). The build proving Hilt + KSP + Kotlin 2.4.21 compile together
  is the deliverable; research.md Decision 4 records the fallback
  (Hilt 2.57.2) if the trio fails.

### Config files

- `network_security_config.xml` (`app/src/main/res/xml/`):
  `<base-config cleartextTrafficPermitted="true">` — a download manager
  must accept `http://` links (spec FR-007). Referenced from the manifest
  (`android:networkSecurityConfig="@xml/network_security_config"`).
  No per-domain overrides in this feature.
- `backup_rules.xml`: `<full-backup-content>` excluding database and
  datastore/sharedpref paths (Room DB + secret references must never reach
  cloud backup). Manifest: `android:allowBackup="false"` plus
  `android:dataExtractionRules="@xml/backup_rules"` (API 31+) and
  `android:fullBackupContent="@xml/backup_rules"` (older APIs).
- Manifest also declares: `applicationId` is in the app build file, not the
  manifest; no permissions, no services, no activities beyond MainActivity
  (launcher, exported) in this feature.

### Module shells (what each module contains)

Every module gets: `build.gradle.kts` (convention plugin + its declared
dependencies from the module table), `src/main/AndroidManifest.xml`
(library manifest — package only), `src/main/java/<package>/` with one
placeholder file, and `src/test/java/<package>/` with one unit test.
Placeholder files (names are the Implement team's call; responsibilities
are fixed):
- `:core-engine` — `Engine.kt` (empty object/class placeholder; the real
  `DownloadEngine` interface arrives in Phase 1).
- `:core-data` — `DataModule.kt` (placeholder; Room arrives in Phase 1.2).
- `:core-network` — `NetworkModule.kt` (placeholder; probe/client arrive
  in Phase 1.1).
- `:core-runtime` — `RuntimeModule.kt` (placeholder; DeviceProfile/HealthBus/
  Supervisor/Doctor arrive in Phase 1.6).
- `:feature-downloads` / `:feature-browser` / `:feature-extractor` —
  placeholder `*Screen.kt` files are **not** created (no screens in this
  feature); instead a single placeholder (e.g. `DownloadsFeature.kt`) marks
  the module's package.
- `:feature-torrent` — no source file at all (empty placeholder; must still
  build).
- `:automation` — `AutomationModule.kt` (placeholder; tool layer arrives in
  Phase 7).
- `:app` — the real files listed above (Application, MainActivity, theme).
- Each unit test asserts something true and non-trivial about its module
  (e.g. a placeholder's existence/behavior or a token value) — no
  `assertTrue(true)` tests.

## Contracts

### C-1 — Module dependency contract (enforced by ArchUnit, FR-004/FR-005)

Allowed edges (only these; everything else fails the build):

```text
:app → :feature-*, :core-runtime
:feature-downloads → :core-engine, :core-data, :core-runtime
:feature-browser → :core-engine, :core-network, :core-runtime
:feature-extractor → :core-engine, :core-network, :core-runtime
:automation → :core-engine, :core-data, :core-runtime
:core-engine → :core-data, :core-network, :core-runtime
:core-data → :core-runtime
:core-network → :core-runtime
:core-runtime → (nothing)
:feature-torrent → (nothing)
```

Forbidden and tested: (a) any class in `com.dreamsofts.neodm.engine`,
`.data`, `.network`, `.runtime` referencing `androidx.compose.*` or
`android.view.*` (FR-005); (b) any feature package referencing another
feature package (FR-004); (c) any core package referencing a feature
package; (d) any module referencing `:app`.

### C-2 — Theme token contract

`design-tokens.md` is the source of truth. The theme files in `:app` must
reproduce its values exactly (colors, type sizes/weights/trackings, radii).
Any token change goes through `design-tokens.md` first, then the theme —
never the reverse. Verified by the `:app` theme unit test.

### C-3 — Version contract

No version literal outside `gradle/libs.versions.toml` (except the Gradle
wrapper version in `gradle-wrapper.properties` and the KGP buildscript pin
in the root `build.gradle.kts`, research.md Decision 1). A dependency added
without a catalog entry fails review. The KGP pin is the single sanctioned
exception: AGP 9's built-in Kotlin can only be version-pinned via that
`buildscript` classpath entry.

## Data Model

**N/A — this feature has no data model.** No Room entities, no DAOs, no
DataStore keys, no state machine, no persisted state of any kind. The first
data model arrives with Phase 1.2 (Room tables `downloads`/`segments`).
Nothing in this plan invents one.

## Risks

| Risk | Impact | Mitigation |
|---|---|---|
| Hilt 2.60.1 + KSP 2.3.12 + Kotlin 2.4.21 trio fails to compile (Hilt predates the Kotlin/KSP versions by 4 months) | Scaffold build fails; Hilt foundation blocked | Fall back to Hilt 2.57.2 and record the outcome; do not downgrade Kotlin (research.md Decision 4). |
| AGP 9 new DSL in convention plugins written the old way | `build-logic` fails to compile | Write against `com.android.build.api.dsl.*`; verify first — the convention plugin is built before any module (see §Implementation order). |
| Compose BOM 2026.08.00 (Compose 1.12.0) needs compileSdk 37, and BOM 2026.11.01 needs compileSdk 37.1 — neither SDK platform is installable | Deferred — not used; BOM 2026.04.01 pinned instead | Spike platform-37 availability + BOM 2026.08.00 adoption in Phase 1 before adopting (research.md Decision 2). |
| Geist TTF filenames in the release asset differ from expectations | Theme fonts missing at build time | Confirm filenames at download; fallback to the repo's `fonts/` directory (research.md Decision 13). |
| Configuration cache + KSP/Hilt interaction | Build fails with configuration-cache errors | Disable `org.gradle.configuration-cache` and record it; the build must stay green without it. |
| No remote repo / CI host yet | CI file exists but has never run | The workflow is written for GitHub Actions (assumed); owner creates the repo and confirms the host. Local `./gradlew` run is the proof until then. |
| Room 3 vs Room 2 | None now (no Room code) | Re-evaluate at Phase 1.2 (research.md Decision 5). |
| OkHttp CVE-2026-129482 (pinning bypass, unfixed) | None now (no client, no pinning) | Re-check for a fixed release at Phase 2 (research.md Decision 7). |

## Implementation Order (for the Tasks Team)

1. **Root build files first**: `settings.gradle.kts`, root `build.gradle.kts`
   (plugin aliases + KGP buildscript pin), `gradle.properties`,
   `gradle/libs.versions.toml`, wrapper (9.9.2 + sha256), `.gitignore`.
   Verify: `./gradlew help` evaluates with no modules yet.
2. **Convention plugins** (`build-logic/`): application, library, compose.
   Verify: plugins compile (`./gradlew :build-logic:build` or equivalent).
3. **`:app` skeleton**: manifest, `NeoDMApplication`, `MainActivity`,
   configs (network security, backup rules). First `./gradlew
   assembleDebug` — must be green before any other module lands.
4. **Theme shell**: fonts (download TTFs + OFL file) → `Color.kt` →
   `Type.kt` → `Shape.kt` → `Theme.kt` → `:app` theme unit test asserting
   token values.
5. **Core modules** (one at a time, build after each): `:core-runtime`,
   `:core-data`, `:core-network`, `:core-engine` — placeholder file + unit
   test each.
6. **Feature modules + `:automation` + `:feature-torrent`**: same pattern;
   `:feature-torrent` stays empty.
7. **Architecture tests** in `:app/src/test` (ArchUnit rules C-1) +
   negative verification: temporarily add a forbidden import, confirm the
   test fails, revert (spec User Story 3).
8. **README.md** module map + **CI workflow** (`.github/workflows/ci.yml`).
9. **Full verification** (see below) and record the evidence in the
   feature directory (build log excerpt + test counts).

## Verification

The feature is done when **all** of the following hold (spec SC-001..SC-006):

1. `./gradlew assembleDebug` completes with zero errors from a fresh
   checkout; the APK installs and launches on an API 29 device/emulator
   (empty shell, no crash).
2. All ten modules exist with the packages from the module table; README
   documents the same map.
3. `./gradlew testDebugUnitTest` passes with at least one passing test per
   module (≥10 tests).
4. Architecture tests pass; the forbidden-import negative test fails-then-
   passes as described in step 7 above.
5. Theme unit test passes: every color/type/radius in the theme matches
   `design-tokens.md`; Geist + Geist Mono TTFs and the OFL license file are
   present in the project.
6. CI workflow file exists and runs the same three commands on push
   (build + unit tests + architecture tests); the first real CI run is
   recorded once the remote repo exists.

## Open Points for the Tasks Team

1. Exact Geist TTF filenames in the `vercel/geist-font` release (research.md
   Decision 13) — confirm at download time.
2. Exact bundled KGP version in AGP 9.5.3 (`./gradlew buildEnvironment`) —
   the buildscript pin covers either outcome.
3. Whether `org.gradle.configuration-cache=true` survives the Hilt/KSP
   build — verify, disable + record if it breaks.
4. CI host confirmation (GitHub assumed) once the owner creates the remote
   repo.
5. The exact `ColorScheme` slot mapping for the NeoDM tokens (values are
   fixed; slot assignment is the Implement team's call).

## Repair log (Analyze gate, 2026-11-26)

Repair Team fixed the 4 issues from the Analyze Team report (2026-11-26).
Re-analyze required before implementation.

1. **HIGH — compileSdk 37 has no installable platform.** Re-validated via web
   search (2026-11-26): BOM 2026.08.00 (Compose 1.12.0) requires compileSdk 37
   (official Android Developers Blog, Aug '26; developer.android.com Compose
   setup page), but `platforms;android-37` does not exist (SDK repository
   manifest tops out at API 36; platform-37 downloads 404). Changed
   compileSdk 37 → 36 in plan.md, tasks.md, research.md, and re-pinned the
   Compose BOM 2026.08.00 → **2026.04.01 (Compose 1.11.0)** — the newest BOM
   proven with compileSdk 36 (official April '26 release notes: the
   compileSdk 37 upgrade arrives only in 1.12.0). Monthly BOMs 2026.05.00–
   2026.07.01 were not adopted (no source confirms their compileSdk floor).
   Material 3 version is now "as pinned by BOM 2026.04.01" (confirm from the
   BOM mapping at implementation); the "1.4.0" figure belonged to BOM
   2026.08.00 and is withdrawn. The android-37 install requirement is
   removed (it was never installable). Upgrade path: spike platform-37
   availability + BOM 2026.08.00 in Phase 1.
2. **MEDIUM — FR-016 had no verifying task.** Added **T052 [US5]** (tasks.md):
   `:app` unit test asserting `BuildConfig.APPLICATION_ID` equals
   `com.dreamsofts.neodm` (FR-016).
3. **MEDIUM — new-module edge case had no FR/task.** Chose option (a) — add
   the FR rather than downgrade to a process note, because "must not
   silently accept" is only enforceable by an automated check. Added
   **FR-017** (spec.md) and **T053 [US5]** (tasks.md): automated module-set
   check asserting `settings.gradle.kts` includes exactly the FR-002 ten
   and the README lists the same ten; fails the build/CI on mismatch.
4. **LOW — C-3 contradicted itself.** Amended plan.md contract C-3 (and the
   matching restatement in tasks.md Notes) to except the KGP buildscript pin
   alongside the Gradle wrapper version.

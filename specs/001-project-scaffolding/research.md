# Research: Project Scaffolding (001-project-scaffolding)

**Date**: 2026-11-26 · **Feature**: Phase 0.3 — project scaffolding + module structure
**Method**: web search against official sources (developer.android.com,
kotlinlang.org, gradle.org, okhttp.org, archunit.org, Google Maven / AndroidX
release pages, Maven Central). Every version below is a **stable** release
verified on 2026-11-26 unless marked otherwise. Nothing is taken from memory.

## Pinned toolchain (the decisions)

| Component | Version | Source |
|---|---|---|
| Gradle (wrapper) | **9.9.2** (19 Nov 2026) | gradle.org/releases — latest stable; sha256 `971fcd7150ca4ba04852c0b2ca0d2d0ab9468e14b03473eab19528809914c76b` |
| Android Gradle Plugin | **9.5.3** | developer.android.com/reference/tools/gradle-api — "Current Release 9.5.3", page updated 2026-11-25 |
| Kotlin (KGP) | **2.4.21** (8 Oct 2026) | Kotlin releases page via search; line supported to 3 Dec 2027 |
| KSP | **2.3.12** | kotlinlang.org/docs/ksp-overview.html (updated 23 Nov 2026) — "latest KSP version, 2.3.12"; supports KGP 2.3.20–2.4.x, AGP 8.13+, Gradle 8.13+, JDK 17+ |
| Compose compiler plugin | **2.4.21** (= Kotlin version) | `org.jetbrains.kotlin.plugin.compose`, version tracks Kotlin |
| Compose BOM | **2026.04.01** (Compose 1.11.0) | see decision below |
| JDK | **17** (toolchain) | AGP 9.5 release notes: JDK 17 minimum/default; Gradle 9.x runs on JDK 17 |
| Android SDK Build Tools | **36.0.0** | AGP 9.5 release notes (default) |
| compileSdk / targetSdk / minSdk | **36 / 36 / 29** | spec FR-006 (target 36, min 29); compileSdk 36 = targetSdk 36; BOM 2026.04.01 is the newest BOM proven with compileSdk 36 (see Decision 2) |

## Decision 1 — AGP 9.5.3 with built-in Kotlin (no `kotlin-android` plugin)

- **Decision**: Use AGP 9.5.3. Do **not** apply `org.jetbrains.kotlin.android`
  anywhere. Kotlin support comes from AGP's built-in Kotlin.
- **Rationale**: developer.android.com "Migrate to built-in Kotlin": "Android
  Gradle plugin 9.0 introduces built-in Kotlin support and enables it by
  default. That means you no longer have to apply the
  `org.jetbrains.kotlin.android` plugin." Applying it anyway fails the build
  ("The 'org.jetbrains.kotlin.android' plugin is no longer required for
  Kotlin support since AGP 9.0"). AGP 9.0 bundles KGP 2.2.10 as a minimum;
  AGP 9.5.3 bundles a newer KGP (exact bundled version to be confirmed at
  build time with `./gradlew buildEnvironment`).
- **How the Kotlin version is pinned**: with built-in Kotlin, the KGP version
  is pinned by adding a `buildscript` classpath entry in the root build file
  — `classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")` — per the
  AGP 9.0 release notes ("To use a higher version of KGP or KSP, add the
  following to your top-level build file"). The `kotlin-android` plugin is
  never applied.
- **Consequence**: `kapt` is incompatible with built-in Kotlin — all
  annotation processing (Hilt, Room) goes through **KSP**. KSP2 is the
  default since KSP 2.0; KSP1 is deprecated and incompatible with Kotlin
  2.3+ and AGP 9.
- **Alternatives considered**: AGP 8.13.2 (older stable line, keeps the
  `kotlin-android` plugin) — rejected: it would pin the project to a
  superseded toolchain on day one and forgo AGP 9's new DSL; the scaffold is
  the right moment to take the current line.
- **Sources**: developer.android.com/build/migrate-to-built-in-kotlin;
  developer.android.com/build/releases/agp-9-0-0-release-notes;
  developer.android.com/build/releases/agp-9-5-0-release-notes.

## Decision 2 — Compose BOM 2026.04.01 (Compose 1.11), not 2026.08.00

- **Decision**: Pin Compose BOM **2026.04.01** (Compose 1.11.0, 22 Apr 2026).
  Defer BOM **2026.08.00** (Compose 1.12.0, Material 3 1.4.0, 12 Aug 2026)
  and BOM **2026.11.01** (Compose 1.13.0, Material 3 1.5.0, 18 Nov 2026)
  to a later phase.
- **Rationale (repaired 2026-11-26 — Analyze gate HIGH)**: BOM 2026.08.00
  requires **compileSdk 37** (official Android Developers Blog, Aug '26
  release; developer.android.com Compose setup page: "starting with Compose
  1.12.0, projects are required to use `compileSdk 37` and AGP 9"), but
  **no installable `platforms;android-37` exists**: the SDK repository
  manifest (`repository2-1.xml`) tops out at API 36 and platform-37
  downloads return 404 (verified by the Analyze Team, 2026-11-26; the
  toolchain on this machine has platform-36 only). Some secondary pages
  claim Android 17 went stable in June 2026, but the operative check is
  the SDK repository itself — a platform that cannot be installed cannot
  be compiled against. BOM 2026.04.01 is the **newest BOM proven with
  compileSdk 36**: the official April '26 release notes state the
  compileSdk 37 upgrade arrives only in Compose 1.12.0. Monthly BOMs
  between the two (2026.05.00–2026.07.01) were not adopted — no source
  confirms their compileSdk floor, and the April release is the newest
  proven one. Material 3 version is whatever BOM 2026.04.01 pins (confirm
  the exact version from the BOM mapping page at implementation; the
  "Material 3 1.4.0" figure belonged to BOM 2026.08.00 and is withdrawn).
  The scaffold contains no screens, so Compose 1.12/1.13 features buy
  nothing today; stability (owner's standing rule) wins. Upgrade path:
  spike platform-37 availability + BOM 2026.08.00 adoption in Phase 1
  before adopting.
- **Alternatives considered**: BOM 2026.08.00 now — rejected: needs an SDK
  platform that does not exist. BOM 2026.11.01 now — rejected: needs
  compileSdk 37.1, also un-installable. Monthly BOMs 2026.05.00–2026.07.01
  — rejected: compileSdk floor unverified.
- **compileSdk 36 = targetSdk 36**: both 36 now. targetSdk stays 36 per
  spec/constitution (Play requirement); minSdk stays 29.
- **Compiler/runtime pairing note**: Kotlin / Compose compiler plugin stays
  2.4.21 (versioned with Kotlin, decoupled from the Compose runtime BOM
  since Compose 1.5). The scaffold build itself is the verification that
  the 2.4.21 compiler + Compose 1.11.0 runtime pair compiles; if it fails,
  pin the compose compiler plugin to the version paired with Compose 1.11
  and record the outcome.
- **Sources**: developer.android.com/blog "What's new in the Jetpack
  Compose April '26 release" (BOM 2026.04.01, Compose 1.11.0; "in the
  upcoming Compose 1.12.0 release, the compileSdk will be upgraded to
  compileSdk 37"); developer.android.com/blog "What's new in the Jetpack
  Compose August '26 release" + developer.android.com Compose setup page
  (BOM 2026.08.00 → compileSdk 37, AGP 9.1.1+); mvnrepository.com
  compose-bom (release dates 2026.04.01 → 22 Apr 2026, 2026.08.00 →
  12 Aug 2026, 2026.11.01 → 19 Nov 2026).

## Decision 3 — Kotlin 2.4.21 + KSP 2.3.12

- **Decision**: Kotlin **2.4.21**, KSP **2.3.12**.
- **Rationale**: Kotlin 2.4.21 is the latest stable (bug-fix release,
  8 Oct 2026; line supported to 3 Dec 2027). The official KSP quickstart
  pairs Kotlin 2.4.21 with KSP 2.3.12 verbatim, and the KSP overview states
  2.3.12 supports KGP 2.3.20–2.4.x — so this is the documented combination,
  not a guess. KSP 2.3.12 is the latest KSP version (23 Nov 2026).
- **Alternatives considered**: Kotlin 2.3.21 + KSP 2.3.x (the coordinated
  stable point as of July 2026) — rejected: superseded by the verified
  2.4.21 + 2.3.12 pairing.
- **Sources**: kotlinlang.org/docs/ksp-quickstart.html;
  kotlinlang.org/docs/ksp-overview.html; Kotlin releases page.

## Decision 4 — Hilt 2.60.1

- **Decision**: Hilt **2.60.1** (runtime, compiler, Gradle plugin — all three
  same version).
- **Rationale**: latest stable on Maven Central (2.60.1, 7 Jul 2026;
  2.60 on 26 Jun 2026; 2.59.2 on 21 Feb 2026). Google's Hilt setup doc still
  shows 2.57.1 in its snippet — stale; repositories are the source of truth.
- **Risk (recorded, not blocking)**: Hilt 2.60.1 predates Kotlin 2.4.21 /
  KSP 2.3.12 by four months. The Hilt + KSP + Kotlin trio must compile in
  the scaffold build; if it fails, fall back to Hilt 2.57.2 (last version of
  the Kotlin 2.2 era, widely used in 2026 projects) and record the outcome.
- **Sources**: mvnrepository.com hilt-compiler versions; riztechacademy.com
  Hilt page (checked Maven Central + plugin portal, 8 Nov 2026).

## Decision 5 — Room 2.8.5 (androidx.room line), not Room 3

- **Decision**: Room **2.8.5** (`androidx.room:room-runtime`,
  `room-compiler` via KSP).
- **Rationale**: latest stable of the established line (9 Sep 2026,
  developer.android.com Room release page). Room 3.0.3 exists as a **new**
  line under new coordinates (`androidx.room3:room3-runtime`, stable
  1 Jul 2026) with a different API surface and far less ecosystem mileage.
  The scaffold writes no Room code at all (Phase 1.2 owns the schema), so
  the conservative line is correct; re-evaluate Room 3 at Phase 1.2 when
  the schema is actually designed.
- **Alternatives considered**: Room 3.0.3 — rejected for now (see above).
- **Sources**: developer.android.com/jetpack/androidx/releases/room;
  AndroidX stable releases page (9 Sep 2026: Room 2.8.5, Room3 3.0.3).

## Decision 6 — DataStore 1.3.0

- **Decision**: DataStore **1.3.0** (`androidx.datastore:datastore-preferences`).
- **Rationale**: latest stable on the AndroidX stable channel page
  (21 Oct 2026). Previous stable was 1.2.1 (11 Mar 2026).
- **Sources**: developer.android.com/jetpack/androidx/versions/stable-channel.

## Decision 7 — OkHttp BOM 5.4.0

- **Decision**: OkHttp **5.4.0** via `com.squareup.okhttp3:okhttp-bom:5.4.0`
  (module `:core-network` declares it; no client is configured in this
  feature — that is Phase 1.1/2.1).
- **Downgrade note (CI, 26 Nov 2026)**: originally 5.5.1; `okhttp-android`
  5.5.1's AAR metadata requires compileSdk 37, which Google has not
  published (no `platforms;android-37`). 5.4.0's requires 36 — verified
  from the AAR itself (`minCompileSdk=36`).
- **Rationale**: latest stable (22 Oct 2026, okhttp.org). OkHttp 5.x is the
  current major line; 4.12.0 is the legacy line (re-released 2 Nov 2026 for
  maintenance).
- **Known issue (recorded)**: CVE-2026-129482 — certificate-pinning bypass
  via trailing-dot hostname, affects OkHttp through 5.5.1, no fix released
  at research time. Not applicable to the scaffold (no pinning, no client
  yet); the engine must not rely on pinning until a fixed release exists.
  Re-check at Phase 2.
- **Note**: OkHttp 5.x is a Kotlin Multiplatform publication; Gradle
  resolves the Android artifact automatically. OkHttp uses AndroidX Startup
  by default — leave the initializer enabled.
- **Sources**: okhttp.org; lysine.dev/okhttp (OkHttp 5.5.1, 22 Oct 2026);
  cve.now (CVE-2026-129482).

## Decision 8 — kotlinx-coroutines 1.11.0

- **Decision**: kotlinx-coroutines **1.11.0**
  (`kotlinx-coroutines-core`, `kotlinx-coroutines-android`, `kotlinx-coroutines-test`).
- **Rationale**: latest stable (GitHub CHANGES.md, version 1.11.0; Maven
  Central release 9 May 2026; companion to Kotlin 2.2.20, compatible with
  2.4.x). Declared by `:core-engine` now so the shell compiles against the
  dependency the engine API (Flow-based) will use in Phase 1.
- **Sources**: github.com/Kotlin/kotlinx.coroutines CHANGES.md + README.

## Decision 9 — Navigation 2.10.2, activity-compose 1.13.0, lifecycle 2.10.0

- **Decision**: `androidx.navigation:navigation-compose` **2.10.2** (stable,
  23 Sep 2026, developer.android.com Navigation release page);
  `androidx.activity:activity-compose` **1.13.0**; `androidx.lifecycle:lifecycle-runtime-compose`
  **2.10.0** (downgraded from 2.11.0 — see note below). Use the `androidx.navigation` coordinates, not
  the `org.jetbrains.androidx.navigation` KMP variants — the app is
  Android-only.
- **Downgrade note (CI, 26 Nov 2026)**: lifecycle 2.11.0's
  `lifecycle-runtime-compose-android` AAR metadata requires compileSdk 37,
  which Google has not published. 2.10.0's requires 35 — verified from the
  AAR itself (`minCompileSdk=35`).
- **Rationale**: Navigation 2.10.2 is the current stable line (2.10.0 on
  15 Sep 2026, 2.10.1 on 21 Sep, 2.10.2 on 28 Sep 2026 per NuGet/Maven
  records). activity-compose 1.13.0 and lifecycle 2.10.0 are the versions
  these releases are built against in production catalogs. Navigation is
  pinned in the catalog now but only wired in Phase 3 (no screens exist yet).
- **Sources**: developer.android.com/jetpack/androidx/releases/navigation;
  Compose Multiplatform 1.13 changelog (Navigation 2.10.0, Lifecycle 2.11.0).

## Decision 10 — ArchUnit 1.5.1 + JUnit 4 for architecture tests

- **Decision**: ArchUnit **1.5.1** (`com.tngtech.archunit:archunit-junit4:1.5.1`)
  with JUnit **4.13.2** for the architecture tests in `:app`'s unit tests.
- **Rationale**: ArchUnit 1.5.1 is the latest (archunit.org getting-started
  shows 1.5.1; v1.5.0 released 4 Aug 2026, 1.5.1 followed). Architecture
  rules are plain unit tests — no Gradle plugin needed. JUnit 4 is AGP's
  default unit-test runner; JUnit 5 would need `useJUnitPlatform()` and
  buys nothing for rule-style tests.
- **How it works on Android**: ArchUnit scans compiled `.class` files with
  `ClassFileImporter`. In `:app`'s `src/test`, add `testImplementation`
  dependencies on every module, import the modules' classes, and assert:
  (a) no class in `..engine..`, `..data..`, `..network..`, `..runtime..`
  depends on `androidx.compose..` or `android.view..`; (b) no feature
  package depends on another feature package; (c) dependency arrows point
  only downward. Android framework classes in the classpath are stubs
  (`android.jar`); ArchUnit ignores unresolvable JDK/Android types by
  default import options — the rules target project packages only.
- **Alternatives considered**: a custom Gradle task scanning imports with
  grep — rejected: brittle, no real class graph. `dependency-analysis`
  plugin — rejected: checks unused/misdeclared dependencies, not package
  rules.
- **Sources**: archunit.org/getting-started (1.5.1); archunit.org/news
  (v1.5.0, 4 Aug 2026); github.com/TNG/ArchUnit releases.

## Decision 11 — Version catalog + convention plugins (build-logic)

- **Decision**: `gradle/libs.versions.toml` pins **every** version (tools,
  libraries, plugins). Two convention plugins in `build-logic/` (an included
  build): `neodm.android.application` and `neodm.android.library`, plus
  `neodm.compose` for modules with Compose code. Shared config lives in the
  convention plugins only: compileSdk 36, minSdk 29, targetSdk 36 (app),
  JVM toolchain 17, `kotlin.compilerOptions { jvmTarget = JVM_17 }`.
- **Rationale**: AGP 9's new DSL makes per-module `android {}` blocks the
  place where drift happens; convention plugins are the documented way to
  keep ten modules identical. The catalog is the single version source the
  spec (FR-001) requires.
- **Risk (recorded)**: AGP 9.0 "uses our new DSL interfaces exclusively"
  (release notes). Convention plugins must be written against AGP 9.5's new
  DSL types (`com.android.build.api.dsl.*`); legacy `android.kotlinOptions`
  and the deprecated variant API do not exist anymore. The Implement team
  verifies the convention plugins compile against AGP 9.5.3 — this is the
  first thing that breaks if the DSL is used the old way.
- **Sources**: developer.android.com/build/releases/agp-9-0-0-release-notes
  (new DSL, built-in Kotlin); Gradle version-catalog documentation
  (convention, not re-verified — standard practice).

## Decision 12 — GitHub Actions for CI (assumed host)

- **Decision**: CI is a GitHub Actions workflow (`.github/workflows/ci.yml`)
  on every push: `setup-java` (Temurin 17) → `setup-android` (or
  sdkmanager) → `./gradlew assembleDebug testDebugUnitTest`.
- **Rationale**: the spec requires CI on every push but names no host; the
  spec's own assumption is "the project's existing Git hosting CI, e.g.
  GitHub Actions if the project lives on GitHub". GitHub Actions is the
  default; the workflow file is written now and works the moment the owner
  creates the repo.
- **Open point**: the project has **no remote repo yet**. If the owner hosts
  elsewhere (GitLab, Bitbucket), the CI file is swapped for that host's
  equivalent — same three commands. The owner decides the host; nothing
  blocks the scaffold on it.
- **Sources**: spec.md Assumptions; GitHub Actions setup-java / setup-android
  actions (standard, versions to be taken from the actions' current
  releases at implementation time — `actions/setup-java@v4`,
  `android-actions/setup-android@v3` or the maintained equivalent).

## Decision 13 — Geist fonts: source and format

- **Decision**: Geist (sans) + Geist Mono, **static TTFs** from the
  `vercel/geist-font` GitHub releases, bundled under `:app`'s `res/font/`
  with the SIL OFL 1.1 license file beside them
  (`app/src/main/assets/fonts/OFL-Geist.txt` — res/font/ was tried first
  but AAPT rejects non-font files there, so the license ships from assets;
  it must ship in the APK).
- **Rationale**: license already verified (OFL 1.1 — bundling allowed, 26 Nov
  2026). design-tokens.md requires static weights (Regular/Medium/SemiBold/
  Bold) — variable fonts are risky on older devices. Weights needed:
  Geist 400/500/600/700/800 (logo uses 800, headings 700), Geist Mono
  500/600/700.
- **Open point**: the exact TTF filenames/paths inside the vercel/geist-font
  release asset must be confirmed at implementation time (release layout may
  change); if the release has no TTFs, fall back to the repo's `fonts/`
  directory. The license file text is the OFL 1.1 from that repo.
- **Sources**: vercel/geist-font (GitHub); design-tokens.md; fontsource.org
  (Geist Sans, OFL-1.1).

## Unverified / open items (for the Implement / Tasks teams)

1. **AGP 9.5.3's bundled KGP version** — confirm with
   `./gradlew buildEnvironment`; the `buildscript` classpath pin to
   2.4.21 covers either outcome.
2. **Hilt 2.60.1 + KSP 2.3.12 + Kotlin 2.4.21 trio** — must compile; fallback
   Hilt 2.57.2 if it does not.
3. **BOM 2026.08.00 (needs SDK 37) and BOM 2026.11.01 (needs SDK 37.1)** —
   deferred; spike platform-37 availability before adopting either, ideally
   in Phase 1. (2026-11-26 repair: SDK 37 was not installable at scaffold
   time — repository manifest tops out at API 36.)
4. **Geist TTF filenames in the release asset** — confirm at download time.
5. **CI host / remote repo** — GitHub Actions assumed; owner decides the host.
6. **Room 3.0.3 re-evaluation** — at Phase 1.2, not now.
7. **OkHttp CVE-2026-129482** — re-check for a fixed release at Phase 2.

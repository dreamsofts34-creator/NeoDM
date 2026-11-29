# Feature Specification: Project Scaffolding

**Feature Branch**: `001-project-scaffolding`

**Created**: 2026-11-26

**Status**: Draft

**Input**: User description: "Phase 0.3 — Project scaffolding + module structure: an Android project (Gradle, version catalog) with the module map from architecture.md §1 (:core-engine, :core-data, :core-network, :feature-downloads, :feature-browser, :feature-extractor, :feature-torrent as empty placeholder, :automation, :app), Hilt DI foundation, Compose theme shell implementing the NeoDM design tokens, platform baseline minSdk 29 / targetSdk 36, cleartext HTTP allowed (networkSecurityConfig), allowBackup=false with backup rules, and CI running assembleDebug + unit tests + architecture tests on every push."

**Sources**: `docs/plan.md` §0.3, `docs/architecture.md` §1 (Module map) and §6 (Performance rules), `design-tokens.md`, `.specify/memory/constitution.md` (principles I, IV, V, X).

## User Scenarios & Testing *(mandatory)*

The "user" of this feature is the developer (and every later team) who builds on top of the scaffold. There is no end-user-visible behavior yet — the value is a correct, building, correctly-bounded foundation that every later phase trusts.

### User Story 1 - A clean project that builds with one command (Priority: P1)

A developer checks out the project, opens it, and builds it with a single standard command. The build succeeds with no errors and no warnings that hide real problems, and the result is an installable empty app.

**Why this priority**: Every later phase depends on this. If the scaffold does not build cleanly, nothing else can be verified.

**Independent Test**: From a fresh checkout, run the standard debug build command; it completes successfully and produces an installable app.

**Acceptance Scenarios**:

1. **Given** a fresh checkout of the project, **When** the developer runs `./gradlew assembleDebug`, **Then** the build completes successfully and an APK is produced.
2. **Given** the built app, **When** it is installed on a device or emulator, **Then** it launches without crashing (an empty shell — no screens, no features yet).

### User Story 2 - The module map exists as real modules (Priority: P1)

A developer finds every module from the architecture's module map as a real, separate module with its own build file and package structure, each carrying only the responsibility the architecture assigns it — and nothing else.

**Why this priority**: The modular architecture is a constitutional principle (V). If modules are wrong now, every later phase inherits the wrong boundaries.

**Independent Test**: List the project modules; each of the ten modules below exists, builds on its own, and contains only its assigned responsibility.

**Acceptance Scenarios**:

1. **Given** the project, **When** the developer lists its modules, **Then** all ten modules exist: `:app`, `:core-engine`, `:core-data`, `:core-network`, `:core-runtime`, `:feature-downloads`, `:feature-browser`, `:feature-extractor`, `:feature-torrent`, `:automation`.
2. **Given** the module map, **When** the developer reads the project README, **Then** the README documents the same map with each module's responsibility, matching `docs/architecture.md` §1.
3. **Given** `:feature-torrent`, **When** the developer builds the project, **Then** the build succeeds even though the module is an empty placeholder (no code, no dependencies of its own).

### User Story 3 - Module boundaries are enforced, not just documented (Priority: P2)

A developer (or a mistaken future change) that imports Android UI classes into an engine module, or makes a feature module depend on another feature module, gets a failing check — before the code is merged.

**Why this priority**: Boundaries that are only written down rot. The constitution requires boundary breaks to be caught by architecture tests.

**Independent Test**: Introduce a forbidden dependency (e.g. an Android UI import in an engine module) and confirm the architecture check fails; remove it and confirm it passes.

**Acceptance Scenarios**:

1. **Given** the project, **When** the architecture tests run, **Then** they pass, proving dependency arrows point only downward (features → core, never the reverse; no feature module depends on another feature module directly).
2. **Given** an engine module (`:core-engine`, `:core-data`, `:core-network`, `:core-runtime`), **When** its code is checked, **Then** it contains no Android UI imports (no Compose, no Views) — verified by the architecture test, not by inspection alone.

### User Story 4 - The NeoDM theme shell shows the real design tokens (Priority: P2)

A developer building the first screen finds a Compose theme shell that already carries the NeoDM look from the UI preview — the exact colors, type scale, shapes and fonts from `design-tokens.md` — so no screen is ever built with invented styling.

**Why this priority**: The preview design is the law (constitution IV). The theme shell is the mechanism that makes it true from day one.

**Independent Test**: Open the theme definition; every token value matches `design-tokens.md`; the bundled fonts render in a preview.

**Acceptance Scenarios**:

1. **Given** the theme shell, **When** the developer reads its color definitions, **Then** light and dark palettes match `design-tokens.md` exactly (cream `#F5F1EA` background, ink `#15110F`, primary `#F2501B`, success `#1E8E5A`, and the dark palette values).
2. **Given** the theme shell, **When** the developer reads its typography, **Then** it uses Geist for text and Geist Mono for numbers/metadata, with the type scale from `design-tokens.md` (headings 32sp/700, speed 46sp mono, meta 11.5sp mono).
3. **Given** the theme shell, **When** the developer reads its shapes, **Then** the corner radii match `design-tokens.md` (cards 28dp, search pill 31dp, buttons 16dp).
4. **Given** the bundled fonts, **When** the developer checks the project, **Then** the Geist / Geist Mono font files are present together with their SIL OFL 1.1 license file.

### User Story 5 - Every module proves itself with a test (Priority: P2)

A developer runs the test suite and sees at least one passing unit test in every module, so no module is ever untested scaffolding.

**Why this priority**: The plan's verification for 0.3 requires one unit test per module; a module with no test is a module whose build was never exercised.

**Independent Test**: Run the unit test task; every module reports at least one passing test.

**Acceptance Scenarios**:

1. **Given** the project, **When** the developer runs the unit tests, **Then** all tests pass and every module contributes at least one passing test.
2. **Given** the project, **When** the developer pushes a change, **Then** CI runs the debug build, the unit tests and the architecture tests, and reports the result.

### Edge Cases

- What happens when a new module is added later? The README module map and the architecture test must be updated with it; the build must not silently accept an unlisted module (FR-017).
- What happens when the `:feature-torrent` placeholder gains its first real code (Phase 9)? The placeholder must not have accumulated stray dependencies or code that the later phase has to undo.
- What happens when the app runs on Android 10 (API 29, the minimum)? The scaffold must install and launch; nothing in it may require a newer API.
- What happens when cleartext HTTP is used? The network security configuration must permit it (a download manager must accept `http://` links); no network code exists yet, so this is configuration only.
- What happens when the device is backed up or restored? The app must not back up its database or secret references to the cloud — backup is disabled with explicit backup rules.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: The project MUST be an Android project built with Gradle and a version catalog that pins every dependency version in one place.
- **FR-002**: The project MUST contain exactly these eleven modules, each with its own build file and package structure: `:app`, `:core-engine`, `:core-data`, `:core-network`, `:core-runtime`, `:feature-downloads`, `:feature-browser`, `:feature-extractor`, `:feature-torrent`, `:automation`, `:mcp`.
- **FR-003**: Each module MUST carry only the responsibility assigned in `docs/architecture.md` §1: `:core-engine` = download lifecycle (planner, workers, state machine, retry, verify, recovery) and never UI; `:core-data` = Room + DataStore as the single source of truth, no network, no file I/O of download bytes; `:core-network` = shared OkHttp instance, probe, limiter, no database, no retry policy; `:core-runtime` = DeviceProfile, health, supervisor, doctor, Safe Mode (shell only — full behavior arrives in Phase 1.6); `:feature-downloads` = download screens only; `:feature-browser` = in-app browser only; `:feature-extractor` = stream extraction only, own code only; `:feature-torrent` = empty placeholder; `:automation` = tool layer / remote / MCP only; `:app` = glue only (DI wiring, navigation, service declarations), no business logic.
- **FR-004**: Module dependencies MUST point only downward: feature modules may depend on core modules; core modules MUST NOT depend on feature modules; no feature module MUST depend directly on another feature module.
- **FR-005**: Engine modules (`:core-engine`, `:core-data`, `:core-network`, `:core-runtime`) MUST NOT import any Android UI classes (no Compose, no Views).
- **FR-006**: The project MUST declare the platform baseline `minSdk 29` and `targetSdk 36` in one shared place used by all modules.
- **FR-007**: The project MUST allow cleartext HTTP traffic via a network security configuration, because a download manager must accept `http://` links.
- **FR-008**: The app MUST set `allowBackup=false` and ship backup rules that exclude the Room database and secret references from cloud backup.
- **FR-009**: The project MUST set up the Hilt dependency-injection foundation (Hilt wired into the application, compiling) — no real bindings are required yet, because there is nothing to bind.
- **FR-010**: The project MUST contain a Compose theme shell that implements `design-tokens.md` exactly: light and dark color palettes, Geist + Geist Mono typography with the documented type scale, and the documented shape radii.
- **FR-011**: The Geist and Geist Mono font files MUST be bundled in the project together with their SIL OFL 1.1 license file.
- **FR-012**: The project README MUST document the module map with each module's responsibility, matching `docs/architecture.md` §1.
- **FR-013**: Every module MUST contain at least one unit test, and the full unit-test suite MUST pass.
- **FR-014**: The project MUST contain architecture tests that verify FR-004 and FR-005, and they MUST pass.
- **FR-015**: CI MUST run on every push: the debug build, the unit tests, and the architecture tests.
- **FR-016**: The applicationId MUST be `com.dreamsofts.neodm` (decided by the owner, 2026-11-26; suggested default accepted). It is fixed now because changing it later is nearly impossible.
- **FR-017**: When a module is added later, the README module map and the architecture test MUST be updated with it, and an automated check MUST verify the Gradle module set matches FR-002 exactly — the build/CI MUST fail if a module is added without updating the README.

### Key Entities

- **Module**: one Gradle module with a single assigned responsibility, its own build file and package structure; the unit of independent testing and updating.
- **Version Catalog**: the single place where every dependency version is pinned.
- **Theme Tokens**: the color palettes, typography scale, shape radii and fonts from `design-tokens.md` that define the NeoDM look.
- **CI Job**: the automated check that runs on every push (debug build + unit tests + architecture tests).

## Out of Scope (explicitly NOT built)

- No download engine logic (no probe, planner, workers, state machine, retry, limiter, verify, publish) — that is Phase 1.
- No Room database, entities, DAOs or migrations — that is Phase 1.2.
- No UI screens (no download list, no browser, no settings screens) — the theme shell is styling only, with no screens to show.
- No foreground service, UIDT job, WorkManager or notifications — that is Phase 1.3 / 2.8.
- No network code, no OkHttp client configuration beyond the module shell — that is Phase 1.1 / 2.1.
- No `:core-runtime` behavior (no DeviceProfile tiers, Supervisor, Doctor, Safe Mode) — the module shell only; behavior arrives in Phase 1.6.
- No torrent code of any kind — `:feature-torrent` stays an empty placeholder until Phase 9.
- No MCP server, remote server, or tool-layer commands — that is Phase 7.
- No test harness / fault-injection server — that is Phase 0.4.
- No Play Console account, tester list, or privacy policy — that is Phase 0.5.
- No Android 17 / `targetSdk 37` work — the scaffold targets 36 and must not hard-code anything that blocks the later upgrade.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: A developer can check out the project and produce a working installable app with one standard build command, with zero build errors.
- **SC-002**: All ten modules exist and are documented in the README with responsibilities matching the architecture.
- **SC-003**: Every module has at least one passing unit test (10 modules → at least 10 passing tests).
- **SC-004**: A forbidden dependency (UI import in an engine module, or a feature-to-feature dependency) is caught by an automated check before merge.
- **SC-005**: The theme shell reproduces the UI preview's look exactly — every color, type size and radius matches `design-tokens.md`, verified by reading the theme definition against the tokens file.
- **SC-006**: Every push triggers the automated build + test + architecture check and reports its result.

## Assumptions

- The architecture diagram in `docs/architecture.md` §1 is a dependency diagram, not Gradle nesting: all ten modules are flat top-level Gradle modules. (`:core-data`, `:core-network`, `:core-runtime` are siblings of `:core-engine`, not subprojects of it.) Plan team to confirm.
- `:core-runtime` is included in this scaffold even though plan.md §0.3's module list does not name it explicitly — it appears in the architecture §1 module map that 0.3 says to realize ("architecture.md wala module map asal folders/modules ki surat me"), and its full behavior is deferred to Phase 1.6.
- The CI provider is not named in the plan; the Plan team picks the provider (default assumption: the project's existing Git hosting CI, e.g. GitHub Actions if the project lives on GitHub). The requirement is only that CI runs the three checks on every push.
- Exact dependency versions (AGP, Kotlin, Compose BOM, Hilt, etc.) are not pinned in the plan; the Plan team researches current compatible versions. The spec requires only that the version catalog exists and pins them.
- The Hilt foundation is wiring-only in this feature: the application class is Hilt-enabled and compiles. Real bindings arrive with the first real classes in Phase 1.
- The theme shell contains token definitions and the font files; it is not required to render any screen in this feature, since no screens exist yet.
- applicationId is fixed: `com.dreamsofts.neodm` (owner decision, 2026-11-26; FR-016 resolved).

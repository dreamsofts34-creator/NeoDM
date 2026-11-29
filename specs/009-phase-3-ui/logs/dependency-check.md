# UI-test dependency check (Phase 3, T002)

- **Date:** 2026-11-27 (Phase A prep)
- **Rule:** UI tests run under Robolectric in `src/test` (JVM) — no emulator
  exists in the sandbox, so no instrumented `androidTest` is added in this
  spec (research Decision 3.0-3).

## Pinned versions (verified live 2026-11-27)

| Artifact | Version | Source verified | License |
|---|---|---|---|
| `org.robolectric:robolectric` | **4.18.1** | Maven Central POM returns HTTP 200 (`repo1.maven.org/.../4.18.1/robolectric-4.18.1.pom`); latest stable, 2026-11-19 | MIT |
| `androidx.hilt:hilt-navigation-compose` | **1.3.0** | Google Maven POM returns HTTP 200 (`dl.google.com/dl/android/maven2/androidx/hilt/hilt-navigation-compose/1.3.0/...`); present on Google Maven metadata, June 2026 audit | Apache-2.0 |
| `androidx.lifecycle:lifecycle-viewmodel-compose` | **2.10.0** | Google Maven POM returns HTTP 200; `version.ref = lifecycle` (2.10.0, already in the catalog) | Apache-2.0 |
| `androidx.compose.ui:ui-test-manifest` | BOM-managed (compose BOM 2026.04.01 → 1.11.0) | Google Maven POM returns HTTP 200 for 1.11.0 | Apache-2.0 |

## Why each is needed

- **Robolectric 4.18.1** — JVM Compose UI tests in `src/test` (`createComposeRule`
  under `RobolectricTestRunner`). Fallback if resolution fails in the sandbox:
  4.17 (record it here if used — the Chunk 1 compile proves resolution).
- **hilt-navigation-compose 1.3.0** — `hiltViewModel()` at the navigation call
  sites (T010). Fallback 1.2.0 if 1.3.0 fails to resolve.
- **lifecycle-viewmodel-compose 2.10.0** — `viewModel()` / `collectAsStateWithLifecycle`
  support in the feature screens (T010/T020).
- **ui-test-manifest** — required for `createComposeRule` on the JVM: it supplies
  the test Activity the Compose test rule needs. Without it, Robolectric Compose
  tests fail at rule creation, not at assertion time. BOM-managed, no version pin.

## Already on the classpath (no change)

- `compose-ui-test-junit4` — in the catalog and in `:app` androidTest; added
  as `testImplementation` to `:feature-downloads` in T010 (the BOM platform
  is added by the `neodm.compose` convention plugin, so the version resolves).
- Navigation-compose 2.9.0, lifecycle 2.10.0, Hilt 2.60.1, Room 2.8.5,
  JUnit 4.13.2 — unchanged.

## Not added

- No `androidTest` (instrumented) test in this spec — no emulator in the
  sandbox. On-device UI rows (TalkBack, QS tile, widget, overnight windows)
  stay open rows for the combined gate (tasks.md T109).

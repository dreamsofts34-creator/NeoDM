# Release Config — NeoDM (spec 012, US-8.10–US-8.12, T022–T029)

Date: 2026-11-30 | Lane: 8.4 (release config) | Status: config landed,
compile-checked only (no Gradle build run in this lane — the parent
builds `assembleRelease` / `bundleRelease` on the VPS).

## Versioning (T023, Decision 8.4-1)

- Scheme: `versionCode` = major × 1,000,000 + minor × 10,000 + patch × 100 + build;
  `versionName` = the train name (`1.0.0`, `1.1.0`, `1.2.0`, `2.0.0`;
  Alpha builds `1.0.0-alpha.N`).
- Implemented in `build-logic/.../neodm.android.application.gradle.kts`
  (`releaseMajor/Minor/Patch/Build` + `releaseVersionName/Code`).
- Current: **1.0.0-alpha.1 → versionCode 1,000,001.** The placeholder
  (`versionCode = 1`, `versionName = "0.1.0-alpha"`) is gone.
- The first real version is assigned at the Alpha gate — bump the four
  numbers there; the scheme never changes. `ReleaseBuildTest`
  (`app/src/test/.../ReleaseBuildTest.kt`) asserts the scheme, the train
  name, and that the R8 mapping file exists per release.

## Signing (T022) — DECISION + owner action

**Decision (2026-11-30, owner-delegated):** the release build must be
producible TODAY without the owner key, so the signing config has two
modes:

1. **Owner key (production):** when all four environment variables are
   set, the release is signed with the owner key:
   - `NEODM_RELEASE_KEYSTORE_FILE` — path to the release keystore
   - `NEODM_RELEASE_KEYSTORE_PASSWORD`
   - `NEODM_RELEASE_KEY_ALIAS`
   - `NEODM_RELEASE_KEY_PASSWORD`
   A partial set counts as absent (no half-signed build).
2. **Dev keystore (Alpha/dev only):** when the owner key is absent, the
   release is DEV-SIGNED with a local keystore generated on demand at
   `app/build/dev-release.keystore` (alias `neodm-dev`, RSA 2048,
   10,000-day validity; fixed dev-only passwords `neodm-dev-store` /
   `neodm-dev-key` — visible in the plugin on purpose, NOT secrets).
   The build prints a loud DEV-SIGNED warning when a release task runs.
   A dev-signed build must NEVER ship to Play as-is.

**Key-handling rule:**
- The release keystore is NEVER in the repo (`.gitignore` already
  excludes `*.jks`, `*.keystore`, `keystore.properties`; the dev
  keystore lives under `build/`, also ignored).
- The owner holds the release key (OQ-3, open since 2026-11-26).
  Custody + rotation are the owner's call; this lane does not invent a
  production key and does not claim any build is production-signed.
- The dev keystore is per-machine, generated on demand, and wiped by
  `clean`. It is not a backup of the owner key and cannot sign a
  production release (different key → Play rejects it as an update to
  a production-signed app).

**Exact owner action needed (before the first production release):**
provide the release keystore file + the four values above (as
environment variables on the build machine / CI secret). Until then,
every release build is dev-signed and labelled as such. The Alpha
build the owner tests on his device will be dev-signed unless he
provides the key first.

## R8 + size (T024)

- Release: `isMinifyEnabled = true` + `isShrinkResources = true`
  (R8 full mode — the AGP 9 default). Keep-rules in
  `app/proguard-rules.pro` (Hilt, Room, kotlinx.serialization,
  OkHttp, WorkManager, Ktor/Netty, MCP SDK, BuildConfig,
  Parcelable/Serializable). Mapping file retained per release at
  `app/build/outputs/mapping/release/mapping.txt`.
- **META-INF/native exclusion:** `META-INF/native/**` is excluded in
  `app/build.gradle.kts` (packaging). Netty QUIC ships macOS `.jnilib`
  + Windows `.dll` there — desktop-only, ~18 MB in the debug APK
  (measured 2026-11-30: 6.8 + 6.5 + 4.5 MB), never read on Android.
  Android natives live in `lib/<abi>/`, never under META-INF.
- **ABI filter:** release `arm64-v8a` + `armeabi-v7a` (FR-921); debug
  adds `x86_64` for the emulator. Set in the application plugin's
  buildTypes.
- **AAB:** `bundleRelease` produces the release AAB (AGP generates it
  once the release build type exists — no extra config). The AAB size
  is recorded in `perf-budgets.md` as the install-size measurement
  (SC-8.10, T048 owns the measurement).

### Expected size delta (ESTIMATED — not yet measured)

Measured debug APK (2026-11-30, `assembleDebug`): **115,017,272 bytes**.
Breakdown (uncompressed): dex ~101 MB, META-INF ~17 MB (of which
~18 MB is the desktop native libs above), res ~2 MB, assets ~0.1 MB,
.so ~0.1 MB.

Release estimate (labelled ESTIMATE — the parent measures the real
AAB on the VPS):
- META-INF/native exclusion removes ~18 MB outright.
- R8 minification typically cuts dex by roughly half on a
  library-heavy app (Netty/Ktor/Compose/OkHttp are the bulk) — dex
  ~101 MB → ~40–55 MB uncompressed is a reasonable expectation, but
  it is NOT a promise; the measured number decides.
- Resource shrinking removes unused resources (~2 MB res → smaller).
- **Expected release AAB: roughly 40–60 MB** (vs the 115 MB debug
  APK), with the exact number measured by the parent and recorded in
  `perf-budgets.md`. If the measured AAB is above ~70 MB, the size
  delta is re-examined (the likely cause would be R8 not stripping a
  library, not the app code).

## Crash / ANR reporting (T028, FR-832)

- **Crash record: Google Play vitals** (Android vitals → Crashes and
  ANRs), live from the first beta (plan §3.9). Crash-free sessions are
  **quoted from Play vitals, never estimated** — a release is judged
  on the vitals number, not on a feeling.
- **Blocker (open):** Play vitals is only accessible once the app is
  in Play under the owner's account — the Play account type (personal
  vs organization) is still undecided (OQ-1, open since 2026-11-26).
  Until the account exists and the app is in a Play track, there is no
  vitals record to quote. If the first beta runs before the Play
  account is decided, the gate records the chosen interim tool and
  why (this task does not invent one).
- Rollout stop threshold: 99.0% crash-free sessions on the rollout
  cohort (Decision 8.4-2) — see `logs/rollout-runbook.md`.

## MCP-SDK pin review (T029, FR-833)

- **Pinned:** `io.modelcontextprotocol:kotlin-sdk-server-jvm` **0.16.0**
  (`gradle/libs.versions.toml`, `libs.mcp.sdk`; used by `:mcp`).
- **Latest stable (checked 2026-11-30):** **0.16.0** — Socket.dev
  package page (version 0.16.0, published 2026-10-27) and modelmoot
  ("Latest release: 0.16.0, published 2026-10-27") agree. The pin is
  current.
- **Upgrade due? NO.** The pinned version IS the latest stable.
  No upgrade, no deferral — nothing to decide.
- **Next quarterly review:** 2027-02-28 (per the catalog comment,
  spec FR-721). The review is repeated at every release; an
  unreviewed pin never ships.
- **Note:** the lane plan (G5) expected T029 to be N/A because Phase 7
  had not landed the SDK when the plan was written (2026-11-28). Phase
  7 has since landed (spec 011, gate CLOSED 99/100) and the pin IS in
  the catalog — so this is a real review, not an N/A. Recorded here
  with the reason.

## What this lane did NOT do (explicit)

- No Gradle build/test run in this lane (parent builds on the VPS).
- No owner key created or claimed. No production signing claimed.
- No changelog entry content (the first entry is written at the
  Alpha gate — see `CHANGELOG.md`).
- No Play account, privacy-policy URL, or signing-key custody
  decision — those are owner questions (OQ-1, OQ-3, OQ-4).

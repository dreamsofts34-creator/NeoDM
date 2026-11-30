# Readiness Checklist — NeoDM (spec 012, US-8.13 / FR-834)

**Date:** 2026-11-30 | **Lane:** 8.3/8.5 (T035) | **Rule (FR-834):** one
red item blocks the release. Every item names its evidence. An item is
GREEN only with evidence attached; OPEN means the work or the
measurement is still missing, with the blocker named.

## A. Quality gates (5) — docs/plan.md "Quality gates"

| # | Gate | State | Evidence / blocker |
|---|---|---|---|
| 1 | **Tests:** unit + contract tests; architecture test (module boundaries intact) | OPEN | Prior gates green with proofs: spec 008 (576 tests), spec 009, spec 010, spec 011 (1,194/1,203, proof `specs/011-phase-6-7/proof.md`). The spec 012 combined gate has **not run** — this spec's build is in progress. |
| 2 | **Heal-ready:** new module/feature registers a `ModuleDescriptor`, reports health, failure scenarios tested via FaultInjector | GREEN (for what exists) | 011 gate Chunk 10: `ModuleSetTest`, 11 modules registered. The 012 addition (torrent `ModuleDescriptor`, T076) is 9.2 work, after the 9.1 gate — not this chunk's to prove. |
| 3 | **Perf-budget:** Macrobenchmark / jank / memory budget unbroken; new feature seen on a low-end device | OPEN | `perf-budgets.md` targets are uncalibrated (install size + idle memory TBD); the reference-device measurement is 8.2 (T048), which needs a phone. No measurement exists yet. |
| 4 | **Permissions:** no new permission / FGS type without justification (Play) | GREEN | This lane's audit: `play-permissions-audit.md` (T030) — every permission + the single `dataSync` FGS type justified; forbidden three absent. Open sub-items (FGS demo video, v1.2 `specialUse` question) are recorded there and block submission, not the audit. |
| 5 | **Docs:** plan / architecture / features state the real situation; "doesn't work" is written down | GREEN | This log set (T030–T036, T041–T042) + `known-issues.md` state the real situation, including what is open. |

## B. Gates

| Item | State | Evidence / blocker |
|---|---|---|
| Chaos gate (8.2, T045–T047: worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, browser-process kill, module `start()` throw) | OPEN | On-device; needs a phone. No chaos run has happened for this release. |
| Perf gate (8.2, T048: `:macrobenchmark:connectedCheck` on the reference device) | OPEN | Needs the reference device + the release build from 8.4. |
| Browser gate 4.11 (owned by the Phase 4 spec) | OPEN | Current state per `specs/010-phase-4-5/logs/browser-release-gate.md`: OFF, no flip. 8.2 requires its pass; it does not run it. |

## C. Play declarations complete

| Item | State | Evidence / blocker |
|---|---|---|
| Permissions audit (T030) | DONE | `play-permissions-audit.md`. |
| Data safety form (T031) | DONE (draft) | `play-data-safety-form.md` — ready to copy into the Play Console. |
| Privacy policy (T032) | DONE (draft) | `privacy-policy.md` — ready to host. **Live URL missing (OQ-4):** the in-app link is the placeholder `https://dreamsofts.example/privacy`. Owner action: provide the real URL. |
| Listing / IP review (T033–T034) | DONE (review) | `play-listing-review.md` — copy drafted + reviewed; screenshots + FGS video still to capture from the release build. |
| Play account (OQ-1) | OPEN — **owner decision** | Personal vs organisation, open since 2026-11-26. Blocks the submission itself, the beta track, Play vitals (T028), and the Alpha 14-day closed-test clock. |
| Crash reporting / Play vitals (T028, owned by the 8.4 lane) | OPEN — blocked on OQ-1 | No Play account → no Play vitals. Crash-free-sessions quoting rule (quoted from the record, never estimated) is recorded here; the record itself does not exist yet. |

## D. Signed release build run on the reference device

| Item | State | Evidence / blocker |
|---|---|---|
| Signed release build exists | OPEN | The 8.4 lane is running in parallel. `build-logic` still carries the placeholder (`versionCode = 1`, `versionName = "0.1.0-alpha"`); no `signingConfigs`, no R8 config yet. No `.aab` exists under `app/build/outputs/`. |
| Release build run on the reference device | OPEN | Blocked on the signed build + a phone. |
| Safe Mode + diagnostics export verified on the release build (T027, wired here) | OPEN | Blocked on the release build. They are the recovery path if a rollout goes wrong, so they are verified *before* the rollout starts. |

## E. Rollback plan ready

| Item | State | Evidence / blocker |
|---|---|---|
| Rollout runbook (T026, owned by the 8.4 lane) | OPEN | Not written yet (8.4 lane). Must name staged percentages, the 99.0% crash-free-sessions stop threshold with its Play vitals source, who stops the rollout, and the rollback steps (halt → assess → fix or revert). |

## F. Known-issues list updated

| Item | State | Evidence / blocker |
|---|---|---|
| Known-issues list (T036) | DONE | `known-issues.md` (this lane) — browser-compat limits, ladder limits, 27 open rows, carried defects, platform notes. Updated at every release. |

## G. Platform checks (US-8.14 / FR-836–FR-841)

### T037 — 16 KB alignment (FR-836)

| Item | State | Evidence / blocker |
|---|---|---|
| APK Analyzer check on the release AAB (every native library 16 KB-aligned) + 16 KB emulator smoke test | **PENDING on the 8.4 lane** | **No release AAB exists yet** (see §D). No AAB was invented for this check. When the 8.4 lane produces the AAB, run APK Analyzer on it and the 16 KB emulator smoke test, and record the outputs here. |

### T038 — Edge-to-edge + predictive back (FR-837)

| Item | State | Evidence / blocker |
|---|---|---|
| Edge-to-edge insets + predictive back on the Compose screens (browser, dialogs) on Android 15+ | OPEN | **Code review (2026-11-30): no `enableEdgeToEdge()`, no `WindowInsets` handling, and no `BackHandler` / `OnBackPressedDispatcher` usage found anywhere in `app/src/main/java/` (nor in `feature-browser` / `feature-downloads`).** The manifest has no `enableOnBackInvokedCallback` attribute. Target SDK is 36, so edge-to-edge is platform-enforced — content may draw under system bars until insets are handled. This is a likely defect to fix before the device check, not a pass. Device check on Android 15+ still required. |

### T039 — Boot / restart (FR-838)

| Item | State | Evidence / blocker |
|---|---|---|
| Queue state after reboot matches the ladder (resume notification / WorkManager re-schedule, no FGS start, no auto-start) | CODE-VERIFIED; device check OPEN | **Code read:** `BootReceiver` / `BootHandler` (`app/.../execution/BootReceiver.kt`) — on `BOOT_COMPLETED` it re-schedules the last chunk via `WorkChunkHost.start()` (KEEP, a no-op when WorkManager already holds it) and posts a resume notification. It holds **no engine reference** — "by construction it cannot start a download". The queue survives in Room; the user resumes with a tap. Matches the ladder. A real reboot on a phone is still required to close this. |

### T040 — Storage destination (FR-839)

| Item | State | Evidence / blocker |
|---|---|---|
| SD card / SAF folder publish + open/share via `FileProvider` / MediaStore URI (never a raw path), clean error when space runs out | PARTLY CODE-VERIFIED; device check OPEN; SD/SAF custom destination NOT PRESENT | **MediaStore path — verified in code:** `MediaStorePublisher` (`core-engine/.../Publisher.kt`) publishes into `MediaStore.Downloads` with `IS_PENDING = 1`, `DISPLAY_NAME`, `MIME_TYPE` — a MediaStore URI, never a raw path. **Free-space preflight — verified in code:** `SpacePreflight` (`EngineImpl.kt`) fails `OUT_OF_SPACE` before any segment is fetched. **SD / SAF custom destination — NOT a feature in this build:** zero hits for `DocumentFile`, `ACTION_OPEN_DOCUMENT_TREE`, `FileProvider`, or `getUriForFile` anywhere in `app/` or `core-engine/`. The app publishes to MediaStore `Downloads/` only. If the owner wants a custom SD/SAF folder, that is new work, not a verification gap. Device check of the MediaStore path still required. |

### T041 — Per-app language (FR-840)

| Item | State | Evidence / blocker |
|---|---|---|
| `localeConfig` (Urdu/English/Arabic, RTL where it applies) honoured | VERIFIED (as shipped: English only) | **Code read:** `app/src/main/AndroidManifest.xml` references `@xml/locales_config`; `locales_config.xml` lists **only `en`**, with the comment "Shipped copy is professional English only — no Urdu/Arabic translations in this spec; the config exists so a locale can be added later without a manifest change." (Lane plan G6 — the spec's Urdu/English/Arabic premise is stale.) `en` is honoured by the platform config. **Urdu/Arabic are NOT shipped and are not this spec's to invent** — translations need a separate owner decision. RTL applies to nothing shipped (English is LTR). |

### T042 — Monetisation-ready hooks (FR-841)

| Item | State | Evidence / blocker |
|---|---|---|
| `Pro`-gated features sit behind separable feature flags; no billing SDK present (G-37) | VERIFIED | **Grep (2026-11-30):** zero hits for `isPro` / `proGated` / `ProGated` / `billing` in `app/src/main/java/`, `core-engine/src/main/java/`, `core-data/src/main/java/`; zero hits for firebase / crashlytics / analytics / sentry / bugsnag / billing in `gradle/libs.versions.toml`. **No `Pro`-gated feature exists yet and no billing SDK is present** — the requirement is vacuously satisfied. Any future `Pro` feature must sit behind a separable feature flag; that is a rule for the feature's own task, not a change here. |

## H. Verdict

**The release is BLOCKED.** Red items: the spec 012 combined gate has
not run; perf / chaos / browser gates are unmeasured; no signed release
build exists; the rollout runbook is unwritten; the Play account, the
real privacy-policy URL, screenshots, and the FGS video are missing;
T037 (16 KB), T038 (edge-to-edge), T039 (reboot), and the T040 device
check are open. Green items: the Play pack documents (audit, data
safety, policy, listing review), the known-issues list, the permissions
quality gate, the docs quality gate, the boot code path, the MediaStore
publish path, the free-space preflight, the English-only locale config,
and the no-billing-SDK state. Nothing on this checklist was claimed
without evidence.

## Release build — Alpha 1.0.0-alpha.1 (2026-11-30, built 09:57 PKT, VPS)

- **Build:** `:app:assembleRelease` + `:app:bundleRelease` — BUILD SUCCESSFUL (33s, 5th attempt). Version 1.0.0-alpha.1, versionCode 1,000,001.
- **Sizes (MEASURED):** APK 13,164,000 bytes (~12.6 MB), AAB 13,739,726 bytes (~13.1 MB). Far below the 8.4 estimate (40–60 MB) — R8 full mode + resource shrinking + the Netty QUIC desktop-native exclusion worked. Debug was 115 MB.
- **Signing:** DEV-SIGNED (dev keystore, alias neodm-dev) — NOT production. Owner key needed before any Play release (OQ-3). APK verified: v2 signature scheme true.
- **T037 16 KB alignment:** `zipalign -c -v 16384` — all 4 native libs OK (arm64-v8a + armeabi-v7a, libandroidx.graphics.path.so + libdatastore_shared_counter.so). Resource files (.png, resources.arsc) are not 16 KB-aligned — expected, only .so files need it. Emulator smoke test NOT run (no emulator on the VPS) — owner-side on his device.
- **Dex:** 2 dex files (classes.dex 10,149,136 + classes2.dex 984,732). 1,597 entries.
- **Release-build defects fixed by the parent (2026-11-30):** (1) baseline-prof.txt method rules lacked H/S/P flags (expandReleaseArtProfileWildcards failed) — both onCreate rules now HS. (2) R8 "Missing class" for Netty optional deps (tcnative, Log4J, OSGi, BlockHound, GraalVM, JFR, JMX, LDAP) — dontwarn rules added to proguard-rules.pro. (3) Dev keystore PKCS12: key password forced to equal store password — DEV_KEY_PASSWORD now equals DEV_KEYSTORE_PASSWORD in build-logic (the original mismatch made signing fail even though the keystore opened fine). (4) Config-cache incompatibility in generateDevReleaseKeystore — release builds run with --no-configuration-cache (follow-up: make the task config-cache compatible).
- **Compile defects fixed by the parent (2026-11-30):** checkpointCoordinator threading (streamIntoSegment/fetchSegmentSlice/handleRangeIgnored) + CheckpointMicrobenchmark DownloadEntity params (partPath/createdAt/updatedAt).
- **1 GiB A/B measurements:** NOT run yet — the parent runs them on the VPS after handover (CheckpointCostHarnessTest). The build ships all three candidates wired in (all-on by default); keep-or-revert follows the numbers.

# Compile check for 4.1 (T026) — lane 4A

**Date**: 2026-11-28 ~04:30 PKT (deadline 5am PKT). **Status: PARTIAL —
code complete, full compile NOT green.** The lane ran out of quiet VM time:
every build attempt in the last ~4 h was killed by the environment (shared
sandbox daemon-stop / journal-lock collisions, then host-build OOM kills on
a 7.9 GB VM shared by 5 lanes), never by a lane-4A code error after the
fixes below. The combined Phase 3+4 gate MUST run the quickstart §1 three
commands first (in a quiet VM) before any test execution.

## What is proven green (host builds, same Gradle tasks)

- `:core-engine:compileDebugKotlin` — green (incl. T010 `EnqueueRequest`
  extension). `:core-data:compileDebugKotlin` — green (incl. T011 migration
  v3→v4; **`4.json` generated and committed** at
  `core-data/schemas/com.dreamsofts.neodm.data.NeoDMDatabase/4.json`,
  version 4, identity hash `46789456e38eee0fb72e18b2510528a9`;
  `playlist_segments` 9 columns, composite PK
  (downloadId, segmentIndex), index `index_playlist_segments_downloadId`;
  `site_rules` host PK; `downloads.liveRecording` present).
  `:core-network:compileDebugKotlin` — green. `:core-runtime:compileDebugKotlin`
  — green. `:harness:compileKotlin` — green (incl. T035).
  `:feature-browser:kspDebugKotlin` — ran (Room codegen for `BrowserDb`).
- No lane-4A file has produced a compile error in the final runs
  (host9/host11/host13). The two 4.1 errors seen earlier were fixed:
  `WebViewCompat.setProfile` takes a profile NAME, not a `Profile`
  (fixed before compile; API verified by `javap` against the resolved
  webkit 1.18.0 AAR, licence Apache-2.0 verified from the resolved POM —
  see `logs/dependency-check.md`).

## What is NOT proven (gate must do first)

- `:feature-browser:compileDebugKotlin` — never completed. Last real
  errors (host14, 25 total): (1) MY missing `:core-data` dependency —
  **fixed** (added `implementation(project(":core-data"))` to
  `feature-browser/build.gradle.kts`); (2) AIDL — `IBrowserService`
  unresolved, `compileDebugAidl` NEVER appears in any build log
  (see below); (3) lane 4B's in-progress code — `BrowserChrome.kt`
  (Compose scope mismatch), `LinkRefreshFlow.kt` (refresh signature +
  `onFirst`), `TabSwitcher.kt` (missing `override`s). Lane 4B must fix
  (3) before the module can go green; the gate re-runs after that.
- `:feature-extractor:compileDebugKotlin`, `:app:compileDebugKotlin`,
  all `compileDebugUnitTestKotlin` / `compileTestKotlin`,
  `assembleDebug` — never reached (builds died earlier).
- `BrowserDb` schema `1.json` — NOT generated yet (feature-browser KSP
  never re-ran after the final code state). The gate's first successful
  `:feature-browser:compileDebugKotlin` generates it under
  `feature-browser/schemas/` — **copy it into the real tree immediately**
  (rsync `--delete` wipes it from the build copy on the next run).

## AIDL — open question for the gate (contracts §1.3 contingency)

`IBrowserService.aidl` exists at
`feature-browser/src/main/aidl/com/dreamsofts/neodm/browser/IBrowserService.aidl`
(standard location, correct package). No build log ever shows a
`compileDebugAidl` task, and no generated stub exists in any build dir.
The library convention plugin does not disable AIDL. Either AGP 9.9.2
needs an explicit `buildFeatures.aidl = true`, or AIDL is no longer
compiled by the plugin. **Do not silently switch transports** — the gate
reports the finding; if AIDL truly does not run, the transport decision
goes back to the parent/spec (a hand-written `Binder`/`onTransact` is the
standard AIDL-free alternative, but it is a design change, not a quiet
substitution). `BrowserProcess.kt` / `BrowserService` are written against
the AIDL stub and will not compile until the stub is generated.

## Decisions recorded (owner-delegated)

- **T023 starter**: `feature-browser` is registered with a documented
  no-op starter. The Supervisor reports a module with no starter as
  FAILED (never silently skipped — `Supervisor.kt:184-189`), so the
  plan's "register none" is conditional on the Supervisor not requiring
  a starter, and it does. `safeModeEligible=false`.
- **T024**: `browser` destination added to the debug NavHost behind
  `browser_enabled`, additive-only. Moves into Phase 3's token nav
  (009 T005) when that lands.
- **T018/T025**: `:browser` process manifest entries (service +
  activity, both `android:process=":browser"`, exported=false) in one
  pass. No CAMERA / RECORD_AUDIO / ACCESS_FINE_LOCATION (those are
  T074, lane 4B).

## Build environment note (why the sandbox route failed)

Three sandbox attempts died on shared-resource collisions (journal-cache
lock, daemon-stop from other lanes' `run-build.sh` — the script stops the
shared host daemon). The host route (`~/toolchain-scratch/lane-4a-build`,
private `GRADLE_USER_HOME`, warm cache copy, `--no-daemon`) worked
mechanically but the VM (7.9 GB, 5 lanes) OOM-killed 4 of 7 host runs.
Root causes found along the way: (1) `JAVA_TOOL_OPTIONS` is EMPTY in a
plain exec shell — host Gradle needs
`-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=...` or the
client↔daemon loopback connection fails (this also explains lane 3-b's
two failed host attempts); (2) the proxy password rotates — `gradle.properties`
proxy props must be refreshed from live env immediately before the build
(stale password → "Unsupported or unrecognized SSL message"); (3) every
rsync wipes copy-only `gradle.properties`/`gradlew` tweaks — re-apply
after each rsync; (4) rsync `--delete` wipes generated schema JSONs —
4.json was generated, wiped, and regenerated (see above).

## Cross-lane fixes applied by this lane (for review)

Three one-line compile unblocks in shared/Phase 3 code, each commented
in place — see `logs/compile-4-2.md` for the list. None changes behaviour.

# Compile check for 4.2 (T036) — lane 4A

**Date**: 2026-11-28 ~04:30 PKT (deadline 5am PKT). **Status: PARTIAL —
code complete, full compile NOT green.** Same environment story as
`compile-4-1.md`: sandbox collisions, then host-build OOM kills. The
combined Phase 3+4 gate MUST run the quickstart §1 three commands first
(in a quiet VM) before any test execution.

## What is proven green

- `:harness:compileKotlin` — green, including T035 (`MediaScenarios`,
  `HarnessRequest.cookie`, the three adapters, the
  `/cookie-gated-page/page` dispatch exemption, `Main.kt` wiring).
  `ScenariosDocTest` is safe: the new scenario is an extra (never in
  `FIRST_LIST`, `EXPECTED_COUNT` stays 28) and its `SCENARIOS.md` entry
  is a `###` heading under a non-matching `##` section.
- `:core-engine:compileDebugKotlin` — green (T010 `EnqueueRequest` +
  `EngineImpl.enqueue` row copy). `:core-data:compileDebugKotlin` —
  green (T013 seven browser settings keys).
- No lane-4A 4.2 file has produced a compile error. `DownloadCapture`
  (RFC 5987 `filename*=` → quoted → bare) and `BlobDownload`
  (classifier + handler) are pure Kotlin, JVM-testable; their tests
  (`DownloadCaptureTest`, `BlobDownloadTest`) are written, compile-check
  pending with the rest of the test sources.

## What is NOT proven (gate must do first)

- `:feature-browser:compileDebugKotlin` — see `compile-4-1.md`
  (AIDL + lane 4B errors). `:app:compileDebugKotlin` (incl.
  `BrowserBridge` + the `CaptureSink` Hilt binding) and all
  `compileDebugUnitTestKotlin` / `compileTestKotlin` + `assembleDebug`
  — never reached.
- `BrowserDb` schema `1.json` — not generated yet (see `compile-4-1.md`).

## Design decisions recorded (owner-delegated)

- **T032 wiring**: `CaptureSink` fun interface in `:feature-browser`;
  `SystemWebViewEngine` takes an optional `captureSink` and submits the
  assembled capture on its scope. The `BrowserDownloadListener` observes
  (UI display); the sink enqueues — the UI must never enqueue from the
  listener (double-enqueue). `:app`'s `BrowserBridge` implements the
  sink (`addWithCookies`, 2-min timeout, requires `sourceType=BROWSER`)
  and is bound as the `CaptureSink` in `AppModule`.
- **Cookie values**: `cookieRef` stays null until the Phase 3.6
  Keystore+Tink store exists. The engine must NOT build a ref from a
  `cookiesForTab` value. Until 3.6, a login-protected capture enqueues
  without a session and 403s honestly. Enforced by the grep-backed test
  in `DownloadCaptureTest` (no `CredentialRef(cookie…` construction,
  no cookie value in request/row/log).
- **Blob bytes gap (NAMED, not hidden)**: the engine cannot fetch
  `blob:`/`data:` URLs (`transportForScheme` rejects non-http/https/ftp/
  ftps). `BlobDownload.handle` returns the bytes to the caller
  (`BytesReady`) for the 4.6 UI to save; no row, no silent fake. A
  future engine "add bytes" seam would turn `BytesReady` into an
  enqueue. T033's "→ enqueue" wording could not be implemented as
  written; the classifier + `NotSupported` path are the gate-verifiable
  behaviours.
- **T035 harness gap (settled with code)**: `HarnessRequest` carried no
  headers, so a cookie gate was impossible without a model change. This
  lane added `cookie: String? = null` (defaulted, so the one named-arg
  test construction still compiles) + populated it in all three adapters
  (Ktor, h2-only, tls-both). The cookie value is never written to the
  request log.

## Cross-lane fixes applied by this lane (for review, all one-line)

1. `core-network/.../DownloadHttpClient.kt:54` — `create()` built the
   client into `builder` but never returned it ("Missing return
   statement"). Added `return builder` (sibling `createProbeClient`
   returns the same way).
2. `core-network/src/test/.../NetworkModuleTest.kt:27` — Phase 3's DoH
   wiring changed `provideDownloadClient` to a required
   `Optional<Dns>`; the Phase 1 test called it with no argument.
   Now `provideDownloadClient(Optional.empty())` (+ import).
3. `automation/build.gradle.kts` — `DownloadCommands` imports
   `com.dreamsofts.neodm.network.ProbeResult` but `:automation` had no
   `:core-network` dependency. Added
   `implementation(project(":core-network"))`.
4. `feature-browser/build.gradle.kts` (own module, not cross-lane) —
   added `implementation(project(":core-data"))`: `DownloadCapture` /
   `BlobDownload` use `SourceType`, which `:feature-browser` could not
   see (`core-engine` exposes `core-data` as `implementation`, not `api`).

Each fix is commented in place ("Lane 4A compile unblock"). None changes
behaviour. The owning lanes should review them; the gate re-verifies.

## Follow-ups for the gate / later lanes

- T024/T032 UI wiring follow-ups (009's token nav + probe-card add-flow)
  are recorded in `logs/phase3-dependency.md`.
- The `bytes → enqueue` gap (above) needs an engine seam decision
  before 4.6 wires blob saves; the session-cookie handoff needs the 3.6
  store.
- `MediaScenarios.kt` is the shared file: lane 4B's T038 (SC-4.5) and
  T095 (500-image gallery) append there.

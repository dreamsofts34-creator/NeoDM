# Browser leftovers — re-audit R-2 (A9) + R-7 — 2026-12-03

Fix lane for NeoDM Spec 025, closing the two small browser-core
gaps the FINAL re-audit found
(`proof-reaudit-browser-core.md` §R-2/R-7). No push, no CI, no
SSH/VPS. Clean-room: 1DM logic reimplemented in NeoDM's own code;
no 1DM code/strings/assets copied.

## Scope compliance

Edited only: `RequestPipeline.kt` (R-2), `WebViewSettingsApplier.kt`
(R-7), the two affected test classes, the two affected checklist
rows in `1dm-parity.md`, and this proof file. NOT touched:
`FulgurisBrowserHost.kt`, `MainActivity.kt`, `EngineImpl.kt`,
`WebPageClient.kt`, `JsBridge.kt`, `DocumentStartScripts.kt`.

## R-2 (P2) — A9 subdocument heuristic misclassified non-XHR HTML fetches

### Root cause (verified in code before fixing)

`RequestPipeline.isSubdocumentRequest` (`RequestPipeline.kt:387`,
pre-fix) classified a non-main-frame, non-XHR-consumed request as
a subdocument whenever its `Accept` header contained `text/html`
or its URL extension mapped to `DOCUMENT`. A real iframe navigation
and a fetch/XHR for an HTML resource look identical to that test:
both send `Accept: text/html` and both can carry an `.html` URL.
The XHR-consumed flag only covers requests the §3.1 AJAX script
already captured — a worker fetch, a fetch issued before the
document-start script installs, or a prefetch-style HTML fetch is
never marked, so it read as an iframe. User-visible effect (as the
re-audit stated): a blocked one was answered with `noopframe`
instead of the CORS empty `text/plain`, and a non-blocked one was
recorded/typed as DOCUMENT for the engine decide and the sniffer.
No fix lane had ever listed A9 and no proof mentioned it — confirmed
by grep over the spec proofs before editing.

### Fix — the platform destination decides

`isSubdocumentRequest` now decides in this order (the 1DM
internals are undecoded, §28.2, so this is the behavioural
equivalent — and the platform's own destination, which is what
1DM's name `isPlatformHtmlSubDocumentRequest` points at):

1. **`Sec-Fetch-Dest`** (Fetch Metadata; Chromium stamps it on
   every request and it reaches `shouldInterceptRequest` in the
   request-headers map — a Chromium bug log shows `Sec-Purpose`
   arriving through the same map, and the map is the full request
   header set): `iframe` / `frame` / `nested-document` is a real
   subdocument; any other present value — `empty` for fetch()/XHR,
   `document` for a navigation, `script` / `image` / `worker` / …
   — is definitively NOT one, whatever the Accept header says.
2. **`Sec-Fetch-Mode`** when the destination is absent: `navigate`
   is a (sub)document navigation; fetch/XHR use `cors` /
   `no-cors` / `same-origin`.
3. **Legacy fallback** when neither Fetch Metadata header is
   present (older WebViews): Accept `text/html` or a DOCUMENT
   extension, unchanged. Still best-effort there — without the
   platform signal a `text/html` fetch cannot be told apart — but
   no worse than before, and modern WebViews always stamp the
   destination.

Deliberate non-choices, documented in the function KDoc: the HTTP
method is NOT consulted (a form POST targeted at an iframe is a
genuine subdocument load); `X-Requested-With` is NOT consulted
(fetch never sets it, and the AJAX script does not add it).
New `RequestPipeline` companion constants `HEADER_SEC_FETCH_DEST`
/ `HEADER_SEC_FETCH_MODE`; header lookup reuses the existing
case-insensitive `requestHeader` helper. Step 14 needed no change:
it already answers `noopframe` vs CORS-empty from the
`isSubdocument` flag, so the fix flows through to the blocked
response automatically.

### Tests (6 new, all in `RequestPipelineTest`, step-9 section)

- HTML fetch with `Accept: text/html` + `Sec-Fetch-Dest: empty`
  → NOT a subdocument (the core regression).
- Iframe load, `Sec-Fetch-Dest: iframe`, extension-less URL, no
  Accept header → subdocument (destination alone classifies).
- `Sec-Fetch-Dest: frame` and `nested-document` → subdocuments.
- `Sec-Fetch-Mode: navigate`, destination absent → subdocument.
- `Sec-Fetch-Mode: cors` + `Accept: text/html`, destination
  absent → NOT a subdocument.
- Blocked HTML fetch (`Accept: text/html` + dest `empty`, engine
  blocks with no own response) → CORS empty `text/plain` with
  `Access-Control-Allow-Origin: *`, NOT `noopframe` (the
  user-visible consequence, end to end through step 14).

The three pre-existing step-9 tests (Accept header, `.html`
extension, image + XHR-consumed) pass unchanged — the legacy
fallback preserves them exactly. No test was weakened, deleted,
or skipped.

## R-7 (P2) — iOS UA read as macOS in the Sec-CH-UA platform hint

### Root cause (verified in code before fixing)

`WebViewSettingsApplier.getClientHintPlatformValue` checked
`"Macintosh" || "Mac OS X"` BEFORE the iPhone/iPad/iPod tokens.
A real iOS UA contains `"like Mac OS X"`
(`Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) …`), so
it returned `"macOS"` for the `sec-ch-ua-platform` hint. The
sibling derivation `platformValueFromUa`
(`utils/UserAgent.kt:92-98`) already checks iOS first — the two
derivations disagreed. Reachable only with a custom iOS UA
(NeoDM is Android-only) — hence P2.

### Fix

One reorder in `getClientHintPlatformValue`
(`WebViewSettingsApplier.kt`): the iPhone/iPad/iPod check now
comes before the Macintosh/Mac OS X check, with a comment
explaining why. No other order change (Windows first, Android /
Linux after, fallback `"Android"`). Grep confirmed this was the
only wrong copy: `UserAgent.kt` was already correct.

### Test

The existing test `client hint platform values match the 1DM
table` in `WebViewSettingsApplierTest` ENCODED the bug — it
asserted `"macOS"` for a real iPhone UA with a comment claiming
"1DM checks Mac OS X before iPhone". That expectation was
corrected to `"iOS"` and the comment rewritten (this is a fix to
a wrong expectation, not a weakening — the test still asserts
the same case set, one expectation corrected to the fixed
behaviour), plus an added iPod assertion
(`iPod touch; … like Mac OS X` → `"iOS"`). macOS, Windows,
Android, Linux and null/blank expectations are untouched.

## Verification

Scoped run only (the two affected classes), shared-daemon rule
(`-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, `--offline`),
first attempt green — no journal-lock retry needed:

```
./gradlew :fulguris-core:testDebugUnitTest \
  --tests "com.dreamsofts.neodm.fulguris.pipeline.RequestPipelineTest" \
  --tests "com.dreamsofts.neodm.fulguris.view.WebViewSettingsApplierTest" \
  -Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp \
  --offline
```

Log: `~/workspace/gap-browser-leftovers-run1.log`
(`BUILD SUCCESSFUL in 28s`).

Counts parsed from the JUnit XML with ElementTree (never regex),
XML 4 s old at parse:

| Class | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `RequestPipelineTest` | 60 | 0 | 0 | 0 |
| `WebViewSettingsApplierTest` | 37 | 0 | 0 | 0 |
| **Total** | **97** | **0** | **0** | **0** |

`@Test` counts in the source files match the XML exactly
(60 / 37). All 6 new step-9 tests pass by name in the XML; the
corrected client-hint platform test passes. Pre-existing
`RequestPipelineTest` count was 54 before this lane (the 51 cited
in older proofs predates later lanes' additions) + 6 new = 60.

## Checklist rows updated (`1dm-parity.md`)

- §2 Step 9 row — appended the 2026-12-03 note (destination
  classification + `RequestPipelineTest` 60/0).
- §1 Step 11 (Sec-CH-UA hints) row — appended the 2026-12-03
  note (iOS-before-Mac reorder + `WebViewSettingsApplierTest`
  37/0).

## Files changed

- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/pipeline/RequestPipeline.kt`
  — `isSubdocumentRequest` rewritten (destination → mode →
  legacy fallback) + `HEADER_SEC_FETCH_DEST` /
  `HEADER_SEC_FETCH_MODE` constants.
- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/view/WebViewSettingsApplier.kt`
  — `getClientHintPlatformValue` iOS-before-Mac reorder.
- `fulguris-core/src/test/java/com/dreamsofts/neodm/fulguris/pipeline/RequestPipelineTest.kt`
  — 6 new step-9 tests.
- `fulguris-core/src/test/java/com/dreamsofts/neodm/fulguris/view/WebViewSettingsApplierTest.kt`
  — corrected iPhone expectation (macOS → iOS), rewritten
  comment, added iPod assertion.
- `specs/025-1dm-logic-parity/1dm-parity.md` — §2 step 9 and §1
  step 11 rows annotated `done — 2026-12-03` with test counts.
- `specs/025-1dm-logic-parity/proof-gap-browser-leftovers.md`
  — this file.

## Residual / open

- Legacy fallback only: on a WebView that omits both Fetch
  Metadata headers, a `text/html` fetch still reads as a
  subdocument — unavoidable without the platform signal, and no
  worse than the pre-fix behaviour. Modern Chromium WebViews
  stamp `Sec-Fetch-Dest` on every request.
- No phone/device verification (standing rule — the owner's
  phone verdict remains the final gate).

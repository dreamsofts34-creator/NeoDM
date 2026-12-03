# Proof — relay activation, final production line: host `getAjaxOverrideMode` override

Date: 2026-12-03. Lane: one-line host fix (re-audit R-2/R-3 P1). Spec: 025
(1DM-logic parity), checklist `1dm-parity.md` §3 row 124 — was `partial`
(relay-activation lane, `proof-gap-relay-activation.md`), now `done`.
This is the fenced one line that lane left for the parent / one-liner
lane. No VPN/DNS touched; this is NOT K4's VPN relay.

## The fix (one line, verbatim as specified)

`FulgurisBrowserHost.NeoDomainSettings`
(`app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt:931-932`),
immediately after the `getPopupOverrideMode` override (:921-922):

```kotlin
override fun getAjaxOverrideMode(domain: String): Int =
    siteSettings(domain).ajaxOverrideMode
```

No adaptation was needed: the neighbouring overrides use exactly this
shape. `siteSettings(host)` (`:828-829`) is non-null — it returns
`SiteSettingsResolver.resolve(canonicalPermissionHost(host), siteSettings)`,
a `SiteSettings` (never a nullable/map lookup) — so
`siteSettings(domain).ajaxOverrideMode` is the same expression the
adjacent `getCacheIFrameUrlsEnabled` / `getAdditionalContentTypesInSniffer`
overrides use. A short KDoc was added above the line (same house style
as the popup override's KDoc: bit meanings, default 1, Batch J owns the
UI). Nothing else in the file was touched — no crash-lane region, no
popup transport, no editor-skip decision, no multi-select enqueue path.

Prerequisites (verified by the coordinator, re-confirmed while reading):
`SiteSettings.ajaxOverrideMode: Int = 1` (`BrowserChrome.kt:107`),
`BrowserPrefsStore` round-trips it (`:128`, `:177`),
`DomainSettings.getAjaxOverrideMode` carries the contract KDoc.

## Regression test (production host, not the seam fake)

`app/src/test/java/com/dreamsofts/neodm/neo/FulgurisBrowserHostEdgeStateTest.kt`
— new test `stored ajax override mode reaches the production host domain settings`.
It lives in the host test class, NOT `BrowserPrefsSiteSettingsTest`:
that class builds only a `BrowserPrefsStore` against its own DataStore
file and cannot reach the host implementation.

- Builds the production host (`FulgurisBrowserHost(app, state)`, `awaitReady`,
  `tabsReady` asserted), then drives the site-info sheet's production
  path `state.onSiteSettingsChanged("ajax-mode.example",
  SiteSettings(ajaxOverrideMode = 4))`, which refreshes the host's
  in-memory `NeoDomainSettings` cache synchronously.
- Reads the mode from the host's private `domainSettings` field via
  reflection (precedent: `FulgurisBrowserHandoffTest:427` reads
  `WebPageTab.serviceWorkerBridge` the same way — there is no public
  accessor, and the field is the exact object the production `JsBridge`
  reads per navigation via `JsBridge.getAjaxOverrideMode`).
- Asserts: stored site yields **4**; subdomain `sub.ajax-mode.example`
  inherits **4** (same `SiteSettingsResolver` walk as the other
  overrides); unset site yields **1**.

## Verification — Gradle scoped run, 20/0, attempt 1 GREEN

Scoped to the two affected classes only; `--offline --no-build-cache`;
shared 2048m daemon + `JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`;
fresh log `~/workspace/relay-host-line-app.log`
(`=== attempt 1 2026-12-03T03:08:46Z ===`, `BUILD SUCCESSFUL in 3m 15s`,
no journal-lock retry needed). JUnit XML parsed with ElementTree;
both XMLs 4.1 s old at parse time (fresh).

| Run (log) | Class | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| app, attempt 1 GREEN (`relay-host-line-app.log`) | `FulgurisBrowserHostEdgeStateTest` | 2 | 0 | 0 | 0 |
| app, attempt 1 GREEN | `BrowserPrefsStoreTest` | 18 | 0 | 0 | 0 |
| **Total** | | **20** | **0** | **0** | **0** |

`FulgurisBrowserHostEdgeStateTest` was 1 test before this lane; the new
one is listed by name in the XML (`stored ajax override mode reaches the
production host domain settings`). `BrowserPrefsStoreTest` holds its 18/0
baseline (incl. the relay-activation lane's 3 new tests).

Delta-testing only: no other class was run; the relay transport, Node
smoke (15/15), `JsBridgeTest` (48/0) and the store tests are unchanged
by this lane and were not re-run.

## What this completes / what is still open

- Row 124 is now `done`: the production host override exists, so
  `JsBridge.getAjaxOverrideMode` in production returns the stored
  per-site mode (4/5 when set) instead of the interface default 1 —
  the relay is no longer inert in production. The full chain is now
  proven end to end: store → `SiteSettings` → production
  `NeoDomainSettings` → `JsBridge` → relay object (Node R2/R10).
- Still open (unchanged from the relay-activation proof): **no
  per-site UI sets the field yet (Batch J, Beta.7)** — until then it
  is settable only via the store API / the site-info path; **no
  global default, no 1DM relay-eligibility predicate** (K4 territory).

## Files changed

- `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt`
  (one override + KDoc, :924-932)
- `app/src/test/java/com/dreamsofts/neodm/neo/FulgurisBrowserHostEdgeStateTest.kt`
  (reflection helper + 1 regression test)
- `specs/025-1dm-logic-parity/1dm-parity.md` (row 124: `partial` → `done`)
- This proof file.

No test weakened, deleted, or skipped. No push, no CI, no SSH/VPS.

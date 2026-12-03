# Proof — host one-liners lane (NeoDM Spec 025), 2026-12-03

Lane: apply the host one-liners left outstanding by F-BROWSER-SETTINGS
(B3 live path + Gap 12 skip lambda) and by F-SCRIPTS (Gap 4 cosmetic
injection wiring + WebRTC toggle reload). Tree head at lane start:
`5dcac84d`, 1.0.0-beta.6 build 8, CI GREEN. No push, no CI, no SSH/VPS
(per brief). Clean-room: reimplementation in NeoDM's own code; no 1DM
code/strings/assets copied.

All four changes are in one file only:
`app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt`
(+ no other file touched — no test, pipeline, settings, or engine file
was edited). No test was weakened, deleted, or skipped.

## Round 1 — B3 + Gap 12 (F-BROWSER-SETTINGS residuals)

### B3 — live browsing path uses the subdomain walk-up
`NeoDomainSettings.siteSettings(host)` (inner class, line ~814)
replaced the exact-host lookup with the resolver already live in
`BrowserPrefsStore.get`:
```kotlin
fun siteSettings(host: String): SiteSettings =
    SiteSettingsResolver.resolve(canonicalPermissionHost(host), siteSettings)
```
(replaces `siteSettings[canonicalPermissionHost(host)] ?: SiteSettings()`).
Import added: `com.dreamsofts.neodm.browser.SiteSettingsResolver`.
The `Map.plus` walk-up-loss trap the F-BROWSER-SETTINGS proof warned
about does not apply here: `refreshSiteSettings` still stores exact
rows in the plain map, and the walk-up happens at read time in
`resolve`, so edits cannot silently lose it. The `isUseForSubDomain()`
gate still belongs to Batch J (unchanged — the walk-up ships
without the gate, per the Batch A stub's design).

### Gap 12 — page-aware skip lambda
At the `FilterEngineAdBlock` construction (line ~323), next to the
kept 3-arg fallback:
```kotlin
skipTargetWithPage = { tabId, url, pageUrl, blocked -> adBlock.getUrlSkipTarget(tabId, url, pageUrl, blocked) },
```
The adapter prefers `skipTargetWithPage` when present
(`FilterEngineAdBlock.kt:128`), so production skips are now resolved
against the source page URL instead of the request URL as its own
page. The 3-arg `skipTarget` stays as the fallback.

### Round 1 test runs (scoped, delta-only; shared 2048m daemon)
Flags: `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`. Counts parsed
from JUnit XML with ElementTree; XML freshness verified by mtime.
Logs: `~/workspace/tmp/lane-host-core.log`, `lane-host-browser.log`,
`lane-host-app.log`. All three runs GREEN on attempt 1 (no
journal-lock contention hit this round).

| Run | Result | Counts (tests / failures / skipped) |
|---|---|---|
| `:fulguris-core:testDebugUnitTest` (FilterEngineAdBlockTest) | BUILD SUCCESSFUL | 13 / 0 / 0 |
| `:feature-browser:testDebugUnitTest` (AdBlockFacadeTest) | BUILD SUCCESSFUL | 12 / 0 / 0 |
| `:app:testDebugUnitTest` (BrowserPrefsSiteSettingsTest) | BUILD SUCCESSFUL | 4 / 0 / 0 |
| **Total** | | **29 / 0 / 0** |

Note on the round-1 `:feature-browser` run: Gradle reported the test
task up-to-date (82 tasks up-to-date), so its XML was the one written
by the sibling lane's run earlier the same day (01:38 UTC, 12/0) —
the code under that test had not changed between the two runs (the
round-1 host edits are in `:app`, not `:feature-browser`). Round 2
re-executed it fresh (`cleanTest` first) at the same 12/0, confirming
the count.

## Round 2 — Gap 4 + WebRTC reload (F-SCRIPTS residuals, proof-gap-scripts.md §5)

### Gap 4 — cosmetic injection wiring
At the same `FilterEngineAdBlock` construction (line ~325):
```kotlin
applyCosmetics = { pageUrl, evaluate -> adBlock.cosmetics.applyCosmeticFilters(pageUrl, evaluate) },
```
The client call site (`WebPageClient.onPageFinished`), the
`NetworkAdBlock.applyCosmeticFilters` seam, and the adapter
delegation (`applyCosmetics` ctor param, last on purpose) were all
built and tested by F-SCRIPTS; this line is what activates
production injection. Signature verified before wiring:
`CosmeticFilters.applyCosmeticFilters(pageUrl: String,
evaluateJavascript: (String) -> Unit)` matches the adapter param
`(String, (String) -> Unit) -> Unit`.

### WebRTC toggle reload
In host `onSiteSettingsChanged` (line ~672): the reload condition
now also fires when the per-site `blockWebRTCLeak` flag flips:
```kotlin
val webRtcLeakChanged =
    domainSettings.siteSettings(host).blockWebRTCLeak != settings.blockWebRTCLeak
// ...
var needsReload = adBlockOffChanged || webRtcLeakChanged
```
Read before `refreshSiteSettings` (same pattern as
`adBlockOffChanged`); the guard is injected at document start, so
without a reload a toggle change only reached the next document.
Desktop-mode handling and the single-reload shape are unchanged.
The player side of WebRTC stays Batch I (parity line 475, not
started) — untouched.

### Round 2 test runs (scoped, delta-only; same daemon flags)
`cleanTest` first on every module so every XML below is freshly
executed. Logs: `~/workspace/tmp/lane-host2-core.log`,
`lane-host2-browser.log`, `lane-host2-app.log`,
`lane-host2-app-siteinfo.log`. All GREEN on attempt 1.

| Run | Result | Counts (tests / failures / skipped) |
|---|---|---|
| `:fulguris-core:testDebugUnitTest` (FilterEngineAdBlockTest) | BUILD SUCCESSFUL in 12s | 13 / 0 / 0 |
| `:feature-browser:testDebugUnitTest` (AdBlockFacadeTest + CosmeticFiltersTest) | BUILD SUCCESSFUL in 14s | 12 / 0 / 0 + 6 / 0 / 0 |
| `:app:testDebugUnitTest` (BrowserPrefsSiteSettingsTest) | BUILD SUCCESSFUL in 1m | 4 / 0 / 0 |
| `:app:testDebugUnitTest` (SiteInfoSheetWebRtcTest + SiteInfoSheetSslTest) | BUILD SUCCESSFUL in 35s | 3 / 0 / 0 + 3 / 0 / 0 |
| **Total** | | **41 / 0 / 0** |

Fix rounds on the way (round 2, test invocation only — no
production or test code touched): the first `:app` run passed the
SiteInfoSheet filters with the wrong package
(`com.dreamsofts.neodm.neo.*` — the tests live in
`com.neodm.ui.screens`), so Gradle silently matched zero tests for
those two filters while the run still went green on
BrowserPrefsSiteSettingsTest alone. Caught by the missing XMLs at
count time; re-ran with the correct package (3/0 + 3/0, XMLs 3 s
old at parse). Lesson: a green `--tests` run proves nothing for a
filter that matched nothing — always confirm the XML exists.

## Checklist rows flipped (2026-12-03)

- §21 "Subdomain inheritance" (line 554): `not started` → done
  (walk-up live in both the store path and the live browsing path;
  Batch J still owns the `isUseForSubDomain()` gate).
- §2 step 13 (line 103): `partial` → done (host lambda applied;
  the 4-arg skip is now live end to end).
- §4 cosmetic rows (lines 283–284): `partial` → done (host
  `applyCosmetics` wiring applied; injection is live in production).
- §15 WebRTC row (line 451): note appended — the toggle now reloads
  the tab immediately via the `onSiteSettingsChanged` condition
  (row stays `partial`: the player side is still Batch I).

## Files changed (production)

| File | Change |
|---|---|
| `app/.../neo/FulgurisBrowserHost.kt` | B3: `siteSettings()` via `SiteSettingsResolver.resolve` + import; Gap 12: `skipTargetWithPage` lambda (3-arg kept as fallback); Gap 4: `applyCosmetics` lambda; WebRTC: `webRtcLeakChanged` in the `onSiteSettingsChanged` reload condition |

## Files changed (proof/checklist)

- `specs/025-1dm-logic-parity/proof-gap-browser-settings-host.md` (this file)
- `specs/025-1dm-logic-parity/1dm-parity.md` — 4 rows flipped (see above)

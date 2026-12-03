# Proof — Spec 025 gap fix: app chrome (Gap A SSL revocability + Gap B `configChanges`)

Lane: app chrome. Date: 2026-12-03. Tree: `~/workspace/project-neo`
(1.0.0-beta.6 build 8, CI GREEN at main head 5dcac84d — head taken from
the task brief; this VM's tree has no `.git` dir, so no push was made
and none was attempted). No CI run, no SSH/VPS use, no GitHub push.

## Gap A — "Always ignore SSL for this site" was not revocable (P1, §14)

### Root cause

`FulgurisBrowserHost.answerSslErrorAlwaysIgnore` (host, crash-lane-owned,
NOT touched) persists `ignoreSSLErrors = true` for the host and its
comment claims the flag is "revocable in the site-info sheet like any
per-site setting". That was false: `SiteInfoSheet.kt` exposed only 6
settings (JavaScript, third-party cookies, desktop, block ads, pop-ups,
text size) + 4 permission grants, and no `ignoreSSLErrors` row existed
anywhere in the UI. Once set, the site's SSL errors were ignored
forever (until data cleared).

### Fix

`app/src/main/java/com/neodm/ui/screens/SiteInfoSheet.kt` only:

- New "Ignore SSL errors" row, same shape as the other per-site rows
  (`SiteSettingRow` + `settings.copy(...)` through the existing
  `state.onSiteSettingsChanged` seam). Toggling it off clears the flag;
  toggling it on sets it. No `blockWebRTCLeak` row (Batch J scope) and
  no `httpsEverywhere` row (separate pipeline-consult fix) were added.
- When the flag is on, a one-line note reads: "SSL errors are ignored
  for this site. Turn this off to require valid certificates again."
  (own wording, no 1DM strings).
- Header + field-count comments updated (six → seven settings).

No host change was needed, and none was made: the seam already
existed. `onSiteSettingsChanged` (host) persists via
`prefsStore.set(host, settings)`, calls
`domainSettings.refreshSiteSettings(host, settings)` (which is what
`ignoreSslErrors(domain)` consults on the next SSL error), and updates
`state.siteInfoSettings` — so revoking takes effect for the next SSL
error on that site. The store round-trip was already covered by
`BrowserPrefsSiteSettingsTest` (`ignoreSSLErrors` round-trips; old rows
default it to false).

### Regression tests — `SiteInfoSheetSslTest` (new, 3 tests, Robolectric + Compose)

`app/src/test/java/com/neodm/ui/screens/SiteInfoSheetSslTest.kt`
(follows the existing `OmniboxLockSweepTest` compose-rule pattern):

1. `ssl row shows the ignore state when the flag is set` — row + warning
   note displayed when `ignoreSSLErrors = true`.
2. `tapping the ssl row revokes the ignore flag` — tap invokes
   `onSiteSettingsChanged` once with `ignoreSSLErrors = false` and all
   other fields unchanged.
3. `ssl row is shown with the flag off and tapping it sets the flag` —
   row displayed when off, no warning note, tap sets the flag.

## Gap B — `configChanges` did not match 1DM's list exactly (P2, §24)

### Root cause

`app/src/main/AndroidManifest.xml:147` (MainActivity) declared
`orientation|screenSize|screenLayout|keyboardHidden|smallestScreenSize|density|layoutDirection`
— missing `keyboard` and `uiMode`, adding `density|layoutDirection`.
Missing `uiMode` meant a dark/light change recreated the browser
activity instead of being handled in place. The second browser
activity, `com.dreamsofts.neodm.browser.BrowserActivity` (`:browser`
process), declared no `configChanges` at all. These are the only two
activities in the app manifest; 1DM's rule (§24) is the full set "on
every browser activity".

### Fix

`app/src/main/AndroidManifest.xml` only — both browser activities now
declare exactly 1DM's set, in 1DM's order:

`keyboard|keyboardHidden|orientation|screenLayout|uiMode|screenSize|smallestScreenSize`

- MainActivity: value replaced; the spec 022 (E-1) comment kept and
  extended to record why (`keyboard`/`uiMode` were missing,
  `density|layoutDirection` are not in 1DM's set).
- BrowserActivity: same exact value added (it is a browser activity
  by name and process, so §24's "every browser activity" covers it).

### Regression test — `ManifestConfigChangesTest` (new, 1 test, plain JVM)

`app/src/test/java/com/dreamsofts/neodm/neo/ManifestConfigChangesTest.kt`
parses the source manifest and asserts, by exact string equality
(not a subset check), that both browser activities declare the 1DM
value. An extra or missing flag fails it.

### Independent verification — merged manifest

The test run's merged manifests were parsed with ElementTree
(`app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`
and `.../merged_manifests/debug/processDebugManifest/AndroidManifest.xml`):
both `com.dreamsofts.neodm.MainActivity` and
`com.dreamsofts.neodm.browser.BrowserActivity` carry the exact set.
(The three other activities in the merged manifest — Glance
trampolines and `GoogleApiActivity` — come from libraries, declare no
`configChanges`, and are not browser activities; 1DM's rule does not
cover them.) No `aapt2 dump badging` run was done: it needs a built
APK and this lane builds no APK; the task allows "aapt2 dump badging
or a manifest test", and the manifest test + merged-manifest check
(the exact input an APK manifest is compiled from) were used instead.

## Test runs (scoped, delta-only)

Command (shared-daemon rule):
`./gradlew :app:testDebugUnitTest --tests "com.neodm.ui.screens.SiteInfoSheetSslTest" --tests "com.dreamsofts.neodm.neo.ManifestConfigChangesTest" -Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp`
with `JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, env from
`ANDROID_ENV.sh`. No test was weakened, deleted, or skipped; no other
class was run.

| Run | Outcome |
|---|---|
| Launches 1–5 (single attempts) | All failed before any test ran: `Timeout waiting to lock journal cache (~/.gradle/caches/journal-1)` — owner PIDs 1757, 3321, 3236, 6011, 8151 in turn (other gap/crash lanes building concurrently; same contention the crash-fix lane hit on `:app` verification). No test executed. |
| Loop 1, attempts 1–8 | All 8 failed the same way (journal-lock timeout, ~1–2 min each). No test executed. |
| Loop 2, attempt 9 | **BUILD SUCCESSFUL in 41s.** 213 actionable tasks: 2 executed, 211 up-to-date. |

Per-run counts (JUnit XML parsed with ElementTree, never regex;
both XMLs mtime 00:15:18, ~6 s after the run — fresh):

| Test class | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `com.neodm.ui.screens.SiteInfoSheetSslTest` | 3 | 0 | 0 | 0 |
| `com.dreamsofts.neodm.neo.ManifestConfigChangesTest` | 1 | 0 | 0 | 0 |
| **Total** | **4** | **0** | **0** | **0** |

Individual cases, all PASS:
- `ssl row is shown with the flag off and tapping it sets the flag`
- `ssl row shows the ignore state when the flag is set`
- `tapping the ssl row revokes the ignore flag`
- `every browser activity declares exactly 1DM configChanges set`

## Files changed

- `app/src/main/java/com/neodm/ui/screens/SiteInfoSheet.kt` (SSL row + note)
- `app/src/main/AndroidManifest.xml` (exact `configChanges` on both browser activities)
- `app/src/test/java/com/neodm/ui/screens/SiteInfoSheetSslTest.kt` (new, 3 tests)
- `app/src/test/java/com/dreamsofts/neodm/neo/ManifestConfigChangesTest.kt` (new, 1 test)
- `specs/025-1dm-logic-parity/1dm-parity.md` (§14: new revocability row
  ticked "done — 2026-12-03"; §24: manifest row stays "partial" —
  only its `configChanges` part is done, `largeHeap` /
  `hardwareAccelerated` are still to verify and were NOT ticked)
- `specs/025-1dm-logic-parity/proof-gap-app-chrome.md` (this file)

NOT touched (scope): `FulgurisBrowserHost.kt`, `EngineImpl.kt`,
`NeoState.kt`, `MainActivity.kt`, `WebPageClient.kt`, `WebPageTab.kt`,
`JsBridge.kt`, `DocumentStartScripts.kt`, `RequestPipeline.kt`,
`TabsManager.kt`, `DownloadHandoff.kt`, `DownloadRefresh.kt`,
`DownloadEditorDialog.kt`, `WebViewSettingsApplier.kt` (the task
names it `WebPageSettingsApplier.kt`; no file of that name exists in
the tree — the actual file is `fulguris-core/.../WebViewSettingsApplier.kt`,
also untouched).

## Notes for the parent

- The 13 blocked launches are the known shared-`~/.gradle` journal
  contention (5+ lanes building at once), not a defect in this lane.
  A quiet-tree re-run of the same scoped command should reproduce
  4/0; the command and the fresh-XML check are above.
- Source-manifest cross-check (ElementTree, pre-Gradle): both
  activities already read EXACT MATCH before the test run.
- Clean-room: all new strings are NeoDM's own wording; no 1DM
  code/strings/assets copied.

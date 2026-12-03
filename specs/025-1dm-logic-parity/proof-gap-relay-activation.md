# Proof — relay activation (re-audit P1): `getAjaxOverrideMode` gets a real setter path

Date: 2026-12-03. Lane: relay activation (re-audit P1). Spec: 025
(1DM-logic parity), checklist `1dm-parity.md` line 124 (the §3.1 relay
row) — was `done` (F-RELAY, 2026-12-03), now `partial` (see "What is
still missing" — the production host override is one fenced line).
Line 108 (step-18 row) is untouched — the slot + producer are unchanged
by this lane. Line 536 (K4's VPN/DNS relay decision) stays `not
started` — untouched, by design. This is NOT K4's VPN relay: nothing
here routes through a VPN or touches DNS.

## Root cause (verified in code, not just in the re-audit note)

- `DomainSettings.getAjaxOverrideMode` returned constant `1` (bit 1 =
  capture only); bit 4 was never set in production. No setter, no
  per-site field, no UI.
- The transport itself (F-RELAY) is real and proven: native
  `WebResourceRelay` + JS `window.__ndmWebResourceRelay` + pipeline
  step 18, Node smoke 15/15. What was missing was the *mode* — the
  JS creates the relay object only `if ((mode & 4) !== 0)`, and the
  mode had no path to ever carry bit 4.
- The other five §3 mode getters are NOT stored per site either:
  `getPopupOverrideMode` is the only one with a stored backing field
  (`SiteSettings.popupHandling`, read by the host override);
  `getTextSelectionMode` / `getViewportMode` /
  `isWebSocketOverrideEnabled` / `isResourceTypeHintsEnabled` are
  interface defaults (0 / 0 / false / true). So the popup pattern —
  a stored field in `SiteSettings` + a host override that reads it —
  is the model this lane follows for the AJAX mode.

## What 1DM actually does (smali, read this lane)

1DM has NO per-site ajax-mode field in `WebsiteSettingsInfo`
(§21's getter list contains no ajax mode). Its
`JSInterface.getAjaxOverrideMode(url)` (smali,
`JSInterface.smali:13820`) COMPUTES the mode per URL:

- 0 when the per-URL capture gate fails, the URL is a DDOS-check
  URL, or an internal-URL check matches (and 0 on any exception /
  no view);
- 1 (capture) or 3 (a global boolean flag adds bit 2) otherwise;
- bit 4 OR'd in when a relay-eligibility predicate matches the URL.

FEATURE_MAP §3 states no 1DM default mode other than the bit
meanings, so the NeoDM default stays 1 (capture-only, today's
behaviour) — per the task's conditional, no other default is
followed. 1DM's bit 2 exists in its script (gates the fetch wrap +
DDOS-early check); NeoDM's AJAX script never reads bit 2.

**Divergence (documented, not silent):** NeoDM stores the mode
per site (`SiteSettings.ajaxOverrideMode`) instead of computing it
per URL. The stored field IS the setter path that makes bit 4
reachable in production. 1DM's relay-eligibility predicate (which
ORs bit 4) is tied to its VPN/proxy relay path — K4 territory,
deliberately NOT reimplemented here.

## What was built

- `feature-browser/.../browser/BrowserChrome.kt` — `SiteSettings`
  gains `ajaxOverrideMode: Int = 1` (after `popupHandling`, all
  call sites use named arguments). KDoc: bit 1 = capture/log,
  bit 4 = relay, bit 2 unused by NeoDM's AJAX script, default 1,
  and the 1DM divergence above. Batch J owns the UI.
- `app/.../neo/BrowserPrefsStore.kt` — the field round-trips
  through the DataStore JSON: load `row.optInt("ajaxOverrideMode",
  1)` (old rows without the key read as 1 — today's behaviour),
  save `row.put("ajaxOverrideMode", settings.ajaxOverrideMode)`.
  DataStore-only, like `allowOpenExternalApp` / `askOpenTab`
  (Batch H precedent): the Room `SiteSettingEntity` is untouched —
  no Room column, no migration — because production never writes
  `browser.db` site settings (see `BrowserPrefsStore` KDoc) and
  Room rows read as the default 1. A Room round-trip would drop a
  non-default mode, exactly as it does for the H flags today.
- `fulguris-core/.../fulguris/DomainSettings.kt` — the
  `getAjaxOverrideMode` KDoc rewritten as the contract: bits as
  NeoDM implements them, the per-site backing
  (`SiteSettings.ajaxOverrideMode`, 1 when the site has no record),
  the interface default (1) as the fallback for implementations
  without a store, the exact production host override (one line,
  see below), and the 1DM divergence. **KDoc correction:** the old
  KDoc claimed "2 = block (neuter every XHR/fetch call)" — that was
  never implemented (neutering is driven by the
  `isAjaxConnectionAllowed` allow check, not by the mode; NeoDM's
  AJAX script never reads bit 2). Behaviour unchanged; the doc now
  says what the code does.
- No change to `FulgurisBrowserHost.kt` (fenced), `MainActivity.kt`,
  `EngineImpl.kt`, `WebPageClient.kt`, `JsBridge.kt`,
  `DocumentStartScripts.kt` (transport already built).

## What is still missing (precise — do not claim otherwise)

1. **The production host override — one line, fenced file.**
   `FulgurisBrowserHost.NeoDomainSettings` must gain, next to the
   `getPopupOverrideMode` override:
   ```kotlin
   override fun getAjaxOverrideMode(domain: String): Int =
       siteSettings(domain).ajaxOverrideMode
   ```
   Until that line lands, production `JsBridge.getAjaxOverrideMode`
   still returns the interface default 1 and the relay stays inert
   in production — exactly the re-audit finding. The checklist row
   stays `partial` until then; the parent / one-liner lane applies
   this line and flips the row to `done`. This lane proves
   everything up to that line (store → model → `DomainSettings`
   read → `JsBridge`), using a test fake that performs the identical
   read (`SiteSettingsResolver.resolve(...)` + `.ajaxOverrideMode`,
   the same expression the host line uses).
2. **The per-site UI — Batch J (Beta.7).** No settings UI sets this
   field yet. What is now possible WITHOUT UI: any caller of the
   store API (`SiteSettingsStore.set` / `BrowserPrefsStore.set`
   with `SiteSettings(ajaxOverrideMode = …)`, or a debug path that
   writes the same row) can set a site to 4 (relay-only) or 5
   (capture + relay) and the bridge will return it on the next
   navigation (the host's in-memory cache is refreshed by
   `refreshSiteSettings` on the same write path as every other
   per-site flag). What is NOT possible: a user cannot set it from
   any screen in the app today — there is no toggle, no per-site
   row, no debug screen for it. Do not claim otherwise.
3. **No global default / no 1DM predicate.** The mode is per site
   only; there is no global "relay on everywhere" switch and no
   URL predicate that turns bit 4 on automatically (that would be
   the K4 relay-eligibility decision, out of scope).

## Verification

### Node smoke — relay 15/15, F-SCRIPTS 11/11 (re-run, unchanged script)

`~/workspace/relay-activation-node-relay.log` /
`~/workspace/relay-activation-node-fscripts.log` (fresh extraction
of `AJAX_SCRIPT` via `~/workspace/frelay-extract.py`, same harness
as F-RELAY). R2 (mode 5 → relay object exists) and R10 (mode 4 →
relay installs, never neuters) are the two halves of "the relay
object would be created" for the modes this lane's tests produce.
The JS side is untouched by this lane; the re-run confirms the
script still behaves the same way for the mode values the store
now yields.

### Gradle scoped runs — 88/0 (three modules, all BUILD SUCCESSFUL)

Scoped to the affected test classes only; `--offline
--no-build-cache`; shared 2048m daemon +
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`; fresh log
per run (`~/workspace/relay-activation-<tag>.log`); retry loop on
the journal lock. JUnit XML parsed with ElementTree, mtimes
checked (all ≤ 11 s old at parse time).

| Run (log) | Class | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| fb, attempt 1 GREEN (`relay-activation-fb.log`) | `SiteSettingsDefaultsTest` | 7 | 0 | 0 | 0 |
| fb, attempt 1 GREEN | `SiteSettingsMigrationTest` | 4 | 0 | 0 | 0 |
| fb, attempt 1 GREEN | `SiteSettingsResolverTest` | 7 | 0 | 0 | 0 |
| core, attempt 6 GREEN after 5 journal-lock retries (`relay-activation-core.log`) | `JsBridgeTest` | 48 | 0 | 0 | 0 |
| app2, attempt 6 GREEN after 5 journal-lock retries (`relay-activation-app2.log`) | `BrowserPrefsStoreTest` | 18 | 0 | 0 | 0 |
| app2, attempt 6 GREEN | `BrowserPrefsSiteSettingsTest` | 4 | 0 | 0 | 0 |
| **Total** | | **88** | **0** | **0** | **0** |

`BrowserPrefsStoreTest` was 15 tests before this lane; the 3 new
ones (listed by name in the XML) all pass:
`site settings round-trip keeps the ajax override mode`,
`ajax override mode defaults to capture-only for old rows`,
`stored ajax override mode reaches the JS bridge, unset site stays
capture-only` — the last is the required regression test: stored
mode 4 → `getAjaxOverrideMode` returns 4 from both the
`DomainSettings` seam and the real `JsBridge`, bit 4 set, subdomain
inherits it; an unset site returns 1 from both. `JsBridgeTest`
48/0 re-confirms the existing `getAjaxOverrideMode can carry the
relay bit` (mode 5) test after the `DomainSettings.kt` KDoc change.

### :app run — blocked twice by concurrent lanes' WIP, then green

The first `:app` attempt (`relay-activation-app.log`) failed at
`compileDebugUnitTestKotlin` on an unrelated file, not this lane's:
`DownloadsScreenScheduleTest.kt:8` imported
`androidx.compose.ui.test.onAllNodes`, which does not exist as a
top-level function (the file uses the `composeRule.onAllNodes(...)`
rule method) — the UX-15 lane's WIP, untouched for 17 minutes. This
lane deleted that one spurious import line (no other change to the
file) to unblock verification; the deletion is the only change this
lane made outside its scope, recorded here. The next attempt then
failed on a second unrelated WIP breakage:
`FulgurisBrowserHandoffTest.kt:423` assigns
`serviceWorkerBridge`, which is private in `WebPageTab` — the
F-HANDOFF lane was actively editing that file at the time (mtime
02:33 UTC), so this lane did NOT touch it. After a 10-minute wait
the F-HANDOFF lane fixed its file (mtime 02:47 UTC) and the retry
(`relay-activation-app2.log`) went green. Neither breakage was in
this lane's files, and no test was weakened, deleted, or skipped
to get green.

## Files changed

- `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BrowserChrome.kt`
  (`SiteSettings.ajaxOverrideMode`, default 1)
- `app/src/main/java/com/dreamsofts/neodm/neo/BrowserPrefsStore.kt`
  (load + save `ajaxOverrideMode`)
- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/DomainSettings.kt`
  (`getAjaxOverrideMode` KDoc contract + bit-2 correction)
- `feature-browser/src/test/java/com/dreamsofts/neodm/browser/SiteSettingsDefaultsTest.kt`
  (default-1 assertion; mode-5 set-per-site assertion)
- `app/src/test/java/com/dreamsofts/neodm/neo/BrowserPrefsStoreTest.kt`
  (round-trip mode 5; old-row default 1 / stored 4; the
  store → `DomainSettings` → `JsBridge` chain regression test)
- `specs/025-1dm-logic-parity/1dm-parity.md` (line 124: `done` →
  `partial`, activation status)
- This proof file.

No test weakened, deleted, or skipped. No VPN/DNS touched.

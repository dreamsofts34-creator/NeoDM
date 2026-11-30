# Extractor maintenance checklist (Phase 5.7, FR-546)

A site breaks. Follow this checklist start-to-finish — report to
fixed release. The drill is rehearsed in
`MaintenanceDrillTest.kt` (T142); the rehearsal record is at the
bottom (FR-547).

## 1. Report — identify the site

- Which site broke? The failure is in one extractor only: run the
  site's contract tests (`SiteExtractorTest`, the site's section) and
  confirm the other sites still pass (the isolation rule, FR-542).
  If two sites fail at once, it is not a site break — it is the
  shared fetch seam or the registry; stop and diagnose there.
- Reproduce: capture the live response shape (API JSON) for the
  broken page and save it as a fixture under
  `feature-extractor/src/test/resources/sites/` (synthetic, modelled
  on the live shape — never copy a real user's content). The failing
  contract test is the reproduction.

## 2. Isolate — confirm the blast radius

- The break is confined to one extractor file under
  `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/sites/`.
- No change is allowed in `:core-engine`, the `Extractor` interface,
  the registry, or any other site's extractor. (The architecture test
  in `SiteExtractorTest` enforces the engine side; the drill test
  enforces the one-file surface.)

## 3. Fix — one extractor only

- Edit only the broken site's extractor file (URL pattern, API URL,
  or response parsing — usually just the parsing). Accept both the
  old and the new response shape when the site is mid-migration, so
  the fix does not break again on a slow rollout.
- Do not widen the fix: no new dependency, no engine change, no
  interface change. If the site now needs HTML parsing, the jsoup
  pin is already verified (`logs/dependency-check.md`, 1.24.1, MIT);
  add it only then, with a catalog entry and a licence re-check.

## 4. Contract tests

- Run the full `:feature-extractor:testDebugUnitTest` suite
  (or the Phase 5 verification gate): the broken site's tests pass
  on the new fixture, the other sites' tests still pass, and the
  drill test passes. A fix that breaks another site's tests is not
  a fix — revert it and re-isolate.

## 5. Spot-check

- Debug build, real page for the broken site, end-to-end: sniffer →
  extractor → picker → engine enqueue. Confirm the title, the
  formats, and one segment download. Confirm the other two sites
  still extract (one page each). No spot-check, no release.

## 6. Release

- Bump the broken site's version in
  `feature-extractor/extractor-version.properties` (and the
  top-level `version` when any site changes) with a changelog line.
  The extractor version is tracked separately from the app version
  (FR-548); a site fix ships with the next app release — no
  downloaded executable code ever adds or fixes a site (FR-544,
  Play policy).
- Commit the fixture, the fix, the version bump, and this checklist
  update (if the break taught a new step) together.

## Rehearsal record (FR-547)

- **Simulated break rehearsed**: Framatube renames its API fields
  (`files` → `mediaFiles`, `streamingPlaylists` → `streamLists`).
  The drill is automated in `MaintenanceDrillTest` (detect + isolate
  → one-extractor fix as a subclass override → contract tests pass
  → one-file surface proven).
- **Status (honest)**: the rehearsal is defined and automated, but
  it has **not been executed yet** — under the one-test-pass workflow
  (owner decision 2026-11-27) no suite runs during the build; its
  first execution is the Phase 5 verification gate. This checklist
  does not claim a run that did not happen. After the gate runs it,
  append the run result (date, suite, pass/fail) here.

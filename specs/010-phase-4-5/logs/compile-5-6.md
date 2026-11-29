# Phase 5.6 compile check (T135–T141)

Date: 2026-11-28 (Chunk 5, 5.6 — site extractors).
Command (the changed modules, main + test):

```
bash sandbox/run-build.sh \
  :core-engine:compileDebugKotlin :feature-extractor:compileDebugKotlin \
  :harness:compileKotlin :app:compileDebugKotlin \
  :core-engine:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin \
  :harness:compileTestKotlin :app:compileDebugUnitTestKotlin
```

## Result: BUILD SUCCESSFUL in 2m 11s (attempt 1)

- 189 actionable tasks, 14 executed, 175 up-to-date. No test suites
  executed (per brief — tests run once in the Phase 5 verification
  gate). No errors, no new warnings.

## What Chunk 5 landed (T135–T141)

**T135 (site gates, first)** — one gate record per site, committed
before that site's code (`logs/site-gate-<site>.md`):
- `site-gate-archive-org.md` — Internet Archive, public metadata API,
  public-domain/CC video, no DRM. SHIP.
- `site-gate-wikimedia-commons.md` — Wikimedia Commons, MediaWiki API,
  freely licensed media, no DRM. SHIP.
- `site-gate-framatube.md` — Framasoft PeerTube, public API v1,
  CC video, no DRM; exactly one instance handled. SHIP.

**T136 (tests)** — `SiteExtractorTest.kt` (new, `:feature-extractor`
tests, 17 tests): per-site `supports()` patterns, per-site extraction
against synthetic fixtures, registry dispatch (site extractors before
the generic fallback), the isolation rule (a changed framatube API
shape fails only the framatube extractor), and T140's grep-backed
architecture rule (no site host string in `:core-engine`).
Fixtures are synthetic JSON modelled on the documented public-API
shapes (`src/test/resources/sites/`): `archive-metadata.json`,
`archive-metadata-no-video.json`, `wikimedia-imageinfo.json`,
`wikimedia-missing.json`, `framatube-video.json`,
`framatube-video-v2.json` (renamed `files` → `mediaFiles` and
`streamingPlaylists` → `streamLists` — the simulated site change).

**T137 (framework)** — `sites/SiteExtractors.kt` (new):
`JsonApiSiteExtractor` (abstract base — host + URL-pattern match +
API URL + response parse; fetch errors and malformed JSON are typed
errors, never a throw; `parseResponse` is `protected open` so the
5.7 drill can demonstrate a one-extractor fix as a subclass
override), lenient JSON helpers (`stringOrNull`, `longOrNull`,
`stringListOrNull`, `objectOrNull`, `arrayOrNull` — the APIs are
loosely typed), and the `SiteExtractors` registry helper
(`all()` / `registerInto()`).

**T138 (first sites)** — three extractors in
`feature-extractor/.../extractor/sites/`, each one small `Extractor`
with its own contract tests, no per-site branch anywhere else:
- `ArchiveOrgExtractor.kt` — details/download pages → metadata API;
  video files (known formats / extensions) as progressive streams,
  originals first; no-video item → typed error.
- `WikimediaCommonsExtractor.kt` — `File:` pages → MediaWiki API
  `imageinfo`; one progressive stream with mime; missing file →
  typed error.
- `FramatubeExtractor.kt` (`open` for the drill) — `/w/` + legacy
  `/videos/watch/` → PeerTube API v1; progressive files + HLS
  playlist; no files and no playlist → typed error.
- `AppModule.provideExtractor` now registers the site extractors
  between the debug fake and the generic manifest extractor (the
  KDoc already reserved that slot); the fetcher instance is shared.
  The browser slot in `provideLinkRefresher` is untouched.

**T139 (dependency check)** — jsoup **1.24.1, MIT, re-verified** from
Maven Central at implement time (crawled 2026-11-28 16:14 UTC; POM
`<licenses>` = "The MIT License") and **NOT added**: no site
extractor parses HTML — all three sites use public JSON APIs, parsed
with `kotlinx.serialization-json` 1.9.0 (already in the catalog,
Apache-2.0, used by `:core-runtime`) via `Json.parseToJsonElement`
(no codegen, no new plugin). Recorded in
`logs/dependency-check.md`; the pin stays available if a site ever
genuinely needs HTML parsing. Zero new dependencies in 5.6 except
the already-catalogued serialization runtime, added as one
`implementation` line in `feature-extractor/build.gradle.kts`.

**T140 (architecture rule)** — in `SiteExtractorTest.kt` (same file
as T136): grep-backed, `core-engine/src` scanned for
`archive.org` / `commons.wikimedia.org` / `framatube.org` — none may
appear (FR-545). The pattern copies `ForbiddenPermissionsTest`
(`user.dir` walk-up to `settings.gradle.kts`).

**T141** — this log; no suite execution.

## Notes / deviations

- One real bug caught while writing (not by the compiler):
  `WikimediaCommonsExtractor` first read `imageinfo` as an object
  member; it is an **array** on the page. Fixed before the compile
  check (`page.arrayOrNull("imageinfo")`).
- The `ExtractorArchitectureTest` rule is unaffected: site extractors
  are `Extractor` implementations (names end in `Extractor`) and use
  no parser, so they are allowed callers by name and touch no
  parser class.
- `GenericManifestExtractor`'s KDoc says the debug fake registers
  last; the real order in `AppModule` is fake first (its one test URL
  must win over the generic fallback). Not changed here — the KDoc
  line is stale, the behaviour is correct. Recorded for a docs pass.

## 5.7 follow-up compile check (T142–T144)

Date: 2026-11-28 (Chunk 6, 5.7 — maintenance drill).
Command: same module set as above. Log:
`logs/compile-5-7-attempt1.log` (no separate `compile-5-7.md` —
per the lane plan, the drill has no compile gate of its own; its
evidence is the checklist + rehearsal below).

### Result: BUILD SUCCESSFUL in 1m 44s (attempt 1)

- 189 actionable tasks, 8 executed, 181 up-to-date. No test suites
  executed (per brief — the drill test runs once in the Phase 5
  verification gate). No errors, no new warnings.

### What Chunk 6 landed (T142–T144)

**T142 (drill test)** — `MaintenanceDrillTest.kt` (new,
`:feature-extractor` tests, 3 tests): the simulated site break
rehearsed end-to-end against the real extractors — (1) the v2
framatube fixture breaks only the framatube extractor while archive
+ wikimedia still succeed; (2) the fix, demonstrated as a subclass
override of `parseResponse` (accepts both the old and the new field
names), restores the framatube contract while the other two sites
still succeed; (3) the fix surface is one file — only
`FramatubeExtractor.kt` in the sites package references the
`framatube.org` host string. The test pins the drill's properties,
not a code change: the real fix is the same one-file change in
production, rehearsed here and recorded in the checklist (T143).
(`FramatubeExtractor.parseResponse` is `open` for this override;
the other two sites' parsers stay final.)

**T143 (checklist + rehearsal)** —
`logs/extractor-maintenance-checklist.md` (new): the report →
extractor-only fix → contract tests → spot-check → release flow
(FR-546), with the rehearsal recorded (FR-547): the drill is
automated in `MaintenanceDrillTest` and its first execution is the
Phase 5 verification gate, per the one-test-pass workflow — the
checklist states that plainly rather than claiming a run that did
not happen.

**T144 (version tracking)** — `feature-extractor/extractor-version.properties`
(new): the extractor version (`1.0.0`) plus a per-site version
(`archiveOrg`, `wikimediaCommons`, `framatube` — each `1.0.0`) and a
changelog, tracked in the extractor module, separately from the app
version (`versionName "0.1.0-alpha"` in the build-logic convention
plugin). `ExtractorVersionTest.kt` (new) reads the file from the
source tree (the proven `user.dir` walk-up pattern) and pins: the
file exists, the version is semver, all three sites are listed with
semver versions. No runtime loader was added — FR-548 asks for
tracking, not for a runtime display; if a later phase needs the
version at runtime it can add a `BuildConfig` field then, reading
this same file.

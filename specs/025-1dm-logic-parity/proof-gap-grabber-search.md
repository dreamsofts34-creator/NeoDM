# Proof — gap fix: Grabber search `lang:xx` and `4k` tokens dead

- Date: 2026-12-03
- Scope: spec 025 §6, Grabber search (P2 gap from the deep audit)
- Tree: `~/workspace/project-neo`, main head 5dcac84d (1.0.0-beta.6 build 8)
- Lane: Grabber search only. No push to GitHub, no CI, no SSH/VPS.
- Clean-room: reimplemented in NeoDM's own code; no 1DM code/strings/assets copied.

## Root cause (verified in code before fixing)

`GrabberRepository.search` (`feature-browser/.../browser/GrabberRepository.kt:334–360`
pre-fix) required `file.language == token` for `lang:xx` and
`file.resolution` containing `3840`/`2160` for `4k` — but no producer
ever sets those fields:

- `CapturedLink.resolution` / `language` are always null at capture:
  the sniffer records URL/MIME/size/duration only (a playlist body
  yields duration via `MediaSniffer.parsePlaylistDurationMs`); the
  `CapturedLink.upgradeWith` merge only propagates a non-null value
  nobody ever supplies.
- `FacebookSource.kt:60–61` copied the (null) values through;
  `MegaSource.kt:86–87` hardcoded null.
- There is no playlist-variant producer to wire instead:
  `:feature-browser` does not depend on `:feature-extractor`, so
  `HlsParser` (which does parse `RESOLUTION` and `LANGUAGE`) is not
  reachable from the browser module, and the sniffer never expands a
  master playlist into per-variant links. Building variant expansion
  would be a new feature, not this fix.

So `lang:xx` always returned zero results, and `4k` never matched
(720p/1080p worked only via the filename fallback in the `else`
branch, which the `4k` branch lacked).

## The fix (route: populate from filename tokens + search fallback)

The filename is the only place the information exists in practice
(`movie.2160p.en.mp4`) — which is exactly 1DM's "resolution/language
in filename search" (FEATURE_MAP §6). Both halves were done, so the
tokens are real at every construction path:

1. **Populate at row-build time** — new `internal` helpers in
   `GrabberRepository.kt` (same package, so the sources use them):
   - `deriveResolutionFromFilename`: explicit `WxH` (`3840x2160`),
     height tags (`1080p`, `2160p`), standalone `4k`/`UHD` →
     `3840x2160`, `8k` → `7680x4320`. Guards: `1080px` is not 1080p
     (`p` followed by a letter), `a4k` / `4koma` are not 4K
     (token boundaries).
   - `deriveLanguageFromFilename`: filename split on non-alphanumerics;
     3-letter codes map to ISO 639-1 (`eng`→`en`, `fre`/`fra`→`fr`,
     `deu`/`ger`→`de`, …), full names map too (`german`→`de`), bare
     2-letter codes match directly — **except as the first token**,
     where it is usually the title (`It.2017.1080p.mp4` is not Italian).
   - Applied in `refreshFromSniffer` (stored value wins, filename
     derives otherwise), in `add`, in `FacebookSource.extractVideos`,
     and in `MegaSource.extractLinks` (replacing the hardcoded nulls).
2. **Search falls back to the filename** — `search` now uses
   `effectiveResolution` / `effectiveLanguage` (stored value, else
   filename-derived), so rows built through `replace`/`update` match
   too; the `4k` branch also matches a stored literal `4k`.

No other behaviour changed: the existing `720p`/`1080p` filename
fallback is untouched, and the pre-existing test asserting `4k → 0`
over two non-4K files still passes as written (neither fixture is 4K).

## Files changed

- `feature-browser/src/main/java/com/dreamsofts/neodm/browser/GrabberRepository.kt`
  (helpers + `refreshFromSniffer` + `add` + `search`)
- `feature-browser/src/main/java/com/dreamsofts/neodm/browser/FacebookSource.kt`
- `feature-browser/src/main/java/com/dreamsofts/neodm/browser/MegaSource.kt`
- `feature-browser/src/test/java/com/dreamsofts/neodm/browser/GrabberRepositoryTest.kt`
  (5 new tests; no existing test weakened, deleted, or skipped)
- `feature-browser/src/test/java/com/dreamsofts/neodm/browser/FacebookSourceTest.kt`
  (1 new test)
- `feature-browser/src/test/java/com/dreamsofts/neodm/browser/MegaSourceTest.kt`
  (1 new test)
- `specs/025-1dm-logic-parity/1dm-parity.md` (§6 search row ticked
  `done — 2026-12-03`)

Not touched (out of scope / crash-lane-owned): `GrabberScreen.kt`,
`FulgurisBrowserHost.kt`, `NeoState.kt`, `MainActivity.kt`,
`WebPageClient.kt`, `WebPageTab.kt`, `JsBridge.kt`,
`DocumentStartScripts.kt`, `RequestPipeline.kt`, `TabsManager.kt`,
`DownloadHandoff.kt`, `DownloadRefresh.kt`, `DownloadEditorDialog.kt`,
`WebViewSettingsApplier.kt`, `EngineImpl.kt`, `MediaSniffer.kt`.

## New regression tests (7)

- `search4kTokenMatchesFilenameAndExplicitResolution` — `4k` matches a
  `movie.4k.mp4` filename, a `clip.3840x2160.mp4` filename, and a stored
  resolution of `3840x2160`; does not match a 1080p file. `4K`
  (uppercase) and `2160p` match the same 3 files.
- `searchLangTokenMatchesFilename` — `lang:en` matches `movie.en.srt`
  and `clip.eng.720p.mp4` (3-letter normalised); `lang:fr` matches
  `film.fr.1080p.mp4` and a stored `fr`; `lang:de` matches
  `doc.german.1080p.mp4`; `lang:es` matches nothing; `lang:it`
  matches nothing (`It.2017…` first-token guard).
- `search720p1080pFilenameFallbackIntact` — `1080p`/`720p` still match
  by filename with null stored resolution; `4k` still matches nothing
  there.
- `refreshFromSnifferPopulatesResolutionAndLanguageFromFilename` —
  a captured `movie.2160p.en.mp4` refreshes to resolution `2160p`,
  language `en`, and is found by both `4k` and `lang:en`.
- `deriveResolutionAndLanguageFromFilename` — direct helper cases
  including the negatives (`1080px`, `a4k`, `It.2017…`, plain names).
- `extractVideosPopulatesResolutionAndLanguageFromFilename`
  (FacebookSource) and
  `extractLinksPopulatesResolutionAndLanguageFromFilename`
  (MegaSource).

## Test runs (scoped, delta-only; 3 classes)

Command (shared-daemon rule):
`./gradlew :feature-browser:testDebugUnitTest --tests
com.dreamsofts.neodm.browser.GrabberRepositoryTest --tests
com.dreamsofts.neodm.browser.FacebookSourceTest --tests
com.dreamsofts.neodm.browser.MegaSourceTest
-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`.
Counts parsed from the JUnit XML with ElementTree (never regex);
XML mtimes verified fresh (7 s old at count time).

| Run | Result |
|---|---|
| run1 (`/tmp/gap-grabber-search-run1.log`) | FAILED at Gradle startup — journal-1 lock held by the crash lane's daemon (PID 1757). No tests ran. |
| run2 (`/tmp/gap-grabber-search-run2.log`) | FAILED at Gradle startup — journal-1 lock held by another lane's daemon (PID 3236). No tests ran. |
| run3 attempts 1–5 (`/tmp/gap-grabber-search-run3-attempt1..5.log`) | Same journal-lock contention (sibling lanes building concurrently on the shared 2048m daemon). No tests ran. |
| run3 attempt 6 (`/tmp/gap-grabber-search-run3-attempt6.log`) | **BUILD SUCCESSFUL in 1m 17s** — 92 actionable tasks, 9 executed, 83 up-to-date. |

Final counts (attempt 6, 0 failures / 0 errors / 0 skipped in all three):

| Class | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `GrabberRepositoryTest` | 25 (20 pre-existing + 5 new) | 0 | 0 | 0 |
| `FacebookSourceTest` | 7 (6 pre-existing + 1 new) | 0 | 0 | 0 |
| `MegaSourceTest` | 7 (6 pre-existing + 1 new) | 0 | 0 | 0 |
| **Total** | **39** | **0** | **0** | **0** |

New-test names confirmed present in the fresh XML (all 7 ran and passed).

## Known limitation (noted, not fixed here)

The sniffer itself still captures `resolution`/`language` as null
(`MediaSniffer.kt`, out of scope for this lane); the Grabber layer
derives them from filenames. If a future lane wires real playlist
variant parsing (master-playlist expansion in the sniffer, or a
`:feature-browser` → `:feature-extractor` dependency for `HlsParser`),
the stored values already win over the filename derivation everywhere
it is applied, so this fix stays correct and becomes a fallback.

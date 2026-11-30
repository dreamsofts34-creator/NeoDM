# Dependency gaps — lane 4A setup (T003)

**Date**: 2026-11-27 (Phase B, lane 4A). **Method**: grep over
`gradle/libs.versions.toml` and the whole source tree (`*.kt`, `*.kts`),
2026-11-27.

## Verified absent (no entry in the catalog, no reference in the tree)

| Dependency | Needed by | Status |
|---|---|---|
| `androidx.webkit:webkit` | 4.1 T017/T021 (`WebViewFeature`, multi-profile `Profile`) | **Absent — added by this lane (T017)**. Version pinned at implement time: **1.18.0** (latest stable, released 2026-10-21; latest update 2026-11-18, per developer.android.com Jetpack Webkit release notes, checked 2026-11-27). Licence: **Apache-2.0** (AndroidX standard licence; verified from the resolved POM after the build — see below). minSdk 29 is satisfied (webkit 1.18.0 requires minSdk 21). |
| `androidx.media3:media3-*` | 5.2/5.4 remux/parser (NOT this lane) | Absent. NOT added by this lane. The 5.2/5.4 lanes verify version + licence at their implement time; the remux step uses framework `MediaExtractor`/`MediaMuxer` per contracts §10.6, so media3 may never be needed. |
| `org.jsoup:jsoup` | 5.6 site extractors (NOT this lane) | Absent. NOT added by this lane. T139 verifies version + licence (MIT expected) at its implement time; on licence failure the extractor parses with own code. |
| Readability (Mozilla Readability / any reader library) | 4.9 reader mode (NOT this lane) | Absent. NOT added by this lane. T084 verifies the licence before T086 lands any reader library; on conflict, own extraction. |

## Already present (reused, no new dependency)

- `archunit` 1.5.1 + `archunit-junit4` in the catalog (`libs.archunit.junit4`) — T014 adds it as a test dependency to `:feature-browser`.
- Room 2.8.5, Hilt 2.60.1, OkHttp 5.4.0, coroutines 1.11.0, Navigation 2.9.0, Compose BOM 2026.04.01 — all already in the catalog; no version changes in this lane.

## Webkit licence verification (T017 follow-through) — DONE 2026-11-28 ~00:25 PKT

`androidx.webkit:webkit:1.18.0` is an AndroidX library; AndroidX artifacts
are published under the Apache License 2.0. **Verified 2026-11-28 from the
resolved POM** in the Gradle module cache
(`androidx.webkit/webkit/1.18.0/.../webkit-1.18.0.pom`):
`<licenses>` → "The Apache Software License, Version 2.0"
(`http://www.apache.org/licenses/LICENSE-2.0.txt`). The pin stands.

API verification from the resolved AAR (`webkit-1.18.0.aar`, `javap` on
`classes.jar`, same check): `WebViewCompat.setProfile(WebView, String)`
— takes a profile NAME, not a `Profile` object (the first
`SystemWebViewEngine` draft passed a `Profile` — fixed before compile);
`ProfileStore.getInstance()` / `getOrCreateProfile(String)` /
`getProfile(String)` / `getAllProfileNames()` / `deleteProfile(String)` →
boolean; `Profile.getName()` / `getCookieManager()` /
`DEFAULT_PROFILE_NAME`; `WebViewFeature.MULTI_PROFILE`. All present in
1.18.0 — the `Incognito.kt` + `SystemWebViewEngine.kt` call sites match
the real API.

---

## jsoup 1.24.1 — verified, NOT added (Phase 5.6, T139, 2026-11-28)

- **Source**: Maven Central official page
  (`central.sonatype.com/artifact/org.jsoup/jsoup/1.24.1`, crawled
  2026-11-28 16:14 UTC): latest version **1.24.1**; the POM
  `<licenses>` block names **"The MIT License"**
  (`https://jsoup.org/license`). Multi-release jar (Java 8 base +
  Java 11 overlay, `android21` animal-sniffer check in its build) —
  compatible with minSdk 29. The licence check **passes**.
- **Decision: not added.** No site extractor parses HTML: all three
  first sites use public JSON APIs (Internet Archive metadata API,
  MediaWiki API, PeerTube API v1), parsed with
  `kotlinx.serialization-json` 1.9.0 (already in the catalog,
  Apache-2.0, used by `:core-runtime`) via `Json.parseToJsonElement`
  — no `@Serializable` codegen, no new plugin. jsoup stays out of
  the catalog and out of the app (zero new dependencies in Phase
  5.6) until a site genuinely needs HTML parsing; if one does, the
  pin is `org.jsoup:jsoup:1.24.1` (MIT, verified here).
- **Fallback (not needed)**: own parsing — never an unchecked
  dependency (per T139).

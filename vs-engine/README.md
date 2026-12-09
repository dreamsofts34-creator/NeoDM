# VS Engine (`:vs-engine`)

Standalone Video Sniffer Engine for NeoDM. It finds videos on a web page,
resolves the real stream URL + quality variants, and hands a resolved
download request to NeoDM's existing core-engine. That is all it does.

## Boundary (owner order 2026-12-08 13:43 PKT)

> "Normal Download alag hai, aur VS engine alag."

- **VS Engine = finder + resolver.** Detection, variant grouping, dedup,
  audio attachment, manifest/playlist resolution.
- **core-engine = downloader.** The normal download flow (editor →
  multi-threaded engine with pause/resume + HLS merge + remux) downloads,
  joins and remuxes. This module downloads nothing — no segment bytes,
  no keys, no files, no remuxing.
- Remuxing lives in core-engine already (`RemuxStep` / `RemuxPlanner`,
  `PlaylistDownloader.remuxJoined`, FR-527–FR-533), so this module
  carries no remuxer. Downloading lives in core-engine already
  (`PlaylistDownloader`: parallel segment fetch, AES-128, join), so this
  module carries no downloader. KesTrel's `DownloadEngine.kt` was never
  vendored.

## What it is

- **Standalone module first** (owner order 2026-12-08): develop here, wire
  into NeoDM later. No dependency on `:app`, `:feature-browser`,
  `:core-engine` or `:feature-extractor`. Everything is pure JVM and
  unit-testable (the module touches no `android.*` API at all).
- **No yt-dlp, no NewPipe, no analytics.** The only network calls are the
  sniffer's own probes and the resolver's manifest/playlist fetches.

## Public API

```kotlin
val sniffer = VsSnifferEngine(okHttpClient, blocklist = ..., cookieProvider = ...)
val registry = VsRegistry(sniffer, scope = CoroutineScope(Dispatchers.Default))

// Per page (call from the browser's page lifecycle):
registry.startPage(pageUrl, pageTitle)
registry.clear()

// Feed intercepted requests (WebView shouldInterceptRequest):
registry.onRequest(VsRequest(url, headers, pageUrl, pageTitle, userAgent))

// Feed DOM media (JS bridge: window.VsSniffer.onMediaFound(url, title, poster, format)):
registry.onDomMedia(url, title, posterUrl, formatHint)

// Observe (StateFlow<List<VsVideo>>):
registry.videos.collect { videos -> /* show picker */ }

// Resolve the picked variant into a download request for core-engine:
val resolver = VsResolver(sniffer)
val resolved: Result<VsResolvedDownload> = resolver.resolve(video.bestVariant!!)
// Integration maps `resolved` 1:1 onto EnqueueRequest (see below).
```

## Detection rules (the important ones)

- **Video only.** Images, CSS, JS, JSON and HLS segments (`.ts`/`.m4s`)
  are ignored. `Sec-Fetch-Dest: video/audio`, video extensions, `Range`
  headers and manifest hints classify a request; anything else is probed
  by magic bytes (`#EXTM3U`, `<MPD`, `ftyp`, EBML) — one probe per URL,
  cached, never repeated.
- **Dedup forever.** The same URL is one entry per page, across
  re-intercepts and refreshes (canonical key = URL minus fragment).
- **Audio is never a video.** HLS `#EXT-X-MEDIA:TYPE=AUDIO` and DASH audio
  AdaptationSets attach as `audioUrl` on their video variants. A lone
  audio-only playlist (`mono.m3u8`, `audio/en.m3u8`, or any URL already
  known as a companion audio track) is dropped — this was the exact
  failure of the removed in-house grabber (phone log 2026-12-08: the same
  two `.m3u8` URLs re-captured, media count climbing 1→7).
- **Master wins.** A direct file duplicating an existing HLS/DASH group
  with the same title is skipped (it is a preview of the same video).
- **Ad clips filtered.** Once a video with duration ≥ 60 s or size ≥ 20 MB
  exists, videos whose variants are 1–15 s long are hidden.
- **Playlist fetching is lazy and once-per-URL.** Master/variant playlists
  are fetched only to resolve variants, and the registry probes each URL
  at most once per page.

## Resolution (what `VsResolver` hands over)

`VsResolvedDownload` — the resolved download request:

- `stream` — the picked variant; `fileName` — suggested name from the
  title (the engine sanitises it at enqueue).
- `transferKind` — `DIRECT` (one file URL) or `PLAYLIST` (HLS/DASH).
- `segments: List<VsSegment>` — video segments, field-for-field mirroring
  core-engine's `PlaylistSegmentInput` (`url`, `byteRange`, `keyUri`,
  `keyIvHex`, `initSegmentRef`, `initSegmentByteRange`, `durationMs`).
  A key URI always carries its IV — the engine rejects a key without one,
  and the resolver always derives it (explicit `IV=`, else the
  media-sequence IV).
- `audioSegments: List<VsSegment>` — the companion audio track, kept
  separate because the engine joins video and audio by its remux step,
  never by concatenation.
- `estimatedTotalBytes` — variant bandwidth × duration, for the engine's
  space preflight only, never a shown total.
- DRM is refused at resolve time — the module never attempts circumvention.

The resolver re-fetches the manifest/playlist fresh at pick time, so a
resolve never goes stale while the user browses. DASH resolution covers
SegmentTemplate (Number/Time, SegmentTimeline), SegmentList and BaseURL
manifests.

## Provenance (what came from where)

- **Vendored from KesTrel (MIT)** — see `LICENSE-KESTREL-MIT`:
  `VsSnifferEngine.kt` (from `VideoSnifferEngine.kt`) ONLY. KesTrel's
  `DownloadEngine.kt` and `MediaRemuxer.kt` were deliberately NOT vendored
  — core-engine already does both jobs.
  Adaptations: package rename, models renamed to `Vs*`, CookieManager
  replaced by the `VsCookieProvider` interface, `android.net.Uri`
  replaced by `java.net.URI`, JS bridge renamed `VsSniffer`, DASH parsing
  delegated to `VsDashParser`.
- **Written fresh for NeoDM:** `VsModels.kt`, `VsBlocklist.kt`,
  `VsRegistry.kt`, `VsDashParser.kt`, `VsResolver.kt`, all tests.
- **SuperX (GPL-3.0): behaviour reference ONLY.** No line of SuperX code
  is in this module. Behaviours reimplemented from studying it: master-wins
  dedup, quality-variant grouping, audio-track attachment, DRM refusal.

## Tests

Plain JUnit4 + an in-memory fake OkHttp transport (`VsFakeTransport`) —
no network, no MockWebServer, no Robolectric. Run from the parent:

```
./gradlew :vs-engine:testDebugUnitTest
```

Coverage: classifier, registry dedup/audio/ad-clip/master-wins/disguised-URL,
DASH parser (all segment schemes), resolver (HLS best-variant + audio,
AES-128 key/IV incl. media-sequence derivation, byteranges, DASH picked
representation + audio, direct, DRM refusal).

## Wiring preview (later, separate step)

1. `WebViewClient.shouldInterceptRequest` → `registry.onRequest(...)`
   (headers from the request; never block the request itself).
2. Inject `VS_SNIFFER_INJECTION_JS` after page load →
   `window.VsSniffer.onMediaFound(...)` → `registry.onDomMedia(...)`.
3. Picker UI observes `registry.videos`; on pick, call
   `resolver.resolve(pickedVariant)` and map the result onto
   `EnqueueRequest` — `transferKind = PLAYLIST` + `segments` mapped 1:1
   from `VsSegment` (video), `audioSegments` per the engine's audio
   handling — following the established `:feature-extractor`
   `MediaFlow.buildPlaylistRequest` pattern, or `transferKind = RANGE`
   with the file URL for `DIRECT`. The engine owns the queue, the
   worker, pause/resume, the join and the remux.
4. Supply the app's cookies via `VsCookieProvider` and the ad-block list
   via `VsBlocklist`; the module never touches `CookieManager` itself.

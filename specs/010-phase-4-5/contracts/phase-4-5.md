# Contract: Phases 4–5 Combined — Browser Module + Extractor Module

**Feature**: `010-phase-4-5` | **Spec**: `spec.md` | **Plan**: `plan.md`

Normative rules for the implement team. Where this contract and the spec disagree, the spec wins and the disagreement is a defect to report, not a choice to make silently.

## §1. Browser shell (4.1)

1.1. All browser behaviour goes through `BrowserEngine`. No file outside the engine implementation references a `WebView` class (architecture test enforces).
1.2. The browser runs in process `:browser` (`android:process=":browser"`, `WebView.setDataDirectorySuffix(":browser")`), started lazily only when the user opens the browser.
1.3. Browser↔engine communication is bound-service IPC (AIDL) only. Cookies cross as strings; the engine never opens WebView's data dir or `browser.db`.
1.4. Live WebViews are capped by `DeviceProfile.browserTabs` (LOW 2 / MID 4 / HIGH 8). Excess tabs suspend LRU-first, pinned last; suspension saves snapshot + scroll/form state first.
1.5. Tabs persist in `browser.db` (`tabs` table) and restore after process death and browser-process kill.
1.6. Incognito is androidx.webkit multi-profile only: one `Profile` per session, deleted on close. Unsupported WebView → incognito disabled with a clear reason; no pseudo-incognito ever.
1.7. `feature-browser` registers `ModuleDescriptor(id="feature-browser", safeModeEligible=false)`; the 2.12 Supervisor policy applies unchanged.

## §2. Download handoff (4.2)

2.1. `DownloadListener.onDownloadStart` yields URL, user-agent, content-disposition, MIME, length. Cookies come from the correct profile's `CookieManager` as an opaque `CredentialRef`; referrer is browser-tracked.
2.2. `EnqueueRequest` gains optional `referrer`, `cookieRef: CredentialRef?`, `userAgent`, `sourceType` (default `DIRECT`). No `downloads` row change for these fields.
2.3. Every browser capture passes through the normal add-flow with `sourceType=BROWSER`. Nothing starts silently.
2.4. `blob:`/`data:` classification: extractable → JS-bridge bytes → enqueue; not extractable → "not supported" UI + reason, no download row.
2.5. POST-form downloads: warn the user (engine will GET; may 403 / wrong bytes) and require confirmation before the engine tries.
2.6. `BrowserBridge` never blocks the engine on IPC (timeouts + async). A dead browser process fails the handoff with a reason, never hangs the engine.

## §3. Sniffer (4.3)

3.1. Classification is suffix/MIME match on `shouldInterceptRequest` observations. No body reads, no per-request allocation, no extra fetches to confirm candidates.
3.2. The sniffer never claims POST requests, post-redirect targets, response bodies, or `blob:`/MSE content. The panel states these limits.
3.3. Playlist URLs route to the extractor; direct files route to the normal add-flow.
3.4. Sniffer observations are per-tab, cleared with the tab, never persisted.

## §4. Link refresh (4.4, 5.5)

4.1. One contract: `LinkRefresher` (2.4, defined in `:core-engine`). The browser (4.4) and the extractor (5.5) implement it; neither redefines it.
4.2. The engine calls it at most once per expiry; the suspension is cancellable; a failed refresh is never retried by looping.
4.3. Match rule: file name + size + ETag, all three, against the stored row. A null validator is "not observed", never a match or a mismatch.
4.4. Match → resume at the same offset (0 bytes re-downloaded). Mismatch → restart from zero (4.4) / restart affected segments (5.5), user told why.
4.5. No matching event → the download stays FAILED with the reason; the session ends. No silent background WebView refresh ever runs.

4.6. One engine slot: the `CompositeLinkRefresher` (FR-483) is the single bound `LinkRefresher`. It routes by the row's `sourceType` (`BROWSER` → browser, `EXTRACTOR` → extractor, else browser-if-referrer-else-null). Neither implementor binds to the engine directly.

## §5. Blocker + page tools (4.5, 4.9)

5.1. No filter list ships until its licence is verified and recorded (`logs/filter-list-license-check.md`). On conflict: own list or permissive list.
5.2. The blocker never blocks a download capture or a `DownloadListener` event (regression test).
5.3. List updates are data downloads only, never executable code; a failed update keeps the old list.
5.4. Reader mode: no reader library ships until its licence is verified and recorded (`logs/reader-license-check.md`). On conflict: own extraction.
5.5. Blocker matching is a compiled matcher (no per-request list scan); page load is not measurably slowed.

## §6. Navigation, web platform, browser data (4.6–4.8)

6.1. Omnibox suggestions come from indexed, paged history/bookmarks queries. Search-engine suggest is opt-in (off by default); the engine is choosable.
6.2. Tab suspension: LRU-first, pinned last, snapshot + state saved first. A suspended tab restores URL + scroll + form state on tap.
6.3. Permissions (camera/mic/location/notifications): per-site prompt, remembered per site; camera/mic/location never default to ALLOW.
6.4. `intent://`/custom-scheme/app-links open only after user confirmation, every time. Cert errors show an interstitial, never a silent bypass.
6.5. `browser.db` is opened only by the `:browser` process. The engine never opens it. Bookmarks HTML import/export round-trips exactly.
6.6. Passwords/forms go through Android Autofill only. The app stores no password and ships no password manager.

## §7. Grabber (4.10)

7.1. Long-press menu: "Download with NeoDM", "Open in new tab", "Copy link" — all three work on link/image/video.
7.2. Grabber lists page links/images/media with type/size, filterable by type/size/regex, with select-all; the list is virtualized.
7.3. A grabber selection goes through the normal add-flow (3.8 batch add). Nothing is silently queued.
7.4. Per-site auto-capture rules (`site_rules`: ASK/AUTO/NEVER + folder + UA + max connections + extra headers ref) are honoured per site; the browser reads them over IPC, never by opening the main DB.

## §8. Release gate (4.11)

8.1. `browser_enabled` (DataStore, default OFF) gates the browser destination.
8.2. The gate runs web-compat + perf + chaos as one gate. Any failure keeps the flag OFF and names the failing item. The flag flips only on a full pass, and the flip is recorded.

## §9. Extractor (5.1–5.2)

9.1. One interface: `Extractor.supports(url)` + `extract(url, context): ExtractResult`. No feature code calls a parser directly (architecture test enforces).
9.2. The extractor never downloads and never writes the database. It returns URLs + metadata only; every download goes through the engine.
9.3. The parser is pure Kotlin (no Android imports), JVM unit-testable on recorded manifest fixtures.
9.4. Parser inputs are bounded: manifest size cap 1 MiB, segment-count cap 10,000 per playlist. Exceeding a cap is a typed error, never a crash or OOM.
9.5. DRM (Widevine/PlayReady/FairPlay) and DRM-based SAMPLE-AES produce a clear "DRM not supported" error — no key fetch, no circumvention.
9.6. Malformed manifests produce a typed error, never a crash. Live playlists (no `ENDLIST`) are record-until-stop or reject — decided before the download starts.

## §10. Playlist downloads (5.3–5.4)

10.1. Playlist downloads use `transferKind=PLAYLIST` and the `Transport` interface; planner/workers/retry/checkpoint/recovery are shared with HTTP — no second downloader.
10.2. `playlist_segments` is the single source of truth for playlist progress (composite PK `downloadId + segmentIndex`). Resume is segment-level; finished segments are never re-fetched.
10.3. Parallelism is capped by `DeviceProfile.hlsParallelSegments` (LOW 3 / MID 6 / HIGH 8).
10.4. Unknown total size shows segments done/total, never a faked byte total.
10.5. Playlist downloads ride the 2.5 speed limiter and the 2.8 execution ladder like any download.
10.6. Remux is `MediaExtractor` → `MediaMuxer` (MP4: AAC, H.264, HEVC). On failure the original container is kept with a clear reason — never an empty or corrupt file.
10.7. Preflight requires ~3× the file size (part + remux temp + publish copy); short space pauses with `OUT_OF_SPACE` before starting.
10.8. Publish goes through the existing single-pass verify+publish (2.7) after remux — one publish path.

## §11. Site extractors + drill (5.6–5.7)

11.1. One small `Extractor` implementation per site, each with its own contract tests, registered by URL pattern.
11.2. **Site gate before every site ships**: ToS/copyright review, DRM excluded, Play listing wording checked; the gate record is committed per site.
11.3. Site extractors ship in the APK. No downloaded executable code (dex/JS) ever adds a site.
11.4. A site's structure change breaks only that site's extractor. No per-site branch inside `:core-engine`.
11.5. The maintenance drill (report → extractor-only fix → contract tests → spot-check → release) is rehearsed once; extractor versions are tracked separately from the app version.

## §12. Forbidden (whole spec)

12.1. No YouTube downloading, no NewPipe, no yt-dlp, no DRM circumvention — in any form, in any micro-phase.
12.2. No silent background WebView refresh. No pseudo-incognito. No second refresh path, second credential store, second host-history table, second supervisor, second limiter, second ladder.
12.3. No credential value (cookie, password, key) in Room, logs, error strings, or IPC extras — references only.
12.4. No WebView behaviour claimed from a JVM test. On-device behaviour is proven on-device (Phase 8.2) or recorded as an open on-device row.
12.5. No GitHub push, no CI (owner rule: all phases 0–9 complete locally first).

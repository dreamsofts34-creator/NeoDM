# FINAL re-audit — Spec 025 settings / services / misc + Beta.7 plan (§16–§25, §27–§29)

Date: 2026-12-03 ~07:08–08:00 PKT. Lane 4 (re-audit). Read-only: no file
edited, no build/test run, no push, no SSH/VPS. Tree at main head
`5dcac84d` + all gap-fix batches landed.

Sources re-read in full for this span: `FEATURE_MAP.md` §16–§25, §27–§28
(plus §15 WebRTC cross-check and §29 UX rows in Beta.7 scope),
`1dm-parity.md` §16–§25 + §27–§29, `plan.md` (Batches I–M, §28 handling,
open questions 1–13), `proof-gap-audit.md` (first audit, 80 findings).
Every "done" row below was verified in code — row text was never trusted.
Clean-room throughout: 1DM research used for analysis only; no 1DM
code/strings/assets quoted beyond short identifiers needed as evidence.

## Headline verdict

**Zero Beta.6-scope code gaps remain in this span.** Every Beta.6 claim in
§16–§25/§27–§28 that says "done" was verified in the tree (manifest flags,
WebRTC guard, voice wiring, B3 walk-up, hide-element picker, minimal
per-site model, Media3 catalog), and no row in this span turned out to be
Beta.6 scope that was missed and left unbuilt.

What remains in this span is **16 documentation / plan / count items
(G-1–G-16, all P2 except G-13 at P1)** — stale row statuses that
under-claim what is built, a Beta.7 plan that omits one row from one
batch's exit criteria and over-claims one row's remaining scope, and a
count reconciliation that is wrong in four places, not one. No code gap,
no constraint violation, no owner-gate breach. The single most
consequential finding is the count one: **the true checklist total is
543 rows, not 542** (G-1), and the plan batch-map table is **two** rows
short of it, not one (G-2).

## Counts (span rows only)

Span = §16–§25 (118 rows) + §27–§28 (17 rows) + §29 Beta.7 rows (21 rows:
J 5, K1 2, K2 1, K3 5, L 8) = **150 rows**.

| Verdict | Count | Rows |
|---|---|---|
| Verified done / correctly not-built / correctly plan-only / 0-violation | 40 | §16: 1 (Media3 catalog) · §19: 2 (hide-element picker; find-in-page, code-verified, row still says partial — see G-8) · §21: 3 (minimal model, subdomain walk-up, defaults) · §23: 8 (plan-only, module empty) · §24: 3 (manifest flags, notification, Firebase not-built) · §25: 6 (voice, NTP, 4 not-built) · §27: 9 (0 violations) · §28: 8 (handling verified) |
| Partial — remainder is Beta.7-planned | 8 | §18: 1 (generation counter built, UserScriptAPI not) · §21: 1 (consumers) · §22: 1 (fragment mapping) · §24: 3 (FGS types, tiles, manifest flags row) · §29: 2 (UX-01, UX-09 — cores ship) |
| Beta.7-planned (not started) | 102 | §16: 20 · §17: 9 · §18: 8 · §19: 11 · §20: 7 · §21: 11 · §22: 10 · §24: 6 · §25: 1 (reverse-image) · §29: 19 |
| **Total** | **150** | 40 + 8 + 102 = 150 ✓ |
| Still open, Beta.6 scope (code) | **0** | — |
| Still open, Beta.7 scope (code) | 102 + 8 partial remainders | = the Beta.7 program, as planned |

## (1) Per-row verdict table

Status key: `VD` = verified done (or correctly not-built / plan-only /
0-violation) · `P` = partial, remainder Beta.7-planned · `B7` = Beta.7-planned,
not started · `DOC` = row status is stale (see gap list); the code state is
given, not the row text.

### §16 Overlay video player — Batch I (21 rows)

| Row | Verdict | Evidence |
|---|---|---|
| In-browser overlay player (Media3/ExoPlayer, OUR Compose overlay, NOT a separate activity) | B7 | No `:feature-player` module; no `VideoPlayerOverlay`/player code anywhere in `app/`, `feature-browser/`, `fulguris-core/` |
| Aspect-ratio control (`applyAspectRatio`, `buildAspectJS`) | B7 | No hits |
| Subtitles — SRT/VTT/ASS, bitmap-cue positioning, bottom padding | B7 | No hits |
| Equalizer + loudness gain | B7 | No hits |
| Pinch scale + visual boost | B7 | No hits |
| Toolbar rows (single-line/column/scrollable, draggable, orientation-aware) | B7 | No hits |
| Long-press labels | B7 | No hits |
| Loop (`applyLoopJavascriptResult`) | B7 | No hits |
| Persisted JS values | B7 | No hits |
| HUD theming + popup text colors | B7 | No hits |
| Control visibility + `bringOverlayToFrontForControls` | B7 | No hits |
| PiP (`maintainPipAspectRatio`, `matchVideoRefreshRate`) | B7 | No hits |
| Background playback via `mediaPlayback` FGS + `MediaSession` token (`media_session_token`) | B7 | No `mediaPlayback` FGS type in any manifest; no `MediaSession` token code |
| Completion listener | B7 | No hits |
| Per-site player options (play-in-landscape, minimize, screen-lock, DRM, preview-open, disable-auto-subtitle-capture) | B7 | No hits (getters live only in the §16 12-getters row, also B7) |
| Page-side script (WebRTC guard + PDF `<object>` guard + accept-language caching via `JSInterface.setPageAcceptLanguage`) | B7 | Zero hits for `setPageAcceptLanguage`; zero PDF-`<object>` guard; no player script file. The WebRTC *guard logic* already exists inside the §3 combined script (see §15 split below) — the player script itself is not built |
| Entry points: media sheet "Play" / B-03 fallback / browser menu toggle | B7 | No hits |
| Player → download listener hand-off (`onDownloadStartOverlayVideoPlayer` equivalent) | B7 | §9 overlay-form row is G1/done, but the player side that calls it does not exist |
| FFmpeg muxing path (shared with §26, one native path) | B7 | No FFmpeg artifact/dependency; only `ffmpegConcatRequired` flags + MediaMuxer (see adjudication) |
| Per-site player settings (12 getters) | B7 | None of the 12 getters exist as player settings (3 of them exist only as minimal-model fields — see §21 note) |
| Media3 ExoPlayer 1.11.1 in the version catalog | VD | `gradle/libs.versions.toml:83-86` (`media3 = "1.11.1"`), `:227-229` (`media3-exoplayer`); no player code uses it yet — catalog presence only, correctly "done — keep" |

§16 note — long-press seek: FEATURE_MAP §16's feature list names
"long-press seek" as a behaviour to build, but no §16 checklist row covers
it (the "Long-press labels" row is labels, not seek; the getter
`getOverlayLongPressSeek` appears only inside the 12-getters row). Plan
Batch I *does* name it ("long-press seek + long-press labels" in Delivers),
so this is a checklist-row omission, not a class-(c) item — see G-11.

### §15 WebRTC row — split verification (cross-check, §15 is lane 3's span)

| Row | Verdict | Evidence |
|---|---|---|
| §15 WebRTC leak protection (checklist line 451: `partial`) | VD — split correctly recorded | Guard BUILT by F-SCRIPTS: `WEBRTC_GUARD_SCRIPT` in every combined document-start script (`fulguris-core/.../documentstart/DocumentStartScripts.kt:1234-1265`, `RTCPeerConnection` + webkit/moz prefixes replaced with a SecurityError-throwing constructor); per-site `blockWebRTCLeak` flag (`feature-browser/.../BrowserChrome.kt:119-120`, `BrowserDb.kt:36,212`); toggle in site-info sheet (`app/.../screens/SiteInfoSheet.kt:164-181`); toggle reloads the tab immediately (`FulgurisBrowserHost.kt:672-682`, `webRtcLeakChanged` in `needsReload`); decision function `shouldApplyWebRtcLeakGuard` (`fulguris-core/.../DomainSettings.kt:238-244`). Player side correctly still Batch I: §16 page-side-script row (checklist line 475) is `not started`, and no player script exists (see §16 row above). The row's `partial` status and its "player side stays Batch I" note are accurate. |

### §17 Password manager + autofill — Batch K1 (9 rows)

| Row | Verdict | Evidence |
|---|---|---|
| `PasswordAutofillManager` with the exact two hooks | B7 | Only KDoc references to the name exist: `fulguris-core/.../view/WebPageClient.kt:371,961`, `WebPageChromeClient.kt:91`, `pipeline/MainFrameNavigationHook.kt:5` (hook points built in B/C, manager itself absent) |
| Main-frame navigation hook (`createMainFrameNavigationRequest`, server-redirect detection) | B7 | Hook point exists (`MainFrameNavigationHook`); the manager call does not |
| `onExternalBrowsingContextRequested` FIRST in `onCreateWindow` | B7 | Call site exists in C; the manager call does not |
| Page-side script (OUR OWN JS, login-form detect/offer/fill) | B7 | No hits |
| Encrypted credential storage (Keystore + encrypted Room/DataStore) | B7 | No hits |
| Save/update prompt (per-site `passwordSaveUpdatePromptEnabled`) + master `passwordManagerEnabled` | B7 | No hits |
| System autofill wiring (`setSystemAutofillEnabled(pref)`) | B7 (DOC — see G-12) | §1 step 2 already wires `setSystemAutofillEnabled(autofillEnabled)` (F-BROWSER-SETTINGS A7). This row duplicates it as written; K1 should strike it or re-scope it to the password-manager pref explicitly |
| Saved Passwords screen (list, search, delete, reveal-with-auth) | B7 | No hits |
| Password manager settings screen | B7 | No hits |

### §18 Userscripts — Batch K2 (9 rows)

| Row | Verdict | Evidence |
|---|---|---|
| `UserScript` model (exact field set incl. host-policy sets + `hostPolicyRevision`) | B7 | Zero hits for `UserScript` in `app/`, `feature-browser/`, `fulguris-core/` production code |
| Supporting classes + UI surfaces (list/log/permission/notification) | B7 | No hits |
| Script runner (document-start injection + iframe agent + polyfills) | B7 | No hits |
| `getUserScriptAPI()` accessor; document generation counter is the userscript API's generation | P | Generation-counter half IS built: per-tab `DocumentGeneration`, first document = 0, bound by WebPageClient (F-SCRIPTS B2). The accessor + `UserScriptAPI` itself remain not started (Batch K2) — row text already says exactly this |
| `UserScriptAPI` native bridge (download/storage/notifications/clipboard, permission-gated) | B7 | No hits |
| Permission UI (per-script host allow/block/deny + grant prompts) | B7 | No hits |
| Execution log (per-run entries with errors) | B7 | No hits |
| `action_userscript_download` → §9 hand-off (`allowDownloadWithoutConfirmation`) | B7 | No hits |
| Security rule (hard): page origin + granted permissions ONLY; denied host denied even if `@match` includes it | B7 (rule) | No code to violate it yet; rule stands for K2 |

### §19 Translator + reader + misc — Batch K3 (13 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Translator: OUR OWN page-translator JS + `TranslationBarController` + bottom-sheet picker | B7 | Zero hits for `TranslationBar` / `page_translator` |
| Translator: per-site `getPageTranslation()` + translate-API host exclusion + accept-language caching | B7 | Zero hits for `getPageTranslation` / `setPageAcceptLanguage`; the §5 exclusion itself is done (lane 2's span) |
| Reader mode (Compose screen, reuse existing readability approach) | B7 | Zero hits for `ReadingActivity` / `ReaderMode` |
| Long-press capture (nonce-guarded script + image/link menus → §9) | B7 | The §3 long-press *script* is installed (Batch D, done); the K3 row's menus + wiring are not built — row correctly `not started` |
| Per-site `getForceEnableContextMenu()` + `getForceEnableText()` | B7 | No hits |
| Hide-element picker (OUR OWN element-picker JS + tap-to-hide → manual engine) | VD | Built: `FulgurisBrowserHost.kt:2054-2073` (`startHideElementPicker`, `onHideElementPicked` → `showHideElementConfirm`); row `done — 2026-12-02` verified |
| Text viewer (`view-source:` / text files) | B7 | Zero hits for `TextViewer` |
| URL-to-app mapping (per-URL table + `getAllowOpenExternalApp()`; `<queries>` block already added) | B7 | Zero hits for `UrlToAppMapping`; `allowOpenExternalApp` field exists in the minimal model (`BrowserChrome.kt`, default true) but the mapping table does not |
| Find-in-page — verify `WebViewTextFindListener` semantics (re-run on navigation when open) | VD (DOC — see G-8) | Semantics ARE implemented: `NeoState.rerunFindIfOpen()` (`app/.../model/NeoState.kt:1694-1700`, "Chrome re-applies the query when the page commits or the tab switches") called on tab switch (`FulgurisBrowserHost.kt:1180`) and on `onPageStarted` (`:1228`); test references exist (`NeoStateBrowserTest.kt`, `BrowserEdgeStateTest.kt`). Row still says `partial — verify`; it is verifiable as done |
| Search view (`ESearchView` equivalent — OUR omnibox search UI) | B7 (note) | `OmniboxBar` + search suggestions ship (spec 023 B-05), so K3 should verify-and-tick rather than build a second search view; row as written does not record that question |
| Menu strips (`ShortcutMenuStripSettingsActivity`, `MenuStripInfo`, `ToolbarMenuInfo`) | B7 | No hits |
| `DataUsageInfo` (data-usage tracking) | B7 | Zero hits; overlaps UX-40 (also K3) — K3 owns both rows |
| Start page: NOTHING from 1DM's start page | VD (not-built, correct) | Nothing ported; NTP stays ours (§25) |

### §20 VPN / custom DNS — Batch K4 (7 rows)

| Row | Verdict | Evidence |
|---|---|---|
| `IDMVpnService extends VpnService` (`specialUse`, DNS per-Network, packet/DNS helpers, lifecycle) | B7 | Zero hits for `VpnService` in production code; no `:feature-vpn` module |
| VpnService static helpers (smali-only, implement from observable behaviour) | B7 | No hits |
| Custom DNS (DoT/DoH server selection, `CustomDNSInfo` model) — browser-only, no VPN permission | B7 | No `CustomDNSInfo`. The engine's OkHttp DoH resolver (`AppModule.kt:344-349`, Phase 3.14 T105) is engine DNS, not this feature — not a partial build |
| `removeIdentifyingHeader` + `httpsEverywhere` per-site flags | B7 (DOC — see G-5) | Half built: `httpsEverywhere` per-site field exists (`BrowserChrome.kt:123-124`, `BrowserDb.kt:38,216`) AND is consulted by the pipeline (`WebPageClient.kt:347-350`, `httpsEverywhereForPage`). `removeIdentifyingHeader` exists only as a global pref (`FulgurisCorePreferences.kt:62`, `FulgurisBrowserHost.kt:782`, `WebViewSettingsApplier.kt:343,359`, default false) — no per-site flag. Row says `not started`; it should be `partial` |
| Relay decision in §2 step 18 (route through relay when DNS/VPN on, else pass-through) | B7 (note — see G-14) | Step 18 now has a real producer from F-RELAY (`WebPageClient.kt` `relay = { request -> webResourceRelay.serve(request) }`, with an explicit code comment "This is NOT K4's VPN relay: nothing here routes through a VPN or touches DNS"). K4 must compose its gating with that wiring, not replace it; the plan does not state the composition |
| Full `VpnService` (DNS per-Network, VPN-based blocking) — ONLY on user opt-in | B7 | Not built; correctly gated on opt-in |
| Settings → Privacy → DNS & VPN screen | B7 | No hits |

### §21 Per-site settings model — Batch A (minimal) + Batch J (full) (15 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Minimal model, Batch A (18 P0 fields) | VD | All 18 fields present in `SiteSettings` (`feature-browser/.../BrowserChrome.kt`): `adBlockerOff`, `blockWebsite`, `blockImages`, `thirdPartyCookies`, `popupHandling`, `captureResources`, `skipDownloadEditor`, `javaScriptEnabled` (`:56`, default true), `desktopMode`, `useragent`, `textZoom`, `darkMode`, `cookies`, `doNotTrack`, `saveData`, `blockWebRTCLeak`, `ignoreSSLErrors`, `httpsEverywhere` (+ extras already present: `cacheIFrameUrls`, additional sniffer sets, `allowOpenExternalApp`, `askOpenTab`) |
| Blocking getters (11) | B7 | Tri-state int getters do not exist; Boolean fields exist only for the minimal subset |
| Capture/sniffer getters (10) | B7 | Not started |
| Navigation/popups getters (19) | B7 | Not started |
| Player getters (9) | B7 | Not started. Note: FEATURE_MAP §21's player list has 12 names; the other 3 (`getDisableAutomaticSubtitleCaptureInBrowser`, `getDisableDarkModeInPreviewDialog`, `getDrmHandling`) are covered by the §16 12-getters row, not this row — the 77-getter total still reconciles (11+10+19+9+3+10+4+11 = 77) |
| Permissions getters (3) | B7 | Not started |
| Download/editor getters (10) | B7 | Not started |
| Text/selection getters (4) | B7 | Not started |
| Other/identity getters (11) | B7 | Not started |
| Bit-packed feature store (`OneBitStore`/`FourBitStore` longs + bit accessors) | B7 | No hits |
| Subdomain inheritance (`isUseForSubDomain()` walk-up) | VD | Walk-up LIVE in both paths: `SiteSettingsResolver.resolve` (`feature-browser/.../SiteSettingsResolver.kt:19`) called from `BrowserPrefsStore.kt:82` (store) and `FulgurisBrowserHost.kt:821` (live browsing path, `siteSettings(host)`). `isUseForSubDomain()` gate still Batch J: the only hit is the comment at `SiteSettingsResolver.kt:12` ("Batch J adds the `isUseForSubDomain` gate") — no field, no gate in production code. Row text records exactly this split |
| Every consumer reads the per-site record, never global-only | P | Several consumers already read per-site (`popupHandling` three-state policy wins, `FulgurisBrowserHost.kt:1729-1739`; `ignoreSSLErrors`, `:857,3439`; per-site `skipDownloadEditor`, `:2525-2535`); full coverage is Batch J. Row honestly `partial` |
| Site-info panel + Website settings list + per-site detail screen (OUR Compose) | B7 | Site-info sheet exists with per-site toggles (SSL, WebRTC), but the full list + detail screen do not |
| Migration of existing NeoDM per-site data into the new table | B7 | Not started |
| Per-site defaults (third-party cookies ON, search suggestions ON) | VD (keep) | `thirdPartyCookies` default true (`BrowserChrome.kt`); `searchSuggestEnabled` wired (`NeoSettingsSync.kt:421-424`, default ON per spec 023 B-05) |

### §22 Settings inventory (global) — Batch J (11 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Map 1DM's 9 fragments onto OUR Settings | P | Settings screens exist (`SettingsScreen.kt`); the 9-fragment mapping is incomplete (no UA picker, no ad-block sub-screens, no website-settings link). Row honestly `partial — extend` |
| UA picker (Default / Desktop / Mobile / Custom, single-choice dialog) | B7 | Zero hits |
| Ad-block management sub-screens under Settings → Ad-blocker (§7) | B7 | No hits |
| Website settings link in Advanced (§21) | B7 | No hits |
| Per-pref default-value + persistence tests | B7 (rule) | Rule, not code; stands for J |
| `DomainPartLimitActivity` (per-domain part limits) | B7 | No hits |
| `WebsiteDownloadLimit` (per-site download limits) | B7 | No hits |
| `NotificationOptOutActivity` (notification opt-out) | B7 | No hits |
| `Archive` (archived downloads) | B7 | No hits |
| `ColorSelection` + `CustomThemePreviewActivity` (verify parity with OUR theme system) | B7 | No hits; verify-item, not a build |
| Global prefs cross-check (every §22 pref owned by its section; none stored-but-unwired) | B7 | Not started as a cross-check; individual prefs verified owned elsewhere in this audit |

### §23 Torrent — Batch M, PLAN ONLY (8 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Engine (`jlibtorrent` vs libtorrent4j decision) | VD (plan-only) | No engine; decision open, correctly undecided |
| `Torrent` + `TorrentFile` models | VD (plan-only) | No hits |
| Magnet parsing with tracker extraction | VD (plan-only) | No hits (magnet hand-off row in §9 is honestly `not started (torrent plan only)`) |
| Torrent engine as a `DownloadInfo` source | VD (plan-only) | No hits |
| `TorrentDetails` (details/files/peers) | VD (plan-only) | No hits |
| Torrent settings | VD (plan-only) | No hits |
| Service actions (`torrent_apply_change` / `torrent_apply_rejected` / `remove_non_running_torrents`) | VD (plan-only) | No hits |
| Editor torrent-file cleanup rule (§9.3) | VD (plan-only) | No hits |

Plan-only verification: `feature-torrent/` contains only
`src/main/AndroidManifest.xml`, `src/test/.../TorrentPlaceholderTest.kt`,
`build.gradle.kts` (no production source); `:app` depends on it
(`app/build.gradle.kts:111`) — empty module on the classpath, harmless,
exactly as the first audit recorded. Owner deferral (2026-11-30, after
Alpha) still stands; nothing built.

### §24 Services, notifications, tiles, backup — Batch L (12 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Foreground service types in manifest (`specialUse` download, `dataSync` media-scan/backup, `mediaPlayback` player) + matching permissions | P | Only ONE `foregroundServiceType` in all manifests: `DownloadService` = `dataSync` (`app/src/main/AndroidManifest.xml:126`); `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` permissions declared (`:4-5`). No `specialUse` download type, no `mediaPlayback` player type, no `FOREGROUND_SERVICE_SPECIAL_USE` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK` permissions. Row honestly `partial — declare` |
| Media scanner service (`MediaScannerService`, `dataSync`) | B7 | No hits |
| Temp-files deletion (`TempFilesDeletionService`, `specialUse`) | B7 | No hits |
| 4 quick-settings tiles + tile-settings screen (`TileInfo` model) | P (DOC — see G-6) | ONE tile ships: `DownloadTileService` (pause/resume-all, Phase 3.12 FR-3.12-04), declared in the manifest (`AndroidManifest.xml:242-250`), sole file in `app/.../tile/`. Tiles 2–4 (Wi-Fi-only toggle, scheduler toggle, open NeoDM) + `TileInfo` + settings screen are missing, and the existing tile is a plain `TileService` (no `:IDMTileService` process, no `specialUse` type — see G-16). Row says `not started`; it should be `partial` |
| Backup/restore (encrypted backup file; `BackupRestoreActivity` + `AppActionBackupService` as WorkManager job) | B7 | No hits for `BackupRestore` / `AppActionBackupService` |
| Logcat attachment in Debug-logs export (toggle, OFF by default, sanitised) | B7 | No hits for `LogcatCapture` |
| Check-for-updates job (`CheckAppVersion`, manual, Settings → About) | B7 | No hits for `CheckAppVersion` |
| Manifest flags: `largeHeap`, `hardwareAccelerated`, `configChanges` full set on every browser activity | VD | All three verified: `android:hardwareAccelerated="true"` (`AndroidManifest.xml:108`), `android:largeHeap="true"` (`:109`), `configChanges="keyboard|keyboardHidden|orientation|screenLayout|uiMode|screenSize|smallestScreenSize"` on BOTH browser activities — `.MainActivity` (`:156`) and `com.dreamsofts.neodm.browser.BrowserActivity` (`:277`). Exact 1DM set, both activities |
| Manifest flags: `networkSecurityConfig`, `allowBackup`, `preserveLegacyExternalStorage`, `requestLegacyExternalStorage`; no `usesCleartextTraffic` | P (DOC — see G-7) | `allowBackup="false"` (`:107`) and `networkSecurityConfig="@xml/network_security_config"` (`:116`) ARE declared; `preserveLegacyExternalStorage` / `requestLegacyExternalStorage` absent; `usesCleartextTraffic` absent (correct). Row says `not started`; it should be `partial` |
| Manifest permissions inventory (declare only what is used; QUERY_ALL_PACKAGES / PACKAGE_USAGE_STATS need justification) | B7 | No inventory pass recorded; Batch L scope stands |
| `IDMFirebaseMessagingService` — NOT built (no Firebase, §27) | VD (not-built, correct) | No Firebase service, no Firebase dependency |
| Download notification (stays OUR design) | VD (keep) | Notification exists as before; no 1DM port |

### §25 Start page / NTP — Batch L, wiring only (7 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Reverse-image search wiring (`getReverseImageUploadPage` equivalent — "search by image" in omnibox menu) | B7 | Zero hits for reverse-image / search-by-image in `app/`, `feature-browser/` |
| Voice search result delivery (omnibox voice button → same bridge shape) | VD | Fully wired: mic button `OmniboxBar.kt:362` → `NeoState.requestVoiceSearch()` (`NeoState.kt:2101-2102`) → `MainActivity` `RecognizerIntent` flow (`MainActivity.kt:795-806`, result at `:344`) → `neoState.onVoiceSearchResult(text)` (`:806`, `NeoState.kt:2108`); also the overflow-menu entry (`Overlays.kt:152`). Row `done — 2026-12-03 (L-1)` verified |
| Start-page bridge methods (7) — NOT ported | VD (not-built, correct) | No hits |
| Start-page input handling (`StartPageInputConnection`, `StartPageActionModeCallback[2]`) — NOT ported | VD (not-built, correct) | No hits; OUR NTP is Compose |
| 1DM start-page assets (`homepage.js`, `ui.js`, `a.json`, `android_bridge.js`) — NOT ported | VD (not-built, correct) | No such assets; `app/src/main/assets/` holds only fonts; `feature-browser/.../assets/` holds only our own `neodm-blocklist.txt` / `neodm-filters.txt` |
| 1DM start page (news feed, tile icons, VPAID wrapper) | VD (not-built, correct) | Nothing ported |
| OUR NTP (shortcuts, omnibox, G-logo slot — C-01 still blocked) | VD (keep) | Text wordmark only (`BrowserScreen.kt:388`, "Modest, Chrome-proportioned wordmark"); no Google drawable in `res/`; C-01 still asset-blocked (see adjudication) |

### §27 What NOT to build — constraints (9 rows)

Re-verified 0 violations. Method: case-insensitive greps over all
production sources (`.kt`, `.xml`, `.kts`, excluding `build/`,
`specs/025-*`, `research_notes/`), plus module/graph checks.

| Constraint | Verdict | Evidence |
|---|---|---|
| No Fulguris UI port (no `WebBrowserActivity`, `TabsDrawerView`, `MenuPopupWindow`, Fulguris XML layouts) | VD — 0 violations | Zero code hits. Only hit is a KDoc comment in `fulguris-core/.../view/WebViewEx.kt:29` ("context to `WebBrowserActivity`, show a Material dialog, or…") — a comment, not a port |
| No literal copy of 1DM code, strings, assets, or resources | VD — 0 violations | Zero 1DM strings in `res/`; assets are our own (`neodm-blocklist.txt`, `neodm-filters.txt`, Geist OFL font). Code hits for "1DM" are KDoc/comments only ("1DM's …", e.g. `MainActivity.kt:290-294`, `DownloadService.kt:42-50,90`) — behaviour references, not copied code |
| No 1DM branding, strings, or assets; NTP G-logo needs the official asset (C-01) | VD — 0 violations | Text wordmark only (see §25); no lookalike drawn |
| No torrent build until the owner says go (§23, plan only) | VD — 0 violations | Module empty (see §23) |
| No VPN-based blocking until the user explicitly opts in (§20, custom DNS first) | VD — 0 violations | No VPN code at all |
| No Firebase / remote config (`idmf-20146.firebaseio.com`) | VD — 0 violations | Zero Firebase references in code/gradle. One dead comment: `fulguris-core/.../TabsManager.kt:489` ("TODO: report this using firebase or local crash logs") — a comment, not a dependency (see G-15) |
| No "world's first most intelligent" copy (NIA ambition, not user-facing copy) | VD — 0 violations | No such copy in the app |
| No mock/fake data in the real product | VD — 0 violations | No mock-data code found in production sources in this span |
| Do not resurrect 1DM's or Fulguris's download stack; NeoDM engine stays; Ketch is a separate owner decision | VD — 0 violations | Engine is `:core-engine` throughout; zero Ketch references in production code (only `SocketChannel` noise in `:harness`) |

Dead remnants (NOT violations — cleanup, P2, see G-15): (1)
`DownloadStatus.MCP` enum value + its KDoc ("BROWSER/EXTRACTOR/REMOTE/MCP
are later phases", `core-data/.../DownloadStatus.kt:55-61`) — the `:mcp`
module directory does not exist and `:mcp` is not in
`settings.gradle.kts`; (2) stale KDoc in
`feature-browser/.../BrowserEngine.kt:14` ("Phase 7's MCP browser tools
drive this interface"); (3) MCP-server strings in the reference-only
`ui-v2/NeoDM_Compose/` directory (`SubScreens.kt:137`, `SettingsScreen.kt:50`
— "Runs a local MCP server inside NeoDM"), which is NOT on the build
classpath (no `ui-v2` reference in any `.kts`); (4) the Firebase TODO
comment above. NIA appears only in the historical
`specs/011-phase-6-7/logs/nia-toggle-test-draft.kt` (pre-strip test draft),
never in production code. No dual-connection / NeoNet / local-LLM code.

### §28 Still-unconfirmed items (8 rows — handling verified)

| # | Item | Verdict |
|---|---|---|
| 1 | Filter-list default on/off per list (seed `enabled` not fully decoded) | Handling verified: Batch C shipped the licence-verified default set (Online Malicious URL Blocklist, Fanboy's Annoyance, Easylist Cookie, FFAdblock, NeoDM's own list; GPL/CC BY-SA lists seeded DISABLED — plan OQ-1 correction). The decompile follow-up on 1DM's per-list defaults is still open as recorded; it can only change which *compatible* lists are ON by default |
| 2 | `i.x73` setup call + exact `i.m70` static URL check (call-site only, not fully decoded) | Handling verified as best-effort — with one placement note: F-BROWSER-SETTINGS decoded the `i.m70` check as the ad-block surrogate/redirect-resource factory and recorded "wiring it is engine work, outside this lane". No batch owns that engine plug-in — see G-13 |
| 3 | Firebase (`idmf-20146.firebaseio.com`) — what is fetched at runtime | VD — no action, correctly (§27); no Firebase in the tree |
| 4 | jadx gaps (59 errors; `i.j12`/`i.et6` smali-only; `LightningView.initWebView` not decompiled) | Handling verified: re-read smali on demand; no guessing found in this span |
| 5 | classes10/classes3 jadx runs finished | VD — informational, no action |
| 6 | No runtime behaviour observed (APK never installed/run) | VD — device verification is the only runtime proof; phone verdicts pending (owner) |
| 7 | Spec 022 deferred rows (D2, D4, D5, L1, L3, O1, P-2, P-3) | Recorded as built in Batch H (P-2/P-3 only); D2/D4/D5/L1/L3/O1 stay deferred. P-2/P-3 verification belongs to lane 3 (§15 span); this lane confirms only that the plan/checklist record matches |
| 8 | Spec 024 port lane state (ON HOLD; 31 drawables; Kotlin port NOT started) | VD — superseded by this spec; drawables kept as reference/assets only |

### §29 UX-audit rows in Beta.7 scope (21 rows)

| Row | Verdict | Evidence |
|---|---|---|
| UX-01 Bookmarks, full flow — Batch J scope: export/import, delete-all, 4 settings + OQ-5 gate ONLY (drawer + folders + add/edit/delete + store ship) | P | Core verified shipping: `BookmarkStore.kt` (bookmarks + `folderId`, folders flow `loadFolders`/`saveFolders`, `:16-24,64-88`) + `BrowserLibrary.kt` (BookmarksScreen). Missing sub-parts verified absent: no export/import/delete-all/settings/bookmarklet hits in `BrowserLibrary.kt`. Re-scope correctly recorded in checklist + plan Batch J + OQ-13 |
| UX-09 Search engine picker — Batch J scope: search-by-image entry + suggestions toggle ONLY (picker + dialog ship) | P (DOC — see G-9) | Picker verified shipping: `SearchEngineDialog` (`SettingsScreen.kt:76,170,307-312`), `BrowserPrefsStore.searchEngine` (`:57-61`), `NeoState.searchEngineId` (`:1104-1109`). BUT the suggestions toggle ALSO ships: `SettingsScreen.kt:211` (`ToggleRow("Search suggestions", state.searchSuggestEnabled, …)`), wired via `NeoSettingsSync.kt:421-424`. Remaining Batch J scope is therefore search-by-image entry ONLY, not "search-by-image + suggestions toggle" |
| UX-41 Theme download / import / export / share / submit — Batch J | B7 | Not started |
| UX-43 Settings search — Batch J | B7 | Not started |
| UX-48 Save tokens (OQ-2) — Batch J | B7 | Not started; correctly gated on the owner decision (plan OQ-12) |
| UX-35 Password-manager lock (PIN + biometric, lock on pause, lock-now, change-PIN) — Batch K1 | B7 | Not started; correctly in K1 per the coordinator's correction (G-2 in the first audit) |
| UX-36 Password generator + HTTPS-only — Batch K1 | B7 | Not started; correctly in K1 |
| UX-37 Userscript list bulk actions + update check — Batch K2 | B7 | Not started; correctly in K2 per the coordinator's correction (G-3) |
| UX-04 Save page + Saved pages — Batch K3 | B7 | Not started; correctly in K3 per the coordinator's correction (G-4) |
| UX-05 Print page — Batch K3 | B7 | Not started; correctly in K3 |
| UX-38 Reader text-to-speech — Batch K3 | B7 | Not started; correctly in K3 |
| UX-39 Hide-element bulk review — Batch K3 | B7 | Not started; picker itself is done (§19), bulk review is correctly the only K3 remainder (first-audit L-6) |
| UX-40 Data usage limit + session stats — Batch K3 | B7 (DOC — see G-10) | Not started; checklist says Batch K3, but plan Batch K3's Covers line and exit criteria name only UX-04/05/38/39 — UX-40 is missing from both while the batch-map count (18) assumes it |
| UX-07 Add to Home screen — Batch L | B7 | Not started; correctly in L per the coordinator's correction (G-5) |
| UX-08 Exit flows (two options) — Batch L | B7 | Not started; correctly in L, with the plan's confirm-dialog decision note |
| UX-42 Alternate app icons — Batch L | B7 | Not started; correctly in L |
| UX-44 Help / FAQs / tutorial / community / About — Batch L | B7 | Not started; correctly in L |
| UX-45 Background-download troubleshooter — Batch L | B7 | Not started; correctly in L |
| UX-46 Feedback / copyright — Batch L | B7 | Not started; correctly in L |
| UX-47 Clear app data & cache (in-app) — Batch L | B7 | Not started; correctly in L |
| UX-49 Dropbox link (OQ-1) — Batch L | B7 | Not started; correctly gated on the owner decision (plan OQ-11) |

Beta.7 plan completeness (other batches, verified against the coordinator's
corrections): Batch I names the FFmpeg acquisition step + owner as a
pre-start requirement, lists all 12 player getters, and carries the
WebRTC/FFmpeg exit criteria (guard injection verified — this audit
confirms the guard is built, Batch I owns only the player script) ✓.
Batch J carries the 5 UX rows (re-scoped, with the G-9 correction above)
+ the tri-state migration step (Boolean `skipDownloadEditor` → tri-state
int + 4 variants, `false`→unset mapping; legacy `popupsAllowed` Boolean
folded into tri-state `popupHandling` — both fields currently coexist in
`SiteSettings`, confirming the migration is still needed) ✓. K1 carries
UX-35/36 ✓. K2 carries UX-37 ✓. K3 carries UX-04/05/38/39 + hide-element
struck (L-6) ✓ except UX-40 (G-10). L carries the 8 UX rows + manifest
target values (`allowBackup` decision, `specialUse` Play declaration) ✓,
with voice struck (L-1, verified above) ✓.

## (2) Remaining gaps

Class key: (a) Beta.6-scope code gap — must be fixed before Beta.6 is
declared done · (b) Beta.7-planned item — code work owned by a Beta.7 batch
· (c) FEATURE_MAP logic with NO checklist row and NO plan handling ·
(d) doc/plan/count staleness — no code work, but the record is wrong and
feeds the owner's completion bar.

**There are zero class-(a) gaps in this span and zero class-(c) items
(see adjudication §4 below).** The list below is therefore all class (d),
plus one class-(b)-adjacent placement item (G-13).

### G-1 — Checklist total is 543, not 542 (class d, P2)

1DM evidence: none — this is a counting error in the checklist itself.
Direct row counts (parser + hand-count of §4/§9/§14 tables): §4 = **35**
(header claims 34), §9 = **40** (header claims 41), §14 = **11** (header
claims 10); every other section matches its header claim. True total =
**543**. The "542" appears in three places: the checklist header
("Total: 542 rows"), the checklist coverage-count table (§4 34, §9 41,
§14 10, total 542), and `plan.md:4` ("542 rows — 489 FEATURE_MAP items +
49 UX-audit additions in §29 + 4 audit-added rows"). Root cause: the
audit added **five** rows, not four — §26 D1 (progress stall), §14
revocability row (F-APP-CHROME), §14 D2 + D3 (F-TABS-CRASH), §4 Gap-16
take-for-URL (F-HANDOFF) — but the revocability row was never counted,
and the Gap-16 row was filed under §4, not §9 (it sits in the §4 table
as "Pending SW Prepared: take-for-URL", `1dm-parity.md` §4 tail). Fix:
correct the three "542" claims to 543, §4 34→35, §9 41→40, §14 10→11,
and record the audit-added rows as five.

### G-2 — plan.md batch-map drift is 2 rows, not 1; FOUR batch counts are stale (class d, P2)

1DM evidence: none — plan arithmetic. The plan note (`plan.md:55-58`)
says the batch-map table "sums to 541, one short of the 542 total" and
asks the re-audit to "locate the stale batch count". There is no single
stale count — four are stale, and the true total is 543 (G-1), so the
table is **two** short:
- **Batch E: 34 → 35** (§4 is 35 rows; the Gap-16 row landed in §4).
- **Batch G1: 57 → 56** (§9 is 40, not 41: 40 + §10 6 + 10 UX = 56).
- **Batch H: 52 → 53** (§14 is 11, not 10: §12 14 + §13 11 + §14 11 +
  §15 12 = 48 + 5 UX = 53).
- **Batch G2: 33 → 34** (§26 is 18, not 17: §11 13 + §26 18 + 3 UX = 34;
  the G2 section text still says "§26 (17 rows) = 30 rows").
Corrected sum: 541 − 34 − 57 − 52 − 33 + 35 + 56 + 53 + 34 = **543** ✓.
If the note's framing ("the stale batch count") must name one, G2 is the
one its author suspected (the §26 D1 row was never propagated to the G2
count) — but E, G1 and H are stale from the same audit round and must be
fixed together, or the drift reappears.

### G-3 — Beta.6 staging line "380 parity rows" is stale; true Beta.6 = 385 (class d, P2)

`plan.md` staging: "Beta.6 = batches A–H (stability core, 380 parity
rows)". With corrected counts (G-2): 39+23+68+31+35+46+56+34+53 = **385**.
Beta.7 = 124 ✓ (21+30+11+10+18+7+27, verified). Total check:
385 + 124 + 8 (M) + 9 (§0) + 9 (§27) + 8 (§28) = **543** ✓. The "Beta.6
352 → 380 (+28)" line is history (pre-audit-rows) and may stay as such;
the staging line is present-tense and must read 385. (With the tabled,
uncorrected counts Beta.6 would be 383 — neither 380 nor 385 — which is
why the staging line cannot be fixed by touching one number alone.)

### G-4 — §14 `getHttpsEverywhere()` row says "partial — no pipeline step consults it"; the pipeline DOES consult it (class d, P2)

Row text (`1dm-parity.md` §14): "partial — 2026-12-02 (H): the accessor
exists; no pipeline step consults it (Batch B follow-up)". Falsified by
F-BROWSER-SETTINGS B2: `WebPageClient.kt:347-350` passes
`httpsEverywhereForPage = { pageUrl -> domainSettings.httpsEverywhere(hostOf(pageUrl) ?: "") }`
into the pipeline, and the §2 step-6 row records the consult as done. The
§14 row should be ticked `done — 2026-12-03`. (The §14 table is lane 3's
span for code; this finding is a row-status correction only.)

### G-5 — §20 row 4 ("removeIdentifyingHeader + httpsEverywhere per-site flags") says "not started"; the httpsEverywhere half is built (class d, P2)

Evidence: `httpsEverywhere` per-site field + pipeline consult (G-4
evidence); `removeIdentifyingHeader` exists only as a global pref
(default false — see §20 table). Row should be `partial`, with the
remainder (per-site `removeIdentifyingHeader`) staying in Batch K4. No
Beta.6-scope work is hidden here: the built half arrived via Batch A
(minimal model) + F-BROWSER-SETTINGS (B2), both Beta.6; the remainder is
genuinely K4.

### G-6 — §24 tiles row says "not started"; 1 of 4 tiles ships (class d, P2)

Evidence: `DownloadTileService` (pause/resume-all, Phase 3.12), manifest
`AndroidManifest.xml:242-250`. Row should be `partial`; Batch L's scope
is 3 more tiles (Wi-Fi-only toggle, scheduler toggle, open NeoDM) +
`TileInfo` model + tile-settings screen — not 4 tiles from scratch.

### G-7 — §24 manifest-flags row 9 says "not started"; 2 of 4 flags already exist (class d, P2)

Evidence: `allowBackup="false"` (`AndroidManifest.xml:107`) and
`networkSecurityConfig="@xml/network_security_config"` (`:116`) are
declared; `preserveLegacyExternalStorage` / `requestLegacyExternalStorage`
are absent; `usesCleartextTraffic` is absent (correct). Row should be
`partial`. Plan refinement for Batch L: the two legacy-storage flags are
Android 10/11-scoped and ignored at targetSdk 36 — L should record them
n/a (with the reason) rather than "declare" them, and the `allowBackup`
target decision (keep `false` with encrypted export vs flip to `true`)
is still the open call the plan already names.

### G-8 — §19 find-in-page row says "partial — verify"; the semantics are implemented and test-referenced (class d, P2)

Evidence: `NeoState.rerunFindIfOpen()` (`NeoState.kt:1694-1700`) is called
on tab switch (`FulgurisBrowserHost.kt:1180`) and on `onPageStarted`
(`:1228`), exactly the `WebViewTextFindListener` semantics the row asks
to verify; test files reference the find flow (`NeoStateBrowserTest.kt`,
`BrowserEdgeStateTest.kt`). Row should be ticked done (read-only brief:
tests were not re-run here; the tick is a verification tick on the
existing tests, not new code).

### G-9 — UX-09 Batch J scope over-claims: the suggestions toggle already ships (class d, P2)

Evidence: `SettingsScreen.kt:211` — `ToggleRow("Search suggestions",
state.searchSuggestEnabled, …)` — wired through `NeoSettingsSync.kt:421-424`.
The checklist + plan say Batch J's UX-09 remainder is "search-by-image
entry + suggestions toggle"; the remainder is search-by-image entry
ONLY. Batch J loses one sub-part, not one row — the row stays in J.

### G-10 — Batch K3's Covers line and exit criteria omit UX-40 (class d, P2)

Evidence: plan Batch K3 header says "§19 (13 rows) + UX-04/05/38/39"
(= 17) and its exit criteria say "all §19 rows + UX-04/05/38/39 ticked",
while the batch-map table counts K3 as 18 (= 13 + 5 UX) and the UX
distribution note counts K3 +5 (UX-04/05/38/39/40). UX-40 (Data usage
limit + session stats) is the dropped fifth row. The checklist correctly
assigns UX-40 to K3, so the row is not lost from the program — but K3's
exit criteria as written would let a lane close without it. Fix: name
UX-40 in the Covers line and exit criteria.

### G-11 — §16 long-press seek behaviour has no checklist row (class d, P2 — NOT class (c))

FEATURE_MAP §16's feature list names "long-press seek" as a behaviour to
build. The checklist has the "Long-press labels" row (different feature)
and the `getOverlayLongPressSeek` getter inside the 12-getters row, but
no feature row for long-press seek behaviour. Plan Batch I *does* name it
in Delivers ("long-press seek + long-press labels"), so it has plan
handling and fails the strict class-(c) definition — but Batch I's exit
criterion ("all §16 rows ticked") would not cover it. Fix: add one §16
row (total §16 21→22, program 543→544) or fold it explicitly into the
long-press-labels row.

### G-12 — §17 system-autofill row duplicates §1 step 2, already done (class d, P2)

Evidence: §1 step 2 wires `setSystemAutofillEnabled(autofillEnabled)`
(done 2026-12-02, split by F-BROWSER-SETTINGS A7). §17's row 7 ("System
autofill wiring (`setSystemAutofillEnabled(pref)`)") as written is
therefore already satisfied. Batch K1 should strike it or re-scope it
explicitly (e.g. "wire autofill to the password-manager pref") before
starting, or K1 will rebuild what §1 built.

### G-13 — §28.2 / step-3 surrogate factory has no owning batch (class b-adjacent, P1)

1DM evidence: FEATURE_MAP §2 step 3 (`i.m70` static URL check) + §28.2.
F-BROWSER-SETTINGS decoded the check as the ad-blocker's
surrogate/redirect-resource factory (known tracker/ad filenames →
neutered placeholder responses) and recorded "wiring it is engine work,
outside this lane; the seam stays for a future engine plug-in". No
Beta.7 batch owns that plug-in (it is not in I, J, K1–K4 or L), and no
accepted-gap record exists for it. This is the one item in this span
whose *work* is unplaced (not merely mis-recorded). Placement is for the
coordinator: assign it to a Beta.7 batch (K4's engine-adjacent work or a
small engine follow-up) or record it as an accepted gap with the reason.
Severity P1 (engine behaviour, not a doc nit) — but it is lane 1's
primary span (§2 step 3); this lane surfaces it only via §28.2.

### G-14 — K4 relay-decision row must state its composition with the F-RELAY step-18 producer (class d, P2)

Evidence: step 18 is no longer an empty slot — F-RELAY wires
`relay = { request -> webResourceRelay.serve(request) }` into it
(`WebPageClient.kt`), with an explicit comment that it is NOT K4's VPN
relay. Plan Batch K4's relay-decision item ("route through relay when
DNS/VPN on, else pass-through") does not say how the DNS/VPN gating
composes with the existing serve path. K4 must add the gating without
clobbering the §3.1 transport. Plan sentence, not code.

### G-15 — Dead MCP / Firebase remnants persist (not violations — cleanup, class d, P2)

Evidence: `DownloadStatus.MCP` enum value + KDoc
(`core-data/.../DownloadStatus.kt:55-61`); stale KDoc in
`feature-browser/.../BrowserEngine.kt:14`; MCP-server strings in the
reference-only `ui-v2/NeoDM_Compose/` directory (not on the classpath);
Firebase TODO comment in `fulguris-core/.../TabsManager.kt:489`. All four
were already noted by the first audit (2 remnants); the ui-v2 strings are
a third remnant found by this re-audit, and the Firebase TODO a fourth.
None is reachable from shipped code. Suggested cleanup (not a gate):
remove the enum value + KDocs, delete or annotate the ui-v2 strings,
resolve the TODO to "local crash logs".

### G-16 — Existing tile lacks 1DM's tile shape; Batch L should state adopt-or-diverge (class d, P2)

1DM evidence: FEATURE_MAP §24 — tile services run in process
`:IDMTileService` with `foregroundServiceType="specialUse"`. The shipped
`DownloadTileService` is a plain `TileService` (no dedicated process, no
FGS type). Batch L should state whether the 4-tile build adopts the
1DM process/type shape for all four tiles (including retrofitting the
existing one) or records a divergence with the reason. Plan sentence, not
code.

## (3) Adjudications

### A. Owner-decision gates still open — all correctly recorded, NONE built

| Gate | Verdict | Evidence |
|---|---|---|
| FFmpeg LGPL acquisition (plan OQ-3; Batch I pre-start requirement) | BLOCKED, correctly recorded, NOT built | Zero FFmpeg artifact/dependency in the tree (no match in any `.kts` / manifest / native lib). Only the G2 design anticipating it: `ffmpegConcatRequired*` flags (`DownloadEntity.kt:259-263`, migrations `:359-361`), `conversionNeeded=true` until FFmpeg lands (`EngineImpl.kt:7091,7108`), MediaMuxer-only remux (`RemuxStep.kt:81`, "no ffmpeg, no yt-dlp"). Plan Batch I carries the acquisition-step-or-no-muxing-fallback requirement; the G2 deadline was missed as recorded (G-8 in the first audit). No partial build |
| OQ-1 Dropbox token consumer — UX-49 (plan OQ-11) | PENDING, correctly recorded, NOT built | Zero "dropbox" hits in production code; UX-49 `not started — Batch L`, gated ("do not build until decided") in plan Batch L + OQ-11 |
| OQ-2 Save tokens exact use — UX-48 (plan OQ-12) | PENDING, correctly recorded, NOT built | Zero "save token" hits in production code; UX-48 `not started — Batch J` with the open question ("may belong in K1's token store instead") |
| OQ-5 Bookmarklets security review — UX-01 (plan OQ-13) | GATE, correctly recorded, NOT built | Zero "bookmarklet" hits in production code; gate carried in Batch J's UX-01 scope ("no bookmarklet execution ships without the review") |
| Ketch engine swap (owner: fix-first, deferred not dropped) | PENDING, correctly recorded, NOT built | Zero "ketch" hits in production code (only `SocketChannel` noise in `:harness`); engine remains `:core-engine` throughout; MEMORY + plan §27 record the deferral |
| C-01 Google G logo (official asset, owner supplies) | BLOCKED, correctly recorded, NOT built | Text wordmark only (`BrowserScreen.kt:388`); no Google drawable in `res/`; no lookalike drawn; NTP row honestly `done — keep` with the C-01 note |
| Play account (undecided — owner: "baad ma dekh len ge") | PENDING, correctly recorded, NOT built | No signing/Play-track config in `app/build.gradle.kts` (no `signingConfig` match); no Play-related code; MEMORY records it undecided. Nothing built, nothing partially built |

No gate was built or partially built in this round. The only near-miss is
FFmpeg-adjacent by design (flags + MediaMuxer), which is the recorded
fallback shape, not a partial FFmpeg build.

### B. plan.md 1-row table-sum drift — located (see G-2)

The stale batch count is not one count but four (E, G1, H, G2), and the
drift against the TRUE total is two rows (541 vs 543), because the "542
total" the note measures against is itself one short (G-1). The single
count the note's author most plausibly suspected — G2 (33 vs 34, the §26
D1 row never propagated) — is indeed stale, but fixing only G2 would
leave the table at 542 against a true 543: E (+1), G1 (−1) and H (+1)
must be fixed in the same edit. Corrected batch-map sum: 543.

### C. Checklist total (542) vs plan.md totals — full reconciliation

| Source | Claimed | Actual | Status |
|---|---|---|---|
| `1dm-parity.md` header ("Total: 542 rows") | 542 | **543** (G-1: §4 35, §9 40, §14 11) | Stale by 1 |
| `1dm-parity.md` coverage-count table (per-section numbers) | 542 | **543** (same three per-section errors) | Stale by 1 |
| `plan.md:4` ("542 rows — 489 + 49 + 4 audit-added rows") | 542 | **543** (audit added 5 rows, not 4 — the §14 revocability row was never counted; Gap-16 filed under §4, not §9) | Stale by 1 |
| `plan.md` batch-map table (sums to 541) | 541 (table sum) vs 542 (its Total row) | **543** (G-2: E 35, G1 56, H 53, G2 34) | Table is 2 short of truth; its Total row is 1 short |
| `plan.md` coverage-audit table (per-section numbers) | 542 | **543** (same three per-section errors: §4 34, §9 41, §14 10) | Stale by 1 |
| `plan.md` staging ("Beta.6 = 380 parity rows") | 380 | **385** (G-3) | Stale by 5 |
| `plan.md` staging ("Beta.7 = 124 parity rows") | 124 | **124** | Correct ✓ |
| Cross-check: 385 (Beta.6) + 124 (Beta.7) + 8 (M) + 9 (§0) + 9 (§27) + 8 (§28) | — | **543** ✓ | Reconciles once G-1–G-3 are applied |

Every count mismatch found is listed above. No other count mismatch was
found: the header per-section counts match the coverage tables everywhere
except §4/§9/§14, and every batch count except E/G1/G2/H matches its
sections + UX rows.

### D. Class (c) — FEATURE_MAP logic with NO checklist row and NO plan handling

**None found in §16–§25/§27–§29.** Checked section by section against the
checklist + plan:
- §16: all features have rows except long-press *seek behaviour* — but
  plan Batch I names it (G-11), so it has plan handling and is not
  class (c). (The 3 "extra" §21 player getters are covered by the §16
  12-getters row.)
- §17–§20: every FEATURE_MAP item has a row (including the §17 hook
  points, §18 supporting classes, §19 translator/reader/long-press/
  hide-element/text-viewer/URL-mapping/find/menu-strips/DataUsageInfo,
  §20 helpers/CustomDNS/relay/settings screen).
- §21: all 77 getters accounted for across the group rows + §16
  (11+10+19+9+3+10+4+11); bit store, walk-up, consumers, UI, migration,
  defaults all have rows.
- §22: every manifest surface in FEATURE_MAP §22 maps to a row here or
  by cross-reference (§7 ad-block screens, §17 Saved Passwords, §24
  tiles/backup, §18 userscript activities, §23 TorrentDetails, §9
  FolderPicker, §21 website-settings list); the global-prefs list is
  covered by the cross-check row.
- §23/§24/§25: all rows present, including `CheckAppVersion`,
  `AppActionBackupService`, `TileInfo`, `IDMFirebaseMessagingService`
  (not-built), and all 7 start-page bridge methods (not-built). §24's
  two receivers (`DownloadReceiver`, `SystemDownloadCompleteReceiver`)
  are handled by §11 rows (boot resume + command protocol incl. the
  system-download-complete action) — plan handling exists, so not
  class (c).
- §27/§28: all 9 constraints + all 8 unconfirmed items have rows and
  plan handling.
- §29 Beta.7 rows: all 21 have batch assignments matching the
  coordinator's corrections.

## What the coordinator should do with this report

1. Fix the counts (G-1–G-3): checklist header + coverage table + plan
   header + plan batch-map (E/G1/H/G2) + plan coverage-audit table +
   Beta.6 staging line. One edit, all five places, or the drift reappears.
2. Tick the four under-claimed rows (G-4, G-5, G-6, G-7, G-8): §14
   httpsEverywhere → done; §20 row 4 → partial; §24 tiles → partial;
   §24 flags row 9 → partial; §19 find-in-page → done. None needs code.
3. Correct the two Batch J/K3 scope texts (G-9, G-10) and add the §16
   long-press-seek row or fold it (G-11); strike or re-scope the §17
   autofill row (G-12).
4. Place G-13 (step-3 surrogate plug-in) in a Beta.7 batch or record it
   as an accepted gap; add the G-14 composition sentence to K4 and the
   G-16 adopt-or-diverge sentence to L.
5. G-15 cleanup is optional hygiene — not a gate for Beta.6 or Beta.7.
6. **Beta.6 in this span is done.** No Beta.6-scope code work remains
   here; the 102 not-started + 8 partial rows are the Beta.7 program
   (I–L + K4), correctly planned except for G-9–G-14 above.

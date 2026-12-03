# FINAL re-audit — Spec 025 settings / services / misc + Beta.7 plan (§16–§25, §27–§29)

Date: 2026-12-03 ~08:33–09:00 PKT. Final re-audit lane. Read-only: no file
edited, no build/test run, no push, no CI, no SSH/VPS. Tree at main head
`5dcac84d`, version 1.0.0-beta.6 build 8.

Sources re-read in full for this span: `FEATURE_MAP.md` §16–§25, §27–§28
(plus §29 UX rows in Beta.7 scope), `1dm-parity.md` §16–§25 + §27–§29,
`plan.md` (Batches I–M, §28 handling, open questions 1–13, batch map,
coverage audit), `proof-reaudit-settings-misc.md` (first audit, G-1–G-16),
`proof-gap-doc-reconcile.md` (doc lane, 550 settlement). Every "done" row
below was verified in code — row text was never trusted. Clean-room
throughout: 1DM research used for analysis only; no 1DM code/strings/assets
quoted beyond short identifiers needed as evidence.

## Headline verdict

**NOT zero gaps — but zero Beta.6-scope code gaps, and zero class-(c) misses.**
Every Beta.6 claim in §16–§25/§27–§28 that says "done" was verified in the
tree, and no row in this span turned out to be Beta.6 scope that was missed
and left unbuilt. The 101 not-started + 10 partial rows are the Beta.7
program (I–L + K4), correctly owned except for the five plan staleness
items below (F-1–F-5, all class (d), all P2, no code work).

What remains in this span is **5 documentation / plan items (F-1–F-5)**:
the doc-reconciliation lane closed the checklist side of G-9–G-14 and G-16
but left the corresponding `plan.md` batch text stale in four places
(K1 autofill, K3 find-in-page/search-view, Batch I WebRTC exit criterion,
K4 httpsEverywhere half), and the plan nowhere states the two
compositions the brief requires (A7 pref splits, A14 global JS pref).
G-15 cleanup (dead MCP/Firebase remnants) is still present, still not a
violation, still non-gate.

## Counts (span rows only)

Span = §16–§25 (114 rows) + §27–§28 (17 rows) + §29 Beta.7 rows (21 rows:
J 5, K1 2, K2 1, K3 5, L 8) = **152 rows**.

| Verdict | Count | Rows |
|---|---|---|
| Verified done / correctly not-built / correctly plan-only / n/a / 0-violation | 41 | §16: 1 (Media3 catalog) · §17: 1 (autofill row, n/a duplicate) · §19: 3 (hide-element picker, find-in-page, start-page not-built) · §21: 2 (minimal model, defaults) · §23: 8 (plan-only, module empty) · §24: 3 (manifest flags, notification, Firebase not-built) · §25: 6 (voice, NTP, 4 not-built) · §27: 9 (0 violations) · §28: 8 (handling verified) |
| Partial — remainder is Beta.7-planned | 10 | §18: 1 (generation counter built, UserScriptAPI not) · §20: 1 (httpsEverywhere built, removeIdentifyingHeader not) · §21: 2 (subdomain gate, consumers) · §22: 1 (fragment mapping) · §24: 3 (FGS types, tiles, manifest flags row 9) · §29: 2 (UX-01, UX-09 — cores ship) |
| Beta.7-planned (not started) | 101 | §16: 21 · §17: 8 · §18: 8 · §19: 10 · §20: 6 · §21: 12 · §22: 10 · §24: 6 · §25: 1 (reverse-image) · §29: 19 |
| **Total** | **152** | 41 + 10 + 101 = 152 ✓ |
| Still open, Beta.6 scope (code) | **0** | — |
| Still open, Beta.7 scope (code) | 101 + 10 partial remainders | = the Beta.7 program, as planned |

## (1) Per-row verdict table

Status key: `VD` = verified done (or correctly not-built / plan-only /
n/a / 0-violation) · `P` = partial, remainder Beta.7-planned · `B7` =
Beta.7-planned, not started.

### §16 Overlay video player — Batch I (22 rows)

| Row | Verdict | Evidence |
|---|---|---|
| In-browser overlay player (Media3/ExoPlayer, OUR Compose overlay, NOT a separate activity) | B7 | No `:feature-player` module; no player code. Only hit is the §9 hand-off side `FulgurisBrowserHost.kt:2831` `onOverlayVideoPlayerDownload` (referer from tab, length −1, overlay flag — the G1-done listener side, not a player) |
| Aspect-ratio control (`applyAspectRatio`, `buildAspectJS`) | B7 | No hits |
| Subtitles — SRT/VTT/ASS, bitmap-cue positioning, bottom padding | B7 | No hits |
| Equalizer + loudness gain | B7 | No hits |
| Pinch scale + visual boost | B7 | No hits |
| Toolbar rows (single-line/column/scrollable, draggable, orientation-aware) | B7 | No hits |
| Long-press labels | B7 | No hits |
| Long-press seek (press-and-hold seeks; per-site `getOverlayLongPressSeek()`) | B7 | Row present (`1dm-parity.md:474`, added by doc lane per G-11); no code. Plan Batch I Delivers names it |
| Loop (`applyLoopJavascriptResult`) | B7 | No hits |
| Persisted JS values | B7 | No hits |
| HUD theming + popup text colors | B7 | No hits |
| Control visibility + `bringOverlayToFrontForControls` | B7 | No hits |
| PiP (`maintainPipAspectRatio`, `matchVideoRefreshRate`) | B7 | No hits |
| Background playback via `mediaPlayback` FGS + `MediaSession` token (`media_session_token`) | B7 | No `mediaPlayback` FGS type in any manifest; no `MediaSession` token code |
| Completion listener | B7 | No hits |
| Per-site player options (play-in-landscape, minimize, screen-lock, DRM, preview-open, disable-auto-subtitle-capture) | B7 | No hits (getters live only in the §16 12-getters row, also B7) |
| Page-side script (WebRTC leak guard + PDF `<object>` guard + accept-language caching via `JSInterface.setPageAcceptLanguage`) | B7 | Zero hits for `setPageAcceptLanguage` in all `.kt`/`.js`; no player script file. The WebRTC *guard logic* already exists inside the §3 combined script (`DocumentStartScripts.kt:1256` `WEBRTC_GUARD_SCRIPT`, added to parts at `:1337`) — the player script itself is not built; see F-3 |
| Entry points: media sheet "Play" / B-03 fallback / browser menu toggle | B7 | No hits |
| Player → download listener hand-off (`onDownloadStartOverlayVideoPlayer` equivalent) | B7 | §9 overlay-form row is G1/done, but the player side that calls it does not exist |
| FFmpeg muxing path (shared with §26, one native path) | B7 | No FFmpeg artifact/dependency; only `ffmpegConcatRequired` flags + MediaMuxer. Acquisition unresolved — Batch I pre-start requirement, plan OQ-3 |
| Per-site player settings (12 getters) | B7 | None of the 12 getters exist as player settings |
| Media3 ExoPlayer 1.11.1 in the version catalog | VD | `gradle/libs.versions.toml:86` (`media3 = "1.11.1"`), `:229` (`media3-exoplayer`); zero `ExoPlayer`/`Media3` references in any production `.kt` — catalog presence only, correctly "done — keep" |

### §17 Password manager + autofill — Batch K1 (9 rows)

| Row | Verdict | Evidence |
|---|---|---|
| `PasswordAutofillManager` with the exact two hooks | B7 | Only KDoc references: `WebPageClient.kt:381,1073`, `WebPageChromeClient.kt:91`, `pipeline/MainFrameNavigationHook.kt:5` (hook points built in B/C, manager itself absent) |
| Main-frame navigation hook (`createMainFrameNavigationRequest`, server-redirect detection) | B7 | Hook point exists (`MainFrameNavigationHook`); the manager call does not |
| `onExternalBrowsingContextRequested` FIRST in `onCreateWindow` | B7 | Call site exists in C; the manager call does not |
| Page-side script (OUR OWN JS, login-form detect/offer/fill) | B7 | No hits |
| Encrypted credential storage (Keystore + encrypted Room/DataStore) | B7 | No hits |
| Save/update prompt (per-site `passwordSaveUpdatePromptEnabled`) + master `passwordManagerEnabled` | B7 | No hits |
| System autofill wiring (`setSystemAutofillEnabled(pref)`) | VD (n/a) | Row now `n/a — duplicates §1 step 2` (`1dm-parity.md:500`); §1 step 2 wires `setSystemAutofillEnabled(autofillEnabled)`. But plan Batch K1 was NOT re-scoped — see F-1 |
| Saved Passwords screen (list, search, delete, reveal-with-auth) | B7 | No hits |
| Password manager settings screen | B7 | No hits |

### §18 Userscripts — Batch K2 (9 rows)

| Row | Verdict | Evidence |
|---|---|---|
| `UserScript` model (exact field set incl. host-policy sets + `hostPolicyRevision`) | B7 | Zero hits for `UserScript` in production code |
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
| Hide-element picker (OUR OWN element-picker JS + tap-to-hide → manual engine) | VD | Built: `FulgurisBrowserHost.kt:2245` `startHideElementPicker` → `:2255` `onHideElementPicked` → confirm dialog; row `done — 2026-12-02` verified |
| Text viewer (`view-source:` / text files) | B7 | Zero hits for `TextViewer` |
| URL-to-app mapping (per-URL table + `getAllowOpenExternalApp()`; `<queries>` block already added) | B7 | Zero hits for `UrlToAppMapping`; `allowOpenExternalApp` field exists in the minimal model (`BrowserChrome.kt:148`, default true) but the mapping table does not |
| Find-in-page — verify `WebViewTextFindListener` semantics (re-run on navigation when open) | VD | Semantics ARE implemented: `NeoState.rerunFindIfOpen()` (`NeoState.kt:1722`) called on tab switch (`FulgurisBrowserHost.kt:1198`) and on page finish (`:1253`); row now `done` (G-8 flip verified at current lines). But plan Batch K3 still lists it as a deliverable — see F-2 |
| Search view (`ESearchView` equivalent — OUR omnibox search UI) | B7 (note) | `OmniboxBar` + search suggestions ship (spec 023 B-05), so K3 should verify-and-tick rather than build a second search view; plan still lists it as a build — see F-2 |
| Menu strips (`ShortcutMenuStripSettingsActivity`, `MenuStripInfo`, `ToolbarMenuInfo`) | B7 | No hits |
| `DataUsageInfo` (data-usage tracking) | B7 | Zero hits; overlaps UX-40 (also K3) — K3 owns both rows |
| Start page: NOTHING from 1DM's start page | VD (not-built, correct) | Nothing ported; NTP stays ours (§25) |

### §20 VPN / custom DNS — Batch K4 (7 rows)

| Row | Verdict | Evidence |
|---|---|---|
| `IDMVpnService extends VpnService` (`specialUse`, DNS per-Network, packet/DNS helpers, lifecycle) | B7 | Zero hits for `VpnService` in production code; no `:feature-vpn` module |
| VpnService static helpers (smali-only, implement from observable behaviour) | B7 | No hits |
| Custom DNS (DoT/DoH server selection, `CustomDNSInfo` model) — browser-only, no VPN permission | B7 | No `CustomDNSInfo`. The engine's OkHttp DoH resolver is engine DNS, not this feature — not a partial build |
| `removeIdentifyingHeader` + `httpsEverywhere` per-site flags | P | Half built: `httpsEverywhere` per-site field exists (`BrowserChrome.kt:146`, `BrowserDb.kt:38,216`) AND is consulted by the pipeline (`WebPageClient.kt:357-359`, `httpsEverywhereForPage`). `removeIdentifyingHeader` exists only as a global pref (`FulgurisCorePreferences.kt:62`, `FulgurisBrowserHost.kt:790`, default false; `WebViewSettingsApplier.kt:343,359`) — no per-site flag. Row now `partial`; remainder (per-site `removeIdentifyingHeader`) stays in Batch K4. Plan K4 does not note the split — see F-4 |
| Relay decision in §2 step 18 (route through relay when DNS/VPN on, else pass-through) | B7 | Step 18 now has a real producer from F-RELAY (`WebPageClient.kt` `relay = { request -> webResourceRelay.serve(request) }`, with an explicit comment "This is NOT K4's VPN relay"). K4 composition sentence IS in the plan — G-14 closed (verified below) |
| Full `VpnService` (DNS per-Network, VPN-based blocking) — ONLY on user opt-in | B7 | Not built; correctly gated on opt-in |
| Settings → Privacy → DNS & VPN screen | B7 | No hits |

### §21 Per-site settings model — Batch A (minimal) + Batch J (full) (16 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Minimal model, Batch A (18 P0 fields) | VD | All 18 fields present in `SiteSettings` (`BrowserChrome.kt`): `adBlockerOff` `:71`, `blockWebsite` `:81`, `blockImages` `:83`, `thirdPartyCookies` `:66` (default true), `popupHandling` `:85`, `captureResources` `:114`, `skipDownloadEditor` `:130`, `javaScriptEnabled` `:56` (default true), `desktopMode` `:67`, `useragent` `:132`, `textZoom` `:69`, `darkMode` `:134`, `cookies` `:136`, `doNotTrack` `:138`, `saveData` `:140`, `blockWebRTCLeak` `:142`, `ignoreSSLErrors` `:144`, `httpsEverywhere` `:146` (+ extras: `cacheIFrameUrls`, additional sniffer sets, `allowOpenExternalApp`, `askOpenTab`, `ajaxOverrideMode` `:107` default 1) |
| Blocking getters (11) | B7 | Tri-state int getters do not exist; Boolean fields exist only for the minimal subset |
| Capture/sniffer getters (10) | B7 | Not started |
| Navigation/popups getters (19) | B7 | Not started |
| Player getters (9) | B7 | Not started. Note: FEATURE_MAP §21's player list has 12 names; the other 3 (`getDisableAutomaticSubtitleCaptureInBrowser`, `getDisableDarkModeInPreviewDialog`, `getDrmHandling`) are covered by the §16 12-getters row, not this row — the 77-getter total still reconciles (11+10+19+9+3+10+4+11 = 77) |
| Permissions getters (3) | B7 | Not started |
| Download/editor getters (10) | B7 | Not started |
| Text/selection getters (4) | B7 | Not started |
| Other/identity getters (11) | B7 | Not started |
| Script-mode getters (6): `getAjaxOverrideMode()`, `getPopupOverrideMode()`, `getTextSelectionMode()`, `getViewportMode()`, `isWebSocketOverrideEnabled()`, `isResourceTypeHintsEnabled()` | B7 | Row present (`1dm-parity.md:561`, added by doc lane per R-8); no per-site control surface exists yet (constants in `DomainSettings.kt` only). Batch J owns it — plan Batch J names the six getters |
| Bit-packed feature store (`OneBitStore`/`FourBitStore` longs + bit accessors) | B7 | No hits |
| Subdomain inheritance (`isUseForSubDomain()` walk-up) | P | Walk-up IS live in both paths (`SiteSettingsResolver.resolve`, `BrowserPrefsStore.get` + live `siteSettings(host)`), but the `isUseForSubDomain()` gate does not exist — the only occurrence in code is the KDoc at `SiteSettingsResolver.kt:12` ("Batch J adds the `isUseForSubDomain` gate"). A parent record therefore applies to subdomains unconditionally, where 1DM applies it only when the record opts in. Batch J owns the gate; row now `partial` (doc-lane flip verified) |
| Every consumer reads the per-site record, never global-only | P | Several consumers already read per-site (`popupHandling` three-state policy wins, `FulgurisBrowserHost.kt:1754-1764`; `ignoreSSLErrors`, `:865,3695`; per-site `skipDownloadEditor`); full coverage is Batch J. Row honestly `partial` |
| Site-info panel + Website settings list + per-site detail screen (OUR Compose) | B7 | Site-info sheet exists with per-site toggles (SSL, WebRTC), but the full list + detail screen do not |
| Migration of existing NeoDM per-site data into the new table | B7 | Not started |
| Per-site defaults (third-party cookies ON, search suggestions ON) | VD (keep) | `thirdPartyCookies` default true (`BrowserChrome.kt:66`); `searchSuggestEnabled` wired, default ON per spec 023 B-05 |

### §22 Settings inventory (global) — Batch J (11 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Map 1DM's 9 fragments onto OUR Settings | P | Settings screens exist (`app/.../screens/SettingsScreen.kt`); the 9-fragment mapping is incomplete (no UA picker, no ad-block sub-screens, no website-settings link). Row honestly `partial — extend` |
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
| Magnet parsing with tracker extraction | VD (plan-only) | No hits |
| Torrent engine as a `DownloadInfo` source | VD (plan-only) | No hits |
| `TorrentDetails` (details/files/peers) | VD (plan-only) | No hits |
| Torrent settings | VD (plan-only) | No hits |
| Service actions (`torrent_apply_change` / `torrent_apply_rejected` / `remove_non_running_torrents`) | VD (plan-only) | No hits |
| Editor torrent-file cleanup rule (§9.3) | VD (plan-only) | No hits |

Plan-only verification: `feature-torrent/` contains only
`src/main/AndroidManifest.xml`, `src/test/.../TorrentPlaceholderTest.kt`,
`build.gradle.kts` (no production source); `:app` depends on it — empty
module on the classpath, harmless. Owner deferral (2026-11-30, after
Alpha) still stands; nothing built. Plan Batch M states "Do not build
until the owner says go" with the 8-step plan + exit criteria gated on
the owner's go-ahead. No `jlibtorrent`/`libtorrent`/`parse_magnet` hits
anywhere in production code.

### §24 Services, notifications, tiles, backup — Batch L (12 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Foreground service types in manifest (`specialUse` download, `dataSync` media-scan/backup, `mediaPlayback` player) + matching permissions | P | Only ONE `foregroundServiceType` in all manifests: `DownloadService` = `dataSync` (`AndroidManifest.xml:126`); `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` permissions declared (`:4-5`). No `specialUse` download type, no `mediaPlayback` player type, no `FOREGROUND_SERVICE_SPECIAL_USE` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK` permissions. Row honestly `partial — declare` |
| Media scanner service (`MediaScannerService`, `dataSync`) | B7 | No hits |
| Temp-files deletion (`TempFilesDeletionService`, `specialUse`) | B7 | No hits |
| 4 quick-settings tiles + tile-settings screen (`TileInfo` model) | P | ONE tile ships: `DownloadTileService` (pause/resume-all, Phase 3.12), declared in the manifest (`AndroidManifest.xml:245`), sole file in `app/.../tile/`. Tiles 2–4 (Wi-Fi-only toggle, scheduler toggle, open NeoDM) + `TileInfo` + settings screen are missing, and the existing tile is a plain `TileService` (no `:IDMTileService` process, no `specialUse` type — see G-16, closed in plan). Row now `partial`; Batch L scope is 3 more tiles + the adopt-or-diverge decision, not 4 tiles from scratch |
| Backup/restore (encrypted backup file; `BackupRestoreActivity` + `AppActionBackupService` as WorkManager job) | B7 | No hits for `BackupRestore` / `AppActionBackupService` |
| Logcat attachment in Debug-logs export (toggle, OFF by default, sanitised) | B7 | No hits for `LogcatCapture` |
| Check-for-updates job (`CheckAppVersion`, manual, Settings → About) | B7 | No hits for `CheckAppVersion` |
| Manifest flags: `largeHeap`, `hardwareAccelerated`, `configChanges` full set on every browser activity | VD | All three verified: `android:hardwareAccelerated="true"` (`AndroidManifest.xml:108`), `android:largeHeap="true"` (`:109`), `configChanges="keyboard|keyboardHidden|orientation|screenLayout|uiMode|screenSize|smallestScreenSize"` on BOTH browser activities — `.MainActivity` (`:156`) and `com.dreamsofts.neodm.browser.BrowserActivity` (`:277`). Exact 1DM set, both activities |
| Manifest flags: `networkSecurityConfig`, `allowBackup`, `preserveLegacyExternalStorage`, `requestLegacyExternalStorage`; no `usesCleartextTraffic` | P | `allowBackup="false"` (`:107`) and `networkSecurityConfig="@xml/network_security_config"` (`:116`) ARE declared; `preserveLegacyExternalStorage` / `requestLegacyExternalStorage` absent; `usesCleartextTraffic` absent (correct). Row now `partial`; plan Batch L records the legacy flags as n/a (Android 10/11-scoped, ignored at targetSdk 36) and the `allowBackup` target decision as still open |
| Manifest permissions inventory (declare only what is used; QUERY_ALL_PACKAGES / PACKAGE_USAGE_STATS need justification) | B7 | No inventory pass recorded; Batch L scope stands |
| `IDMFirebaseMessagingService` — NOT built (no Firebase, §27) | VD (not-built, correct) | No Firebase service, no Firebase dependency |
| Download notification (stays OUR design) | VD (keep) | Notification exists as before; no 1DM port |

### §25 Start page / NTP — Batch L, wiring only (7 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Reverse-image search wiring (`getReverseImageUploadPage` equivalent — "search by image" in omnibox menu) | B7 | Zero hits for reverse-image / search-by-image in `app/`, `feature-browser/` |
| Voice search result delivery (omnibox voice button → same bridge shape) | VD | Fully wired: mic button `OmniboxBar.kt:362` → `NeoState.requestVoiceSearch()` (`NeoState.kt:2129`) → `MainActivity` recognizer flow (result at `MainActivity.kt:816` → `neoState.onVoiceSearchResult(text)`) + overflow-menu entry (`Overlays.kt:152`). Row `done` verified |
| Start-page bridge methods (7) — NOT ported | VD (not-built, correct) | No hits |
| Start-page input handling (`StartPageInputConnection`, `StartPageActionModeCallback[2]`) — NOT ported | VD (not-built, correct) | No hits; OUR NTP is Compose |
| 1DM start-page assets (`homepage.js`, `ui.js`, `a.json`, `android_bridge.js`) — NOT ported | VD (not-built, correct) | No such assets; `app/src/main/assets/` holds only fonts; `feature-browser/.../assets/` holds only our own `neodm-blocklist.txt` / `neodm-filters.txt` |
| 1DM start page (news feed, tile icons, VPAID wrapper) | VD (not-built, correct) | Nothing ported |
| OUR NTP (shortcuts, omnibox, G-logo slot — C-01 still blocked) | VD (keep) | Text wordmark only (`BrowserScreen.kt:388`, "Modest, Chrome-proportioned wordmark"); no Google drawable in `res/`; C-01 still asset-blocked |

### §27 What NOT to build — constraints (9 rows)

Re-verified 0 violations. Method: case-insensitive greps over all
production sources (`.kt`, `.xml`, `.kts`, excluding `build/`,
`specs/025-*`, `research_notes/`), plus module/graph checks.

| Constraint | Verdict | Evidence |
|---|---|---|
| No Fulguris UI port (no `WebBrowserActivity`, `TabsDrawerView`, `MenuPopupWindow`, Fulguris XML layouts) | VD — 0 violations | Zero code hits. Only hit is a KDoc comment in `fulguris-core/.../view/WebViewEx.kt:29` ("context to `WebBrowserActivity`, show a Material dialog, or…") — a comment, not a port |
| No literal copy of 1DM code, strings, assets, or resources | VD — 0 violations | Zero 1DM strings in `res/`; assets are our own (`neodm-blocklist.txt`, `neodm-filters.txt`, Geist OFL font). Code hits for "1DM" are KDoc/comments only — behaviour references, not copied code |
| No 1DM branding, strings, or assets; NTP G-logo needs the official asset (C-01) | VD — 0 violations | Text wordmark only (see §25); no lookalike drawn |
| No torrent build until the owner says go (§23, plan only) | VD — 0 violations | Module empty (see §23) |
| No VPN-based blocking until the user explicitly opts in (§20, custom DNS first) | VD — 0 violations | No VPN code at all |
| No Firebase / remote config (`idmf-20146.firebaseio.com`) | VD — 0 violations | Zero Firebase references in code/gradle. One dead comment: `fulguris-core/.../TabsManager.kt:489` ("TODO: report this using firebase or local crash logs") — a comment, not a dependency (see G-15) |
| No "world's first most intelligent" copy (NIA ambition, not user-facing copy) | VD — 0 violations | Zero hits |
| No mock/fake data in the real product | VD — 0 violations | No mock-data code found in production sources in this span |
| Do not resurrect 1DM's or Fulguris's download stack; NeoDM engine stays; Ketch is a separate owner decision | VD — 0 violations | Engine is `:core-engine` throughout; zero Ketch references in production code (only `SocketChannel` noise in `:harness`) |

Dead remnants (NOT violations — cleanup, P2, see G-15): (1)
`DownloadStatus.MCP` enum value + its KDoc ("BROWSER/EXTRACTOR/REMOTE/MCP
are later phases", `core-data/.../DownloadStatus.kt:55-61`) — the `:mcp`
module directory does not exist and `:mcp` is not in
`settings.gradle.kts`; (2) stale KDoc in
`feature-browser/.../BrowserEngine.kt:14` ("Phase 7's MCP browser tools
drive this interface"); (3) MCP-server strings in the reference-only
`ui-v2/NeoDM_Compose/` directory (`SubScreens.kt:137`,
`SettingsScreen.kt:50` — "Runs a local MCP server inside NeoDM"), which is
NOT on the build classpath (no `ui-v2` reference in any `.kts`); (4) the
Firebase TODO comment above. NIA appears only in the historical
`specs/011-phase-6-7/logs/nia-toggle-test-draft.kt` (pre-strip test draft),
never in production code. No dual-connection / NeoNet / local-LLM code.

### §28 Still-unconfirmed items (8 rows — handling verified)

| # | Item | Verdict |
|---|---|---|
| 1 | Filter-list default on/off per list (seed `enabled` not fully decoded) | Handling verified: Batch C shipped the licence-verified default set (Online Malicious URL Blocklist, Fanboy's Annoyance, Easylist Cookie, FFAdblock, NeoDM's own list; GPL/CC BY-SA lists seeded DISABLED — plan OQ-1/OQ-2 correction). The decompile follow-up on 1DM's per-list defaults is still open as recorded; it can only change which *compatible* lists are ON by default |
| 2 | `i.x73` setup call + exact `i.m70` static URL check (call-site only, not fully decoded) | Handling verified — CLOSED by the B4-surrogate lane: `i.m70` decoded as the ad-block surrogate/redirect factory and WIRED (`SurrogateResponses`, `WebPageClient.kt:340`); §2 step-3 row done; plan §28 row 2 records it CLOSED (see G-13) |
| 3 | Firebase (`idmf-20146.firebaseio.com`) — what is fetched at runtime | VD — no action, correctly (§27); no Firebase in the tree |
| 4 | jadx gaps (59 errors; `i.j12`/`i.et6` smali-only; `LightningView.initWebView` not decompiled) | Handling verified: re-read smali on demand; no guessing found in this span |
| 5 | classes10/classes3 jadx runs finished | VD — informational, no action |
| 6 | No runtime behaviour observed (APK never installed/run) | VD — device verification is the only runtime proof; phone verdicts pending (owner) |
| 7 | Spec 022 deferred rows (D2, D4, D5, L1, L3, O1, P-2, P-3) | Recorded as built in Batch H (P-2/P-3 only); D2/D4/D5/L1/L3/O1 stay deferred. P-2/P-3 verification belongs to lane 3 (§15 span); this lane confirms only that the plan/checklist record matches |
| 8 | Spec 024 port lane state (ON HOLD; 31 drawables; Kotlin port NOT started) | VD — superseded by this spec; drawables kept as reference/assets only |

### §29 UX-audit rows in Beta.7 scope (21 rows)

| Row | Verdict | Evidence |
|---|---|---|
| UX-01 Bookmarks, full flow — Batch J scope: export/import, delete-all, 4 settings + OQ-5 gate ONLY (drawer + folders + add/edit/delete + store ship) | P | Core verified shipping: `BookmarkStore.kt` (bookmarks + `folderId`, folders flow) + `BrowserLibrary.kt` (BookmarksScreen). Missing sub-parts verified absent: no export/import/delete-all/settings/bookmarklet hits in `BrowserLibrary.kt`. Re-scope correctly recorded in checklist + plan Batch J + OQ-13 |
| UX-09 Search engine picker — Batch J scope: search-by-image entry ONLY (picker + dialog ship) | P | Picker verified shipping: `SearchEngineDialog` (`SettingsScreen.kt:76,170,307-312`), `BrowserPrefsStore.searchEngine`. Suggestions toggle ALSO ships: `SettingsScreen.kt:211` (`ToggleRow("Search suggestions", state.searchSuggestEnabled, …)`), wired via `NeoSettingsSync.kt:421-424`. Remaining Batch J scope is therefore search-by-image entry ONLY — correctly recorded in checklist + plan Batch J (G-9 closed) |
| UX-41 Theme download / import / export / share / submit — Batch J | B7 | Not started |
| UX-43 Settings search — Batch J | B7 | Not started |
| UX-48 Save tokens (OQ-2) — Batch J | B7 | Not started; correctly gated on the owner decision (plan OQ-12) |
| UX-35 Password-manager lock (PIN + biometric, lock on pause, lock-now, change-PIN) — Batch K1 | B7 | Not started; correctly in K1 per the coordinator's correction |
| UX-36 Password generator + HTTPS-only — Batch K1 | B7 | Not started; correctly in K1 |
| UX-37 Userscript list bulk actions + update check — Batch K2 | B7 | Not started; correctly in K2 |
| UX-04 Save page + Saved pages — Batch K3 | B7 | Not started; correctly in K3 |
| UX-05 Print page — Batch K3 | B7 | Not started; correctly in K3 |
| UX-38 Reader text-to-speech — Batch K3 | B7 | Not started; correctly in K3 |
| UX-39 Hide-element bulk review — Batch K3 | B7 | Not started; picker itself is done (§19), bulk review is correctly the only K3 remainder |
| UX-40 Data usage limit + session stats — Batch K3 | B7 | Not started; checklist says Batch K3, and plan Batch K3's Covers line and exit criteria now name UX-40 (G-10 closed — verified: Covers "+ UX-04/05/38/39/40", exit "UX-04/05/38/39/40 ticked") |
| UX-07 Add to Home screen — Batch L | B7 | Not started; correctly in L |
| UX-08 Exit flows (two options) — Batch L | B7 | Not started; correctly in L, with the plan's confirm-dialog decision note |
| UX-42 Alternate app icons — Batch L | B7 | Not started; correctly in L |
| UX-44 Help / FAQs / tutorial / community / About — Batch L | B7 | Not started; correctly in L |
| UX-45 Background-download troubleshooter — Batch L | B7 | Not started; correctly in L |
| UX-46 Feedback / copyright — Batch L | B7 | Not started; correctly in L |
| UX-47 Clear app data & cache (in-app) — Batch L | B7 | Not started; correctly in L |
| UX-49 Dropbox link (OQ-1) — Batch L | B7 | Not started; correctly gated on the owner decision (plan OQ-11) |

## (2) Remaining gaps

Class key: (a) Beta.6-scope code gap — must be fixed before Beta.6 is
declared done · (b) Beta.7-planned item — code work owned by a Beta.7 batch
· (c) FEATURE_MAP logic with NO checklist row and NO plan handling ·
(d) doc/plan/count staleness — no code work, but the record is wrong and
feeds the owner's completion bar.

**There are zero class-(a) gaps in this span and zero class-(c) items
(see §4 below).** The list below is therefore all class (d), plus the
G-15 cleanup note. Each item states its class, severity, 1DM evidence,
and tree evidence.

### F-1 — plan Batch K1 still lists system-autofill wiring as a deliverable though §17 row 7 is now n/a (class d, P2)

- 1DM evidence: FEATURE_MAP §17 — system autofill is `initializePreferences`
  step 2 (`setSystemAutofillEnabled(pref)`), i.e. §1 territory, not a
  password-manager build.
- Tree evidence: checklist `1dm-parity.md:500` now reads `n/a — duplicates
  §1 step 2 (already done — 2026-12-02; F-BROWSER-SETTINGS A7 split it into
  its own `autofillEnabled` pref)`. But `plan.md` Batch K1 Delivers still
  says "Save/update prompt … + master per-site `passwordManagerEnabled`
  toggle; system autofill wiring (`setSystemAutofillEnabled`)". The doc
  lane flipped the checklist row (G-12) but did not touch plan K1.
- Fix: strike the autofill clause from K1 Delivers or re-scope it to "wire
  autofill to the password-manager pref", as the checklist row itself
  instructs. Until then a K1 lane will rebuild what §1 built.
- Consequence: G-12 is HALF-closed (checklist struck, plan not re-scoped).

### F-2 — plan Batch K3 still lists find-in-page verification AND a search-view build as deliverables, though one is done and the other ships (class d, P2)

- 1DM evidence: FEATURE_MAP §19 — find-in-page is `WebViewTextFindListener`
  semantics; search is `ESearchView` (OUR omnibox search UI).
- Tree evidence: (a) find-in-page is done — `NeoState.rerunFindIfOpen()`
  (`NeoState.kt:1722`) called on tab switch (`FulgurisBrowserHost.kt:1198`)
  and on page finish (`:1253`); checklist row `done` (G-8 flip verified at
  current lines). But `plan.md` Batch K3 Delivers still lists "find-in-page
  verification (`WebViewTextFindListener` semantics)". (b) The search view
  ships — `OmniboxBar` + search suggestions (spec 023 B-05) — so K3 should
  verify-and-tick rather than build a second search view; the first
  re-audit already raised this, and plan K3 still lists "search view
  (`ESearchView` equivalent — OUR omnibox search UI)" as a build.
- Fix: strike the find-in-page bullet from K3 Delivers (keep it only as a
  verification tick if the exit criteria need it) and re-scope the search
  view bullet to verify-and-tick.
- Consequence: G-8 is HALF-closed the same way as G-12 (checklist ticked,
  plan not updated).

### F-3 — plan Batch I exit criteria still claim Batch I owns the WebRTC guard injection, though F-SCRIPTS built it (class d, P2)

- 1DM evidence: FEATURE_MAP §16 — the player page-side script carries the
  WebRTC leak guard; FEATURE_MAP §15/§3 — the guard is also the
  document-start guard.
- Tree evidence: `WEBRTC_GUARD_SCRIPT` exists in
  `fulguris-core/.../documentstart/DocumentStartScripts.kt:1256`
  (`RTCPeerConnection` + webkit/moz prefixes replaced with a
  SecurityError-throwing constructor, gated on
  `bridge.isWebRtcLeakProtectionEnabled`), and is added to every combined
  script at `:1337`. The first re-audit already recorded "Batch I owns
  only the player script". But `plan.md` Batch I exit criteria still read:
  "WebRTC leak guard injection verified (flag → injected
  `RTCPeerConnection` guard — gap audit L-5/A3: Batch I owns the injection,
  Batch D did not deliver it)". The doc lane did not fix this line.
- Fix: rewrite the exit criterion to "player page-side script's WebRTC
  guard verified (the document-start guard injection is already built —
  F-SCRIPTS)". Batch I owns only the player script.
- Consequence: as written, a Batch I lane would re-verify/rebuild an
  injection that already ships, and could close without the player script.

### F-4 — plan Batch K4 lists both per-site flags as to-build without noting the httpsEverywhere half is already built (class d, P2)

- 1DM evidence: FEATURE_MAP §20/§21 — `getRemoveIdentifyingHeader()` and
  `getHttpsEverywhere()` are per-site flags.
- Tree evidence: `httpsEverywhere` per-site field exists
  (`BrowserChrome.kt:146`, `BrowserDb.kt:38,216`) AND is consulted by the
  pipeline (`WebPageClient.kt:357-359`); checklist §20 row 4 is now
  `partial`. But `plan.md` Batch K4 Delivers lists
  "`removeIdentifyingHeader` + `httpsEverywhere` per-site flags" with no
  note that the second half is built. The doc lane flipped the checklist
  row (G-5) but did not touch plan K4.
- Fix: one sentence in K4 Delivers — "`httpsEverywhere` per-site already
  ships (Batch A + F-BROWSER-SETTINGS B2); K4 builds only per-site
  `removeIdentifyingHeader`". Same pattern as F-1/F-2: checklist flipped,
  plan not updated.

### F-5 — plan nowhere states the A7 pref splits or the A14 global-JS-pref composition (class d, P2)

- 1DM evidence: FEATURE_MAP §1 step 2 vs step 12 — `setSystemAutofillEnabled`
  (own pref, `system_autofill_enabled`, default true) vs `setSaveFormData`
  (`password` pref, default true); FEATURE_MAP §1 step 13 — per-site JS
  with a global fallback, whose reload nuance needs a global JS pref.
- Tree evidence: the knowledge IS in the checklist — §1 step 2 row (A7
  split: `autofillEnabled` separate from `savePasswordsEnabled`) and §1
  step 13 row (A14: "global wins over per-site on reload in 1DM —
  unimplementable without a global JS pref"). But a grep of `plan.md` for
  `A7`, `A14`, `autofillEnabled`, `savePasswords`, `global JS` returns
  ZERO hits. Neither Batch J (which owns the per-site full model + the
  tri-state migration) nor Batch K1 (which owns the password-manager pref
  the re-scoped autofill row must wire to) states: (a) that the two prefs
  are separate and which consumer reads which; (b) whether Batch J adds
  the global JS pref that would unlock the step-13 reload nuance, or
  records it as an accepted divergence.
- Fix: add one sentence to Batch J (global-JS-pref decision: add it in J
  or record the reload nuance as a divergence) and one to Batch K1 (the
  re-scoped autofill row wires to the password-manager pref, distinct
  from §1 step 2's `autofillEnabled`).
- Consequence: the two compositions the brief requires the plan to state
  are stated nowhere; a J/K1 lane has to rediscover them from the
  checklist rows.

### G-15 (carried) — Dead MCP / Firebase remnants still present, still not violations, still non-gate (class d, P2)

- Tree evidence (re-verified this lane): `DownloadStatus.MCP` enum value +
  KDoc (`core-data/.../DownloadStatus.kt:55-61`); stale KDoc in
  `feature-browser/.../BrowserEngine.kt:14`; MCP-server strings in the
  reference-only `ui-v2/NeoDM_Compose/` directory (not on the classpath);
  Firebase TODO comment in `fulguris-core/.../TabsManager.kt:489`. All
  four still present exactly as the first re-audit found them; the doc
  lane did not clean them (it was docs-only by scope). None is reachable
  from shipped code; none is a §27 violation. Suggested cleanup (not a
  gate): remove the enum value + KDocs, delete or annotate the ui-v2
  strings, resolve the TODO to "local crash logs".

## (3) First-audit items G-1–G-16 — closure verdicts

| Item | Verdict | Evidence |
|---|---|---|
| G-1 — Checklist total 543, not 542 | CLOSED, settlement holds — true total is **550** | Direct recount by this lane (script counting `\| `-prefixed data rows per `## §N` span, header/separator/Total excluded): §0 9, §1 38, §2 23, §3 **29**, §4 37, §5 25, §6 14, §7 57, §8 10, §9 40, §10 6, §11 13, §12 15, §13 13, §14 11, §15 12, §16 22, §17 9, §18 9, §19 13, §20 7, §21 16, §22 11, §23 8, §24 12, §25 7, §26 18, §27 9, §28 8, §29 49 = **550**. Method note: my first script run returned 549 because its header filter (`startswith('\| Feature')`) wrongly excluded the §3 data row "`\| Feature-check + Debug-logs flag …`"; the corrected count is 29, matching the doc lane. The doc lane's 550 stands. |
| G-2 — plan batch-map drift (2 rows, four stale counts) | CLOSED | Batch map verified by arithmetic: 39+23+68+31+37+46+56+34+56+22+31+11+10+18+7+27+8+9+9+8 = **550**; Total row 550. Staging cross-check: Beta.6 390 + Beta.7 126 + M 8 + §0 9 + §27 9 + §28 8 = 550 ✓ |
| G-3 — Beta.6 staging 380→390 | CLOSED | Staging line now reads Beta.6 = 390, Beta.7 = 126 (`plan.md` staging). Beta.6 walk: A–H = 39+23+68+31+37+46+56+34+56 = 390 ✓; Beta.7: I–L = 22+31+11+10+18+7+27 = 126 ✓ |
| G-4 — §14 `getHttpsEverywhere()` row stale "partial" | CLOSED | Checklist row now `done`; consult verified at `WebPageClient.kt:357-359` (`httpsEverywhereForPage` lambda into the pipeline). (Code is lane 3's span; this lane confirms only the row + consult.) |
| G-5 — §20 row 4 under-claims httpsEverywhere half | CLOSED in checklist; plan half open — see F-4 | Checklist row now `partial` with the split recorded; plan K4 does not note it |
| G-6 — §24 tiles row says "not started"; 1 of 4 ships | CLOSED | Checklist row now `partial`; 1 tile verified shipping (`DownloadTileService`, `AndroidManifest.xml:245`, sole file in `app/.../tile/`) |
| G-7 — §24 flags row 9 says "not started"; 2 of 4 exist | CLOSED | Checklist row now `partial`; `allowBackup="false"` (`:107`) + `networkSecurityConfig` (`:116`) verified declared; plan Batch L records the legacy flags as n/a + the `allowBackup` target decision as open |
| G-8 — §19 find-in-page row says "partial — verify" | CLOSED in checklist; plan half open — see F-2 | Checklist row now `done`; semantics verified at current lines (`NeoState.kt:1722`, host `:1198` tab switch + `:1253` page finish — note the second call is in `onPageFinished`, not `onPageStarted` as the first re-audit cited; still satisfies "re-run on navigation when open"). Plan K3 still lists it as a deliverable |
| G-9 — UX-09 Batch J scope over-claims (suggestions toggle ships) | CLOSED | Checklist + plan Batch J now say "search-by-image entry only — picker/dialog + suggestions toggle already ship"; toggle verified at `SettingsScreen.kt:211` |
| G-10 — Batch K3 omits UX-40 from Covers + exit criteria | CLOSED | Plan K3 Covers now "+ UX-04/05/38/39/40" and exit criteria "UX-04/05/38/39/40 ticked"; batch-map K3 count 18 (= 13 + 5 UX) was already right |
| G-11 — §16 long-press-seek row missing | CLOSED | Row added (`1dm-parity.md:474`, "not started — Batch I"); plan Batch I Delivers names "long-press seek + long-press labels"; §16 is now 22 rows |
| G-12 — §17 system-autofill dup | HALF-CLOSED — see F-1 | Checklist row now `n/a` (duplicate of §1 step 2). Plan Batch K1 was NOT re-scoped — it still lists the autofill wiring as a deliverable |
| G-13 — step-3 surrogate factory has no owning batch | CLOSED | B4-surrogate lane built it: `SurrogateResponses` (`fulguris-core/.../adblock/SurrogateResponses.kt:65`, 30 decoded filenames → catalog surrogates) wired as the pipeline's `staticUrlResponse` (`WebPageClient.kt:340`, consulted at `RequestPipeline.kt:191`); §2 step-3 row done; plan §28 handling row 2 records it CLOSED. The dex list's trailing '…' (more filenames may exist) is a future dex pass, not an unplaced batch |
| G-14 — K4 relay-decision composition with F-RELAY step-18 | CLOSED | Plan Batch K4 carries the composition sentence: step 18 already has a real producer (`relay = { request -> webResourceRelay.serve(request) }`, `WebPageClient.kt:367`), K4 adds DNS/VPN gating (gate first, then serve), must not replace or clobber the transport; the two relay layers stay separate |
| G-15 — dead MCP/Firebase remnants | OPEN as cleanup, still not a violation, still non-gate | All four remnants still present (see F/G-15 above); no code change was in the doc lane's scope. Not a gate for Beta.6 or Beta.7 |
| G-16 — existing tile lacks 1DM's tile shape; Batch L must state adopt-or-diverge | CLOSED | Plan Batch L carries the sentence: 1DM's tiles run in process `:IDMTileService` with `foregroundServiceType="specialUse"` while the shipped tile is a plain `TileService` — Batch L states whether the 4-tile build adopts the shape for all four tiles (including retrofitting the existing one) or records a divergence with the reason |

## (4) Beta.7 plan-completeness verdict

**Every Beta.7-scope row has an owning batch, and the batch counts
reconcile exactly.** Batch map: I 22 (§16) · J 31 (§21-full 15 + §22 11 +
UX 5) · K1 11 (§17 9 + UX 2) · K2 10 (§18 9 + UX 1) · K3 18 (§19 13 + UX 5)
· K4 7 (§20) · L 27 (§24 12 + §25 7 + UX 8) = 126 = the Beta.7 staging
total. UX distribution: J 5 (UX-01/09/41/43/48), K1 2 (UX-35/36), K2 1
(UX-37), K3 5 (UX-04/05/38/39/40), L 8 (UX-07/08/42/44/45/46/47/49) —
all 21 Beta.7 UX rows owned, none double-owned, none unowned. Batch M
(torrent, 8 rows) is plan-only with the owner's go-ahead as its exit gate.

Compositions stated in the plan — verified:
- **K4 with F-RELAY step-18:** STATED (G-14, plan Batch K4) — gate first,
  then serve; transport not clobbered; layers separate. ✓
- **Batch L tile adopt-or-diverge:** STATED (G-16, plan Batch L). ✓
- **Batch J relay-mode UI + tri-state skip-editor migration + `isUseForSubDomain` gate:** STATED — relay-mode UI ("Per-site UI for the §3.1
  relay mode field (`SiteSettings.ajaxOverrideMode`)"), tri-state
  migration (Boolean `skipDownloadEditor` → tri-state int + 4 variants,
  `false`→unset; legacy `popupsAllowed` folded into `popupHandling`),
  gate ("owns the `isUseForSubDomain()` gate … and the six §21 script-mode
  getters"). ✓
- **Batch J A7 pref splits + A14 global JS pref:** NOT STATED — see F-5.
  Zero hits for `A7`/`A14`/`autofillEnabled`/`savePasswords`/`global JS`
  anywhere in `plan.md`. ✗
- **Batch I FFmpeg:** STATED — pre-start requirement (name the acquisition
  step + owner, or record the no-muxing fallback in the exit criteria;
  player ships without muxing; A/V download-only; `conversionNeeded=true`
  until FFmpeg lands). OQ-3 deadline miss recorded. ✓ (The one stale line
  in Batch I is the WebRTC exit criterion — see F-3.)
- **Batch J UX-09 re-scope, Batch K3 UX-40, Batch L voice-struck:**
  STATED. ✓

Plan staleness that remains (all doc, P2): F-1 (K1 autofill), F-2 (K3
find-in-page/search-view), F-3 (Batch I WebRTC criterion), F-4 (K4
httpsEverywhere half), F-5 (A7/A14 compositions). None of these changes
any row's ownership or any batch's count; each is a one-sentence fix in
`plan.md`.

## (5) Class (c) — FEATURE_MAP logic with NO checklist row and NO plan handling

**None found in §16–§25/§27–§29.** Checked section by section against
the checklist + plan:
- §16: all features have rows (long-press *seek behaviour* now has its own
  row, G-11; the 3 "extra" §21 player getters are covered by the §16
  12-getters row).
- §17–§20: every FEATURE_MAP item has a row (including the §17 hook
  points, §18 supporting classes, §19 translator/reader/long-press/
  hide-element/text-viewer/URL-mapping/find/menu-strips/DataUsageInfo,
  §20 helpers/CustomDNS/relay/settings screen).
- §21: all 77 getters accounted for across the group rows + §16
  (11+10+19+9+3+10+4+11); bit store, walk-up, consumers, UI, migration,
  defaults, script-mode getters all have rows.
- §22: every manifest surface in FEATURE_MAP §22 maps to a row here or
  by cross-reference (§7 ad-block screens, §17 Saved Passwords, §24
  tiles/backup, §18 userscript activities, §23 TorrentDetails, §21
  website-settings list); `FolderPicker` has its own §9 row
  (`1dm-parity.md:345`, done via SAF OpenDocumentTree picker); the
  global-prefs list is covered by the cross-check row.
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

## (6) Adjudications

### A. Owner-decision gates still open — all correctly recorded, NONE built

| Gate | Verdict | Evidence |
|---|---|---|
| FFmpeg LGPL acquisition (plan OQ-3; Batch I pre-start requirement) | BLOCKED, correctly recorded, NOT built | Zero FFmpeg artifact/dependency in the tree. Only the G2 design anticipating it: `ffmpegConcatRequired*` flags, `conversionNeeded=true` until FFmpeg lands, MediaMuxer-only remux. Plan Batch I carries the acquisition-step-or-no-muxing-fallback requirement; the G2 deadline was missed as recorded |
| OQ-1 Dropbox token consumer — UX-49 (plan OQ-11) | PENDING, correctly recorded, NOT built | Zero "dropbox" hits in production code; UX-49 `not started — Batch L`, gated ("do not build until decided") in plan Batch L + OQ-11 |
| OQ-2 Save tokens exact use — UX-48 (plan OQ-12) | PENDING, correctly recorded, NOT built | Zero "save token" hits in production code; UX-48 `not started — Batch J` with the open question ("may belong in K1's token store instead") |
| OQ-5 Bookmarklets security review — UX-01 (plan OQ-13) | GATE, correctly recorded, NOT built | Zero "bookmarklet" hits in production code; gate carried in Batch J's UX-01 scope ("no bookmarklet execution ships without the review") |
| Ketch engine swap (owner: fix-first, deferred not dropped) | PENDING, correctly recorded, NOT built | Zero "ketch" hits in production code (only `SocketChannel` noise in `:harness`); engine remains `:core-engine` throughout |
| C-01 Google G logo (official asset, owner supplies) | BLOCKED, correctly recorded, NOT built | Text wordmark only (`BrowserScreen.kt:388`); no Google drawable in `res/`; no lookalike drawn; NTP row honestly `done — keep` with the C-01 note |
| Play account (undecided — owner: "baad ma dekh len ge") | PENDING, correctly recorded, NOT built | No signing/Play-track config; no Play-related code. Nothing built, nothing partially built |

No gate was built or partially built in this round. The only near-miss is
FFmpeg-adjacent by design (flags + MediaMuxer), which is the recorded
fallback shape, not a partial FFmpeg build.

### B. Count reconciliation — full table (re-verified this lane)

| Source | Claimed | Actual | Status |
|---|---|---|---|
| `1dm-parity.md` header ("Total: 550 rows") | 550 | **550** (direct recount, §3 = 29) | Correct ✓ |
| `1dm-parity.md` coverage-count table | 550 | **550** | Correct ✓ |
| `plan.md` sources line ("550 rows — 489 + 49 + 5 audit-added + 5 post-re-audit + 2 re-audit-omission") | 550 | **550** | Correct ✓ |
| `plan.md` batch-map table | 550 | **550** (verified sum) | Correct ✓ |
| `plan.md` coverage-audit table | 550 | **550** | Correct ✓ |
| `plan.md` staging ("Beta.6 = 390 / Beta.7 = 126") | 390 / 126 | **390 / 126** (verified sums) | Correct ✓ |
| Cross-check: 390 + 126 + 8 (M) + 9 (§0) + 9 (§27) + 8 (§28) | — | **550** ✓ | Reconciles |

No count mismatch remains. The first re-audit's G-1/G-2/G-3 settlement
holds at 550, not 543 — the five post-re-audit rows and the two
re-audit-omission rows landed after it.

## What the coordinator should do with this report

1. Fix the five plan staleness items (F-1–F-5): one sentence each in
   `plan.md` — strike/re-scope the K1 autofill bullet; strike the K3
   find-in-page bullet and re-scope the search-view bullet to
   verify-and-tick; rewrite the Batch I WebRTC exit criterion to the
   player script only; note the built httpsEverywhere half in K4; add
   the A7/A14 composition sentences to Batches J and K1. No code work,
   no count changes.
2. G-15 cleanup is optional hygiene — not a gate for Beta.6 or Beta.7.
3. **Beta.6 in this span is done.** No Beta.6-scope code work remains
   here; the 101 not-started + 10 partial rows are the Beta.7 program
   (I–L + K4), every row owned, counts reconciled at 550.

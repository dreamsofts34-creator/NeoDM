# Spec 025 — UX audit: 1DM's complete user-facing surface vs the 489-row parity checklist

Date: 2026-12-02. Lane: UX-AUDIT. Owner order 2026-12-02 15:28 PKT:
"1DM k A to Z sb features, flows, UX wgera sb NeoDM ma copy kro, kuch b miss ni
hona chahiye." Owner clarification 2026-12-02 15:30 PKT: "Ui ux design hamara hi
hoga lekin ux flows wgera 1dm ka." — UI/UX DESIGN stays OURS (NeoDM's own
Chrome-like UI, cream/ink/orange, Geist); UX FLOWS are 1DM's. This audit maps
1DM's flows onto OUR UI surfaces. It does NOT propose copying 1DM's layouts,
screens, strings, assets, or visual design.

## Method

Enumerated 1DM's user-facing surface from the decompiled output (read as TEXT,
analysis only — nothing run, installed, or copied):

- `~/workspace/research_notes/1dm/apktool-out/res/layout/*.xml` (969 files) —
  1DM-owned screens/dialogs/rows, after excluding ad-SDK layouts (AppLovin,
  Mintegral, Pangle, ironSource, Chartboost, StartApp, Yandex, MyTarget,
  Smaato, ZMaticoo, TaurusX, VRV, Appodeal, InMobi, Unity, Vungle, Ogury,
  Bigo, Mobvista, MobileFuse, DT Store, HSDP, IA, ZM) and library layouts
  (AppCompat `abc_*`, Material `m3_*`/`mtrl_*`, MaterialDialogs `md_*`,
  ExoPlayer `exo_*`/`bm_exo_*`, Calendar/TimePicker, Preferences, notification
  templates, Design support).
- `apktool-out/res/menu/*.xml` (56 files) — every menu: browser main menu,
  incognito menu, download-list menu, per-row menus, Grabber, history, site
  settings, page resources, userscripts, password manager, saved pages,
  backup/restore, manual filters, hosts, archive, text viewer, search,
  domain-part-limit, custom theme, hide-element filters, URL-to-app mapping,
  torrent details, folder picker, hosts sources.
- `apktool-out/AndroidManifest.xml` — activities, services, receivers.
- `apktool-out/res/values/strings.xml` (3,950 strings) — string groups, read
  to identify what a screen/dialog does (labels paraphrased here, never copied
  into NeoDM).
- `apktool-out/res/xml/pref_*.xml` + `preference_*.xml` — the 9 settings
  fragments + bookmarks settings.
- `~/workspace/research_notes/1dm/decompiled/` — activity classes for the exit
  flows and the record-list screen.

Checked every enumerated item against
`~/workspace/project-neo/specs/025-1dm-logic-parity/1dm-parity.md` (489 rows)
and `FEATURE_MAP.md` (§0–§28).

**Result: 162 user-facing items enumerated — 113 already covered by the
checklist, 49 PROPOSED NEW ROWS below.** A further 3 items are deliberate
non-gaps (covered by an explicit not-built decision, listed at the end).

**Rule for this file:** the parent merges the proposed rows into
`1dm-parity.md` — this lane does NOT edit the checklist (Batch B and G2+H
lanes are ticking rows in it right now). Clean-room: every behaviour below is
described in our own words; no 1DM code, strings, layouts, or assets are
pasted here.

## Covered items (113) — already in the checklist

Grouped by area. Section references are to `1dm-parity.md`.

| # | Area | Items (count) | Checklist § |
|---|---|---|---|
| A | Browser chrome & menus | New tab; incognito switch; return to downloader; block-ads toggle; whitelist add/remove; capture A/V toggle; Grabber entry; reading mode; desktop site; JS toggle; find in page; share; add to shortcuts; Settings; About; manage open tabs; use-proxy toggle (17) | §12, §19, §22, §7, §5, §1 |
| B | Download list | Rows with state; pause/resume; remove; refresh link; error reason on the row (5) | §9, §10, §26 |
| C | Download editor | Filename + folder fields; folder history dropdown; hidden toggle; expandable section; check-URL; paste/open; share/copy; skip-editor decision; blob/data-URI handling; system-downloader option; standalone editor + skip-editor activity (11) | §9 |
| D | Grabber + PageResourceList | List; multi-select; select-all; sort; filename search; size/duration filters; refresh links; export selected; per-item download; all-resources list; snapshot restore (10) | §6 |
| E | Ad-blocker screens | 8 management screens; list management; manual rules; hosts; whitelist; bad filters; hide-element entry; cosmetic filters; block page; blocked counter + shield icon (9) | §7 |
| F | Popup blocking | Blocked-popup notice with allow-once / always-allow (1) | §8 |
| G | Tabs | Placement next to parent; restore; closed-tab restore; tab switcher (4) | §12 |
| H | Renderer crash | "Aw, Snap!" card + reload; crash dialog (reload / close tab / close browser) (2) | §13 |
| I | SSL | SSL dialog (proceed / stay / ignore-for-site); site-info lock state (2) | §14 |
| J | Permissions | Per-site prompts; file chooser + camera; JS alert/confirm dialogs (3) | §15 |
| K | Overlay player | Overlay player; aspect ratio; subtitles; equalizer; pinch scale; loop; toolbar; HUD; PiP; background playback; completion (10) | §16 |
| L | Passwords | Save/update prompt; Saved Passwords screen; manager settings screen (3) | §17 |
| M | Userscripts | List; execution log; permission UI; runner + security rule (4) | §18 |
| N | Translator / reader / misc | Translation bar + language picker; reader mode; long-press menus; hide-element picker; text viewer; URL-to-app mapping; find in page; search view; menu strips (9) | §19 |
| O | VPN / DNS | DNS & VPN settings screen (1) | §20 |
| P | Per-site settings | Site-info panel; website settings list; per-site detail screen (3) | §21 |
| Q | Settings inventory | 9 fragments mapped; UA picker; DomainPartLimit; WebsiteDownloadLimit; NotificationOptOut; Archive; theme colour selection (7) | §22 |
| R | Torrent | Torrent details screen (plan only) (1) | §23 |
| S | Services / tiles / backup | Quick-settings tiles; backup/restore; logcat in Debug logs; check-for-updates; download notification (5) | §24 |
| T | Resume / boot / scheduler | Boot resume; scheduler behaviour; clipboard capture (3) | §11 |
| U | Expired-link refresh | Refresh-link flow (1) | §10 |
| V | Media sheet | Captured-media sheet fed by the sniffer (1) | §5 |
| W | Blocked-download notice | Download-blocked SnackBar (1) | §9 |

**Total covered: 113.**

Notes on close calls (counted as covered, not proposed):
- "View page source" is the §19 text-viewer row (same job: show a page's
  source as text). "View page source with" (choose an app) is a minor
  sub-option of the same row.
- The generic "record list" screen (`activity_record_list.xml`) is the
  shared CRUD list UI used by the hosts/filters/mapping screens — covered by
  the §7/§19 list-screen rows, not a separate feature.
- Export/import data in the main menu is the §24 backup/restore mechanism
  (same job: move the app's data out/in).
- "Return to 1DM" is ordinary app navigation (browser → downloader), covered
  by our own navigation.

## Proposed NEW rows (49) — not covered by the checklist

Each row: the 1DM behaviour in our own words (with the UI source it was found
in), the NeoDM owner module AND the NeoDM UI surface it drives, priority, and
suggested batch. All of these are FLOWS mapped onto OUR design — none of them
asks for 1DM's layouts or visual design.

### Browser chrome & flows

| # | 1DM behaviour (source) | NeoDM owner + our UI surface | Pri | Batch |
|---|---|---|---|---|
| UX-01 | **Bookmarks, full flow.** Bookmark drawer with folders; add/edit/delete a bookmark; export bookmarks (browser-format file) and import a backup; delete all; settings for folders-first ordering, bookmark inclusion in search suggestions, bookmarklet suggestions, and bookmark item width. (`bookmark_drawer.xml`, `dialog_edit_bookmark.xml`, `dialog_view_bookmark.xml`, `dialog_export_bookmarks.xml`, `preference_bookmarks.xml`, main menu) | `:feature-browser` (store) + `:app` (bookmark drawer in `BrowserScreen`, Settings → Bookmarks) | P1 | J |
| UX-02 | **Browser history screen.** List of visited pages with date/name sort, filter dialog, history-limit dialog, delete (single/all), and per-row actions: open in new tab / background tab / incognito tab, copy link, share. (`activity_browser_history.xml`, `menu_browser_history.xml`, `menu_history_row.xml`, `dialog_browser_history_delete/filter/limit.xml`) | `:app` (new History screen) + `:feature-browser` (history store) | P1 | H |
| UX-03 | **Clear browsing data.** Dialog to clear cache / cookies / history from the browser menu. (main browser menu) | `:app` + `:fulguris-core` (clear in `BrowserScreen` overflow) | P1 | H |
| UX-04 | **Save page + Saved pages.** Save the current page for offline reading; a Saved pages list with view-in-browser / view-live-page / reading mode / share / delete / select-all. (`menu_saved_pages.xml`, main browser menu) | `:app` (Saved pages screen) + `:feature-browser` (offline page store) | P2 | K3 |
| UX-05 | **Print page.** Send the current page to the system print flow. (main browser menu) | `:app` (`BrowserScreen` overflow) | P2 | K3 |
| UX-06 | **Login using external browser.** Open the current site in the system browser so the user can log in there, then return. (main browser menu) | `:app` (`BrowserScreen` overflow) | P2 | H |
| UX-07 | **Add to Home screen.** Shortcut dialog showing the site favicon and an editable title, creating a home-screen shortcut. (`dialog_home_shortcut.xml`, main browser menu) | `:app` (`BrowserScreen` overflow) | P2 | L |
| UX-08 | **Exit flows, two options.** Exit the UI only (downloads keep running in the service) vs exit the UI AND stop the download service. (`ExitDownloadService`, `ExitAppUiAndDownloadService`, browser menu) | `:app` (exit menu in `BrowserScreen`) | P2 | L |
| UX-09 | **Search engine picker.** Dialog to pick the search engine, with search-by-image entry and a search-suggestions toggle. (`dialog_search_engine.xml`) | `:app` (Settings → Search) | P2 | J |
| UX-10 | **Download progress at bottom + floating download button.** Two prefs: show the download progress bar at the bottom of the screen, and a floating download button at bottom-right. (`pref_general.xml`: `idm_pref_download_progress_bottom`, `fab_download_br`) | `:app` (Downloads UI) | P3 | G1 |
| UX-11 | **Navigation-gesture override.** Override the system edge gestures (left/right edge swipe, top-to-bottom, gesture height in dp) for in-app navigation. (`dialog_navigation_gesture_override.xml`) | `:app` (Settings → Advanced) | P3 | H |
| UX-12 | **Disabled file-picker guidance.** When no file-picker app is available on the device, show a guidance dialog instead of failing silently. (`dialog_disabled_picker_handlers.xml`) | `:app` (file-chooser flow) | P3 | H |

### Download list & rows

| # | 1DM behaviour (source) | NeoDM owner + our UI surface | Pri | Batch |
|---|---|---|---|---|
| UX-13 | **Download-list bulk actions + sort + reorder.** Start all, pause all, remove all, remove all finished, remove leftover `.part` files, sort by date/name/size (asc/desc), move a row up/down in the queue. (`main_menu_idm.xml`, `multi_row_download.xml`) | `:feature-downloads` + `:app` (Downloads list) | P1 | G1 |
| UX-14 | **Per-download row actions.** Force start, force recheck, copy/move/rename the file, export a single download, properties dialog, redownload (plain and with additional options). (`menu_download_row.xml`, `multi_row_download.xml`) | `:feature-downloads` + `:app` (Downloads row menu) | P2 | G1 |
| UX-15 | **Per-download scheduler.** Add a single download to the scheduler from its row menu (run it at a set time). (`menu_download_row.xml`) | `:feature-downloads` + `:core-engine` (scheduler) | P2 | G2 |
| UX-16 | **Post-download file operations.** Decrypt an AES-encrypted file (key/IV entry dialog), merge split files, force-merge. (`menu_download_row.xml`, `dialog_update_decryption_key.xml`) | `:feature-downloads` + `:core-engine` | P2 | G2 |
| UX-17 | **Import downloads.** Import a download list exported in 1DM's own format; import a list of URLs (hide duplicates, skip server check); import a single download from a pasted link. (`main_menu_idm.xml`, `import_urls.xml`, `import_download.xml`) | `:feature-downloads` + `:app` (Downloads overflow) | P2 | G1 |
| UX-18 | **Export download links.** Export the download list's links to a file/share target. (`main_menu_idm.xml`) | `:feature-downloads` (Downloads overflow) | P2 | G1 |
| UX-19 | **Batch download.** Create many downloads from one URL pattern (digit sequences, case-sensitive matching, discard duplicate links, advance options). (`new_download_batch.xml`, main menu) | `:feature-downloads` (Downloads → Batch) | P2 | G1 |
| UX-20 | **Storage info.** A screen showing how much storage the downloads use. (main menu) | `:app` + `:feature-downloads` (Settings → Downloads) | P2 | G1 |
| UX-21 | **Battery-optimization prompt.** Dialog guiding the user to exempt the app from battery optimization (with a "view steps online" action and don't-show-again), so downloads survive in the background. (`dialog_battery_optimization.xml`, main menu) | `:app` (Downloads / first-run) | P1 | G1 |
| UX-22 | **Folder permission (SAF).** A "give folder permission" flow that grants the app access to the download folder. (main menu) | `:app` (Downloads → folder settings) | P1 | G1 |
| UX-23 | **A/V links chooser dialog.** Separate audio-link and video-link fields for a download whose audio and video arrive as two streams — the UI for the §26 A/V split. (`dialog_av_links.xml`) | `:feature-downloads` (download editor) | P1 | G2 |

### Capture / Grabber

| # | 1DM behaviour (source) | NeoDM owner + our UI surface | Pri | Batch |
|---|---|---|---|---|
| UX-24 | **Multi-link download.** Download all links on the current page — dialog with number of parts, speed limit, advance download method, capture-page-title option. (`dialog_browser_multi_link_download.xml`) | `:feature-browser` + `:feature-downloads` (browser menu → media sheet) | P2 | F |
| UX-25 | **Multi-post download.** Download media from several posts on a page — select-all, skip existing links, use the post title as the filename, Wi-Fi-only option. (`dialog_multi_post_download.xml`) | `:feature-browser` + `:feature-downloads` (media sheet) | P2 | F |
| UX-26 | **Facebook downloader.** List the videos found on a Facebook page and download the selected ones (select-all, title-as-filename, Wi-Fi-only). (`dialog_facebook_downloader.xml`, `row_facebook_url.xml`) | `:feature-browser` + `:feature-downloads` (media sheet) | P2 | F |
| UX-27 | **MEGA downloader.** MEGA login (token entry) and MEGA folder download (browse the folder's file list, pick files). (`dialog_mega_login.xml`, `dialog_mega_folder_downloader.xml`, `row_mega_file.xml`) | `:feature-browser` + `:feature-downloads` (media sheet / add-download) | P2 | G1 |
| UX-28 | **HLS AES key management.** A list of AES decryption keys for encrypted HLS streams, plus an update-decryption-key dialog (key and IV in base64). (`dialog_m3u8_aes_key.xml`, `m3u8_aes_key_row.xml`, `dialog_update_decryption_key.xml`) | `:feature-browser` + `:feature-downloads` (media sheet / download editor) | P1 | F |
| UX-29 | **Grabber recursion level.** When grabbing, recurse into pages on the same domain up to a chosen level. (`dialog_grabber_level.xml`) | `:feature-browser` + `:app` (Grabber screen) | P2 | F |
| UX-30 | **Grabber thread count.** Set the number of threads the Grabber uses. (`menu_grabber.xml`) | `:feature-browser` (Grabber screen) | P2 | F |
| UX-31 | **Byte preview.** Preview the bytes of a captured resource, with an encoding choice. (`dialog_byte_preview.xml`) | `:feature-browser` + `:app` (PageResourceList row) | P3 | F |

### Ad-blocker

| # | 1DM behaviour (source) | NeoDM owner + our UI surface | Pri | Batch |
|---|---|---|---|---|
| UX-32 | **Tracker list editor.** A multi-line text dialog for editing a list of tracker domains. (`dialog_tracker.xml`) — exact owner screen unconfirmed, see OQ-3. | `:feature-browser` + `:app` (ad-blocker hosts/trackers editor) | P2 | C |
| UX-33 | **Ad-blocker maintenance actions.** Delete the filter cache, force-update filters, manage disabled filters, reset the ad-blocker to defaults, auto-rebuild the hosts file every X days, "use hosts to block websites" toggle. (`menu_adblocker_source_list.xml`, `host_management.xml`) | `:feature-browser` + `:app` (Settings → Ad-blocker) | P2 | C |

### DDOS / Cloudflare

| # | 1DM behaviour (source) | NeoDM owner + our UI surface | Pri | Batch |
|---|---|---|---|---|
| UX-34 | **Cloudflare issue dialog.** When a challenge page is detected, show an issue dialog with a live preview of the challenge page (small WebView + progress). (`dialog_cloudflare_issue.xml`) | `:fulguris-core` + `:app` (`BrowserScreen` overlay) | P1 | D |

### Passwords

| # | 1DM behaviour (source) | NeoDM owner + our UI surface | Pri | Batch |
|---|---|---|---|---|
| UX-35 | **Password-manager lock.** PIN entry + biometric unlock for the password store, lock on pause, lock-now action, change-PIN. (`dialog_pin_entry.xml`, `dialog_password_manager_settings.xml`, `menu_password_manager.xml`) | `:feature-browser` + `:app` (Saved Passwords screen) | P2 | K1 |
| UX-36 | **Password generator + HTTPS-only.** Generate a password when adding/editing a credential; an HTTPS-only flag per credential. (`dialog_add_edit_password.xml`) | `:feature-browser` + `:app` (add/edit password dialog) | P2 | K1 |

### Userscripts

| # | 1DM behaviour (source) | NeoDM owner + our UI surface | Pri | Batch |
|---|---|---|---|---|
| UX-37 | **Userscript list bulk actions + update check.** Enable all / disable all / delete all scripts; check a script for updates. (`menu_userscript_list.xml`, `menu_userscript_item.xml`) | `:feature-userscripts` + `:app` (Userscripts screen) | P2 | K2 |

### Reader / misc

| # | 1DM behaviour (source) | NeoDM owner + our UI surface | Pri | Batch |
|---|---|---|---|---|
| UX-38 | **Reader text-to-speech.** Read the article aloud from reader mode. (`reading.xml`) | `:feature-browser` + `:app` (reader screen) | P2 | K3 |
| UX-39 | **Hide-element bulk review.** Review many hide-element rules at once (approve/reject in bulk). (`dialog_hide_element_filter_bulk_review.xml`) | `:feature-browser` + `:app` (hide-element screen) | P2 | K3 |
| UX-40 | **Data usage limit + session stats.** A limit dialog (MB cap, mobile data, include upload data, session period with start/end time, reset session) plus current-session usage details. (`dialog_data_usage_limit.xml`, main menu) | `:core-engine` + `:feature-downloads` + `:app` (Settings → Data usage) | P2 | K3 |

### Settings / theme / help

| # | 1DM behaviour (source) | NeoDM owner + our UI surface | Pri | Batch |
|---|---|---|---|---|
| UX-41 | **Theme download / import / export / share / submit.** A theme list with download, import, export, share, and submit-a-theme actions. (`menu_custom_theme.xml`, `download_theme_list.xml`, `downloaded_theme_row.xml`, `submit_theme_layout.xml`) | `:app` (Settings → Theme) | P2 | J |
| UX-42 | **Alternate app icons.** An app-icon chooser offering several launcher icons (the app ships alternate launcher activities). (`dialog_app_icon_chooser.xml`, `LauncherAlt01–04` + `Disable*Launcher` activities) | `:app` (Settings → Appearance) | P2 | L |
| UX-43 | **Settings search.** Search within Settings. (`bottom_sheet_settings_search.xml`, main menu) | `:app` (Settings) | P2 | J |
| UX-44 | **Help / FAQs / tutorial / community / About.** Help entries, an FAQ list, a video-tutorial link, community links, and an About dialog (changelog, privacy policy, community). (`dialog_about.xml`, main menu) | `:app` (Settings → Help / About) | P3 | L |
| UX-45 | **Background-download troubleshooter.** "Fix background downloading issue" and "scheduler not working" help flows that diagnose the problem and open the right system settings. (main menu) | `:app` (Settings → Help) | P2 | L |
| UX-46 | **Feedback / copyright.** Submit feedback (category picker, include device info, include screenshot) and a copyright-info dialog. (`dialog_submit_feedback.xml`, `dialog_copyright_info.xml`, main menu) | `:app` (Settings → Help) | P3 | L |
| UX-47 | **Clear app data & cache.** In-app clearing of the app's own data and cache. (main menu) | `:app` (Settings → Advanced) | P3 | L |
| UX-48 | **Save tokens.** A "save tokens" action (exact use unconfirmed — most likely saving site login tokens; see OQ-2). (main menu) | `:app` (Settings) | P2 | J |
| UX-49 | **Dropbox link.** A Dropbox token entry (exact use unconfirmed — cloud backup destination or cloud download source; see OQ-1). (`dialog_dropbox_token.xml`, `AuthActivity` in manifest) | `:app` (Settings) | P2 | L |

**Total proposed: 49 new rows.**

## Open questions (with recommendations)

| # | Question | Recommendation |
|---|---|---|
| OQ-1 | **Dropbox — what is the token for?** The decompiled output shows a Dropbox token-entry dialog and the Dropbox auth activity, but the token's consumer was not traced in this audit. | Small decompile follow-up: trace the token's consumer. If it is a backup destination, fold UX-49 into the §24 backup batch (L). If it is a cloud download source, build it as a G1 download source. Until confirmed, keep UX-49 as a P2 row in Batch L (backup side is the more likely use). |
| OQ-2 | **Save tokens — what is saved?** The main menu has a "save tokens" action; the most likely reading is saving site login/auth tokens for the browser, but it was not traced. | Small decompile follow-up: find the caller. If it is the browser's token store, fold UX-48 into §17 (K1) as a token store beside the password manager. Until confirmed, keep UX-48 as a P2 row in Batch J. |
| OQ-3 | **Tracker dialog — which screen opens it?** The tracker list editor dialog exists, but its caller was not traced in this audit. | Small decompile follow-up: find the caller activity. Until then, Batch C builds UX-32 as part of the ad-blocker hosts/trackers editor (the most likely home). |
| OQ-4 | **Facebook / MEGA downloaders — in scope?** These are site-specific downloaders, not generic browser behaviour. The owner said "A to Z, kuch b miss ni hona chahiye", so they are proposed (UX-26, UX-27, both P2). | Build them, but keep each as a separate source module behind the §9 hand-off, so a site-side change cannot destabilise the core engine or the browser. If the owner later says a site-specific downloader is out of scope, drop the row — do not build it silently. |
| OQ-5 | **Bookmarks — new screen family.** NeoDM has no bookmarks at all, so UX-01 is a whole new surface (drawer + settings + search-suggestion integration). Bookmarklets (`javascript:` URLs offered in suggestions) need a security review before shipping. | Build the drawer + store in Batch J, hosted in `BrowserScreen`'s drawer in our design language. Hold bookmarklet execution behind a security review (a bookmarklet runs script in the page's context). |
| OQ-6 | **"Record list" — resolved, no action.** `activity_record_list.xml` looked like an unknown feature, but it is the shared CRUD list UI used by the hosts/filters/mapping screens. | Covered by the §7/§19 list-screen rows. No new row. |

## Deliberate non-gaps (covered by an explicit not-built decision — NOT proposed)

- **1DM start page (news feed, tile icons, VPAID wrapper)** — §25 decision: not
  built. Only reverse-image search and voice wiring are adopted.
- **Firebase messaging / remote config** — §27 decision: not built.
- **Torrent build** — §23 plan only until the owner says go.

## Summary

| | Count |
|---|---|
| User-facing items enumerated | 162 |
| Already covered by the 489-row checklist | 113 |
| **Proposed NEW rows (UX-01…UX-49)** | **49** |
| Open questions | 6 (OQ-1…OQ-6; OQ-6 resolved in-audit, no action) |
| Deliberate non-gaps (not-built decisions) | 3 |

New rows by priority: P1 — 9 (UX-01, UX-02, UX-03, UX-13, UX-21, UX-22, UX-23,
UX-28, UX-34); P2 — 33; P3 — 7. Total 49.

New rows by suggested batch: C: 2 (UX-32, UX-33); D: 1 (UX-34); F: 7 (UX-24,
UX-25, UX-26, UX-28, UX-29, UX-30, UX-31); G1: 10 (UX-10, UX-13, UX-14, UX-17,
UX-18, UX-19, UX-20, UX-21, UX-22, UX-27); G2: 3 (UX-15, UX-16, UX-23); H: 5
(UX-02, UX-03, UX-06, UX-11, UX-12); J: 5 (UX-01, UX-09, UX-41, UX-43, UX-48);
K1: 2 (UX-35, UX-36); K2: 1 (UX-37); K3: 5 (UX-04, UX-05, UX-38, UX-39, UX-40);
L: 8 (UX-07, UX-08, UX-42, UX-44, UX-45, UX-46, UX-47, UX-49). Total:
2+1+7+10+3+5+5+2+1+5+8 = 49.

Effect on the program if the parent merges all 49 rows: the checklist grows
from 489 to **538 rows**. Beta.6 (A–H) gains 28 rows (C: 2, D: 1, F: 7, G1: 10,
G2: 3, H: 5); Beta.7 (I–L) gains 21 rows (J: 5, K1: 2, K2: 1, K3: 5, L: 8).
28 + 21 = 49. Beta.6 would go from 352 to 380 rows; Beta.7 from 103 to
124 rows.

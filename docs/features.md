# NeoDM (Neo Download Manager) — Features

Ye hamari app ki mukammal feature list hai, areas me grouped. Har feature ke sath us ka **phase/version tag** hai aur jahan Mister se parity ya farq hai, wahan chhota note hai.

**Version mapping:** **v1** = plan ke Phases 1–7 (pehli mukammal release; **release train** — Alpha → v1.0 → v1.1 → v1.2 — plan 8.3 me, user confirm) · **v2** = Phase 9 (torrent) + pehli post-release behtari · **v3** = us ke baad ki direction. *(Revision 2: Phase 8/9 ki tarteeb badli — release pehle, torrent baad me.)*

> **Revision 3 — FINAL (2026-11-25).** Naye hisse neeche: **Advanced In-App Browser**, **Extra download-manager features**, **Performance / low-end**, **Resilience (auto-heal)**, **UX/privacy**. Tags release train ke mutabiq: **Alpha / v1.0 / v1.1 / v1.2 / v2 / v3** (plan 8.3). Browser ka matlab: downloader ke **andar** Chrome-class browser (extension-handoff nahi).

**Ek baat sab se pehle:** is list me **YouTube downloader nahi hai — by decision** (user, 2026-11-22). NewPipe Extractor drop ho chuka hai; is ka zikar aakhir me "Decided against" me record ke tor par hai.

Zabaan: feature naam English, notes Roman Urdu + English mix.

---

## 1. Core engine

| Feature | Tag | Note |
|---|---|---|
| Multi-connection segmented download (HTTP Range) | v1 | Mister parity. **Default 8**, normal max **32**, advanced toggle ke baad **128** (pehle 32/128 likha tha — Mister ke settings ke mutabiq theek kiya). Lazmi **HTTP/1.1** (HTTP/2 multiplex kar deta hai) |
| Dynamic segmentation (work stealing) | v1 | Mister ka core usool: connection free → sab se bara remaining segment aadha |
| Crash-safe resume | v1 | `.part` + **Room transaction (fsync ke baad commit)**; process-kill par **0 bytes dobara**, power-loss par ≤ ek checkpoint interval — "har halat me zero" ka wada nahi |
| Resume validation (ETag / If-Range) | v1 | File badal jaye to partial discard + saaf restart, khamoshi se corrupt file nahi |
| No-range server support (single-stream mode) | v1 | Range na mile to single connection, restart-on-change ke sath |
| Retry with exponential backoff | v1 | Retryable (timeout/5xx/429) vs fatal (404/403) alag; 429 par `Retry-After` ki izzat |
| Global + per-download speed limiter (token bucket) | v1 | Mister parity — shared token buckets |
| "Full speed when away" | v1 | **Android adaptation:** desktop ka input-inactivity signal nahi milta; hamara signal screen-off / no-interaction hai. Parity nahi, adaptation — UI me saaf likha hoga |
| Per-host learned connection limits | v1 | Engine khud seekhta hai kis host par kitni connections chalti hain; ⭐ adaptive segments ki bunyad |
| Checksum verification (SHA-256; MD5/SHA-1 sirf compatibility) | v1 | User-supplied expected hash support (Mister ke `add_download` checksum field ki tarah) |
| FTP/FTPS downloads | v1 | Mister parity — segment = `REST`+`RETR`; phase 2.9 (pehle koi phase nahi tha) |
| Proxy support (auth ke sath) | v1 | 1DM/IDM parity item; phase 2.10 |
| Metered/Wi-Fi-only rules + network-aware auto-resume | v1 | Per-download aur global; Wi-Fi→mobile switch par rukna, network wapas aane par resume; phase 2.11 |
| Low-battery auto-pause | v2 | ADM parity item |

## 2. Queue & scheduler

| Feature | Tag | Note |
|---|---|---|
| Built-in queues: Main + Synchronization | v1 | Mister parity — Main se finished nikal jata hai, Sync me rehta hai |
| Custom queues | v1 | Mister parity |
| Per-queue concurrency (default **4** files) | v1 | Mister ka default bhi 4 hai |
| Priority + list order | v1 | Queue = database query, in-memory list nahi — process mare to kuch nahi khota |
| Failed item → queue ke aakhir me retry | v1 | Mister parity (30 s baad dobara) |
| Start all / pause all / remove all | v1 | 1DM parity item |
| Scheduler: start/stop time per queue (once ya daily) | v1 | Android par **window ka wada, exact minute ka nahi**; asal chalna execution ladder (plan 2.8) par — background me bari download sirf wahan jahan 2.0 spike ne saabit kiya; optional precise mode `SCHEDULE_EXACT_ALARM` (user ki ijazat) |
| Scheduler: retries per file | v1 | Mister parity |
| Download data cap (N MB har H ghanton me) | v1 | Mister parity — cap par "Waiting: limit reached", next period me auto-resume |
| On-complete actions (notify, file kholna) | v1 | Desktop walay shutdown/sleep Android par nahi hote — sirf app-level actions |
| IDM queue import | v2 | Mister parity — IDM export file se URL + referrer + cookies ke sath import; pure parser, asan jeet |
| Batch add (link list paste/import) | v1 | Ek sath bohat se links, sab probe ho kar queue me; phase 3.8 |

## 3. Browser

| Feature | Tag | Note |
|---|---|---|
| Multi-tab browser + incognito tabs | v1 | WebView — interface ke peeche. Incognito = WebView multi-profile API (version-dependent; na ho to disable) |
| Bookmarks + history | v1 | Table stakes (1DM/ADM dono dete hain) |
| Desktop mode, find-in-page, UA switch | v1 | |
| Ad/tracker blocking (built-in filter lists) | v1 | WebView me extensions **nahi** lagti — built-in blocker; phase 4.5 (pehle koi phase nahi tha); **filter-list ka license check pehle** |
| User scripts (per-site JS injection) | v2 | Tampermonkey wala khayal, lekin hamare control me aur origin-gated |
| DownloadListener capture (cookies ke sath) | v1 | Browser ka asal kaam: login/session walay links engine ko cookies ke sath dena |
| Media sniffer ("Media on this page") | v1 | Mister ki extension wali list ka Android badal. **Best-effort:** direct MP4/MP3 aur playlist URLs pakarta hai; POST/blob/MSE nazar nahi ate — ye hudood UI me chhupayi nahi jayengi |
| Expired-link refresh via browser | v1 | 1DM+ ki signature feature: browser flow dobara chala kar fresh signed URL, validators match hon to usi offset se resume |
| Share intent / VIEW chooser se link intake | v1 | Android par desktop jesa browser hook mumkin nahi — yehi asal raste hain |
| Clipboard-on-foreground prompt ("Smart Download") | v1 | Background clipboard read Android 10+ par band hai — app khulne par paste ki peshkash, khamosh monitoring nahi |

## 4. Extraction & video

| Feature | Tag | Note |
|---|---|---|
| HLS (m3u8) download — variant selection ke sath | v1 | Apna parser, apna code; segments parallel + MP4 remux |
| DASH (MPD) download | v1 | Apna parser |
| AES-encrypted HLS support | v1 | Jahan keys manifest se milti hon |
| Video+audio alag streams ka mux / TS→MP4 remux | v1 | `MediaExtractor`+`MediaMuxer` (MP4: AAC/H.264/HEVC); fail par original container + wajah; desktop ffmpeg (~80 MB) size ki wajah se nahi. **DRM/DRM-SAMPLE-AES support nahi** |
| Format/quality selection UI | v1 | Extractor jo formats de, user chune; download hamesha apna engine kare ga |
| Site-wise extractors (hamare likhe hue) | v1 framework, sites batadreej | Har site ka chhota extractor ek hi interface ke peeche; site toote to sirf wohi fix. Kaun si sites pehle — demand par |
| Subtitle download (jahan site natively de) | v2 | Extractor ke result me subtitles hon to sath save |
| Gallery/image-set downloads | v3 | Desktop par ye gallery-dl karta hai — Android par us ka equivalent nahi; alag scraper kaam hoga, abhi direction sirf |
| **YouTube downloading** | **NAHI** | **Decided against — neeche dekhen** |

## 5. Torrent

| Feature | Tag | Note |
|---|---|---|
| Magnet / .torrent / torrent-URL intake | v2 (Phase 9 gate ke baad) | Mister parity — lekin pehle engine ka faisla (neeche note) |
| Torrent ke andar file selection | v2 | Mister parity |
| Peers / trackers / pieces ki tafseel | v2 | Mister parity |
| Seeding limits + share ratio | v2 | Mister parity |
| Sequential download (streaming ke liye) | v3 | Mister me hai; hamari priority baad ki hai |

**Gate note:** Mister librqbit (Rust) istemal karta hai — **saaf Kotlin equivalent mojood nahi**. Teen raste hain: JNI/libtorrent wrapper (isolated module me), Rust core (hamare "sab Kotlin" usool se takrata hai), ya defer. Faisla Phase 9.1 me hoga; torrents usi list/queue/scheduler me shamil honge jis me HTTP downloads hain; speed-limit "shared bucket" nahi balke ek arbiter se (libtorrent ka apna native limiter hai — plan 9.2).

## 6. Remote, MCP & AI operation

| Feature | Tag | Note |
|---|---|---|
| Internal tool layer (automation API) | v1 | Saari cheezon ki bunyad — UI ke ilawa har consumer yahi istemal kare ga |
| MCP server (Kotlin MCP SDK + Streamable HTTP) | v1 (release train me v1.2) | **Android adaptation:** Mister ka MCP stdio hai — Android par mumkin nahi, is liye in-app hosted Streamable HTTP. **LAN se Claude Code/Cursor/MCP Inspector connect ho sakte hain; Claude.ai/Desktop ke cloud-brokered connectors nahi** (Desktop sirf local stdio bridge se). ("kisi competitor ke paas nahi" wala daawa hata diya — verify nahi hua) |
| MCP ke 7 baseline tools | v1 | Mister ke bilkul wohi: `list_downloads`, `add_download`, `pause_downloads`, `resume_downloads`, `remove_downloads`, `start_queue`, `stop_queue` |
| Automation default OFF + user gate | v1 | Mister ki safety posture: AI khud isay on nahi kar sakta; settings tak rasaai nahi; remove par files default mehfooz, delete sirf explicit kehne par |
| Remote control (LAN, HTTPS) | v1 (v1.2) | Mister ke remote ka ulta: **hamari app server hai**; sirf trusted network par; pairing lockout; Android 17 par `ACCESS_LOCAL_NETWORK` |
| QR pairing + 8-digit one-time code | v1 | Mister parity — code 10 minute valid, ek dafa istemal; per-device token, foran revoke |
| Self-signed certificate + fingerprint display | v1 | Mister parity |
| Sirf private LAN addresses par bind | v1 | Internet-facing kabhi nahi |
| Remote capability scoping | v1 | Mister parity: add/list/pause/remove/queue control bas — **settings nahi, file paths nazar nahi** |
| In-app AI assistant (tool layer par) | v2 | Model ka faisla khula (default tajwiz: on-device/rules pehle, cloud opt-in). **Iska abhi koi plan phase nahi — v2 roadmap me banana hoga** |
| AI privacy note (in-app) | v1 | Saaf alfaaz me: assistant jo parhe ga wo us ki AI service ke paas jaye ga (Mister khud yehi kehta hai) |

## 7. ⭐ AI features

| Feature | Tag | Note |
|---|---|---|
| ⭐ Adaptive segment count | v1 | Per-host history (Phase 2.6 ki wahi table) + **live marginal-gain controller**; default 8 se shuru. On-device statistics — koi cloud nahi |
| ⭐ Smart file name / folder suggestion | v1 | Rules-based: spam suffix hatana, `S01E02`/saal/version pehchanna, category/folder suggestion. Suggestion user confirm kare ga — khud se apply nahi |
| ⭐ Duplicate warning | v1 | Add par sasti checks (URL, naam+size); confirm par partial hash (do chhoti ranged requests). Sirf hamari app ke downloads ka index |
| ⭐ Dead-link health check | v1 | Queued/paused links ki sasti probe (**`GET Range 0-0`**, HEAD nahi; single-use signed URLs par band; Wi-Fi-only, opt-in); link mare to download fail hone se **pehle** khabar + refresh ka rasta |
| Predictive ETA (range ke sath) | v2 | Segment velocity + host history se "12–18 min" — naive ETA se wazeh behtar |
| Smart scheduling (network/off-peak aware) | v2 | Seekhe hue patterns: bari files unmetered Wi-Fi/off-peak par khud shift |
| Malicious-link warning | v2 | On-device heuristics + opt-in reputation check; "antivirus" keh kar market **nahi** karenge |
| Natural-language search over downloads | v3 | Local FTS index ke upar ("pichle mahine ki 1 GB se bari videos") |
| Content-aware quality suggestion | v3 | Screen/storage/network dekh kar quality ki tajweez, jahan formats natively available hon |
| Generative rename/summarise (Gemini Nano waghera) | v3 | Sirf capable devices par progressive enhancement — core path kabhi is par depend nahi kare ga |

## 8. Settings & misc

| Feature | Tag | Note |
|---|---|---|
| Categories (built-in + custom, har ek ka apna folder) | v1 | Mister parity: General, Compressed, Documents, Music, Programs, Video |
| Auto-sort by type (category rules) | v1 | Extension/MIME/domain par mabni rules |
| Secrets ka Keystore-backed storage | v1 | Cookies/credentials/proxy-password: Keystore key + **Tink** (EncryptedSharedPreferences deprecated hai); DataStore me encrypted blob, row me sirf reference |
| Archive auto-extract (zip waghera) | v2 | JDownloader/Mister parity item |
| Backup/restore (download list + settings) | v2 | ADM parity item |
| Completion sound/vibration, per-download notifications | v1 | Combined + individual notifications (1DM pattern) |
| Battery-optimization guidance (in-app samjhaya hua) | v1 | OEM killers #1 field failure — user ko saaf guide (system settings screen ka intent; restricted direct permission nahi) |
| Copyright disclaimer + user responsibility note | v1 | Har Play-listed competitor rakhta hai; plus Play listing wording/DRM exclusion/site-gate (plan 5.6, 8.1) |
| Koi ads download path me nahi | v1 (policy) | Category ki sab se bari shikayat ads se downloads ka kharab hona hai — monetization jo bhi ho, engine ke raste me ads nahi ayengi |

---

## Advanced In-App Browser (Chrome-class) — Rev 3

Engine: system WebView (Chromium), alag process `:browser`. **Hudood:** Chrome extensions, Google-account sync, Chrome translate/Lens **nahi**; web-compat = device ke WebView version ke barabar.

| Feature | Tag | Note |
|---|---|---|
| Tabs: switcher grid, **groups**, pinned, reorder, duplicate, recently closed | v1.0 | Chrome-style |
| Tab restore (crash/process death ke baad) + **tab suspension** | v1.0 | Low-end ki bunyad — live tabs DeviceProfile se (2/4/8) |
| Omnibox (URL+search), suggestions, search-engine choice, paste&go | v1.0 | Search-engine suggest opt-in |
| Navigation: back/forward history long-press, pull-to-refresh, swipe gestures, per-site zoom, desktop mode | v1.0 | |
| **File upload**, per-site **permission manager** (camera/mic/location/notifications) | v1.0 | Iske baghair browser "toota" lagta hai |
| Popups/`window.open`/new-tab handling + popup blocker, JS dialogs, HTTP-auth | v1.0 | |
| **Fullscreen video + Picture-in-Picture** | v1.0 | |
| `intent://`/custom-scheme/app-links (confirmation ke sath), cert-error page | v1.0 | |
| Safe Browsing, HTTPS-only mode, third-party-cookie control, DNT/GPC, per-site JS toggle | v1.0 | |
| Incognito (multi-profile API; unsupported WebView par disable) | v1.0 | Khamosh pseudo-incognito nahi |
| Bookmarks (folders, HTML import/export), history (search/paged), new-tab/speed-dial | v1.0 / v1.1 | basic v1.0, baqi v1.1 |
| Autofill/passwords via **Android Autofill framework** | v1.1 | Apna password manager nahi |
| Find-in-page, share, page info, view-source, UA switcher, text size | v1.0 / v1.1 | |
| **Reader mode**, save page (MHTML/PDF), reading list (offline), data-saver/lite mode | v1.1 | |
| Download capture: `DownloadListener` + cookies/referrer/UA handoff, blob/POST ki hudood saaf | v1.0 | |
| **Long-press menu** (NeoDM se download / naye tab) + **page grabber** (saare links/images/media → batch) | v1.0 | |
| Media sniffer (best-effort badge+list) | v1.0 | `blob:`/MSE par kaam nahi karta |
| Per-site auto-capture rules | v1.1 | |
| Ad/tracker blocker (built-in lists) | v1.1 | List license check pehle |
| Expired-link refresh (user-assisted) | v1.1 | |
| Browser extensions / GeckoView engine | v3 (option) | Size/RAM — low-end goal ke khilaf, abhi nahi |

---

## Extra download-manager features (competitor-parity + behtari) — Rev 3

| Feature | Tag | Note |
|---|---|---|
| Download history search/filter/sort/tags + storage manager (space analyzer, cleanup, auto-delete opt-in) | v1.0 (basic Alpha) | Plan 3.10 |
| Post-processing: checksum verify, **zip/7z extract** (password-zip), auto-move/rename rules; **RAR nahi** | v1.0 / v1.1 | 3.11 |
| Preview: image/audio/video (Media3), zip contents; **sequential mode** ("download karte hue dekho") | v1.1 | 3.11 |
| Share-target, foreground clipboard prompt, **Quick Settings tile**, app shortcuts, home **widget** | v1.0 | 3.12 |
| Priority, per-queue concurrency, **file-conflict policy**, custom headers/Referer/UA profiles | v1.1 | 3.14 |
| **HTTP Basic/Digest credentials per site**, `cookies.txt` import | v1.1 | Keystore+Tink |
| **URL pattern batch** (`file[01-20].jpg`), **mirrors** (kai URLs ek file ke) | v1.1 | |
| **Per-site rules** (capture/folder/UA/connections) | v1.1 | |
| "Sirf jab" conditions: charging / Wi-Fi / battery>X% / thermal theek | v1.0 | |
| **VPN-only mode** (VPN band → downloads ruk jayen) | v1.1 | Mister parity |
| Bandwidth profiles (din/raat), DoH (opt-in) | v1.1 | |
| Segment visualization (IDM-style) — sirf details screen khule to | v1.1 | Low-end par draw sirf visible par |
| Backup/restore (list+settings, secrets ke baghair) | v1.1 | |
| Multi-network aggregation (Wi-Fi + cellular ek sath) | v2 (opt-in) | Data-cost warning; spike pehle |
| Site grabber/spider (bounded), cloud sources/destinations, Debrid accounts (user ke apne) | v2 / v3 | |
| RSS auto-download | v3 | |

---

## Performance / low-end devices — Rev 3

| Feature | Tag | Note |
|---|---|---|
| **DeviceProfile tiers** (LOW/MID/HIGH) — connections, parallel files, buffers, UI tick, live tabs auto-tuned | Alpha | Architecture §14.1 |
| Live reactions: memory pressure, **thermal**, battery saver | Alpha | Concurrency ghatna, caches shrink, tabs suspend |
| Zero-alloc hot path (pooled buffers), bounded dispatchers, throttled progress/UI | Alpha | |
| Baseline/Startup Profiles, R8 full mode, lazy module init | Alpha | |
| Browser alag process + lazy start | v1.0 | Main process halka |
| Perf budgets **CI me** (start/jank/memory/size) reference low-end device par | Alpha | Numbers 2.13 me naap kar tay honge |
| "Lite mode" (kam animations/graphs, kam concurrency) manual toggle | v1.0 | |

---

## Resilience — modular auto-heal — Rev 3

| Feature | Tag | Note |
|---|---|---|
| Module health + **Supervisor** (restart, backoff, **circuit breaker**) | Alpha | Architecture §13 |
| Download **stall watchdog** (recycle → fewer connections → link refresh → mirror → fail) | Alpha | |
| Startup **Doctor** (DB check, invariants, DB↔`.part`↔MediaStore reconcile) | Alpha | |
| **Journal snapshot** — DB corrupt hone par rebuild | Alpha | |
| **Crash-loop guard → Safe Mode** (sirf core chale, optional modules band) | Alpha | |
| Disk-full pause + **auto-resume** jab space mile; network flap auto-resume | Alpha | |
| Browser renderer/process crash recovery (tab restore, loop-guard) | v1.0 | |
| "Self-heal activity" screen + diagnostics export (redacted) | Alpha | Cloud upload default nahi |
| Chaos/fault-injection suite (release gate) | Alpha → | |
| **Hudood:** OS force-stop/Doze/kharab storage/galat credentials heal se bahir | — | Saaf bataya jata hai |

---

## UX / privacy / accessibility — Rev 3

| Feature | Tag | Note |
|---|---|---|
| Themes (light/dark/AMOLED/Material You) | v1.0 | |
| **i18n + RTL (Urdu/Arabic)**, TalkBack labels | v1.0 | Pehle din se (start/end layout) |
| Tablet/foldable adaptive layouts | v1.1 | |
| Biometric app-lock, lock-screen notification privacy, incognito downloads | v1.0 / v1.1 | |
| Analytics default OFF; crash reports opt-in | v1.0 | |

---

## Decided against — ye NAHI bane ga

| Feature | Faisla |
|---|---|
| **YouTube downloading (NewPipe Extractor)** | **NAHI — user ka faisla, 2026-11-22.** NewPipe poori tarah drop. Natija: koi GPL bojh nahi (NewPipe GPL-3.0 tha, app GPL ho jati), Play Store ka rasta saaf, app 100% apna code |
| **yt-dlp (kisi bhi surat me — bundled ya downloadable pack)** | **NAHI.** Android par seedha sahi chalta nahi (user ka apna tajurba), size barhata hai, aur YouTube ke baghair is ki zaroorat hi khatam ho jati hai |
| Do-build majboori (Play clean + direct-APK full) | **Khatam.** YouTube na hone se ek hi build Play par jaye gi (1DM/ADM model). Direct-APK dena kabhi chaha to optional channel hoga, alag feature-set nahi |
| AccessibilityService se link interception | **NAHI.** Play policy ke khilaf (sirf disability tools ke liye hai) |
| `MANAGE_EXTERNAL_STORAGE` (all-files access) | **NAHI.** MediaStore + SAF kaafi hai; Play par restricted bhi hai |
| Khamosh background clipboard monitoring | **NAHI.** Android 10+ par mumkin hi nahi — sirf foreground prompt hoga |
| Desktop browser extensions jesa Chrome capture / extension-handoff | **Android par mumkin nahi.** Chrome Android extensions support hi nahi karta; badal share intent + apna browser hai |

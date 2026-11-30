# NeoDM — Plan Audit (Revision 2, 2026-11-25)

Ye document batata hai ke `plan.md`, `architecture.md`, `features.md` ko double-check karne par kya ghalat/missing mila, saboot kya hai, aur fix kahan lagaya gaya. Teeno docs me jagah-jagah `[G-xx]` isi table ke ID ke hawale hain.

**Severity:** 🔴 plan toot'ta / jhoota wada · 🟠 bara gap ya ghalat tarteeb · 🟡 chhota/ehtiyat.
**Saboot:** ✅ primary/official source se verify · 🔶 secondary source ya apna tajziya (spike se confirm karna) · ❓ verify nahi ho saka.

## A. Factually ghalat ya jhoote wade

| ID | Sev | Masla | Saboot | Fix |
|---|---|---|---|---|
| G-01 | 🟠 | "Default **32** connections/file, max 128" — Mister ke settings me default **8**, max **32**, 128 sirf "many connections" unlock par. Mobile par 32 default battery/ban ka khatra. | 🔶 Mister ke settings.rs ka hawala dene wali third-party port README; Mister ki apni ARCHITECTURE.md me default nahi likha → primary se confirm baqi | plan 2.1, arch §2.2, features |
| G-02 | 🔴 | **OkHttp HTTP/2 par ek host ki saari requests ek TCP connection par multiplex karta hai** → "32 connections" asal me 1 connection ki 32 streams; multi-connection ka faida khatam. Plan me ye zikr hi nahi tha. Mister har worker ke liye alag HTTP/1.1 connection istemal karta hai. | ✅ OkHttp docs/issues (h2 connection reuse); ✅ Mister ARCHITECTURE.md ("one HTTP/1.1 connection per worker") | `protocols=[HTTP_1_1]`, bara Dispatcher/Pool; 2.1 ka test h2 server par; arch §1.3 |
| G-03 | 🔴 | **Do source of truth:** arch §2.4 "segment table temp-file+rename" **aur** §3 Room `segments`. Aur durability ka tartib nahi: DB commit se pehle `fsync` na ho to power-loss par DB kahe "itna aa chuka" jab bytes disk par nahi. Wada "ek byte bhi dobara nahi" har halat me jhoota. | 🔶 tajziya (Mister file par save karta hai, hum Room par — mix ho gaya) | Room hi sach; write→`force()`→commit; wada: kill par 0, power-loss par ≤ ek checkpoint interval (plan 2.3, arch §2.4) |
| G-04 | 🔴 | **Background execution ka asal masla hal nahi tha.** UIDT sirf user-visible waqt schedule hota hai; FGS background se start nahi ho sakta (exemptions ke sath); BOOT se dataSync FGS nahi. To "overnight scheduler", "reboot ke baad resume" ka executor koi tha hi nahi (WorkManager sirf ~10 min). Android 16: FGS ke sath chalne wale jobs bhi runtime-quota ke tabe (UIDT mustasna). | ✅ developer.android.com (UIDT, FGS restrictions, FGS timeout, Android 16 behavior changes) | Phase **2.0 spike** + **execution ladder** (2.8, arch §4); wade hata diye / halka kiye; 3.5 scheduler |
| G-19 | 🔴 | 7.3 ki verification "Desktop **Claude**/Cursor se connection" — **Claude.ai/Desktop custom connectors Anthropic ke cloud se connect hote hain**, LAN/private IP unreachable. Aur Node clients self-signed TLS reject karte hain. | ✅ support.claude.com (custom connectors: connection Anthropic servers se; local config stdio alag) | Clients: Claude Code (`--transport http`), Cursor, MCP Inspector; Desktop sirf stdio-bridge; TLS ke do mode (plan 7.3, arch §9.2, features) |
| G-07 | 🟠 | "Public folder me segmented writing mumkin hi nahi" **ghalat** — MediaStore FD seekable hai (FUSE; Android 12+ par passthrough kuch devices par). Aur asal masla chhupa tha: **publish copy hai** → ~2× space + copy ka waqt; verify alag pass; publish ke dauraan kill ka koi state nahi. | ✅ source.android.com (FUSE passthrough: random I/O sust, har device par nahi) | verify+publish ek pass, PUBLISHING state, benchmark (1.3), space preflight (arch §2.3, §5) |
| G-14 | 🟠 | `MediaStore` se bina permission "Android 11+" likha — asal me **API 29 (Android 10)+**. `minSdk` kahin tay nahi tha. | 🔶 platform knowledge | Open decision #6: minSdk 29, targetSdk 36 (0.3, arch §5) |
| G-15 | 🟡 | "Keystore-backed storage" ka rasta nahi bataya; `EncryptedSharedPreferences/security-crypto` **deprecated** (ab Keystore direct / Tink). | ✅ developer.android.com security release notes | Keystore + Tink + DataStore (3.6, features) |
| G-16 | 🟠 | **Incognito:** WebView `CookieManager` process-global; "alag cookie store" ka mechanism nahi diya. Multi-profile API hai lekin WebView-version par mabni. Plus blob:/data:/POST downloads ka zikr nahi. | ✅ androidx.webkit `Profile` / `WebViewFeature.MULTI_PROFILE` docs | plan 4.1/4.2, arch §7 |
| G-18 | 🟠 | "TS ko **MediaMuxer** se MP4" — MediaMuxer sirf muxer hai; input ke liye `MediaExtractor` (TS parh sakta hai, seekable nahi) chahiye; MP4 me MP3/Opus-in-TS nahi; extra pass/space. | ✅ developer.android.com MediaMuxer + supported-formats | plan 5.4, arch §8 (fallback + remuxer ka option) |
| G-26 | 🟠 | Play **copyright/IP** policy: unauthorized download ko facilitate/encourage karna mana. Site-wise extractors "demand par" ka koi gate nahi; HLS "AES support" ke sath DRM ki hadd nahi likhi. | ✅ Play policy (IP/Copyright, Encouraging Infringement) | DRM exclusion, site-gate (5.2, 5.6, 8.1), listing wording |

## B. Logical / structural ghaltiyan

| ID | Sev | Masla | Fix |
|---|---|---|---|
| G-29 | 🔴 | **Tarteeb:** torrent (Phase 8, v2) release (Phase 9) se *pehle* tha; aur "v1 = Phases 1–7 ek sath" matlab pehli release tak koi beta/feedback nahi, aur sab se bari security-surface (MCP/remote) pehli hi release me. | Phase 8↔9 badle (release v1 = Phase 8, torrent v2 = Phase 9); **release train** Alpha→v1.0→v1.1→v1.2 (8.3) |
| G-11 | 🟠 | Play ki **12 testers × 14 din** closed-test shart (personal account, Nov 13 2023 ke baad) ka zikr nahi — timeline ko seedha 2+ hafte bhaar. `targetSdk` ki shart bhi nahi. | ✅ Play Console Help | naya **0.5** (clock jaldi shuru), Open decision #7, 8.1 |
| G-05 | 🟠 | **Dependency order:** Phase 1.3/2.3 ke on-device kill/reboot tests execution model (2.8, Phase 2 ke *aakhir* me) par tike the. | Minimal FGS Phase 1.3 me; **2.0 spike** Phase 2 ke shuru me |
| G-06 | 🟠 | State machine me **PUBLISHING / WAITING_NETWORK / WAITING_LIMIT / REFRESHING_LINK / PROBING** missing (scheduler "waiting: limit reached" ka zikr tha lekin state nahi). Network-change handling (Wi-Fi-only mid-download) kisi phase me nahi. | plan 1.2, 2.11, arch §3 |
| G-09 | 🟠 | **403 ka tazaad:** 2.4 "403 fatal (bina refresh)" aur 2.6 "403 par host limit kam" — ek hi signal do mayne. | Saboot-based disambiguation (2.4/2.6) |
| G-10 | 🟡 | Expired-link refresh **teen jagah** (2.4 hook, 4.4, 5.5) aur "browser flow khamoshi se dobara chalana" practically captcha/click sites par nahi chalta. | Ek `LinkRefresher` contract; user-assisted refresh |
| G-12 | 🟠 | "Torrent wahi token bucket share kare ga" — libtorrent ka apna native limiter hai; interceptor bucket us par lagta hi nahi. (Aur OkHttp interceptor body throttle nahi karta, `Source` wrap karna hota hai.) | Arbiter (2.5, 9.2, arch §2.6) |
| G-13 | 🟠 | **Features jin ka phase nahi tha:** FTP/FTPS (aur MCP `add_download` ftp maangta hai), proxy+auth, Wi-Fi-only/network policy, batch add, start/pause-all, on-complete, ad/tracker blocking, battery guidance, disclaimer/onboarding. | Naye micro-phases 2.9, 2.10, 2.11, 3.8, 3.9, 4.5 |
| G-25 | 🟡 | Tool layer: arch "UI ke ilawa har consumer" vs plan "UI bhi jahan mumkin" — ulta. | Ek qaida: UI writes bhi `DownloadCommands` se, reads repositories se |
| G-22 | 🟡 | 6.1 "adaptive segments" aur 2.6 "per-host learned limits" ek hi kaam do dafa; host_history table dono ka. | 6.1 = sirf live marginal-gain controller |
| G-17 | 🟠 | HLS/DASH: live playlists, `EXT-X-MAP`, byterange, key rotation, fMP4/CMAF, playlist-mode persistence (byte-range `segments` table fit nahi), unknown total size/ETA — kuch define nahi. | 5.2/5.3, `playlist_segments` table |
| G-20 | 🟠 | Probe: HEAD par bharosa; `Accept-Encoding: identity` (gzip+Range offsets), weak ETag, `filename*`, **path-traversal sanitization**, `text/html` trap, cross-host credentials, ≥4 GiB, cleartext policy. | 1.1, 1.4, arch §2.1 |
| G-08 | 🟡 | "Sparse file" space reserve nahi karti → disk-full beech me. | Preflight + `allocateBytes`/`posix_fallocate` (1.3) |
| G-21 | 🟡 | Harness scenarios kam (h2-only, gzip+Range, HEAD=405, chunked, truncated body, host-limit, disk-full…); harness JVM-based ho taake unit tests me bhi chale. | 0.4, arch §11 |
| G-23 | 🟡 | Duplicate check ka partial-hash nayi URL se network maangta hai; index sirf hamari app ke downloads ka. | 6.3 |
| G-24 | 🟡 | Health-check `HEAD` + single-use signed URLs ko khud "maar" sakta hai. | 6.4 |
| G-27 | 🟠 | "Sirf private LAN par bind" ≠ bharosa (cafe/hotspot). Pairing 8-digit code par lockout nahi. Android 17 (`targetSdk 37`): **`ACCESS_LOCAL_NETWORK` inbound LAN ke liye bhi** lazmi. Wi-Fi/multicast lock. | ✅ developer.android.com local-network permission | 7.2, arch §10 |
| G-28 | 🟠 | MCP server ka FGS type: dataSync se budget kha jata + type galat; open decision bina recommendation. | `specialUse` + auto-off, ya app-khula-mode (Open decision #5, 7.3) |
| G-30 | 🟡 | "Clean-room" ka amli tareeqa nahi (Mister GPLv3; third-party GPL-derived Android port mojood hai). | 0.2 hygiene rules, arch §12 |
| G-31 | 🟡 | Ad-block filter lists ka license (GPL/CC-BY-SA ho sakta hai) "100% apna code" posture se takra sakta hai. | 4.5 (license check pehle) ❓ list ka exact license verify baqi |

## C. Jo verify nahi ho saka (aap ko confirm karna / spike se dekhna)

- ❓ **Mister ke defaults** (8/32/128, 30 s retry, 200 MB/5 h) aur **remote ka port 8463 / 8-digit code 10 min** — Mister ki ARCHITECTURE.md me nahi; ek third-party port README se default mile. Hamara design in par nahi tikta (apne merit par tay hai), lekin "Mister ke mutabiq" wale daawe jab tak primary source (Mister ka user-guide/source) se na milen, unverified samjhen.
- ❓ **Play ki battery-optimization permission policy** (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`): mujhe primary page nahi mila; plan ne ehtiyatan direct permission na lene (settings-screen intent + guide) ka rasta chuna.
- 🔶 **Kotlin MCP SDK Android par** chalta hai ya nahi (server module Ktor par; SDK pre-1.0) — 7.3 ka 1-din spike.
- 🔶 **MediaStore direct-FD write ki asli speed**, **UIDT/WorkManager ka asal behavior raat ko Doze me** — Phase 1.3 benchmark aur 2.0 spike.
- 🔶 **WebView multi-profile** kis WebView version se; **minSdk 29 ka device-share** — Play Console data se.

## D. Aap se 3 faisle (plan.md → Final decisions (ab defaults tay))

1. **minSdk 29** (recommended) ya 26?
2. **Play account:** personal (12 testers × 14 din) ya organization?
3. **Release train** (Alpha → v1.0 → v1.1 → v1.2) manzoor, ya purana "sab ek sath v1"?

## Sources

- [UIDT jobs](https://developer.android.com/develop/background-work/background-tasks/uidt) · [UIDT (Android 14 changes)](https://developer.android.com/about/versions/14/changes/user-initiated-data-transfers)
- [FGS background-start restrictions & exemptions](https://developer.android.com/about/versions/12/foreground-services) · [FGS timeout (dataSync 6h/24h)](https://developer.android.com/develop/background-work/services/fg-service-timeout) · [FGS changes](https://developer.android.com/develop/background-work/services/fgs/changes)
- [Android 16 behavior changes (job quotas)](https://developer.android.com/about/versions/16/behavior-changes-all)
- [Local network permission (Android 17)](https://developer.android.com/privacy-and-security/local-network-permission)
- [FUSE passthrough](https://source.android.com/docs/core/storage/fuse-passthrough) · [MediaMuxer](https://developer.android.com/reference/android/media/MediaMuxer) · [Supported media formats](https://developer.android.com/media/platform/supported-formats)
- [androidx.webkit Profile](https://developer.android.com/reference/androidx/webkit/Profile) · [security-crypto deprecation](https://developer.android.com/jetpack/androidx/releases/security)
- [Play: closed testing requirement](https://support.google.com/googleplay/android-developer/answer/14151465) · [Play: IP/copyright policy](https://support.google.com/googleplay/android-developer/answer/9888072)
- [Claude custom connectors (cloud-brokered)](https://support.claude.com/en/articles/11175166) · [Kotlin MCP SDK](https://kotlin.sdk.modelcontextprotocol.io)
- [OkHttp h2 connection reuse issue](https://redirect.github.com/square/okhttp/issues/7768) · [Mister ARCHITECTURE.md](https://github.com/anefzaoui/misterdownloadmanager/blob/main/docs/ARCHITECTURE.md)

---

## Revision 3 — FINAL (2026-11-25)

**Naye faislay:** Chrome-class in-app browser (WebView, alag `:browser` process); modular auto-heal (`:core-runtime`, Supervisor, Doctor, Safe Mode); low-end performance tiers (DeviceProfile); extra download-manager features; release train Alpha → v1.0 → v1.1 → v1.2 → v2; Phase 8 (release) aur 9 (torrent) ki jagah badli.

**Naye unverified / uncalibrated items (inhe maan kar mat chalna):**
- Perf budgets (start/jank/RAM/size) **targets** hain — ≈2GB/A53 reference device par naap kar final karne hain (plan 2.13).
- GeckoView ka size/RAM aur Readability ka license verify nahi hua; isi liye v3 option / v1.1 me license check.
- WebView multi-profile (incognito) har device par supported nahi — fallback = incognito disable.
- Ad-block lists ka license check baqi.

**Honest hudood:** WebView browser me extensions/Google sync/translate nahi. Auto-heal OS force-stop, Doze, kharab storage ya galat credentials ko theek nahi kar sakta. Firefox-extension handoff promise nahi kiya.

**Baqi user input (sirf 1):** Play account type (default: personal). **Monetization user ne baad par chhori** (app stable hone ke baad) — abhi free, koi ads/billing nahi.

### Last gap sweep (plan.md 8.5 me checklist ban gaye)
| ID | Gap | Fix | Source |
|---|---|---|---|
| G-32 | 16 KB page-size: native libs (torrent JNI) ke liye Play ki shart | Alignment check + 16 KB test; Play: targetSdk 35+ updates ko support lazmi, aur 1 Feb 2027 ke baad non-compliant updates release nahi ho saktay | developer.android.com/16kb-page-size |
| G-33 | Edge-to-edge / predictive back targetSdk 35+ | Insets + back test | Android 15 behavior changes |
| G-34 | Reboot ke baad queue behaviour likha nahi tha | Boot receiver sirf resume notification/WorkManager | architecture §4 ladder |
| G-35 | SD card/SAF destination aur FileProvider se open/share | 8.5 checklist | Android storage docs |
| G-36 | Per-app language | `localeConfig` | Android 13+ API |
| G-37 | Baad me monetization lagana mushkil na ho | Pro-feature flags abhi se alag | — |

# NeoDM (Neo Download Manager) — Plan

Ye plan hamari app ka poora build roadmap hai. Bunyad ek hai: **Mister Download Manager ki architecture, features aur engine logic blueprint hai, lekin code saara hamara apna Kotlin hoga** — clean-room reimplementation. Mister ka Rust code port nahi hoga (GPL masla bhi khatam, app size bhi control me).

Har phase micro-phases me divided hai. Har micro-phase ke sath teen cheezen tay hain: **kya bane ga**, **deliverables** (kya haath me mile ga), aur **done/verification** (kis saboot par micro-phase complete mana jaye ga — test, harness run, ya on-device check). Bina verification ke koi micro-phase "done" nahi.

Zabaan: headings/technical terms English, wazahat Roman Urdu + English mix.

> **Revision 2 (2026-11-25) — audit ke baad.** Is plan ko research ke saath double-check kiya gaya; ghaltiyan/gaps `review.md` me ID ke saath darj hain (G-01…) aur yahan jagah-jagah `[G-xx]` se inka hawala hai. Sab se bare changes: (1) Phase 8/9 ki tarteeb badli — **release (v1) pehle, torrent (v2) baad me**; (2) Android background-execution ka asal masla (scheduled/boot start) ek spike (2.0) aur "execution ladder" (2.8) se hal; (3) default connections 32 se **8** (Mister ka asal default), HTTP/1.1 lazmi; (4) state machine/data model me missing states aur publish-step; (5) MCP verification ka ghalat daawa (Claude Desktop LAN se connect nahi hota) theek; (6) FTP/proxy/network-policy/batch/ad-block jese features jin ka koi phase nahi tha, un ke phase shamil.

> **Revision 3 — FINAL (2026-11-25).** Ye plan ab final hai. Naya: (1) **Advanced in-app browser** (Chrome-class, alag process) — Phase 4 dobara design; (2) **Modular auto-heal** pehle din se (1.6, 2.12, architecture §13); (3) **Low-end performance** pehle din se (2.13, architecture §14); (4) missing features ka tier-wise izafa (3.10–3.14, features.md); (5) khule faisle band (neeche "Final decisions"). Sirf **1 cheez aap se chahiye** (Play account type — default likha hai). **Monetization app stable hone ke baad** (v1.0 ke baad) dekhi jaye gi; tab tak app free, download path me ads nahi. Koi phase kisi input par nahi ruka.

## Plan at a glance

| Phase | Kya | Size* | Release | Depends on |
|---|---|---|---|---|
| 0 | Foundation, harness, Play clock | M | — | — |
| 1 | Engine vertical slice + health skeleton (1.6) | L | — | 0 |
| 2 | Full engine + background ladder + FTP/proxy/network + **self-heal core + low-end foundation** | XL | **Alpha** (3 ke baad) | 1 |
| 3 | App shell, queues, scheduler, history, post-processing, quick surfaces, power features | XL | Alpha → v1.0/v1.1 | 2 |
| 4 | **Advanced in-app browser** (tabs, web-platform, data, page tools, grabber, sniffer, ad-block) | XL | v1.0 (daily-usable), v1.1 (baqi) | 2, 3.1 |
| 5 | Extractor (HLS/DASH, mux, site extractors) | L | v1.1 | 2, 4.3 |
| 6 | Smart features (adaptive, rename, duplicates, health-check) | M | v1.0 (6.2/6.3), v1.1 (6.1/6.4) | 2, 3 |
| 7 | Tool layer, remote, MCP | L | v1.2 | 3 |
| 8 | Hardening, chaos+perf gates, Play release | L | har release | sab |
| 9 | Torrent | XL | v2 | 8 |

*Size = relative (M<L<XL), din nahi — team size/waqt maloom nahi, isliye jhoote din likhna ghalat hota. **Critical path:** 0 → 1 → 2 (2.0 spike → 2.8 ladder) → 3 → Alpha. Browser (4) aur engine-hardening parallel chal sakte hain jab 2.1–2.7 stable hon.

## Quality gates (har phase par lagoo — "done" ki shart)

1. **Tests:** unit + contract tests; architecture test (module sarhad na tootein).
2. **Heal-ready:** naya module/feature `ModuleDescriptor` register kare, health report kare, aur us ke failure-scenarios FaultInjector se test hon (architecture §13).
3. **Perf-budget:** 2.13 ke baad har phase par Macrobenchmark/jank/memory budget na toote (architecture §14); naya feature low-end device par chal kar dekha jaye.
4. **Permissions:** koi nayi permission/FGS type bina justification ke nahi (Play).
5. **Docs:** plan/architecture/features me asal halat likhi ho; "kaam nahi karta" bhi likha jaye.

---

## Locked decisions (dobara nahi khulenge)

- **Stack:** Native Kotlin — Jetpack Compose UI, Coroutines/Flow, Room, DataStore, OkHttp, Hilt.
- **Browser (Rev 3):** downloader ke **andar Chrome-class in-app browser** — system WebView (Chromium) par, `BrowserEngine` interface ke peeche, **alag Android process `:browser`** me. Hudood saaf: extensions/Google-sync/translate nahi. GeckoView = v3 ka option (size/RAM ki wajah se abhi nahi).
- **Self-healing (Rev 3):** har module `ModuleDescriptor` + health; supervisor + circuit breaker; startup Doctor; crash-loop Safe Mode; bounded + data-safe + visible heal (architecture §13). "Sab kuch heal" ka wada nahi — OS-level kill/force-stop heal se bahir hain.
- **Low-end performance (Rev 3):** DeviceProfile tiers (LOW/MID/HIGH), live pressure signals, budgets CI me (architecture §14). Pehle din se design, aakhir me "optimize" nahi.
- **Architecture:** Modular, bilkul WMA ki tarah — ek module = ek zimmedari, modules sirf defined interfaces se baat karte hain, har module alag test/update ho sakta hai. Tafseel `architecture.md` me hai.
- **Extraction:** Sirf hamara apna native kaam — browser media sniffer + HLS/DASH parsing + (baad ke phases me) hamare khud likhe hue site-wise extractors, sab Kotlin me, extractor module ke andar. **YouTube downloader app me hoga hi nahi (user ka faisla, 2026-11-22)** — NewPipe Extractor drop kar diya gaya hai, yt-dlp bhi istemal nahi hoga.
- **License:** NewPipe drop hone ke baad app **100% hamara apna code** hai — koi GPL component nahi, poori commercial azadi.
- **MCP:** Mister ka MCP stdio hai jo Android par copy nahi ho sakta. Hamara MCP server official Kotlin MCP SDK + Streamable HTTP par bane ga, in-app host hoga, default OFF, token + QR pairing.
- **Distribution:** Play Store hi primary route hai — YouTube downloading na hone ki wajah se app Play-compatible hai (1DM/ADM ki tarah). Alag direct-APK build ki koi majboori nahi; agar kal ko chahiye hua to wo ek optional choice hogi, requirement nahi.
- **Storage:** `.part` file app-private storage me (tez tareen, direct `File`), complete file MediaStore se public `Download/` me publish. **Qeemat saaf likhi hai** [G-07]: publish ek **copy** hai (move nahi) — is liye bari file par ~2× disk space aur copy ka waqt lagta hai. Is ko kam karne ke liye verify + publish **ek hi pass** me hote hain (hash copy ke dauraan), aur har download shuru hone se pehle free-space preflight hota hai. (Shared storage me seedha random-access likhna mumkin hai — FUSE ke zariye — lekin sust/risky hai, is liye default nahi; Phase 1.3 ka benchmark isay data se tay kare ga.)
- **Execution:** Teen auzaar, lekin **kaun kab chal sakta hai ye platform tay karta hai, hum nahi** [G-04]: (a) **UIDT job** sirf tab schedule hota hai jab user ne abhi action kiya ho / app visible ho — iske baghair nahi; (b) **dataSync FGS** background se start nahi ho sakta (Android 12+) jab tak koi exemption (notification tap, exact alarm, battery-optimization off) na ho, aur Android 15 par 6h/24h cap hai; (c) **WorkManager/JobScheduler** background me chalta hai lekin ~10 min ke tukron me. Isliye background/scheduled/reboot-ke-baad ke liye alag **execution ladder** hai (Phase 2.8) — "overnight exact start" ya "reboot par khud chal pare ga" jese wade nahi.

---

## Phase 0 — Foundation, naam aur faisle

Maqsad: code shuru karne se pehle wo faisle band karna jin ka bad me badalna mehenga pare ga.

### 0.1 Project name finalize + availability check — DONE (2026-11-22)
- **Final naam: NeoDM (Neo Download Manager)** — user ka final faisla, 2026-11-22. IDM/1DM/FDM wali short code-style family ka modern naam.
- **Basic check ke results (2026-11-22, web + Play search):** Google Play par "NeoDM" naam ki koi app — aur khaas taur par koi download manager — nahi mili (search me sirf ghair-mutaliqa apps ayin: Neomed medical, NEO banking, NEO.emu emulator waghera). Qareebi naam sirf **desktop** par hain, Android par koi nahi: Neat Download Manager (NeatDM, Windows/Mac), NeXDM (Windows), NeoDLP — Neo Downloader Plus (desktop). In se koi seedha takrao nahi, lekin naam ki awaaz ki mushabihat note kar li gayi hai.
- **Baqi:** Formal trademark search (target markets) launch se pehle wala step hai — basic web/Play check us ka badal nahi. Package id (`applicationId`) ab tay ho sakta hai — bad me badalna taqreeban namumkin hota hai, is liye ye pehle band kiya gaya.

### 0.2 License posture — RESOLVED (2026-11-22, faisla band ho gaya)
- **Faisla:** User ne **NewPipe Extractor drop** kar diya hai aur app me **YouTube downloader hoga hi nahi**. Is ke sath GPL wala saara masla khatam: NewPipe GPL-3.0 tha aur use link karne se poori app GPL ho jati — ab wo dependency hai hi nahi.
- **Natija:** App **100% hamara apna code** hai, koi GPL contamination nahi, **poori commercial azadi** — band (proprietary) build, paid features, Play Store, sab mumkin. Mister ka code bhi port nahi ho raha (sirf logic/features blueprint hain), is liye udhar se bhi koi license bojh nahi.
- **Deliverables:** Ye decision record + **clean-room hygiene rules** [G-30]: Mister GPLv3 hai. Hum sirf uski public docs/behaviour se *khayal* lete hain; uska code, text, tool-descriptions, icons copy nahi; kisi bhi third-party "Mister ka Android port" (jo GPL-derived hoga) ko kholna/dekhna nahi; tool/command ke **field names** interop ke liye same ho sakte hain, lekin schema descriptions aur docs hamare apne alfaaz me likhe jayen. Mister ke baare me jo "facts" docs me hain (defaults, ports) wo `review.md` me "verified/unverified" mark hain — unverified wale apne design merit par tay hon, "Mister ne kiya" ki bunyad par nahi.
- **Done/verification:** Codebase me koi GPL-licensed dependency na ho — har phase ke dependency review me ye check shamil rahe ga (khaas taur par Phase 9 torrent libraries ke liye).

### 0.3 Project scaffolding + module structure
- **Kya bane ga:** Android project (Gradle, version catalog), `architecture.md` wala module map asal folders/modules ki surat me: `:core-engine`, `:core-data`, `:core-network`, `:feature-downloads`, `:feature-browser`, `:feature-extractor`, `:feature-torrent` (khali placeholder), `:automation` (tool layer + remote + MCP; pehle naam `:ai-tools` tha jo gumrah karta tha), `:app`. Hilt DI ki bunyad, Compose theme ki khali shell. **Platform baseline (recommended defaults, final decision — "Final decisions" table) [G-14]:** `minSdk 29` (scoped storage + `MediaStore.Downloads` API 29 se), `targetSdk 36` (Play ki maujooda shart), Android 17/`targetSdk 37` ke liye tayyari (local-network permission, 7.2/7.3 dekhen); **cleartext HTTP ki ijazat** (`networkSecurityConfig`) kyun ke download manager ko `http://` links lene hote hain; `allowBackup=false`/backup rules taake Room DB/cookie references cloud backup me na jayen.
- **Deliverables:** Build hone wala khali project; har module ka `build.gradle` aur package structure; README me module map; CI (har push par `assembleDebug` + unit tests + architecture tests).
- **Done/verification:** `./gradlew assembleDebug` saaf build; ek unit test har module me chal raha ho (chahe trivial); module dependency rules check (engine module me koi Android UI import nahi — lint/architecture test se verify).

### 0.4 Test harness: local fault-injection server
- **Kya bane ga:** Mister ke `labserver` wale khayal par apna local test server — **JVM (Ktor) tool**, taake wahi code desktop par unit tests me bhi chale aur phone ke LAN par bhi (cleartext HTTP + TLS/HTTP-2 variants). Scenarios (pehli list, har phase naye jorta jaye ga) [G-21]: Range ok / no-range; slow / dropped / reset connection; mid-download file change (ETag badle); weak ETag; **HTTP/2-only server**; **gzip `Content-Encoding` ke sath Range**; chunked / unknown length; HEAD=405; `200` jawab Range ke jawab me; `416`; truncated body (Content-Length se pehle EOF); 429+`Retry-After`, 503; **host jo N se zyada connections par 403/RST de**; signed URL jo T second me expire ho; redirect chain (cross-host); disk-full simulation; Wi-Fi↔mobile switch (device side).
- **Deliverables:** Harness tool + us ke scenarios ki list.
- **Done/verification:** Harness se ek file download karke dikhaya jaye; drop-connection scenario me download ruk kar resume ho; scenario list `harness/SCENARIOS.md` me commit ho.

### 0.5 Play account + closed-test clock + policy basics [G-11]
- **Kya bane ga:** Play Console account ka faisla aur setup. **Haqeeqat (verified):** agar personal account Nov 13 2023 ke baad bana hai to production se pehle **closed test me kam az kam 12 testers, 14 din lagatar opt-in** lazmi hain (organization account is se mustasna hai, lekin D-U-N-S/verification me khud waqt lagta hai). Ye 14 din code se nahi bachte — is liye clock **jaldi** shuru hona chahiye, release ke qareeb nahi.
- **Deliverables:** Account type ka faisla (Final decisions #7), tester list (≥12 asli log, Play se install karne wale), privacy-policy ka pehla draft (Data safety form ke liye), Play listing wording ka draft (copyright policy ke mutabiq — 8.1 dekhen).
- **Done/verification:** Account verified; 12 testers invited aur ek khali/pehli internal build closed track par upload ho kar tester opt-in confirm hon (clock Phase 3 ke end tak chal chuka ho).

---

## Phase 1 — Core engine: vertical slice

Maqsad: **ek file, shuru se aakhir tak** — add → download → complete → public Download folder me. Pehle ye seedhi lakeer chalegi, phir is ke gird features banein ge. Scale baad me, proof pehle.

### 1.1 Probe
- **Kya bane ga:** URL probe [G-20]. **HEAD par bharosa nahi** (kai servers 405 dete hain / ghalat length): pehle `GET` + `Range: bytes=0-0` (aur `Accept-Encoding: identity`) — `Content-Range: bytes 0-0/TOTAL` se asal size aur range-support; HEAD sirf fallback. Nikalna: size (ya "unknown/chunked"), `Accept-Ranges`, validators (**strong** ETag ya Last-Modified — weak `W/` ETag `If-Range` me kaam nahi karta), `Content-Disposition` (`filename*=` RFC 5987 decode), MIME. **File-name sanitization lazmi:** `../`, absolute path, control characters, reserved names hatao; length cap; collision par naya naam (`name (1).ext`) — server ka naam kabhi seedha path me nahi. Red flags: `text/html` jawab jab file mutawaqqa ho (login/error page), redirect chain me host badle to Authorization/Cookie na bhejna, size ≥ 4 GiB (Long), cleartext/TLS error policy (self-signed par user se poochna, khamoshi se accept nahi).
- **Deliverables:** `core-network` me probe API + us ke unit tests (mock server ke against).
- **Done/verification:** Tests pass: range-supporting server, no-range server, redirect chain (cross-host sahit), name-missing response, HEAD=405 server, chunked/unknown-length, weak-ETag, `text/html` trap, path-traversal wala `Content-Disposition` — sab me sahi probe result.

### 1.2 Data model + state machine
- **Kya bane ga:** Room tables `downloads` aur `segments` (tafseel `architecture.md` §3). State machine [G-06]: QUEUED → **PROBING** → RUNNING ⇄ PAUSED; RUNNING → **WAITING_NETWORK** / **WAITING_LIMIT** (scheduler ka data-cap) / **REFRESHING_LINK** (expired URL) → RUNNING; ERROR → RETRY_WAIT → RUNNING; RUNNING → VERIFYING → **PUBLISHING** → COMPLETED; kisi bhi halat se FAILED/CANCELLED. (Pehle PUBLISHING aur WAITING_* ghayab thay — bari file ka publish minutes le sakta hai aur beech me kill ho sakta hai, is liye alag state lazmi hai.) `transferKind` field: RANGE / STREAM / PLAYLIST / TORRENT — taake baad ke modes ke liye schema dobara na toote.
- **Deliverables:** Room schema + DAO + migration test ki bunyad; state machine ka pure-Kotlin implementation.
- **Done/verification:** Schema export commit; state transition tests pass (ghalat transition reject hoti hai).

### 1.3 Single-stream download → `.part` → publish
- **Kya bane ga:** Ek connection se download, app-private storage me `.part` file; **shuru se pehle free-space preflight** (file size + publish ka 2× hissa) aur space ki reservation (`StorageManager.allocateBytes` / `posix_fallocate`) — sirf "sparse" file space reserve nahi karti, download beech me disk-full se mar sakta hai [G-08]. Complete par size check, phir MediaStore se public `Download/` me publish (`IS_PENDING` pattern) — **verify + copy ek pass me** (2.7), aur `.part` tab tak rahe jab tak publish verified na ho; crash ke baad orphan `IS_PENDING` entries ki safai. Ek **minimal foreground service** (dataSync, activity se start) is micro-phase me hi ho — warna "app beech me kill/background" ka test jhoota hai [G-05].
- **Deliverables:** Engine ka pehla chalta hua rasta; koi UI nahi — test activity/debug screen se trigger.
- **Done/verification:** On-device check: asli phone par 100 MB+ file download, app beech me kill karke dobara khola jaye to state database se wapas aye; complete file `Download/` folder me doosri apps (Files/gallery) ko nazar aye. **Benchmark (data se faisla):** 1 GB file ka `.part`→publish copy time + (agar mumkin ho) direct-MediaStore-FD random write ki speed — result record ho taake "private-then-copy" ka faisla andaze se nahi, number se ho.

### 1.4 Pause / resume (single-stream)
- **Kya bane ga:** Pause par state save; resume par `Range` + `If-Range` (**strong ETag**, warna Last-Modified; dono na hon to "resume unsafe" — restart ka option user ko). Server `206` de to `Content-Range` ka start offset check karke aage se; `200` de to file badal chuki hai ya server Range ignore karta hai — partial discard karke restart. Har ranged request par `Accept-Encoding: identity` (warna gzip ke sath offsets compressed/uncompressed ke darmiyan mismatch hote hain). `416` ya size-change par saaf wajah.
- **Deliverables:** Pause/resume logic + harness tests.
- **Done/verification:** Harness par: pause → resume same offset se; file-change scenario me restart; `416` halat handle. **Verification ka saboot: harness logs + downloaded file ka hash source se match.**

### 1.5 Vertical-slice proof (GATE)
- **Kya bane ga:** Kuch naya nahi — is micro-phase ka kaam sirf saboot jama karna hai ke Phase 1 ka rasta asal me kaam karta hai.
- **Deliverables:** Ek chhoti proof report: test results, on-device run ki tafseel, file hash match.
- **Done/verification:** Proof report parent review se pass. **Ye gate pass hue baghair Phase 2 nahi khule ga.**

### 1.6 Health + runtime skeleton (`:core-runtime`) [Rev 3]
- **Kya bane ga:** `:core-runtime` ka chhota version: `ModuleDescriptor`, `HealthBus`, `DeviceProfile` (sirf tier detection), `HealLog`, `FaultInjector` hooks. Engine apni health report kare aur `.part`/DB-open fail ko `HealthBus` par bhejay — abhi sirf dekhna, repair nahi (repair 2.12).
- **Deliverables:** `:core-runtime` module + engine ka descriptor + debug "Health" screen.
- **Done/verification:** Test: engine ke andar jaan-boojh kar exception → HealthBus par FAILED/DEGRADED nazar aye, app crash na kare.

---

## Phase 2 — Full engine (Mister wali asal taqat)

Maqsad: engine ko single-stream se Mister-level par le jana — multi-connection, dynamic segmentation, crash-safe resume, limiter.

> **Workflow change — Full-phase build, then one test pass (owner decision 2026-11-27):** 2.1–2.3 are done/proven and are not rebuilt. 2.4's remaining code/audit work finishes now; its verification folds into the combined Phase 2 test pass. 2.5–2.13 are built together under one combined spec + plan (no separate pipeline per micro-phase), implemented in per-user-story chunks with compile checks only. **No testing after micro-phases — testing only once, after the full phase build. Owner decision 2026-11-27.** Testing happens once, after the full phase: one verification gate + one proof report for 2.4–2.13. Test names attribute failures to their micro-phase (e.g. RetryHarnessTest = 2.4).

### 2.0 Spike: background execution feasibility (Phase 2 ka pehla kaam) [G-04, G-05]
- **Kyun:** plan ka sab se bara aqeeda-numa wada — "overnight queue chale gi", "reboot ke baad resume" — platform ke qawaid par tika hai jo verify nahi the. Verified haqeeqat: UIDT sirf user-visible waqt schedule hota hai; FGS background se start nahi ho sakta jab tak exemption (user ka notification/UI action, **exact alarm**, battery-optimization off) na ho; Android 15 par dataSync 6h/24h; Android 16 me FGS ke sath chalne wale jobs runtime-quota ke tabe hain (UIDT is quota se mustasna hai). Ye sab asli device par naap kar hi design banta hai.
- **Kya bane ga:** Chhota throwaway app/harness jo in ko naapta hai: (1) UIDT screen-off par 30+ min chalta hai? system kab rokta hai? (2) dataSync FGS ka timeout/`onTimeout` behavior; (3) raat 02:00 par WorkManager se kya chal sakta hai (Doze me) — regular worker kitni der, expedited kitni der/quota; (4) `SCHEDULE_EXACT_ALARM` fire → FGS start ho jata hai? (5) reboot ke baad kya chal sakta hai; (6) OEM battery-killer wale phone par kya bachta hai. Android 14, 15, 16 (aur 17 jab device mile).
- **Deliverables:** Natijon ka jadwal + **execution ladder** ka tahreeri faisla (2.8 isi se bane ga).
- **Done/verification:** Har sawal ka jawab asli device par record (device model + Android version + log); jo wada pehle plan me tha aur pass nahi hua wo yahan se hata diya jaye.

### 2.1 Segment planner + parallel workers
- **Kya bane ga:** Pure-Kotlin planner jo segment table banata hai; N workers (OkHttp), har worker apne segment ko `.part` file me apne offset par likhta hai. **Connections [G-01]: default 8 per file, normal maximum 32, "many connections" advanced toggle ke baad 128** (Mister ke settings ke mutabiq; pehle plan me "default 32/max 128" likha tha jo ghalat/aggressive tha — mobile par battery, NAT/CDN throttling, aur bans ka khatra). **HTTP/1.1 lazmi [G-02]:** OkHttp HTTP/2 par ek host ki saari requests **ek hi TCP connection par multiplex** kar deta hai — "32 connections" asal me 1 connection ki 32 streams ban jati hain aur multi-connection ka faida khatam ho jata hai (Mister bhi har worker ke liye alag HTTP/1.1 connection istemal karta hai). Is liye download client `protocols = [HTTP_1_1]`, `Dispatcher.maxRequests/maxRequestsPerHost` aur `ConnectionPool.maxIdleConnections` workers ki tadad ke mutabiq bare, aur preview/probe wala client alag.
- **Deliverables:** Planner (pure logic, UI/Android se azad) + workers; planner ke simulation tests (random scenarios — Mister bhi planner ko random simulation se test karta hai).
- **Done/verification:** Planner unit/simulation tests pass; harness par 8/16/32 connections ke sath download aur hash match; **HTTP/2-only harness server par wakai N alag TCP connections khulen** (server logs se saboot) — warna 2.1 pass nahi.

### 2.2 Dynamic re-splitting (work stealing)
- **Kya bane ga:** Mister ka core usool: **jab koi connection free hoti hai, sab se bare remaining segment ko aadha kar diya jata hai** — naya worker wahan lag jata hai. Slow worker ka segment bhi re-split ho sakta hai.
- **Deliverables:** Planner me split logic + worker lifecycle.
- **Done/verification:** Harness par ek slow-connection scenario: ek segment jaan boojh kar slow, baqi fast — total time single-split ke muqable me wazeh kam; koi byte overlap/gap nahi (hash match).

### 2.3 Crash-safe state + recovery
- **Kya bane ga:** Crash-safe state [G-03]. **Ek hi source of truth: Room.** (Pehle "segment table ki temp-file+rename atomic save" aur Room `segments` dono likhe thay — do jagah sach = bug ka rasta. Room/SQLite transaction khud atomic hai, isliye sidecar file nahi.) **Durability ka lazmi tartib:** worker bytes likhe → checkpoint se pehle `FileChannel.force(false)` → phir Room transaction me `downloadedBytes` commit. (Is ke baghair power-loss/kernel-crash par DB bataye ga "itna aa chuka" jab ke file me wo bytes disk par nahi pohnche — corrupt file.) Save triggers: segment completion + throttled periodic flush (har 1–2 s ya chand MB, **batch** me ek transaction). Progress ki live ginti memory me. Recovery: app start → DB se RUNNING/PAUSED parho → `.part` ka size/validators check → jahan durable offset tha wahin se resume. **Wada ab sahi alfaaz me:** process-kill/force-stop par **koi byte dobara nahi**; power-loss/reboot par zyada se zyada **ek checkpoint interval ka kaam** dobara hota hai (bound saaf aur naapa jata hai) — "bilkul zero, har halat me" jhoota wada hai.
- **Deliverables:** State persistence layer + recovery flow.
- **Done/verification:** On-device brutal test: (a) `kill -9`/force-stop/swipe-away — resume par **0 bytes dobara** (harness byte-count); (b) `adb reboot` + asli power-cycle (emulator ka battery-pull jhoota hota hai) — dobara-download bytes ≤ ek checkpoint interval × active segments, aur **final hash source se match**; (c) fsync ke baghair wala variant bhi chalao taake dikhe ke ordering rule kyun zaroori tha.

### 2.4 Retry + backoff + link expiry handling
- **Kya bane ga:** Retryable (timeout, 5xx, 429 + `Retry-After`) vs fatal (404) ki classification; exponential backoff + jitter; failed download queue ke aakhir me ja kar dobara try (Mister: 30 s baad). **403 ka matlab ek nahi hota [G-09]** — faisla saboot se: agar pehli/mojooda connection chal rahi ho aur nayi connection par 403/429/RST aye → **host connection-limit** (2.6, limit kam karo, error nahi); agar pehli hi request par 403 ya chalte chalte sab par 403 → **auth/expired link** (refresh, warna fatal). **Link refresh ka ek hi contract [G-10]:** `LinkRefresher` interface (core-engine me, bahir se inject) — `refresh(download): RefreshedLink?`; browser (4.4) aur extractor (5.5) is ke implementors hain; engine ko pata nahi wo kaun hai. Refresh **khamosh background WebView nahi** — captcha/click wali sites par wo chalta hi nahi; is liye user-assisted: notification "link expire ho gaya — tap karein", browser referrer page par khule, agla matching download (naam+size+ETag) khud pakar liya jaye.
- **Deliverables:** Retry policy + tests.
- **Done/verification:** Harness fault scenarios: 429, 503, connection drop, expired-link — sab me expected behavior.

### 2.5 Speed limiter (token bucket)
- **Kya bane ga:** Mister model: **shared token buckets** — per-download cap + global cap; global cap sab downloads par mila kar lagta hai. Implementation: OkHttp **interceptor body ko khud throttle nahi kar sakta** — response `Source` ko `ForwardingSource` se wrap kar ke read par bucket se tokens lene hon ge (blocking wait worker thread par, hot path me allocation nahi). **Torrent par "wahi bucket" lagoo nahi hota [G-12]** (libtorrent ka apna native limiter hai): Phase 9 me ek **arbiter** global budget me se HTTP ki asal ginti ghata kar torrent ka `download_rate_limit` dynamically set kare ga, torrent ko minimum guaranteed hissa dete hue.
- **Deliverables:** Limiter `core-network`/`core-engine` me + settings hooks.
- **Done/verification:** Harness par measured speed cap ke ±10% ke andar; cap beech download me badalne par foran asar.

### 2.6 Per-host learned limits
- **Kya bane ga:** Mister ke HostLimits ki tarah: engine seekhe ga ke kis server par kitni connections chalti hain; **evidence 2.4 ke 403-qaide se aye** (sirf "nayi connection par 403/429/RST jab purani chal rahi ho"), us host ke liye limit kam; lagatar kamyabi par ahista barhao (har kamyab download ke baad +1, cap tak). Isi history se naye download ka shuruaati connection count bane ga (Phase 6.1 ka adaptive policy isi table par khara hai — dono ek hi cheez dobara na banayen).
- **Deliverables:** Host history Room table + limit logic.
- **Done/verification:** Harness par host jo 4 se zyada connections par 403 de — engine khud 4 par settle ho jaye, user ko error na mile.

### 2.7 Checksum verification + publish (ek pass)
- **Kya bane ga:** Complete par SHA-256 verify. **Verify aur publish ek hi pass [G-07]:** `.part` se parhte hue hash banta hai aur usi waqt `IS_PENDING=1` MediaStore entry me likha jata hai; hash (expected ho to us se) match ho to `IS_PENDING=0` (state PUBLISHING→COMPLETED), warna entry delete + FAILED with clear reason. Is se bari file ka alag "sirf verify" pass bachta hai. Out-of-order segments ki wajah se download ke dauraan incremental hash mumkin nahi, isliye ye pass lazmi hai. (MD5/SHA-1 sirf compatibility ke liye.)
- **Deliverables:** Verify step state machine me (VERIFYING state).
- **Done/verification:** Harness par corrupted-byte scenario — verify fail ho aur user ko saaf wajah mile.

### 2.8 Android execution model — "execution ladder" (2.0 ke natijon par)
- **Kya bane ga:** Execution ki saaf seerhi; har seerhi par likha hai kya wada hai aur kya nahi [G-04, G-05]:
  1. **User-visible (app khula, ya user ne abhi notification/button dabaya):** **UIDT job** (API 34+; **ek job poore engine ke liye**, per-file nahi; `setEstimatedNetworkBytes` probe ke baad) — standard job-quota se mustasna. API 29–33 par **dataSync FGS**. UIDT par user Task Manager se Stop dabaye to process foran mar jata hai aur `onStopJob` nahi chalta — isliye 2.3 ka crash-safe design hi asal hifazat hai. System stop par `onStopJob` me checkpoint.
  2. **Background, bina user action (scheduled window, reboot ke baad, retry sweep):** yahan UIDT/FGS **nahi** chal sakte. Zariye: WorkManager/JobScheduler job (network constraint) jo ~10 min ke tukron me engine chalata hai aur checkpoint karta hai (Android 16 me quota aur sakht); ya **"tap to resume" notification** jisse user ka tap seerhi #1 khol de (notification tap exemption hai). Raat ki bari downloads ke liye asal hal: user ko saaf batana ke "raat ko chalane ke liye shaam ko app se queue start karein (seerhi #1) ya precise alarm (seerhi #3) allow karein".
  3. **Optional precision (user ki marzi se):** `SCHEDULE_EXACT_ALARM` (special access, user settings me deta hai) — alarm fire hone par FGS start ki ijazat hoti hai (exemption verified). Play me `USE_EXACT_ALARM` sirf alarm/calendar apps ke liye hai, isliye hum sirf `SCHEDULE_EXACT_ALARM` mangen ge aur declaration me wajah likhen ge; battery-optimization ki ijazat ke liye direct `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` nahi, system settings screen ka intent + in-app guide (Play me restricted).
  4. **dataSync FGS ka budget:** Android 15 par 6h/24h; `onTimeout` par saari state checkpoint karke saaf band hona; app foreground par aane se budget reset (user ko notice). WorkManager ke 15-min periodic aur ~10-min runtime ki hudood zehen me.
- **Wade jo ab NAHI hain:** "02:00:00 par exact start", "phone restart hote hi khud chal pare ga", "raat bhar bari download bina user ke chalti rahe gi (har phone par)". **Wade jo hain:** queue/state restart ke baad mehfooz; resume user-visible tap par ya (jahan platform ijazat de) background chunks me; scheduler "window" ka hai (3.5).
- **Deliverables:** Execution layer `app`/`core-engine` ke darmiyan interface (`ExecutionHost`) ke peeche; 2.0 ke natijon ka jadwal docs me.
- **Done/verification:** On-device (Android 14, 15, 16): lamba download (UIDT), FGS timeout ki simulation, reboot ke baad queue recovery, scheduled-window ka asal natija (kitna chala, kab ruka) — sab ke results record; jo seerhi device par kaam nahi kari wo docs me "kaam nahi karta" likhi jaye.

### 2.9 FTP / FTPS [G-13]
- **Kya bane ga:** `features.md` me v1 likha tha lekin kisi phase me nahi tha (aur MCP `add_download` ftp/ftps maangta hai; OkHttp FTP nahi karta). Apache Commons Net (Apache-2.0, license check ke sath) ya apna chhota client; segment = `REST`+`RETR` har connection par; resume; FTPS (explicit TLS); passive mode; auth credentials Keystore-backed (3.6). Engine ke `Transport` interface ke peeche taake planner/workers wahi rahen.
- **Deliverables:** FTP transport + harness me FTP server scenario (resume, REST unsupported fallback).
- **Done/verification:** FTP/FTPS file multi-connection download + hash match; REST-unsupported server par single-stream fallback.

### 2.10 Proxy support (auth ke sath) [G-13]
- **Kya bane ga:** HTTP/SOCKS proxy, username/password (Keystore), per-download ya global; proxy credentials logs me kabhi nahi.
- **Deliverables:** Proxy config + OkHttp/FTP transports me wiring.
- **Done/verification:** Harness ke saamne local proxy chala kar download proxy se guzre (proxy logs); ghalat credentials par saaf error.

### 2.11 Network policy (connectivity-aware) [G-06]
- **Kya bane ga:** `ConnectivityManager` network callbacks: network jaye to downloads **WAITING_NETWORK**, wapas aye to auto-resume (backoff ke sath); Wi-Fi-only/metered rule (global + per-download) — chalte download ke dauraan Wi-Fi→mobile switch par rokna; VPN/captive-portal (html jawab) pehchan; (low-battery pause v2).
- **Deliverables:** Network policy module + settings hooks (3.6).
- **Done/verification:** On-device: download ke dauraan Wi-Fi band → WAITING_NETWORK → Wi-Fi wapas → resume (offset se); Wi-Fi-only par mobile data par switch hote hi ruk jaye.

### 2.12 Self-heal core [Rev 3]
- **Kya bane ga:** architecture §13 ka amal: `Supervisor` (restart+backoff+circuit breaker), per-worker **stall watchdog** (recycle → connections ghatao → LinkRefresher → mirror → FAILED), startup **Doctor** (DB quick-check, state invariants, DB↔`.part`↔MediaStore reconcile, orphan `IS_PENDING`), **journal snapshot** (DB-corruption se rebuild), **crash-loop guard + Safe Mode**, disk-full auto-resume, HealLog + diagnostics export. FaultInjector ke hooks.
- **Deliverables:** Supervisor/Doctor/Safe-Mode + "Self-heal activity" screen + chaos test suite ka pehla set.
- **Done/verification:** Chaos scenarios (worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, module `start()` throw, crash ×3) — har me **koi data-loss nahi, recovery bounded, final hash match**; restart-storm nahi (breaker saboot).

### 2.13 Low-end performance foundation [Rev 3]
- **Kya bane ga:** DeviceProfile tiers + knobs (architecture §14.1), buffer pool, bounded dispatchers, throttled progress pipeline, memory-pressure/thermal/battery-saver reactions, Baseline/Startup Profile ka setup, Macrobenchmark harness, **reference low-end device (≈2 GB RAM, A53-class)** par baseline naap — isi se §14.2 ke budgets (start time, idle memory, jank, install size) **tay** hon (abhi target hain, naapi hui qeemat nahi).
- **Deliverables:** Tier-wise defaults, perf CI job, budgets ka doc (`perf-budgets.md`).
- **Done/verification:** Reference device par 1 GB download + 4 parallel files: UI smooth (jank budget ke andar), memory pressure simulate karne par app crash nahi, kam tier par connections/concurrency waqai kam; budget tootne par CI fail dikhaya jaye.

---

## Phase 3 — App shell, downloads UI, queues, scheduler

### 3.1 Add-download flows
- **Kya bane ga:** Link add karne ke saare raste: paste/add dialog, share intent (`ACTION_SEND`), `ACTION_VIEW` chooser (downloadable types par), clipboard-on-foreground prompt (Android 10+ background clipboard read nahi ho sakta — desktop wala silent clipboard watch **nahi** hoga, ye wada nahi karenge). Add par probe chal kar file info dialog (naam, size, category, queue, start now / later).
- **Deliverables:** Intent filters + add UI (Compose).
- **Done/verification:** On-device: Chrome se share → app me add dialog; VIEW chooser me app nazar aye.

### 3.2 Download list + categories
- **Kya bane ga:** Mister model: branches — All / Unfinished / Finished / Queues; categories extension ke hisaab se: General, Compressed, Documents, Music, Programs, Video (+ Torrents baad me). Har category ka apna folder (MediaStore publish target). Custom categories: naam + extensions + folder.
- **Deliverables:** List UI (Compose, Material 3), filter/sort (name/size/date/status).
- **Done/verification:** UI tests + on-device manual pass: har category me file sahi folder me publish ho.

### 3.3 Details, notifications, progress
- **Kya bane ga:** Per-download detail screen (segments ka visual, speed, ETA, host, hash); notifications: ek combined progress notification + per-download (1DM pattern), pause/cancel actions ke sath. Progress UI updates throttled/conflated hongi (engine ki speed par UI kabhi bojh nahi bane gi).
- **Deliverables:** Detail screen + notification system; `POST_NOTIFICATIONS` permission pehle download par context me manga jaye ga. Agar user deny kare to downloads phir bhi chalte hain (UIDT/FGS ki notification Task Manager me nazar aati hai) — UI me ek halka banner "notifications band hain" aur settings ka rasta; app crash/rukta nahi.
- **Done/verification:** On-device: notification se pause/resume; detail screen par segment map live update.

### 3.4 Queue system
- **Kya bane ga:** Mister model: do built-in queues — **Main** (download khatam hone par item queue se nikal jata hai) aur **Synchronization** (finished bhi rehte hain); custom queues. Har queue: ek waqt me kitni files chalein — **default 4**, configurable. Order list ke hisaab se; failed item aakhir me ja kar retry.
- **Deliverables:** Queue engine (database query par mabni, in-memory list nahi) + queue UI.
- **Done/verification:** Tests: 10 items, concurrency 4 — kabhi 4 se zyada RUNNING nahi; process kill ke baad queue database se bilkul wesi wapas.

### 3.5 Scheduler
- **Kya bane ga:** Per-queue schedule: start time (ek dafa ya daily ticked days par), stop time, retries per file, data cap ("N MB har H ghanton me" — Mister ka download limit; Mister ka default 200 MB/5 h hai). Android par implementation **execution ladder (2.8)** ke mutabiq: WorkManager trigger sirf "window khul gayi" ka ishara hai; asal chalna seerhi #2 (background chunks / tap-to-resume) ya, user ki ijazat se, `SCHEDULE_EXACT_ALARM` (seerhi #3). **Wada "window" ka hai, exact 02:00:00 ka nahi, aur "raat bhar bina user ke" sirf wahan jahan 2.0 spike ne asal device par saabit kiya** [G-04]. Data cap par state **WAITING_LIMIT** ("waiting: limit reached").
- **Deliverables:** Scheduler UI + WorkManager trigger layer.
- **Done/verification:** On-device overnight test: queue raat ko window me chale, cap par ruk kar "waiting: limit reached" state dikhaye, next period me khud resume ho.

### 3.6 Settings + per-download options
- **Kya bane ga:** DataStore settings: global/per-file speed caps, connections default, Wi-Fi-only rule, per-download options (folder, naam, category, checksum, Referer/User-Agent/Cookie — Mister ke `add_download` fields ki tarah). **Secrets (cookies/credentials/proxy-password) plain settings me nahi [G-15]:** Android Keystore key + **Tink (AEAD)** se encrypted blob (DataStore me), sirf reference download row me. (`androidx.security:security-crypto`/EncryptedSharedPreferences **deprecated** hai — naya kaam us par nahi.) Logs/crash reports me URL ke query-tokens, cookies, Authorization redact.
- **Deliverables:** Settings screens + DataStore schema.
- **Done/verification:** Settings restart ke baad persist; per-download override global par jeet ta hai — tests se verify.

### 3.7 "Full speed when away" (Android adaptation)
- **Kya bane ga:** Desktop par ye mouse/keyboard ki 1 minute khamoshi se trigger hota hai. **Android par input-inactivity nahi milti** — proxy signal: **screen-off / app se X minute koi interaction nahi**. Global cap sirf tab lage ga jab user "present" ho; away par full speed. Ye parity nahi, **adaptation** hai — docs aur UI dono me saaf likha hoga.
- **Deliverables:** Away-detection (screen state + interaction timer) + limiter integration.
- **Done/verification:** On-device: screen on = cap active; screen off 1 minute baad = full speed; dono transitions log/state se verify.

### 3.8 Batch add + bulk actions + on-complete [G-13]
- **Kya bane ga:** Links ki list paste/import (ek sath bohat se links, sab probe ho kar queue me; probe concurrency capped), Start all / Pause all / Remove all, on-complete actions (notify, file kholna — shutdown/sleep Android par nahi).
- **Deliverables:** Batch-add UI + bulk commands (wahi `DownloadCommands` layer jo 7.1 me hai, taake UI aur automation ek hi raste par rahen).
- **Done/verification:** 100 links paste → sab probe, queue concurrency cap ke andar; bulk pause/resume ke baad state DB se sahi.

### 3.9 Onboarding: battery guidance, disclaimer, privacy [G-13]
- **Kya bane ga:** Pehli dafa: copyright/user-responsibility note, notification permission ka context, in-app battery-optimization guide (OEM-wise steps; direct restricted permission nahi), privacy-policy link. Crash/analytics ka faisla (Play vitals vs doosra tool) yahan band ho (8.3 ko crash-free-sessions ka data chahiye).
- **Deliverables:** Onboarding screens + settings "Help: downloads ruk jate hain" page.
- **Done/verification:** Fresh install par flow chale; permission deny/allow dono raste test.

### 3.10 History, search, filters, storage manager [Rev 3]
- **Kya bane ga:** Downloads ki history ka search/filter/sort (naam, type, site, date, size, status), tags; storage manager (space analyzer, bari/purani files, duplicates ki safai, "completed ko N din baad auto-delete" opt-in). Local FTS index (low-end par paged).
- **Done/verification:** 5,000 downloads par search/scroll smooth (reference device); auto-delete sirf user ki ijazat se, files-vs-record ka option saaf.

### 3.11 Post-processing + preview [Rev 3]
- **Kya bane ga:** Complete par actions: checksum verify (user-supplied hash), archive **extract** (zip — AES wale ke liye Apache-2.0 library; 7z — commons-compress; **RAR nahi** — license/size, "open with" external), auto-move/rename rules, open/share/move/rename/delete. **Preview:** image/audio/video (Media3 — Apache-2.0), zip ke andar ki list. **Sequential mode:** "download karte hue dekho" (segments order me, aage se) — video ke liye.
- **Done/verification:** zip/7z extract, password-zip, corrupt archive par saaf error; sequential mode me video shuru se chalne lage jab tak baqi download ho; low-end par extract memory-bounded (stream, poori file RAM me nahi).

### 3.12 Quick-access surfaces [Rev 3]
- **Kya bane ga:** Share-target (kisi bhi app se "NeoDM me add"), foreground **clipboard prompt** (khamosh background monitor nahi — Android 10+ me mumkin nahi), Quick Settings tile (pause/resume all), app shortcuts, home-screen widget (active downloads — Glance), notification quick-actions.
- **Done/verification:** Har surface se add/pause kaam kare; widget ki update frequency battery-friendly (throttled).

### 3.13 Personalization, accessibility, privacy [Rev 3]
- **Kya bane ga:** Themes (light/dark/AMOLED/Material You), **i18n + RTL (Urdu/Arabic)** — start/end layout aur string-resources pehle din se, TalkBack/accessibility labels, tablet/foldable adaptive layouts, **biometric app-lock** (opt-in), lock-screen par notification-privacy (filenames chhupa), incognito downloads (history/recents me nahi), analytics default OFF (crash reports opt-in).
- **Done/verification:** Urdu RTL screenshots/tests; TalkBack se add→complete flow; lock par private mode sahi.

### 3.14 Power features (per-download aur per-site control) [Rev 3]
- **Kya bane ga:** priority, per-queue concurrency, **file-conflict policy** (rename/overwrite/skip), custom headers/Referer/UA profiles, **HTTP Basic/Digest credentials per site** (Keystore+Tink), `cookies.txt` import, **URL pattern batch** (`file[01-20].jpg`), **mirrors** (ek file ke kai URLs, failure par next), **per-site rules** (`site_rules`), "sirf jab" conditions (charging / Wi-Fi / battery>X% / thermal theek), **VPN-only** (network capability check, kill-switch jese ruk jana), bandwidth profiles (din/raat), DoH (opt-in), per-download segment visualization (details screen khulne par hi draw), settings+list **backup/restore** (secrets ke baghair).
- **Done/verification:** Har option ka harness/unit test; VPN-only: VPN band hote hi downloads ruk jayen; mirror failover harness me; pattern batch 100 URLs sahi expand.

---

## Phase 4 — Browser module

**Maqsad (Rev 3):** downloader ke andar ek **mukammal, advanced, Chrome-class browser** — rozmarra browsing ke qabil — jo downloads ke sath gehra jura ho (capture, grabber, sniffer, cookies/referrer handoff). Engine system WebView (Chromium) hai: web-compat Chrome-WebView ke barabar; extensions/Google-sync/translate **nahi** (saaf hudood). Browser alag process `:browser` me hai (architecture §7). **Quality bar:** "daily-usable" — uploads, logins, video fullscreen, popups, permissions sab chalen; warna v1.0 me nahi jata. Browser `ModuleDescriptor` register kare (heal) aur low-end tier ke hisab se live tabs ghataye.

### 4.1 WebView shell (interface ke peeche)
- **Kya bane ga:** Multi-tab WebView browser — history, bookmarks, incognito tabs, desktop mode, find-in-page. WebView **`BrowserEngine` interface ke peeche** hoga taake kal ko engine badle to sirf ye module badle; aur **alag process `:browser`** me (bound-service IPC, lazy start, `setDataDirectorySuffix`) taake browser ki memory/crash se downloads na girein [Rev 3]. **Incognito ka asal mechanism [G-16]:** `CookieManager` process-global hai, isliye "alag cookie store" khud nahi milta. Rasta: `androidx.webkit` ka **multi-profile API** (`WebViewFeature.MULTI_PROFILE`; har incognito session ka alag `Profile`, band hone par delete). Ye feature WebView version par mabni hai — `isFeatureSupported` check, na ho to incognito ka option disable/saaf wajah (khamoshi se "pseudo-incognito" nahi).
- **Deliverables:** `:feature-browser` ka pehla version.
- **Done/verification:** Tabs/incognito isolation test (normal tab me login → incognito me cookie nazar na aye; incognito band karne par uska data delete); unsupported-WebView par graceful disable; interface ke baghair feature code WebView class ko directly na chhooye — architecture test.

### 4.2 DownloadListener → engine handoff
- **Kya bane ga:** `DownloadListener.onDownloadStart` se URL, user-agent, content-disposition, MIME, length pakar kar engine ko; **cookies `CookieManager` (sahi profile ka) se khud nikaal kar** sath bhejna (listener cookies nahi deta), referrer hamara tracked hoga. Khaas halatein [G-16]: `blob:`/`data:` URL download (JS se bytes nikaalne ka alag rasta — warna saaf "support nahi"), POST-form se shuru hone wale downloads (engine GET karega → ghalat/403; pehchan kar user ko batana).
- **Deliverables:** Handoff layer + add-dialog integration.
- **Done/verification:** On-device: login-protected file browser se download → engine cookies ke sath kamyab; bina cookies ke wahi link 403 — dono halat demonstrate hon.

### 4.3 Media sniffer (best-effort — hudood saaf)
- **Kya bane ga:** `shouldInterceptRequest` se page ke resources observe karke media list (`.mp4/.mp3/.m3u8` waghera) — "Media on this page" panel, Mister ki extension wali list ki tarah.
- **Hudood (verified, wada nahi karenge):** POST requests observe nahi hotay; redirects ke baad ke targets nahi miltay; **`blob:`/MSE players bilkul invisible hain**; response bodies nahi miltay. Is liye sniffer akela kaafi nahi — **bharosay wala rasta extractor module hai (Phase 5): HLS/DASH parsing aur site-wise extractors**. Aur saaf baat: jo sites sirf blob/MSE par chalti hain (YouTube un ki sab se bari misal hai) wo support nahi hongi — app me YouTube downloader by decision hai hi nahi.
- **Deliverables:** Sniffer + media panel UI.
- **Done/verification:** Test pages ki list par: direct MP4 site ✓, HLS page ✓ (playlist URL), MSE/blob page ✗ (expected fail — UI user ko extractor wala rasta suggest kare).

### 4.4 Expired-link refresh (browser flow)
- **Kya bane ga:** 1DM+ ki signature feature, **user-assisted** [G-10]: download 403/expired par engine `LinkRefresher` (2.4) ko bulata hai; browser implementor notification "link expire — tap karein" bhejta hai, tap par stored referrer page khulta hai, aur agla `DownloadListener` event jo (file naam + size + ETag) se match kare us se fresh URL le kar engine ko deta hai; ETag/size match ho to **usi offset se resume**, warna restart. Background me khamosh WebView refresh by-design nahi (captcha/click sites par chalta hi nahi).
- **Deliverables:** Refresh flow engine + browser ke darmiyan.
- **Done/verification:** Harness/browser test: short-expiry signed link expire kar ke refresh — resume same offset se, bytes dobara download na hon.

### 4.5 Ad/tracker blocking (built-in filter lists) [G-13, G-31]
- **Kya bane ga:** `features.md` me v1 likha tha lekin phase nahi tha. `shouldInterceptRequest` par filter-list matching (WebView me extensions nahi lagti). **License check pehle:** popular filter lists (jese EasyList) ka license (GPL/CC-BY-SA dual hone ka ihtimal) — "100% apna code / koi GPL nahi" posture ke liye list ka license verify ho (data hai code nahi, lekin attribution/share-alike shartein), warna apni list ya permissive list.
- **Deliverables:** Blocker engine + list updater (list update = data download, executable code nahi — Play ke executable-code rule ke andar).
- **Done/verification:** Test pages par ads block, aur blocker download-capture/DownloadListener ko kabhi na rokay (regression test).

### 4.6 Chrome-class navigation UX [Rev 3]
- **Kya bane ga:** Omnibox (URL+search unified, suggestions history/bookmarks se; search-engine suggest opt-in, engine choice, paste&go), tab switcher grid, **tab groups**, pinned tabs, reorder/duplicate/close-others, recently closed, **tab restore** (process death/crash ke baad), **tab suspension** (background tab ka WebView destroy, snapshot+state save; DeviceProfile se live-tab cap), back/forward long-press history, pull-to-refresh, swipe gestures, per-site zoom/text-size, desktop mode.
- **Done/verification:** 30 tabs low-end par memory budget ke andar (suspension se); browser-process kill karke dobara kholne par tabs wapas; tab-switch jank budget ke andar.

### 4.7 Web-platform completeness [Rev 3]
- **Kya bane ga:** `onShowFileChooser` (uploads, camera/gallery), **permission manager** (camera/mic/location/notifications — per-site, prompt+yaad), `window.open`/`target=_blank`/multi-window → new tab, popup blocker, JS dialogs, HTTP-auth dialog, **fullscreen video + Picture-in-Picture**, `beforeunload`, cert-error interstitial, `intent://`/custom-scheme/app-links par **confirmation ke sath** external app, print/save-as-PDF, Safe Browsing, HTTPS-only mode (fallback ke sath), third-party-cookie control, DNT/GPC, per-site JS toggle.
- **Done/verification:** **Web-compat checklist** (top ~50 sites + video sites + Google/Microsoft OAuth logins + file upload + payment-redirect flows + PDF) — pass/fail table commit; har regression par dobara chale; jo sites WebView par nahi chalti wo "known issues" me.

### 4.8 Browser data [Rev 3]
- **Kya bane ga:** Bookmarks (folders, import/export HTML), history (indexed, paged, range-clear, search), speed-dial/new-tab page, reading list (offline MHTML), downloads-from-this-site panel, **Android Autofill framework** se passwords/forms (apna password manager nahi), form-state restore. `browser.db` sirf browser process ka.
- **Done/verification:** 50k history rows par omnibox suggestions tez (budget); import/export round-trip; autofill ek password manager ke sath test.

### 4.9 Page tools [Rev 3]
- **Kya bane ga:** Find-in-page, **reader mode** (Readability-type extraction; library license verify), save page (MHTML/PDF), share, page info (security/cert), view-source, UA switcher, data-saver/lite mode (images block), text-size.
- **Done/verification:** Reader mode 20 article sites par; save-page offline khule; lite mode par data kam (naapa hua).

### 4.10 Link/page grabber + long-press menu [Rev 3]
- **Kya bane ga:** Link/image/video par long-press: "NeoDM se download", "naye tab me", "copy"; **page grabber:** page ke saare links/images/media (type/size filter, select-all, regex) → batch add (3.8); download badge + panel (browser ke andar progress); per-site auto-capture rule (`site_rules`). Sab add-flow se guzre (khamoshi se nahi).
- **Done/verification:** 500-image gallery page grab → select → queue; low-end par list virtualized (smooth).

### 4.11 Browser release gate [Rev 3]
- **Kya bane ga:** Web-compat suite + perf (tab-switch, scroll, memory) + chaos (renderer-gone ×N, browser-process kill) ka ek release gate.
- **Done/verification:** Gate pass hone tak browser v1.0 me default-on nahi (feature-flag ke peeche rahe).

---

## Phase 5 — Extractor module (sirf apna native kaam)

Extractor module me **sirf hamari khud likhi hui Kotlin** hogi: HLS/DASH parsing, sniffer se mile hue streams ki resolution, aur baad me site-wise extractors. NewPipe nahi hai, yt-dlp nahi hai, YouTube downloading nahi hai. Module ki boundary is liye rakhi hai ke **jab koi site apna structure badle, sirf ye module update ho** — engine aur UI ko haath nahi lage ga.

### 5.1 Extractor interface + fake implementation
- **Kya bane ga:** Hamara apna `Extractor` interface (URL/page data → stream info: title, formats ki list, alag video/audio streams jahan natively available hon, DASH/HLS manifest URLs, metadata). Pehle ek fake implementation taake baqi app extractor ke baghair bhi ban/test ho sake.
- **Deliverables:** Interface `:feature-extractor` me + fake + contract tests.
- **Done/verification:** Contract tests fake par pass; app ka media flow fake extractor se end-to-end chale.

### 5.2 HLS/DASH parsing engine
- **Kya bane ga:** m3u8 (HLS) aur MPD (DASH) manifests ka apna parser [G-17]: master playlist se variants (quality/bandwidth/codecs), segment lists, `EXT-X-MAP` (init segment), `EXT-X-BYTERANGE`, key rotation, AES-128 (IV = explicit ya media-sequence se), DASH SegmentTemplate/SegmentTimeline/CMAF-fMP4, **live/endless playlists** (`ENDLIST` na ho to record-until-stop ya reject — saaf UX), relative/redirecting URLs. **Jo support NAHI hoga (policy):** DRM (Widevine/PlayReady/FairPlay) aur SAMPLE-AES jo DRM-key server par mabni ho — in par saaf error; hum DRM circumvent nahi karte (Play ki copyright/IP policy ke liye bhi lazmi). Ye parser extractor ka bhi istemal hai aur sniffer ke pakre playlist links ka bhi.
- **Deliverables:** Parser + unit tests (asal duniya ke manifest samples par).
- **Done/verification:** Test manifests (multi-variant, live-style, encrypted) sahi parse hon; ghalat manifest par saaf error, crash nahi.

### 5.3 Playlist download mode (engine integration)
- **Kya bane ga:** Manifest-based downloads engine ka alag mode (`transferKind=PLAYLIST`) [G-17]: segments parallel download; **persistence alag**: har segment ek unit (index → temp file/state) — byte-range wala `segments` table is ke liye nahi, isliye `playlist_segments` (ya generalized schema, architecture §3) lazmi; resume segment-level par; total size unknown ho sakti hai (progress = segments done/total, ETA is hisab se). Phir remux (5.4). Download hamesha **hamara apna engine** — segmented, resumable, queued, speed-limited.
- **Deliverables:** Playlist mode `core-engine` ke sath integration + format/quality selection UI.
- **Done/verification:** Harness par test HLS stream (multi-variant + ek AES case) download ho kar phone ke default player me chale; beech me pause/resume kaam kare.

### 5.4 Muxing / remux
- **Kya bane ga:** Remux/mux [G-18]: **`MediaMuxer` akela TS ko nahi parh sakta** — pipeline `MediaExtractor` (MPEG-TS parh leta hai, seekable nahi) → `MediaMuxer` (MP4: AAC, H.264, HEVC; **MP3/Opus-in-TS jese codecs MP4 me nahi**) hai. Video+audio alag streams (DASH) isi se jore jayen. Fail ho (codec/timestamp/B-frame masle) to fallback: file `.ts`/original container me save + saaf wajah — user ko khali file nahi. Remux ek aur full pass hai (temp space + waqt) — preflight me hisab. (Desktop ffmpeg ~80 MB ka hota hai — app size ki wajah se wo rasta band hai.) Agar MediaMuxer ki hudood bohat tang nikli to apna chhota TS→MP4 remuxer ek alag micro-phase hoga.
- **Deliverables:** Mux/remux step pipeline me (download → mux → publish).
- **Done/verification:** Muxed file default player me chale; audio/video sync check.

### 5.5 URL expiry + re-resolution
- **Kya bane ga:** Signed/CDN URLs expire hotay hain. Engine ka `LinkRefresher` contract (2.4) yahan extractor/sniffer ke liye implement hota hai — naya mechanism nahi. Validators (ETag/size) match hon to usi offset se resume, warna restart.
- **Deliverables:** Engine ↔ extractor ke darmiyan refresh contract.
- **Done/verification:** Harness par short-expiry link expire kar ke resume — poora download dobara na ho (byte count se saboot).

### 5.6 Site-wise extractors (framework + pehli sites)
- **Kya bane ga:** Jo sites generic sniffer/HLS-DASH se na hon, un ke liye **hamare khud likhe hue site-wise extractors** — har site ka apna chhota extractor usi `Extractor` interface ke peeche, apne tests ke sath. **Har nayi site se pehle "site gate" [G-26]:** us site ke ToS/copyright ka jaiza (kya user ke apne/authorised content ke liye hai?), DRM nahi, aur Play listing wording ke saath mutabiqat — Play un apps ko nahi chalne deta jo unauthorized copyrighted download ko encourage/facilitate karti hain. Kaun si sites pehle ayengi, ye istemal ki demand par tay hoga; framework aisa ho ke nayi site jorna ek micro-phase ka kaam ho.
- **Deliverables:** Site-extractor framework + pehli 2–3 sites ke extractors (demand ke hisaab se chuni hui).
- **Done/verification:** Har site extractor ke contract tests + ek asal device spot-check; site toote to sirf us ek extractor ka fix release ho sake — ye amal ek dafa demonstrate ho.

### 5.7 Extractor maintenance drill
- **Kya bane ga:** Sites badalti rehti hain — ye is module ki fitrat hai. Is liye: site breakage ki report aane se lekar fix release tak ka rehearsed amal (issue → sirf extractor module me fix → contract tests → spot-check → release). Extractor versions baqi app se alag track hongi.
- **Deliverables:** Maintenance checklist document.
- **Done/verification:** Ek asal ya simulated site-fix checklist se start-to-finish ho jaye.

---

## Phase 6 — ⭐ AI features (v1 set)

Ye chaar features v1 ke ⭐ hain — sab on-device, koi cloud nahi, koi bara ML model nahi (statistics/heuristics pehle, ML baad me agar zaroorat pari).

### 6.1 ⭐ Adaptive segment count
- **Kya bane ga:** Phase 2.6 ke per-host history par (wahi table, naya nahi): naye download ki shuruaati connection count host ki history se (default 8 se shuru); download ke dauraan marginal gain dekh kar barhao/ghatao; 429 aane par peeche hato. **Hudood:** 2.6 pehle se "limit kam/zyada" seekhta hai — 6.1 ka naya kaam sirf **live marginal-gain controller** hai (throughput curve flat ho to connections na barhao), peshgi seekhi hui limit dobara nahi banani [G-22]. Maqsad: blind connection-blast se server bans bhi bacho, speed bhi poori mile.
- **Deliverables:** Adaptive policy planner ke andar (flag ke peeche, A/B compare mumkin ho).
- **Done/verification:** Harness benchmarks: adaptive vs fixed-32 — kamzor host par adaptive jeete (kam errors), tez host par barabar ya behtar.

### 6.2 ⭐ Smart file name / folder suggestion
- **Kya bane ga:** Rules-based pehle: filename cleanup (site spam suffixes hatana, `S01E02`/saal/version patterns pehchanna), Content-Disposition/URL/page title se behtar naam ki suggestion, MIME/extension/source domain se category/folder suggestion. Add dialog me suggestion dikhe gi, user badal sakta hai — khud se kuch apply nahi hoga.
- **Deliverables:** Suggestion engine + add-dialog integration.
- **Done/verification:** Test filename set (50+ asal duniya ke messy naam) par expected suggestions ka pass rate record ho.

### 6.3 ⭐ Duplicate warning
- **Kya bane ga:** Add ke waqt **sasti** checks: same URL? same naam+size? Mehngi check (first/last chunk ka partial hash) tab jab user "add" confirm kare — ye nayi URL se do chhoti ranged requests hain (network + range support chahiye; support na ho to sirf size+naam par warning). Match par warning: "ye file pehle download ho chuki hai (date)". Complete par SHA-256 exact-duplicate detection bhi. `hash_index` sirf hamari app ke downloads ka hai (device par pehle se mojood files ka nahi) — UI me ye saaf likha ho [G-23].
- **Deliverables:** Duplicate check add flow me + hash index Room me.
- **Done/verification:** Tests: same file doosre naam se add → warning; mukhtalif file same size ki → warning nahi (partial hash farq kare).

### 6.4 ⭐ Dead-link health check
- **Kya bane ga:** Queued/paused links ki waqfe waqfe se sasti probe — WorkManager periodic work (minimum 15 min; Doze me deferrable), default Wi-Fi-only aur opt-in. **Probe `HEAD` nahi, `GET Range: bytes=0-0`** (HEAD kai servers par 405) [G-24]. **Single-use/one-time signed URLs ko "istemal" na kar dena:** jin links me single-use ke ishare hon (ya jo ek request ke baad mar jate hon) un par probe band — warna health-check khud link maar de ga. Link mar jaye ya expire ho jaye to user ko **pehle se** khabar + refresh ka rasta (4.4), download fail hone ka intezar nahi. Signed URLs ke expiry patterns (`expires=` jese params) se score bhi bane ga.
- **Deliverables:** Health-check worker + list me link health indicator.
- **Done/verification:** Harness par link ko maar kar health check pakre; battery/data budget: probe sizes capped aur recorded.

---

## Phase 7 — Tool layer, remote control, MCP server

Teeno cheezen **ek hi bunyad** par khadi hongi — bilkul Mister ki tarah, jahan remote, CLI aur MCP sab ek hi automation API par converge hote hain.

### 7.1 Internal tool layer (automation API)
- **Status (spec 011, 2026-11-29): built** — `:automation` `DownloadCommands` + `McpToolRegistry` (Chunk 5); UI writes through the same commands [G-25].
- **Kya bane ga:** App ke har action ka ek saaf internal tool/commands set: list, add, pause, resume, remove, start queue, stop queue (Mister ke 7 MCP tools ke field-names interop ke liye wahi; descriptions hamare apne alfaaz). **UI bhi write-actions (add/pause/resume/remove/queue) isi `DownloadCommands` se karti hai, aur reads repositories se** [G-25] (pehle architecture me "UI ke ilawa har consumer" likha tha aur plan me "UI bhi jahan mumkin" — ek hi qaida ab dono me). **Gate: ye layer default OFF rahe gi jab tak user khud on na kare** (Mister ka automation-API gate).
- **Deliverables:** `:automation` module + command schema (JSON Schema, Mister ki tarah code se generated).
- **Done/verification:** Har command ka test; gate off ho to bahir ke saare raste band — verify.

### 7.2 Remote control (phone ko doosre device se chalana)
- **Status (spec 011, 2026-11-29): built in `:mcp`, not `:automation`** — the LAN server is `McpServer` (HTTPS, `/mcp`) + pairing UI (QR + key, single active client). MCP is a separate module per the 2026-11-26 owner decision; remote control and MCP converged on the one tool layer as designed.
- **Kya bane ga:** Mister ke remote ka Android ulta: **hamari app server hogi** — LAN par HTTPS page/API jahan se doosra phone/PC downloads dekh aur control kar sake. Pairing: **QR code ya 8-digit one-time code (10 minute valid, ek dafa istemal) + galat-code par lockout/rate-limit** (10⁸ ka space bhi online brute-force se tootta hai); har paired device ka apna token, foran revoke; self-signed certificate + SHA-256 fingerprint (doosre device ka browser warning dikhaye ga — pairing page par fingerprint match karne ka UX). **Bind: sirf private LAN addresses, aur sirf user ki "trusted network" ke andar** — cafe/public Wi-Fi/hotspot par private IP ka matlab "bharosay ka" nahi; un par server band ya khula warning [G-27]. **Platform:** server ke liye Wi-Fi lock/multicast lock; Android 17 (`targetSdk 37`) par `ACCESS_LOCAL_NETWORK` runtime permission **inbound LAN requests ke liye bhi** lazmi hai (nahi mili to inbound fail) — pehle se design me. Remote se sirf: add (URL; magnet/.torrent Phase 9 se pehle "support nahi" ka saaf error), list, pause/start, remove, queue start/stop, total speed + free disk. **Settings change nahi, file paths nazar nahi.**
- **Deliverables:** `:automation` ke andar remote server (Ktor CIO) + pairing UI.
- **Done/verification:** On-device: doosre phone se QR pair → download add → pause → remove; ghalat token reject; code dobara istemal reject; unpaired device ko list nazar na aye.

### 7.3 MCP server (Streamable HTTP)
- **Status (spec 011, 2026-11-29): built** — official Kotlin MCP SDK 0.16.0 + Ktor CIO, Streamable HTTP `/mcp`, 11 tools (7 baseline + 4 browser), LAN token enforced per call, relay (Cloudflare Worker + Durable Objects) + OAuth bridge, client guide in `mcp/src/main/assets/mcp-clients.md`. Spike done first (`logs/mcp-sdk-spike.md`).
- **Kya bane ga:** Official **Kotlin MCP SDK** (server artifact; SDK abhi pre-1.0 hai — version pin + quarterly review) + Ktor CIO, single endpoint (`/mcp`) par **Streamable HTTP** (SDK me `mcpStreamableHttp`). SSE/stdio nahi. Tools: 7 baseline — `list_downloads`, `add_download`, `pause_downloads`, `resume_downloads`, `remove_downloads`, `start_queue`, `stop_queue`; remove me files sirf explicit kehne par; running download pehle pause. Server **default OFF**, aur auto-off timer (jaise 30 min / screen-off par). **Service type [G-28]:** server dataSync **nahi** (wo data transfer nahi hai aur download ka 6h budget kha jata) — recommended: user-enabled hone par `specialUse` FGS (Play declaration + demo video) ya sirf "app khula ho tab" mode (FGS ke baghair) — Final decisions #5. **Spike pehle:** Kotlin SDK ka server module Android par (Ktor CIO) chalta hai ya nahi — 7.3 ke shuru me 1 din ka spike.
- **Deliverables:** MCP endpoint + pairing/token auth (remote wala model) + mDNS advertisement (Android 17 par `NsdManager` ke naye qawaid; picker flag) + **client-compatibility guide** [G-19].
- **Done/verification:** **Claude.ai/Claude Desktop ke "custom connectors" phone ke LAN server se connect NAHI ho sakte [G-19] (verified):** wo connector Anthropic ke cloud se connect hota hai, aap ke computer se nahi — private IP unreachable. Isliye verification clients: **Claude Code** (`--transport http`, local machine se), **Cursor**, **MCP Inspector**; Claude Desktop ke liye sirf local `claude_desktop_config.json` stdio entry ke zariye ek bridge (jese `mcp-remote`) — guide me likha ho. TLS: Node-based clients self-signed cert reject karte hain — do mode: (a) HTTPS + user-installed CA/`NODE_EXTRA_CA_CERTS` guide, (b) opt-in "LAN-only HTTP + token" (saaf warning ke sath). 7 ke 7 tools in clients se call karke dikhaye jayen; Origin/Host validation tests; server off par connection refuse.

### 7.4 Security hardening + privacy note
- **Kya bane ga:** Threat review: MCP/remote endpoint LAN par high-value target hai — per-device token, HTTPS (self-signed + fingerprint), private-address binding + trusted-network rule, rate limits (pairing lockout samet), audit log, Origin/Host validation (DNS-rebinding), `allowBackup=false` (token hashes/Room cloud backup me nahi), logs redaction. User ko saaf note: **jo kuch AI assistant parhe ga (file naam, addresses) wo us AI service ke paas jaye ga** — Mister yehi warning deta hai, hum bhi denge. Prompt-injection ka note: file ke naam/URL me chhupa text AI ko hukm de sakta hai — `remove_downloads` jese destructive tools par user-confirm ka option.
- **Deliverables:** Security checklist + in-app privacy note.
- **Done/verification:** Checklist ke har item ka test ya manual proof; koi settings-access path remote/MCP se na mile — penetration-style manual test.

---

## Phase 8 — Hardening, builds, release (v1)

### 8.1 Play Store distribution (primary route)
- **Kya bane ga:** **Ek hi build, Play Store primary.** Play ke liye tayyari [G-11, G-29]: `targetSdk 36` (Play ki maujooda shart; agla target bump aane par `ACCESS_LOCAL_NETWORK` wala kaam 7.2/7.3 ke mutabiq), FGS type declarations + demo videos (dataSync, aur agar server ke liye `specialUse`), **permissions audit** — koi `MANAGE_EXTERNAL_STORAGE` nahi, koi AccessibilityService nahi, koi executable-code download nahi (filter-list/extractor **data** hai, code nahi — extractors app ke sath ship hon, remote se download hone wala Kotlin/JS code nahi), `SCHEDULE_EXACT_ALARM` sirf optional + declaration, **Data safety form + privacy policy**, aur **copyright/IP policy**: listing/screenshots me "kisi bhi site se download" jese alfaaz nahi (Play unauthorized-download ko encourage karne wali listing ko bhi nahi chalne deta); DRM exclusion aur site-gate (5.6) ka record. Direct-APK/F-Droid optional channel.
- **Deliverables:** Play-ready release build + Play Console declarations ka pack (FGS declarations, Data safety, permission justifications, listing copy).
- **Done/verification:** Release APK build + install test; manifest/permissions ki audit report; Play policy checklist pass.

### 8.2 On-device verification suite (release gate)
- **Kya bane ga:** Release se pehle ki fixed checklist: **minSdk (29) / Android 12 / 13 / 14 / 15 / 16 (aur 17 jab device mile)** par — lamba download, kill/restart recovery (kill -9 + asli power-cycle), reboot recovery (execution ladder ke mutabiq), FGS budget behavior, **scheduled-window ka asal natija**, Wi-Fi↔mobile switch, battery-optimization/OEM-killer walay phone, SAF folder publish, **low-storage (preflight + mid-download disk-full)**, bari file (≥4 GiB) ka publish copy, HTTP/2-only host. **Rev 3 izafa:** (a) **chaos suite** (architecture §13.7) — har scenario me no-data-loss/bounded-recovery/hash-match; (b) **perf budgets** (§14.2) reference low-end device par Macrobenchmark; (c) **browser web-compat gate** (4.11); (d) Safe-Mode aur Doctor ka asli device test (DB corrupt kar ke); (e) low-end tier par 1 GB download + 20 tabs + background/foreground cycles.
- **Deliverables:** Checklist + har release par bhari hui report.
- **Done/verification:** Checklist mukammal pass; fail item = release block.

### 8.3 Beta + release pipeline

- **Kya bane ga:** Signed release builds, version catalog se MCP-SDK pin ka review (SDK tez badalta hai — quarterly upgrade budget), changelog, Play ke zariye update. **Release train (FINAL) [G-29]:** **Alpha** (internal track, Phase 3 ke baad): engine + UI + queues + self-heal core (2.12) + perf foundation (2.13) + history (3.10). **v1.0** (closed→production): **daily-usable browser** (4.1, 4.2, 4.3, 4.6, 4.7, 4.8-basic, 4.10, browser gate 4.11) + 3.11/3.12/3.13 + 6.2/6.3. **v1.1:** 4.4, 4.5, 4.8-baqi, 4.9, Phase 5 (HLS/DASH/extractors), 6.1/6.4, 3.14 power features. **v1.2:** Phase 7 (remote + MCP; sab se bari security-surface, is liye aakhir me). **v2:** Phase 9 torrent, archive/cloud extras, in-app AI. 0.5 ka 14-din clock Alpha ke saath hi chal chuka ho. Har release par quality gates (upar) lagoo.
- **Deliverables:** Pehli beta release (Play closed/open track); crash/ANR reporting (Play vitals ya chuna hua tool, 3.9) aur crash-free-sessions ka dashboard.
- **Done/verification:** Beta users se asal downloads ki kamyabi report; crash-free sessions ka record.

### 8.5 Final readiness checklist (har production release se pehle) [Rev 3]
- Quality gates (5) sab pass; chaos suite + perf budgets + browser gate (agar browser shamil) pass.
- Play: Data safety/privacy policy/permissions justification/FGS declarations/listing wording (8.1) mukammal; target SDK ki shart.
- Low-end reference device par signed release build ka asal run (debug build nahi).
- Rollback plan: staged rollout (Play), crash-free-sessions threshold tootne par rollout roko; Safe-Mode aur diagnostics export kaam kar rahe hon.
- Docs: "kaam nahi karta" known-issues list updated (browser compat, execution ladder ki hudood).
- **16 KB page size [G-32]:** koi bhi native lib (libtorrent JNI, SDK ke .so) 16 KB-aligned ho; APK Analyzer se check + 16 KB emulator par smoke test. Play ki shart: targetSdk 35+ updates ko 16 KB support lazmi.
- **Edge-to-edge + predictive back [G-33]:** targetSdk 35+ par edge-to-edge default hai; Compose screens (browser, dialogs) insets/back-gesture ke sath test.
- **Boot/restart [G-34]:** reboot ke baad queue ka haal (`BOOT_COMPLETED` receiver — sirf resume-notification/WorkManager, FGS start nahi) test.
- **Storage destination [G-35]:** SD card/removable aur user-chuni SAF folder ka rasta, aur kam space par saaf error; completed file kholna/share `FileProvider`/MediaStore URI se (raw path nahi).
- **Per-app language [G-36]:** `localeConfig` (Urdu/English/Arabic), RTL ke sath.
- **Monetization-ready hook [G-37]:** abhi koi billing nahi; bas feature flags (`Pro`-gated features ki list) code me alag rakhein taake baad me lagana aasan ho.

### 8.4 Decided against (record ke liye)

- **Rev 3 izafa:** Chrome-jese browser **extensions** (WebView support nahi karta); **GeckoView abhi nahi** (size/RAM — low-end goal; v3 option); apna **password manager nahi** (Android Autofill); **RAR extraction nahi** (license/size); Click'n'Load/localhost listener nahi; khamosh background clipboard monitor nahi; Google-account sync nahi.- **YouTube downloader / NewPipe Extractor / yt-dlp pack — nahi bane ga.** User ka faisla (2026-11-22): app me YouTube download ka feature hi nahi hoga. Is se GPL masla khatam, Play ka rasta saaf, aur app 100% apna code rehti hai. Ye darwaza dobara sirf user ke kehne par khule ga.

---

## Phase 9 — Torrent (v2, decision point ke sath)

### 9.1 Decision: engine ka intekhab (GATE)
- **Haqeeqat:** Mister librqbit (Rust) istemal karta hai; **us ka koi saaf Kotlin equivalent nahi**. Teen raste:
  1. **JNI / libtorrent wrapper** (jlibtorrent class) apne isolated `:feature-torrent` module me — crash risk alag process/module me band.
  2. Rust core via UniFFI/JNI — "sab Kotlin" wale usool se takrata hai.
  3. **Torrents v1 se defer** — v2 me JNI route.
- **Deliverables:** Likha hua faisla + agar JNI ho to size/stability ka spike report.
- **Done/verification:** Spike: ek torrent asal device par download ho (agar rasta 1/2 chuna jaye); faisla record ho.

### 9.2 Torrent implementation (faisle ke baad)
- **Kya bane ga:** Magnet/.torrent/URL intake; torrent ke andar files ka selection; torrents **usi list, queues aur scheduler** me; **speed limiter ka "shared bucket" nahi — arbiter [G-12]:** libtorrent ka apna native rate limiter hai, isliye global budget me se HTTP ki asal ginti ghata kar torrent ka rate-limit dynamically set hota hai (torrent ko minimum guaranteed hissa, warna peers drop); peers/trackers/pieces ki tafseel; seeding limits (seeding = lambi FGS zindagi → execution ladder aur dataSync/FGS-type ka naya sawal, Play declaration ke sath).
- **Deliverables:** `:feature-torrent` module + UI.
- **Done/verification:** On-device: magnet se download, file selection, pause/resume, global cap dono engines par asar kare.

---

## Baad ke phases (v2/v3 — abhi sirf direction)

- **Smart scheduling** — network/off-peak prediction ke sath scheduler (seekha hua Wi-Fi/off-peak pattern).
- **Predictive ETA** — segment velocity + host history se ETA ka range ("12–18 min") naive ETA ki jagah.
- **Natural-language search** — downloads par local FTS index ke upar ("pichle mahine ki 1 GB se bari videos").
- **Malicious-link warning** — on-device heuristics + opt-in cloud reputation; "antivirus" keh kar market nahi karenge.
- **Cloud sources/destinations** — Drive/WebDAV/SFTP se download, complete par auto-upload (poori category me ye gap hai).
- **Gallery downloads** — gallery-dl ka Android par koi equivalent nahi; alag scraper project ki surat me hi mumkin, abhi scope se bahir.

---

## Final decisions (Rev 3 — pehle "Open decisions")

| # | Faisla | Natija |
|---|---|---|
| 1 | Project name | **NeoDM** (2026-11-22) |
| 2 | Torrent | **v2 (Phase 9)**; JNI/libtorrent isolated module spike; license check gate pe |
| 3 | AI cost model | v1 me koi cloud AI nahi; in-app assistant v2 (on-device/rules pehle, cloud opt-in apni key se). MCP alag cheez hai (v1.2) |
| 4 | Monetization | **Baad me (v1.0 stable ke baad).** Abhi: free, koi ads/billing/analytics SDK nahi, **download path me ads kabhi nahi**. Baad me add karne par: Play Billing + Data safety/privacy update |
| 5 | MCP/remote FGS | **`specialUse` + auto-off timer**, ya "app khula ho tab" mode (Play declaration ke sath); dataSync nahi |
| 6 | Platform | **minSdk 29, targetSdk 36** (37 ki tayyari) |
| 7 | Play account | ⚠ **aap ka input** — personal (12 testers × 14 din) ya organization; default: personal + clock 0.5 se shuru |
| 8 | Release train | **Alpha → v1.0 → v1.1 → v1.2 → v2** (8.3) |
| 9 | Browser engine | **System WebView**, alag process; GeckoView v3 option |
| 10 | Self-heal / low-end | Pehle din se (1.6, 2.12, 2.13) |

**Band ho chuke faisle (dobara open nahi):** NewPipe/YouTube downloading — NAHI (2026-11-22). GPL posture — masla hi khatam, app 100% apna code, commercial azadi. yt-dlp nahi. Do-build majboori nahi. AccessibilityService/`MANAGE_EXTERNAL_STORAGE` nahi.

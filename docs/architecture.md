# NeoDM (Neo Download Manager) — Architecture

Ye document app ki technical architecture hai. Usool wohi jo WMA ke hain: **modular** — ek module = ek zimmedari, modules sirf defined interfaces se baat karte hain, har module alag test aur update ho sakta hai. Blueprint Mister Download Manager ki architecture hai (un ke Rust workspace me bhi dependencies andar ki taraf ishara karti hain aur engine UI ko nahi jaanta), lekin **har line hamari apni Kotlin hogi**.

Ek baat pehle saaf: **app me YouTube downloader nahi hai aur NewPipe Extractor istemal nahi ho raha** (user ka faisla, 2026-11-22). Extraction sirf hamara apna native kaam hai — is se app 100% apna code hai, koi GPL bojh nahi, aur Play Store ka rasta saaf hai.

Zabaan: headings/technical terms English, wazahat Roman Urdu + English mix.

> **Revision 3 — FINAL (2026-11-25).** Naye faisle: (1) browser **downloader ke andar Chrome-class in-app browser** hai (sirf link-capture shell nahi), alag Android process `:browser` me; (2) **self-healing** pehle din se architecture ka hissa (§13: supervisor, health, startup doctor, safe mode); (3) **low-end device performance** pehle din se (§14: device tiers, budgets, tuning); (4) naya module `:core-runtime`. Is revision ke hisse: §1 module map, §6, §7, §13, §14.

> **Revision 2 (2026-11-25) — audit ke baad.** Research se verify ho kar ye hisse badle: engine internals (HTTP/1.1 lazmi, durability ka tartib, ek hi source-of-truth, verify+publish ek pass), data model (naye states, playlist segments), execution model (ab "ladder" — UIDT/FGS/WorkManager ki asal hudood), storage (MediaStore ke daawe theek), tool/MCP/remote (Claude connectors LAN se connect nahi hote, trusted-network, Android 17 local-network permission), module naam `:ai-tools` → `:automation`. Tafseel aur ID: `review.md`.

---

## 1. Module map

```
:app
 ├── :feature-downloads   (list, details, add flows, queue/scheduler UI)
 ├── :feature-browser     (Chrome-class in-app browser; alag process `:browser`; sniffer + grabber)
 ├── :feature-extractor   (HLS/DASH parsing, stream resolution, site-wise extractors)
 ├── :feature-torrent     (isolated; Phase 9 ke faisle ke baad active)
 ├── :automation            (tool layer / automation API)
 ├── :mcp                   (MCP server: LAN HTTPS + relay, pairing, permissions, audit)
 └── :core-engine
      ├── :core-data      (Room, DataStore)
      ├── :core-network   (OkHttp, probe, limiter interceptors)
      └── :core-runtime   (DeviceProfile, HealthBus, Supervisor, Doctor, FaultInjector — §13/§14)
```

Dependency ka usool: **teer hamesha neeche ki taraf** — features core ko istemal karte hain, core features ko kabhi nahi. Do feature modules aapas me directly baat nahi karte; zaroorat ho to `app` ya `automation` ke zariye.

### 1.1 `:core-engine` — download ka dimagh
- **Zimmedari:** Probe ke baad se publish tak ka poora download lifecycle: planner, workers, state machine, retry, limiter ka istemal, verify, crash recovery. Engine **UI ko nahi jaanta** — wo sirf events emit karta hai (progress, segment snapshot, done, failed), bilkul Mister ke engine ki tarah jo app ko sirf apne events se milta hai.
- **Public interface:** `DownloadEngine` — `enqueue(request)`, `pause(id)`, `resume(id)`, `cancel(id)`, `observe(id): Flow<DownloadEvent>`, `observeAll(): Flow<List<DownloadSummary>>`. **Bahar se inject hone wale contracts:** `LinkRefresher` (expired URL ka user-assisted refresh; browser/extractor implement karte hain), `ExecutionHost` (UIDT/FGS/WorkManager ka parda — engine ko pata nahi wo kis seerhi par chal raha hai), `Transport` (HTTP-Range / FTP / Playlist / (baad me) Torrent — planner/workers transport se azad). Ye sab Phase 1 me interface ki surat me tay hon taake torrent aur FTP baad me engine ko na torein [G-13].
- **Ye kabhi nahi kare ga:** koi Android UI class import nahi; koi Compose/View import nahi; screen ya notification khud nahi banaye ga; extractor ya browser ko directly call nahi kare ga (expired link ki re-resolution ek callback/interface se hogi jo bahir se inject ho gi).

### 1.1b `:core-runtime` — self-heal aur device-tuning ki buniyad [NEW]
- **Zimmedari:** (a) `DeviceProfile` (LOW/MID/HIGH tier + live signals: memory pressure, thermal, battery saver); (b) `ModuleDescriptor` registry; (c) `HealthBus` (har module ki OK/DEGRADED/FAILED halat); (d) `Supervisor` (restart + backoff + circuit breaker); (e) startup `Doctor` (reconcile/repair); (f) crash-loop guard + Safe Mode; (g) `HealLog`; (h) `FaultInjector` (sirf debug/test builds). Detail §13, §14.
- **Public interface:** `DeviceProfile.current: StateFlow<Profile>`, `ModuleRegistry.register(descriptor)`, `HealthBus.report(...)/observe()`, `Supervisor`, `Doctor.run()`.
- **Ye kabhi nahi kare ga:** download ke business decisions (engine ka kaam); UI; network. Ye sirf "dekhna, rokna, dobara chalana, naapna" hai. Dependency: sab modules isay istemal kar sakte hain, ye kisi feature par depend nahi karta.

### 1.2 `:core-data` — asal such (source of truth)
- **Zimmedari:** Room database (downloads, segments, categories, queues, host history, hash index), DataStore settings. **App ki saari halat yahin rehti hai** — process mare, phone restart ho, halat yahin se wapas uthti hai.
- **Public interface:** Repositories (`DownloadRepository`, `SettingsRepository`, waghera) jo Flow aur suspend functions dete hain.
- **Ye kabhi nahi kare ga:** network call nahi; file I/O (asli bytes) nahi; business decisions nahi (kab retry ho — ye engine ka kaam hai, data sirf halat rakhta hai).

### 1.3 `:core-network` — connections ki teh
- **Zimmedari:** Ek shared OkHttp instance (connection pool, dispatcher), probe implementation, cookies/headers ka injection, speed limiter ke token-bucket interceptors, per-host connection discipline.
- **Public interface:** `ProbeClient` (URL → `ProbeResult`), `DownloadHttpClient` (range-capable calls engine ke liye). **Do alag OkHttp clients:** download client `protocols=[HTTP_1_1]` (HTTP/2 par saari requests ek TCP connection par multiplex ho kar multi-connection ka faida khatam kar deti hain [G-02]) aur bara `Dispatcher`/`ConnectionPool`; doosra aam client (probe/health/preview).
- **Ye kabhi nahi kare ga:** database nahi likhe ga; retry policy nahi banaye ga (engine ka kaam); UI ko kuch nahi dikhaye ga.

### 1.4 `:feature-downloads` — downloads ki screens
- **Zimmedari:** Download list (All/Unfinished/Finished/Queues branches), categories, detail screen, add-download flows (paste, share intent, VIEW chooser), queue/scheduler ki UI, settings screens.
- **Public interface:** Sirf navigation destinations (Compose screens) — doosre modules is ke andar nahi ghuste.
- **Ye kabhi nahi kare ga:** khud download nahi chalaye ga (engine ko command de ga); khud database nahi khole ga (repository se); network call nahi.

### 1.5 `:feature-browser` — Chrome-class in-app browser (alag process)
- **Zimmedari:** Mukammal in-app browser (tabs/groups/omnibox/web-platform/data/page tools — §7) + download capture surface (DownloadListener, sniffer, grabber, link refresh). Process `:browser`; engine se sirf IPC.
- **Public interface:** `BrowserEngine` (`openTab`, `loadUrl`, `setDownloadListener`, `cookiesFor`, `sniffedMedia`, `suspendTab`…) aur engine-side `BrowserBridge` (add-with-cookies, `LinkRefresher` implementor).
- **Ye kabhi nahi kare ga:** engine/data ke internals nahi chhoo'e ga; apna password manager nahi; engine ko blocking IPC se nahi roke ga; WebView class interface ke bahir leak nahi hogi.

### 1.6 `:feature-extractor` — streams nikaalna (sirf apna code)
- **Zimmedari:** Ek page/manifest se downloadable streams nikaalna: HLS (m3u8) aur DASH (MPD) parsing, sniffer ke results ki resolution, aur site-wise extractors (har site ka apna chhota extractor). **Is module me sirf hamari likhi hui Kotlin hai** — koi third-party extractor library nahi.
- **Public interface:** `Extractor` — `supports(url)`, `extract(url, context): ExtractResult` (title, streams ki list — progressive/video-only/audio-only alag, manifest URLs, metadata).
- **Ye kabhi nahi kare ga:** khud download nahi kare ga (sirf URLs/metadata de ga — download hamesha engine ka kaam, bilkul Mister ke model par jahan tool sirf URL nikaalta hai); database nahi likhe ga; kisi site ke liye engine ke andar special-case nahi ghusaye ga.
- **Boundary ki wajah:** site badle → sirf ye module update. Yahi is module ke alag hone ki poori wajah hai.

### 1.7 `:feature-torrent` — isolated torrent engine
- **Zimmedari:** (Phase 9 ke faisle ke baad) magnet/.torrent intake, torrent ke andar file selection, peers/pieces ki halat. Mister librqbit (Rust) istemal karta hai — **us ka saaf Kotlin equivalent nahi hai**, is liye ye module ek decision gate ke peeche hai: JNI/libtorrent wrapper (crash risk is module ke andar band, mumkin ho to alag process) ya defer.
- **Public interface:** `TorrentEngine` — HTTP downloads ke sath **ek hi list/queue/limiter** me shamil hone ke liye wohi event model jo core-engine ka hai.
- **Ye kabhi nahi kare ga:** core-engine ke andar nahi ghuse ga; global speed bucket ko bypass nahi kare ga.

### 1.8 `:automation` — tool layer (automation API)
- **Zimmedari:** App ke actions ki ek saaf command layer (automation API). Mister me bhi remote, CLI aur MCP **ek hi automation API** par converge hote hain — hum bhi wese hi karenge: teen suratein, ek bunyad. Remote-control server aur MCP server **`:mcp` me rehte hain** (§1.8b, §9), isi API par.
- **Public interface:** `DownloadCommands` (list/add/pause/resume/remove/startQueue/stopQueue) — **UI bhi write-actions inhi se karti hai, reads repositories se; remote/MCP bhi yahi** [G-25] (ek hi qaida, pehle plan aur architecture me ulta likha tha).
- **Ye kabhi nahi kare ga:** engine ko bypass karke seedha database nahi chhede ga; settings change karne ka koi command nahi de ga (Mister ki capability scoping); server default ON nahi hoga — kabhi nahi.

### 1.8b `:mcp` — MCP server (Streamable HTTP)
- **Zimmedari:** LAN HTTPS server (`/mcp`, Streamable HTTP) + relay client (Cloudflare Worker + Durable Objects, phone outbound WSS) + pairing (QR + key, single active client) + permissions (3 categories, default OFF) + audit log (500-row ring, no args). 11 tools: 7 baseline download/queue tools + 4 browser tools.
- **Ye kabhi nahi kare ga:** settings change nahi — MCP se Settings tak koi rasaai nahi; LAN endpoint bhi pairing token enforce karta hai (relay wali key, har call par check, 401 warna).
- **Depends on:** `:automation` (commands), `:core-data` (Room), `:core-engine`, `:core-runtime` (CredentialStore), `:feature-browser` (BrowserEngine — one-way; browser kabhi `:mcp` par depend nahi karta).

### 1.9 `:app` — sirf jorna (glue)
- **Zimmedari:** Hilt DI wiring, navigation, foreground service / UIDT job ki declarations, notifications ki peshkash, execution layer ki hosting.
- **Ye kabhi nahi kare ga:** business logic nahi rakhe ga — logic modules me rehti hai, `app` sirf jorta hai.

---

## 2. Engine internals

Mister ke engine ka verified khaka (un ke ARCHITECTURE.md se): `probe → planner → workers` (har worker ek HTTP/1.1 connection), sparse `.part` file, segment table ki atomic saves (Mister file par karta hai; **hum Room transaction par — neeche §2.4**), per-host learned limits, shared token-bucket limiter, events bahir ki taraf. Hum bilkul yehi design Kotlin me likhenge:

```
Probe ──► size? range support? ETag/Last-Modified? file name?
   │
Planner (pure Kotlin, koi Android nahi) ──► segment table
   │
Workers × N (OkHttp, shared pool) ──► har worker apne offset par
   │                                   sparse .part file me likhta hai
   ├─ connection free hui ──► sab se bara remaining segment aadha
   ├─ segment table ──► atomic save (temp + rename)
   └─ events ──► Flow se UI/notifications ki taraf
   │
Complete ──► size check ──► [verify + publish EK pass: .part parhte hue SHA-256 banta hai
                              aur IS_PENDING=1 MediaStore entry me likha jata hai;
                              match par IS_PENDING=0, warna entry delete + FAILED]
```

### 2.1 Probe
`GET` + `Range: bytes=0-0` (+ `Accept-Encoding: identity`) se: total size (`Content-Range`), range support, validators (**strong** ETag / Last-Modified; weak ETag `If-Range` me nahi chalta), `Content-Disposition` naam (RFC 5987 decode + **sanitization**: `../`, absolute path, control chars, length, collision), MIME; HEAD sirf fallback (kai servers 405 dete hain). Red flags: `text/html` jab file mutawaqqa, cross-host redirect par credentials, unknown/chunked length, ≥4 GiB. Range support na ho to engine single-stream mode me (restart-on-change ke sath) — ye halat error nahi, ek mode hai [G-20].

### 2.2 Planner (dynamic segmentation)
- Planner **pure logic** hai — koi Android, koi network nahi; is liye random-simulation tests se verify ho sakta hai (Mister bhi apne planner ko ese hi test karta hai).
- Usool: file segments me banti hai; **jab koi connection free hoti hai, sab se bare remaining segment ko aadha kar diya jata hai** aur naya worker wahan lag jata hai. Slow worker ka segment bhi re-split ho sakta hai.
- Connections per file [G-01]: **default 8, normal maximum 32, advanced toggle ke baad 128** (Mister ke settings ke mutabiq). Asal tadad per-host learned limit (§2.5) aur adaptive policy (Phase 6) se ghut sakti hai.

### 2.3 Workers aur `.part` file
- Har worker ek **HTTP/1.1** connection par ek segment download karke `RandomAccessFile`/`FileChannel` se **apne offset par** likhta hai. `.part` file shuru me hi banti hai aur space **reserve** hoti hai (`StorageManager.allocateBytes`/`posix_fallocate`) — sirf sparse (`setLength`) space reserve nahi karti, disk-full beech me maar sakti hai [G-08]. Download shuru hone se pehle free-space preflight: `size + publish ka hissa (~size) + (HLS remux par ~size aur)`.
- `.part` file **app-private storage** me rehti hai — wahan direct `File` access milta hai aur random-access writing tez tareen hai. Shared storage (`Download/`) me seedha random-access likhna **mumkin hai** (MediaStore `openFileDescriptor("rw")` seekable FD deta hai; Android 12+ par kuch devices par FUSE passthrough overhead kam karta hai) lekin FUSE ki wajah se random writes sust ho sakti hain aur har device par passthrough nahi — is liye default nahi; Phase 1.3 ka benchmark data se faisla kare ga [G-07]. Is liye publish aakhir me hota hai, aur wo ek **copy** hai (move nahi) — ~2× temporary space aur copy ka waqt; §5 dekhen.

### 2.4 State saves aur crash recovery [G-03]
- **Ek hi source of truth: Room.** Pehle yahan "segment table ki temp-file+rename atomic save" aur §3 me Room `segments` dono the — do jagah sach = bug. Room/SQLite WAL transaction khud atomic hai (aadhi halat nahi milti), isliye sidecar file nahi. (Mister file par atomic save karta hai kyun ke wahan DB nahi — hum ne DB chuna to wahi theek.)
- **Durability ka lazmi tartib:** bytes `.part` me likho → checkpoint se pehle `FileChannel.force(false)` → phir Room transaction me `downloadedBytes` commit. Ulta karne par power-loss/kernel-crash ke baad DB bataye ga ke itna aa chuka jab ke wo bytes disk par nahi pohnche — chupi hui corruption.
- Save triggers: har segment completion par + throttled periodic flush (har 1–2 s ya chand MB) **ek batch transaction** me. **Har buffer par database nahi** (performance + flash wear). Live progress memory me, DB me checkpoint waqfe se.
- **Recovery flow:** app start → DB se RUNNING/PAUSED parho → `.part` ka size/durable offset aur validators (ETag) check → jahan durable offset tha wahin se resume.
- **Reliability ka wada, sahi alfaaz me:** process-kill/force-stop/swipe-away par **koi byte dobara download nahi**; power-loss/reboot par zyada se zyada **ek checkpoint interval × active segments** ka kaam dobara hota hai (bound naapa jata hai, harness me). "Har halat me bilkul zero" ka daawa nahi.

### 2.5 Per-host learned limits
Engine seekhta hai ke kis host par kitni connections chalti hain: **"nayi connection par 403/429/RST jab purani chal rahi ho"** to us host ka limit kam; lagatar kamyabi par ahista barhao. (Sirf "403" ko limit-evidence na samjho — pehli request par ya chalte chalte sab par 403 auth/expiry hai, §2.7.) Limit host history table (`core-data`) me persist hota hai.

### 2.6 Speed limiter (token bucket)
- Mister model: **shared token buckets** — ek per-download bucket, ek global bucket. Global cap saare downloads par mila kar lagta hai. Throttle response `Source` ko `ForwardingSource` se wrap kar ke hota hai (interceptor body ko khud throttle nahi karta).
- Torrent (jab aye) **bucket share nahi karta [G-12]** — libtorrent ka apna native limiter hai. Ek **arbiter** global budget me se HTTP ki asal ginti ghata kar torrent ka rate-limit dynamically set kare ga; torrent ko ek minimum guaranteed hissa milega (boht kam limit par peers drop ho kar torrent stall ho jata hai — Mister ki documented warning).
- **"Full speed when away" (adaptation):** desktop par ye mouse/keyboard ki 1 minute khamoshi se trigger hota hai. Android par input-inactivity ka signal nahi milta — hamara proxy signal hai **screen-off / app se X minute koi interaction nahi**. Cap sirf "present" halat me lage ga. Ye parity nahi, adaptation hai — UI me bhi ese hi likha hoga.

### 2.7 Retry policy
Retryable: timeout, 5xx, 429 (`Retry-After` ki izzat ke sath). Fatal: 404. Backoff exponential + jitter. Queue me failed item aakhir me ja kar dobara try hota hai (Mister: 30 s baad). **403 ka faisla saboot se [G-09]:** nayi connection par 403/429/RST jab purani chal rahi ho → host connection-limit (§2.5, error nahi); pehli request par ya sab connections par 403 → auth/expired link → **`LinkRefresher`** (user-assisted: notification "link expire — tap karein", browser referrer page par; fresh URL ko naam+size+ETag se match; khamosh background WebView nahi). Refresh bhi na ho to tab FAILED [G-10].

---

## 3. Data model (Room)

```
downloads
  id, url, referrer, cookieRef (Keystore+Tink-backed secret ka reference — plain text nahi),
  userAgent, fileName (sanitized), mimeType, totalBytes (nullable — unknown length), etag (strong?), lastModified,
  transferKind (RANGE / STREAM / PLAYLIST / TORRENT), transport (HTTP / FTP / ...),
  status (QUEUED / PROBING / RUNNING / PAUSED / WAITING_NETWORK / WAITING_LIMIT / REFRESHING_LINK /
          ERROR / RETRY_WAIT / VERIFYING / PUBLISHING / COMPLETED / FAILED / CANCELLED),
  priority, categoryId, queueId, destination (MediaStore collection / SAF tree ref),
  partPath, publishedUri, publishState (NONE / PENDING_ENTRY / DONE) — publish recovery ke liye,
  expectedHash, actualHash, errorReason, retryCount, nextRetryAt,
  sourceType (DIRECT / BROWSER / EXTRACTOR / TORRENT / REMOTE / MCP),
  createdAt, updatedAt

segments            (transferKind = RANGE)
  downloadId, segmentIndex, startByte, endByte, downloadedBytes (sirf fsync ke BAAD commit), state

playlist_segments   (transferKind = PLAYLIST — HLS/DASH; byte-range wale segments table me fit nahi) [G-17]
  downloadId, index, url, byteRange?, keyRef?, initSegmentRef?, tempFile, state, durationMs

categories
  id, name, extensions (list), targetCollection/folder, isBuiltIn

queues
  id, name, isBuiltIn (MAIN / SYNC), maxConcurrent (default 4), schedule fields, dataCap fields

host_history      (2.6 aur Phase 6.1 dono isi ko istemal karte hain — ek hi table)
  host, learnedConnectionLimit, avgThroughput, lastOutcome, updatedAt

hash_index
  sha256, downloadId, sizeBytes, partialHash (pehle/aakhri chunk ka) — duplicate warning ke liye
  (sirf hamari app ke downloads; device ki pehle se mojood files ka nahi)

paired_devices
  id, displayName, tokenHash, createdAt, lastSeenAt — remote/MCP pairing ke liye

site_rules        (per-site: auto-capture / folder / UA / max connections / referer)
  host, captureMode (ASK/AUTO/NEVER), folderRef, uaProfile, maxConnections, extraHeadersRef

heal_log          (ring buffer; §13.6)
  ts, module, event, action, outcome (redacted)

journal_snapshot  (active downloads ka chhota JSON snapshot — DB-corruption se rebuild ke liye; file ya table, §13.3)
```

**Browser ka apna database** (`browser.db`, **sirf `:browser` process** use karta hai — do processes ek Room DB par na lagayen): tabs (state/group/pinned), bookmarks (folders), history (indexed, paged), reading_list, permissions_per_site, site_settings, search_engines. Engine ko jo chahiye (cookies/URL) wo IPC se jata hai, DB share nahi hota.

- **Schema export commit + migration tests** (Room `exportSchema`), `allowBackup=false` / backup rules: DB me URL/referrer/token-hash hain, cloud backup me nahi jayen ge.
- **Queue koi in-memory list nahi** — ek database query hai: `status = QUEUED ORDER BY priority DESC, createdAt ASC`, dispatcher concurrency cap tak RUNNING promote karta hai. Process mare to kuch nahi khota.
- WorkManager ke apne `Data` (10 KB cap) me download record **kabhi nahi** rakha jaye ga — sirf IDs jayengi.

---

## 4. Android execution model — "execution ladder" [G-04, G-05]

Teen auzaar hain, lekin **kaun kab chal sakta hai ye platform tay karta hai** (sab verified, developer.android.com):

| Zaroorat | Auzaar | Asal hudood |
|---|---|---|
| User ne abhi download start kiya / app khula | **UIDT job** (API 34+) — **ek job poore engine ke liye**, per-file nahi | Sirf tab schedule hota hai jab app user-visible ho (ya user ka action); `RUN_USER_INITIATED_JOBS`; notification lazmi; `setEstimatedNetworkBytes` probe ke baad; standard job quotas se mustasna; user Task Manager se Stop dabaye to process foran mar jata hai, `onStopJob` nahi chalta (→ crash-safe design hi bachao hai); JobScheduler ki total job-limit ki wajah se per-file jobs crash ka rasta |
| API 29–33, ya jahan UIDT fit na ho | **dataSync FGS** | Android 14: type declaration + permission. **Android 15: dataSync kul 6h/24h** — `onTimeout` par state checkpoint karke saaf band hona; app foreground par aane se timer reset. **Android 12+: background se FGS start nahi ho sakta** jab tak exemption na ho (activity/notification/widget par user action, exact alarm, battery-optimization off wagaira) |
| Scheduler triggers, retry sweeps, reboot ke baad re-schedule | **WorkManager/JobScheduler** | Sirf trigger + chhote chunks; aam job ~10 min; periodic ka minimum 15 min; Doze/buckets me deferrable; **Android 16: FGS ke sath ya top-state se shuru hone wale jobs bhi runtime quota ke tabe**; standby bucket se quota |
| Precise scheduled start (optional) | `SCHEDULE_EXACT_ALARM` | User settings me special access deta hai; alarm fire hone par FGS start exempt hai; Play me `USE_EXACT_ALARM` sirf alarm/calendar apps ke liye hai |

**Ladder:** (1) user-visible → UIDT/FGS; (2) background bina user action → WorkManager chunks ya "tap to resume" notification (tap = exemption → seerhi 1); (3) user ki ijazat se exact alarm. Is ka natija: **"raat bhar bina user ke bari download" aur "reboot ke baad khud chal pare ga" ke wade hata diye gaye** jab tak Phase 2.0 spike asal device par unhe saabit na kare.

- **BOOT_COMPLETED se dataSync FGS start nahi ho sakta (Android 15)** — reboot ke baad: WorkManager re-schedule → halat DB se → "resume?" notification (ya background chunks). "Queue restart ke baad mehfooz hai aur resume ho jaye gi" ka wada, "khud chal pare ga" ka nahi.
- Notifications: ek combined progress notification + per-download notifications (pause/cancel actions). `POST_NOTIFICATIONS` pehle download par; deny ho to downloads phir bhi chalte hain.
- Network-aware: `ConnectivityManager` callbacks → WAITING_NETWORK / auto-resume; Wi-Fi-only/metered rules (Phase 2.11).

## 5. Storage model

```
Download chalu:   preflight (free space) → app-private storage me <name>.part (space reserved, random-access)
Complete:         size check
Publish+verify:   EK pass — .part parhte hue SHA-256 banta hai aur MediaStore entry me likha jata hai
                  IS_PENDING=1 → write(+hash) → hash ok → IS_PENDING=0   |  hash bad → entry delete + FAILED
                  .part tab tak rahe jab tak publish verified na ho; crash ke baad orphan IS_PENDING ki safai
Custom folder:    user SAF se folder chune to wahan publish (sequential copy, ek dafa)
```

- Public `Download/` me file **bina storage permission** ke MediaStore se **API 29 (Android 10)+** par daali ja sakti hai (pehle yahan "Android 11+" ghalat likha tha) — `MANAGE_EXTERNAL_STORAGE` bilkul nahi. `MediaStore.Downloads` ke `RELATIVE_PATH` `Download/` ke andar hi hote hain (sub-folders ok); Music/Video category ko apni collection (`Music/`, `Movies/`) me bhejna ho to wahi collection istemal ho.
- **Publish ek copy hai [G-07]:** bari file par ~2× temporary space aur copy ka waqt; HLS/DASH remux par ek aur pass (~3×). Is liye preflight + progress UI ("publishing…" state) lazmi hain, aur PUBLISHING state crash-recoverable.
- SAF publish sust hai (provider IPC) — sirf aakhri sequential copy ke liye, segmented writing ke liye kabhi nahi.
- "Hide downloads" in-progress files ke liye trivial hai — `.part` app-private me doosri apps ko nazar nahi aati.
- Naam ka collision/sanitization (§2.1) publish se pehle; MediaStore khud `(1)` laga sakta hai — final naam DB me wapas likha jaye.

---

## 6. Performance rules (har module par lazim)

1. **Byte hot path me koi layer nahi.** Interfaces module ki sarhad par hain; engine ke andar network-se-aya byte seedha disk par — beech me koi copy, koi abstraction chain nahi. (Throttle ka `ForwardingSource` hot path me hai — allocation-free rakhna.)
2. **Database writes throttled.** Progress/segment checkpoints waqfe se; har chunk par write = design bug mana jaye ga.
3. **UI updates throttled + conflated.** Engine `StateFlow` emit kare ga; UI ek second me chand updates se zyada nahi le gi. UI kabhi engine ko block nahi kare gi.
4. **Shared connection pool.** Ek OkHttp pool saare workers ke liye — TLS connections reuse, har segment ke liye naya handshake nahi.
5. **Bounded concurrency.** Files ki concurrency (queue cap, default 4) aur per-file connections (default **8**) alag alag capped — dono ka product (default 32 simultaneous) hi asal load hai; HTTP/1.1 me ye asli TCP connections hain, isliye OkHttp `Dispatcher`/`ConnectionPool` isi hisab se.
6. **Modules compile-time boundaries hain, runtime bojh nahi.** Do Android processes: **main** (UI + engine + data) aur **`:browser`** (WebView/tabs) — browser ka bhari memory/crash engine ko nahi gira sakta (§7, §13). Modularity se hot path par runtime tax nahi (rule #1). **Baqi performance ke qawaid aur low-end budgets §14 me.**

---

## 7. Browser module design — Chrome-class in-app browser

**Maqsad:** downloader ke andar ek **mukammal, rozmarra istemal ke qabil browser** (Chrome/Brave/Firefox-style), jo web ko normal tarah browse kare **aur** downloads ke sath gehra jura ho. Engine system **WebView (Chromium)** hai — is liye web-compat us device ke Chrome-WebView version ke barabar; extensions, Google account sync, Chrome ka translate/Lens **nahi** (honest hudood, features.md me bhi).

### 7.1 Structure aur process
- WebView **`BrowserEngine` interface ke peeche** hai (`openTab`, `loadUrl`, `setDownloadListener`, `cookiesFor(url)`, `sniffedMedia`, `suspendTab`, ...) — kal ko GeckoView (extensions/uBlock support, lekin size/RAM bhari — low-end goal se takrata hai; v3 option, size/RAM figures verify nahi) lagana ho to sirf is module ke andar badle.
- **Alag process `:browser`** (`android:process=":browser"`, `WebView.setDataDirectorySuffix`): (1) browser ki memory/OOM/crash se downloads zinda rehte hain; (2) low-end par main process halka; (3) browser band hone par uski RAM wapas. Qeemat: IPC. Raasta: bound service (AIDL) — browser→engine ke commands (add download with cookies/referrer/UA), engine→browser ke events (download progress badge). Cookies engine ko **string ki surat me IPC se** jate hain (engine WebView ka data dir nahi chhoota). Browser process sirf tab khulta hai jab user browser kholta hai (lazy).
- **Tab model:** har tab = {id, url, title, favicon, snapshot (chhoti bitmap), scroll/form state, profile (normal/incognito), group, pinned}. Tabs ki list Room/file me persist (process death ke baad restore). **Live WebView ki hadd DeviceProfile se** (LOW: 2, MID: 4, HIGH: 8); baqi tabs **suspended** (WebView destroy, snapshot + state saved, tap par restore).

### 7.2 Chrome-class feature set (tafseel features.md "Advanced Browser" me)
- **Navigation/omnibox:** unified URL+search bar, suggestions (history/bookmarks/opt-in search-engine suggest), search-engine choice, paste&go, back/forward long-press history, pull-to-refresh, swipe gestures, tab switcher grid + groups + pinned + recently closed, desktop mode, per-site zoom.
- **Web-platform completeness (ye na ho to browser "toota hua" lagta hai):** `onShowFileChooser` (uploads), `onPermissionRequest` + geolocation prompts (per-site permission manager), `window.open`/`target=_blank`/multi-window → new tab, popup blocker, JS dialogs, HTTP-auth dialog, fullscreen video (`onShowCustomView`) + Picture-in-Picture, `beforeunload`, cert-error interstitial, `intent://`/custom-scheme/app-links par confirmation ke sath external app, printing/save-as-PDF, Safe Browsing (WebView ka flag), HTTPS-only mode (fallback ke sath), third-party-cookie control, Do-Not-Track/GPC, per-site JS toggle.
- **Data:** bookmarks (folders, import/export HTML), history (search, range-clear), speed-dial/new-tab page, reading list (offline MHTML), downloads-from-here panel; passwords/autofill **Android Autofill framework** se (apna password manager nahi — security-surface kam).
- **Page tools:** find-in-page, **reader mode** (Readability-type extraction, license check — Apache-2.0 hone ka ihtimal, verify), save page (MHTML/PDF), share, page info (security/cert), view-source, UA switcher, text-size, data-saver/lite mode (images block).
- **Privacy:** incognito = `androidx.webkit` multi-profile (feature check; na ho to disable, khamosh pseudo-incognito nahi), tracker/ad blocker (4.5), clear-data tools.

### 7.3 Download integration (browser ki wajah-e-wujood)
- **`DownloadListener` handoff:** URL, user-agent, content-disposition, MIME, length — **cookies nahi miltay**, sahi profile ke `CookieManager` se nikaal kar bheje jate hain; referrer browser track karta hai. `blob:`/`data:` aur POST-form downloads ka alag/"support nahi" rasta (plan 4.2).
- **Long-press menu:** link/image/video par "NeoDM se download", "naye tab me", "copy link"; **page grabber:** is page ke saare links/images/media ki list se select karke batch add (plan 4.10).
- **Sniffer ki hudood (verified, saaf):** `shouldInterceptRequest` POST nahi dekhta, redirect ke baad ke targets nahi deta, response bodies nahi miltay, **`blob:`/MSE players invisible**. Sniffer best-effort convenience hai (badge + list); guarantee nahi.
- **Per-site rules:** "is site ke downloads khud pakro / hamesha poocho / kabhi nahi" aur site-wise folder/UA/connections.
- Browser se pakra gaya link hamesha add-flow se guzre ga — khamoshi se download shuru nahi.

### 7.4 Browser ki self-heal aur performance (§13, §14)
- `onRenderProcessGone` → tab reload/restore, loop-guard (3 baar se zyada crash par tab "sad page" + option), browser-process mare to tabs persisted state se restore.
- Background tab suspension, `onTrimMemory` par live tabs ghatana, WebView pre-warm sirf browser khulne par, thumbnails chhote, history/bookmarks paged queries.

---

## 8. Extractor module design

- **Interface pehle, implementations baad me.** `Extractor` interface ke peeche: generic resolver (sniffer + manifest), HLS parser, DASH parser, aur site-wise extractors — sab **hamari apni Kotlin**.
- **Extractor-first usool:** kisi page ka media chahiye to pehle extractor se poocha jaye ga (structured result: streams, qualities, manifest URLs); sniffer sirf tab jab extractor ke paas jawab na ho. Wajah: sniffer best-effort hai, extractor ka result pakka aur testable hota hai.
- **HLS/DASH alag engine mode hai (`transferKind=PLAYLIST`):** playlist = chhote segments ki list (+ optional AES-128). Segments parallel download (segment-level resume, `playlist_segments` table), phir remux. Range-based planner yahan nahi. Parser ko `EXT-X-MAP`, `BYTERANGE`, key rotation, DASH SegmentTemplate/Timeline/CMAF, live playlists sambhalne hon; **DRM (Widevine/PlayReady/FairPlay) aur DRM-based SAMPLE-AES support nahi — saaf error** [G-17, G-26].
- **Video-only + audio-only streams / remux [G-18]:** `MediaExtractor` (MPEG-TS/MP4 parh leta hai; TS seekable nahi) → `MediaMuxer` (MP4: AAC, H.264, HEVC; MP3/Opus-in-TS MP4 me nahi). Fail par fallback original container (`.ts`) + saaf wajah. Desktop ffmpeg (~80 MB) app size ki wajah se nahi aye ga. Zarurat par apna chhota remuxer alag micro-phase.
- **Expiry:** extractor ke diye URLs expire ho sakte hain — engine ka `LinkRefresher` contract (§2.7) extractor ke liye bhi wahi hai jo browser ke liye; validators match hon to resume, warna restart.
- **Site-wise extractors:** har extractor apne contract tests ke sath; site badle to **sirf wo ek extractor** fix hota hai. Nayi site jorna = naya chhota extractor + tests, core me tabdeeli nahi. **Har nayi site se pehle site-gate [G-26]:** ToS/copyright jaiza, DRM nahi, Play listing wording se mutabiqat. Extractors app ke sath ship hote hain — remote se executable code (dex/JS) download karna Play policy ke khilaf hai; sirf data (config/filter lists) update ho sakta hai.
- **Jo nahi hoga:** YouTube extraction nahi hogi — na kisi library se, na apne code se. Ye feature by decision mojood hi nahi hai.

---

## 9. Tool layer + MCP server design

### 9.1 Tool layer (buniyad)
Har app action ek command: `list_downloads`, `add_download`, `pause_downloads`, `resume_downloads`, `remove_downloads`, `start_queue`, `stop_queue` — **yehi Mister ke 7 MCP tools hain, aur yehi hamara baseline set hai**. Fields Mister walay: add me URL (http/https/ftp/ftps), start-now ya queue, folder, file name, category, checksum, Referer, User-Agent, Cookie; list me filters (id, status, naam/address par substring, category/queue) + available disk space; remove me **files default par mehfooz** rehti hain, delete sirf explicit kehne par; running download remove se pehle pause.

Safety posture (Mister se hi li hui, bilkul wesi):
- Automation layer **default OFF** — user khud on kare ga; AI khud isay on nahi kar sakta.
- **Settings tak koi rasaai nahi** — na remote se, na MCP se.
- Magnet link add par seedha download nahi — torrent file-selection flow khule ga (jab torrent module active ho); **Phase 9 se pehle magnet/.torrent par saaf "support nahi" error**.
- Destructive tools (`remove_downloads`) par optional user-confirm; file ke naam/URL me chhupa text AI ko hukm de sakta hai (prompt injection) — AI jo parhe use data samjha jaye, hukm nahi.

### 9.2 MCP server (Android adaptation)
- **Status (spec 011, 2026-11-29): built.** MCP SDK 0.16.0 + Ktor CIO, `/mcp` Streamable HTTP, 11 tools (7 baseline + 4 browser), LAN HTTPS (self-signed + fingerprint) with the pairing token enforced on every call (same key as the relay, 401 otherwise), relay via own Cloudflare Worker + Durable Objects (phone outbound WSS), OAuth bridge for ChatGPT (DCR + CIMD, PKCE S256), permissions in 3 categories default OFF, audit log 500-row ring with no args. Relay hostname still open (FR-738) — `RELAY_BASE_URL` is null until the owner decides.
- Mister ka MCP **stdio** hai — desktop AI client usay subprocess ki tarah chalata hai. **Android par ye mumkin nahi**: koi bahir ka client APK ke andar process nahi chala sakta. Is liye hamara transport **Streamable HTTP** hai (purana HTTP+SSE deprecated hai).
- Stack: **official Kotlin MCP SDK (server; abhi pre-1.0) + Ktor CIO**, ek endpoint (`/mcp`), app ke andar host. SDK version version-catalog me pin (quarterly review). **Spike done** (spec 011, `logs/mcp-sdk-spike.md`).
- **Kaun connect kar sakta hai [G-19] (verified):** Claude.ai/Claude Desktop ke "custom connectors" Anthropic ke **cloud** se connect hote hain, aap ke computer/LAN se nahi — phone ka private-IP server unko nazar nahi aata. LAN se direct connect karne wale clients: **Claude Code** (`--transport http`), **Cursor**, **MCP Inspector**; Claude Desktop ke liye local config me stdio bridge (jese `mcp-remote`). TLS: Node-based clients self-signed cert reject karte hain → HTTPS+user-installed CA guide, ya opt-in "LAN-only HTTP + token" mode (saaf warning).
- **Zindagi [G-28]:** server dataSync par **nahi** (wo data-transfer nahi, aur downloads ka 6h budget kha jata) — recommended: user-enabled hone par `specialUse` FGS (Play declaration + demo) + auto-off timer, ya sirf "app khula ho tab" mode. Service band = server band. Wi-Fi lock/multicast lock lazmi; **Android 17 (`targetSdk 37`) par `ACCESS_LOCAL_NETWORK` runtime permission inbound LAN requests ke liye bhi chahiye** (nahi mili to inbound fail), mDNS ke liye `NsdManager` ka naya picker/flags.
- **Pairing/onboarding Mister ke remote wala model:** QR code jisme `https://<lan-ip>:<port>/mcp` + token; mDNS se LAN par advertisement; sirf private addresses par bind.
- **Security:** per-device token, HTTPS (self-signed certificate + SHA-256 fingerprint user ko dikhana), `Origin`/`Host` validation (DNS-rebinding se bachao), audit log.
- **Privacy note (in-app, saaf alfaaz me):** jo kuch AI assistant parhe ga (file naam, addresses, folders) wo us AI service ke paas jaye ga — Mister khud yehi warning deta hai, hum bhi denge.

### 9.3 In-app AI assistant
**Dropped by owner decision 2026-11-26** — no in-app AI assistant and no on-device local LLM ("Dfa kro ye ni chahiye"); MCP is the only AI route. The tool layer stays as designed; no second path is built.

---

## 10. Remote control design

Mister me phone desktop ko control karta hai; **hamari app khud phone par hai, is liye remote ulta hai: hamari app server hogi**, aur doosra device (phone/PC browser) usay LAN par control kare ga. Mister ke remote ka design taqreeban 1:1 copy hoga (design copy jaiz hai, code nahi):

- HTTPS server app ke andar, **default OFF**. Default port apna tay hoga (Mister ka 8463 wala daawa unverified hai — `review.md` §C) — faisla implementation par.
- Listen scope: sirf private LAN addresses aur sirf user ki **trusted network** ke andar [G-27] (cafe/public Wi-Fi/hotspot par private IP ≠ bharosa — wahan server band ya saaf warning); internet-facing kabhi nahi.
- **Pairing: QR code ya 8-digit one-time code — code 10 minute valid, sirf ek dafa istemal; galat-code par rate-limit/lockout** (10⁸ space online brute-force se bhi tootta hai). Har paired device ko apna token; devices ki list settings me, foran revoke.
- Certificate self-signed; SHA-256 fingerprint settings me dikhe ga (doosre device ka browser warning dikhaye ga — pairing page par fingerprint match ka UX).
- **Remote se jo ho sakta hai, bas wahi:** add (URL/magnet/.torrent + category + start/queue), list (All/Unfinished/Finished, progress/speed/size), pause/start, remove (file delete optional), queue start/stop; upar total speed + free disk space.
- **Jo nahi ho sakta:** settings change nahi, file paths/folders nazar nahi (list me paths hote hi nahi), koi window/screen nahi khulti.
- Remote se add hue downloads bhi categories, queues, scheduler aur speed limits ke tehat hi chalenge.

---

## 11. Testing strategy (per module)

| Module | Test ki qisam |
|---|---|
| `:core-engine` (planner) | Pure unit tests + **random simulation** (random file sizes/speeds/drops — segment table kabhi overlap/gap na kare) |
| `:core-engine` (lifecycle) | **Fault-injection harness** (JVM/Ktor local server, plan 0.4 ki scenario list): slow/drop/reset, 429/503, no-range, HEAD=405, **HTTP/2-only**, **gzip+Range**, chunked/unknown length, beech me file change, weak ETag, expired link, host-connection-limit (403/RST), truncated body, disk-full — har scenario me expected behavior + **final file ka hash source se match** |
| `:core-data` | Room migration tests + schema export; state-machine transition tests (naye states samet); kill/recovery instrumented tests; **durability-ordering test** (fsync ke baghair variant se farq dikhana) |
| `:core-network` | Mock server ke against probe/limiter tests; measured speed cap ke ±10% andar |
| `:feature-extractor` | Har extractor ke **contract tests** (recorded manifests/pages par); site-fix sirf is module ke tests se verify |
| `:feature-browser` | Browser interface ke contract tests; **web-compat checklist** (top sites, video fullscreen/PiP, file upload, login/OAuth, popups, permissions, intent:// links); incognito isolation; tab suspend/restore; renderer-crash recovery; **browser-process kill** par downloads zinda; low-end device par live-tab limit |
| `:automation` | Har command ka test; gate OFF par saare bahir ke raste band; pairing/token ke negative tests (ghalat token, code dobara istemal) |
| `:core-runtime` | Supervisor/breaker unit tests (restart storm nahi), Doctor reconcile tests (corrupt DB, gayab `.part`, orphan IS_PENDING), crash-loop → Safe Mode test, DeviceProfile tier mapping, **chaos suite** (FaultInjector, §13.7) |
| Performance | **Macrobenchmark + Baseline Profile** (cold start, list scroll jank, browser tab-switch), memory/CPU budgets (§14.2) low-end reference device par; budget toote to CI fail |
| Sab | **On-device release gate** (plan Phase 8.2): minSdk/Android 12/13/14/15/16 (17 jab device mile) par lamba download, kill -9 + asli power-cycle recovery, reboot recovery (execution ladder ke mutabiq), FGS budget behavior, scheduled-window ka asal natija, Wi-Fi↔mobile switch, low-storage/disk-full, ≥4 GiB publish |

Usool: **saboot pehle, dawa baad me** — koi feature "ho gaya" tab mana jaye ga jab us ka test/harness/device saboot mojood ho.

---

## 12. License safai

- App ka **saara code hamara apna** hai. Mister (GPLv3) se sirf architecture/features/logic ka **khayal** liya gaya hai — un ka code, text, tool-descriptions, icons, assets kuch copy nahi hoga (clean-room). **Amal [G-30]:** sirf Mister ki public docs/behaviour se kaam; kisi third-party "Mister ka Android port" (GPL-derived) ko na kholna, na dekhna; command field-names interop ke liye same ho sakte hain, descriptions hamare apne; Mister ke jin "facts" (defaults/ports) par design tika hai wo `review.md` me verified/unverified mark hain.
- NewPipe drop ho chuka hai — koi GPL-licensed component app me nahi. Jo third-party libraries ayengi (OkHttp, Room, Ktor, MCP SDK, Tink, Commons Net waghera) wo permissive licenses (Apache-2.0 waghera) wali hongi; har nayi dependency par license check dependency review ka hissa hai — khaas taur par torrent (Phase 9) aur **ad-block filter lists** (data ka license, plan 4.5).

---

## 13. Self-healing architecture (modular auto-heal) [NEW]

**Usool:** *detect → contain → recover → learn*. Har module apni halat bata'ta hai, ek supervisor galat module ko **akela** rokta aur dobara chalata hai, baqi app chalti rehti hai. Heal hamesha **bounded** (retry budgets, backoff, circuit breaker), **idempotent** (recovery do dafa chale to nuqsan nahi), **data-safe** (user ka data kabhi kam nahi), aur **visible** (HealLog me likha jata hai).

### 13.1 Module contract
Har module `:core-runtime` me ek `ModuleDescriptor` register karta hai: `id`, `dependsOn`, `health(): Health(OK|DEGRADED|FAILED, reason)`, `start()/stop()/restart()`, `safeModeEligible` (core=true; browser/automation/extractor/torrent=false), `recoveryPolicy` (max restarts, backoff, breaker thresholds).

### 13.2 Supervisor + circuit breaker
- Failure par restart: exponential backoff + jitter. **Breaker:** ek module 10 min me ≥3 baar fail → **OPEN** (module band, dependants DEGRADED, user ko saaf notice), cooldown ke baad HALF-OPEN me ek koshish; user "retry" bhi de sakta hai. Infinite restart loop mumkin nahi.
- Coroutines: har module ka `SupervisorJob` scope + `CoroutineExceptionHandler`; ek worker ka crash ek download ko affect kare (us ka heal-ladder), engine ko nahi.

### 13.3 Failure → recovery matrix
| Failure | Detection | Heal (seerhi-war) | Hadd |
|---|---|---|---|
| Download stall (bytes nahi aa rahe) | per-worker progress watchdog (N s) | connection recycle → connections ghatao → link refresh (`LinkRefresher`) → mirror try → FAILED + wajah | har seerhi ka budget; phir user |
| Worker/coroutine crash | exception handler | segment wapas planner me, naya worker; baar-baar ho to host limit kam | per-segment retry budget |
| Network jaye/badle | `ConnectivityManager` callback | WAITING_NETWORK, wapas aane par resume (backoff) | — |
| Disk full / low | preflight + write error | pause, notify, **space milne par auto-resume** | user ko action |
| Execution host (UIDT/FGS) mara/timeout | `onStopJob`/`onTimeout`/service death | checkpoint, ladder (§4) ke mutabiq re-arm / tap-to-resume | OS ke qawaid se bahir nahi (user force-stop = koi heal nahi) |
| DB corrupt / open fail | `Doctor`: `PRAGMA quick_check` (waqt-bound) / exception | rolling **journal snapshot** (active downloads ka chhota JSON, har N min/state-change par) se rebuild + `.part` files scan + re-probe | snapshot se purana ho sakta hai; user ko batana |
| `.part` gayab/size mismatch | Doctor reconcile | validators se segment-level re-verify; sirf mutasir hissa dobara | — |
| State-machine invariant toota (jaise RUNNING bina worker) | Doctor invariants | PAUSED/QUEUED me wapas | — |
| Publish aadha reh gaya | `publishState` + orphan `IS_PENDING` scan | resume/dobara publish ya safai | — |
| Browser renderer/process crash | `onRenderProcessGone`, bind death | tab restore, loop-guard | 3 crash/tab par ruk |
| MCP/remote server crash | module health | ≤3 restart phir band + notice (default OFF wala module hai) | — |
| Module `start()` fail | supervisor | breaker; app Safe Mode me bhi chalti | — |

### 13.4 Startup Doctor
App start par (UI ko block kiye baghair, time-budgeted): DB quick-check → state invariants → DB↔`.part`↔MediaStore reconcile → orphan/temp safai → stuck states theek → HealLog. Bari repairs background me; user ko sirf wo dikhta hai jo us ke liye mayne rakhta hai.

### 13.5 Crash-loop guard + Safe Mode
Process start par "starting" marker file likhi jati hai, **kamyab startup par mita di jati hai**; marker mili = pichla start crash hua. Sliding window me ≥3 crashes → **Safe Mode:** sirf `safeModeEligible` modules (engine + downloads UI), optional modules band, banner + "diagnostics export". Saaf 10 min chalne par ya user action par normal mode.

### 13.6 HealLog + diagnostics
Ring-buffer log (kya fail hua, kis module, kya heal hua, nateeja) — settings me "Self-heal activity" screen; diagnostics zip export (URLs ke query-tokens/cookies redact). Koi cloud upload default nahi; crash reporting opt-in.

### 13.7 FaultInjector + chaos tests
Debug/test builds me hooks: worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, browser-process kill, module `start()` throw. Chaos suite release gate hai (plan 8.2): har scenario me **koi data-loss nahi, recovery bounded, final hash match**.

### 13.8 Honest hudood
Heal "sab kuch theek kar dega" nahi hai: OS ka kill/Doze/force-stop, kharab storage hardware, galat credentials, user ki permission — in ke liye heal sirf saaf natija aur user-action deta hai. Heal ka bhi apna bug na ho — is liye bounded + test.

---

## 14. Performance aur low-end devices [NEW]

**Maqsad:** 2 GB RAM / Android-Go jese phone par bhi smooth. Platform ki rehnumai: `isLowRamDevice()`/`getMemoryClass()` se runtime par memory use scale karna, background activity kam rakhna, wake locks se bachna, `onTrimMemory` par cache chhorna.

### 14.1 Device tiers (DeviceProfile)
Tier input: `isLowRamDevice()`, `memoryClass`, total RAM, CPU cores; **live signals:** `onTrimMemory`/memory pressure, thermal status (`PowerManager` thermal API), battery saver, charging. (Numbers neeche **shuruaati targets** hain — Phase 2.13 me reference low-end device par naap kar calibrate honge.)

| Knob | LOW | MID | HIGH |
|---|---|---|---|
| Connections/file default (max) | 4 (16) | 8 (32) | 8 (32; 128 advanced) |
| Parallel files (queue cap) | 2 | 3 | 4 |
| Copy buffer | 32 KiB (pooled) | 64 KiB | 128 KiB |
| Progress UI tick | 1 Hz | 2 Hz | 2–4 Hz |
| DB checkpoint | har ~3 s | ~2 s | ~1–2 s |
| Live browser tabs | 2 | 4 | 8 |
| Image/thumbnail cache | memoryClass ka chhota hissa | — | — |
| HLS parallel segments | 3 | 6 | 8 |

Live degrade: memory pressure → pools/caches shrink, tabs suspend; thermal ≥ moderate → connections ghatao, naye starts rokna; battery saver/low battery → concurrency kam (aur "charging-only" option).

### 14.2 Performance budgets (shuruaati targets, calibrate karna)
Reference device: 2 GB RAM, A53-class quad-core, 720p. Targets: cold start → pehla frame ≤ ~1.5 s; idle main-process memory halka (budget 2.13 me tay); 500-item list + 4 active downloads par jank < ~5% frames; download ke dauraan CPU kam (copy/hash zero-alloc); AAB-delivered install size chhota (target 2.13 me). CI me **Macrobenchmark + Baseline Profile**; budget tootne par build fail (regression gate).

### 14.3 Techniques (checklist)
- **Engine:** pooled byte buffers (hot path me allocation nahi), bounded dispatchers (`limitedParallelism`) — thread explosion nahi, ek OkHttp pool, batch DB writes, single-pass verify+publish (§2.7), preflight (disk-full se bachao).
- **UI (Compose):** stable keys + `contentType`, immutable UI models, progress `StateFlow` ko 500 ms–1 s par sample, `collectAsStateWithLifecycle`, details-screen ke graphs sirf visible hone par, shimmer/animations kam, Baseline + Startup Profiles, R8 full mode.
- **Startup:** lazy module init (App Startup / `Lazy<>`), browser/automation/extractor sirf zaroorat par; Hilt graph halka; Doctor background me.
- **Data:** Room indices, projection queries (list me BLOB/bare columns nahi), paging (history), WAL, `kotlinx.serialization` (reflection-based JSON nahi).
- **Memory:** thumbnails target size par, tab suspension, `onTrimMemory` handlers har module me, browser alag process.
- **Battery:** koi permanent wake lock nahi — sirf active transfer ke dauraan UIDT/FGS; network activity batch; scheduler WorkManager par.
- **Size:** AAB (split APKs), unused locales/resources strip, koi heavy native lib (ffmpeg/yt-dlp) nahi.
- **Tooling:** StrictMode + LeakCanary (debug), Perfetto traces, ANR/jank metrics Play vitals se.

---

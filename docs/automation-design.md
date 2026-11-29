# Neo Intelligence Algorithm (NIA) — NeoDM's In-Built Intelligence

**Name (owner, 2026-11-26): Neo Intelligence Algorithm (NIA).**
**Settings toggle (owner, 2026-11-26):** Settings gets a **"Neo Intelligence
Algorithm (NIA)"** toggle. Default OFF (same gate posture as the rest of
automation — user turns it on; first-run onboarding offers it). OFF → engine
uses safe fixed defaults. ON → full adaptive intelligence below. The toggle
controls the intelligence only; basic downloading always works.

Decided with owner 2026-11-26. MCP is a SEPARATE module now (see
`muse-connect-flow.md`); local LLM / in-app assistant DROPPED. NIA is the app's
own brain: deterministic algorithms + on-device learning from usage stats. No
external AI, no model download, no server calls. Everything runs on the phone,
works offline, private by design.

**Ambition (owner, 2026-11-26): "world's first most intelligent download
manager algorithm".** This is the goal, not a verified fact — do NOT put the
claim in user-facing copy or marketing until it is proven by benchmarks against
IDM/ADM and others. The research below is what gets us there.

**IDM parity check (verified 2026-11-26, IDM official site + Wikipedia):**
IDM HAS dynamic segmentation (new connection splits the largest segment in
half; connections reused without re-negotiation) + resume, scheduler, queues,
categories, speed quotas, browser integration, site grabber. IDM does NOT have:
per-host learning / speed history, time-of-day prediction, BBR-style
bandwidth/RTT modeling, content-aware first-segment priority, predictive
prefetch, thermal/battery awareness, explainability. IDM is Windows desktop
only (since 1999) — the whole mobile context (Wi-Fi↔mobile, battery, thermal,
low-end) is ground IDM never covered. NIA matches IDM on segmentation and
goes beyond it on the other 7 points — that is where the "most intelligent"
claim must be proven.

## Principles
1. **Adaptive, not fixed numbers** — connection counts, retry waits, queue order
   adapt to measured reality (like TCP congestion control), not hardcoded values.
2. **Rules + learning, no guessing** — every decision is explainable from
   observed data (speed history, failure history, network state).
3. **Measurable** — every behavior is verifiable with the fault-injection
   harness (`harness/`, 21 scenarios) and unit tests. No untestable magic.
4. **User stays in control** — automation suggests/acts only inside
   user-set rules; destructive or costly actions (mobile data, delete) need
   explicit user permission.
5. **Low-end first** — algorithms must be cheap (O(1)/O(n) on small n, no
   heavy compute, no permanent wake locks).
6. **Ease first, tested before it ships (owner rule, 2026-11-26)** — an
   algorithm feature lands only after proper testing (harness scenarios +
   unit tests + the phase proof gate); a feature that irritates users or
   makes their life harder does not ship at all, however clever it is.
   Every new algorithm feature must pass the question: does this make the
   user's life easier or harder? If it does not make it easier, it stays
   out. Phase 1 has no user-facing algorithm features — only invisible
   reliability (probe, safe resume, retry) — so this rule bites from the
   adaptive features in later phases onward.

## What it does

### 1. Smart download engine (`:core-engine`, driven via `:automation`)
- **Adaptive multi-connection:** segment count and per-segment speed adapt to
  measured throughput; slow segments get rebalanced/split; fast servers get
  more connections, slow/capped servers fewer.
- **Per-host learning:** remembers per host — range support, typical speed,
  failure rate, best connection count. New downloads start from history, not
  from zero.
- **Error-aware retry:** retry strategy depends on the error — 429/503 → long
  backoff, network change → pause + resume, 404/410 → stop immediately (no
  pointless retries). Exponential backoff + jitter.
- **Crash-safe resume:** every byte accounted; kill/power-loss resumes exactly
  where it stopped (verified by harness dropped/reset scenarios).

### 2. Network intelligence
- Wi-Fi vs mobile vs metered detection; auto-pause on mobile data (if user
  enabled); seamless resume on Wi-Fi↔mobile switch.
- Speed-aware: slow network → fewer parallel downloads, queue the rest.
- Respects Android battery/network constraints; no permanent wake locks.

### 3. Scheduler + smart queue
- Priority queue (user priority + size + speed history).
- Scheduled windows (e.g. night downloads), battery-aware (only when charging
  or battery above user threshold), Wi-Fi-only mode.
- Auto-start queued items when conditions become right; auto-pause when
  conditions break.

### 4. Link intelligence
- Clipboard link auto-detect (user permission).
- In-app browser link sniffer + extractor: video/audio/file links on pages,
  HLS/DASH stream detection (via `:feature-extractor`).
- Batch import: paste many links → probe all (concurrency capped) → queue.

### 5. Auto-organization
- File-type detection → auto-categorize (video / music / docs / etc.) and folder.
- Smart file naming: clean names, duplicate handling (auto-rename, resume
  existing partial), illegal-character sanitizing.
- Storage guard: low disk → pause new downloads + warn before disk-full
  failures happen.

### 6. Self-heal / Doctor (`:core-runtime`)
- Crash recovery, corrupt DB / missing `.part` / orphan file repair, safe mode
  on crash loops, supervisor + circuit breaker per module (no restart storms).
- Silent where possible; tells the user only when action is needed.

### 7. Smart notifications
- Only meaningful events (finished, failed-needs-attention, storage warning).
- Grouped, quiet-hours aware, no spam.

## Module mapping
- `:automation` — command layer (`DownloadCommands`), remote server, automation
  rules/scheduler orchestration. UI + remote + MCP all use the same commands.
- `:core-engine` — planner, adaptive segmentation, retry, state machine.
- `:core-runtime` — supervisor, Doctor, device profile tiers.
- `:feature-extractor` — link/media detection. `:feature-browser` — in-app browser.
- `:mcp` (separate) — external AI control. NOT part of automation.

## Advanced — what makes NIA smarter than the rest (research, 2026-11-26)
Sources: IDM dynamic segmentation (new connection splits the largest segment in
half; connections reused, no re-negotiation); adPD speed-based adaptive parallel
downloading (ACM 2005 — faster servers reallocate unfinished work of slower
ones, proportional to speed ratio); work-stealing chunk queues (small chunks,
fast connections pick up more); Google BBR (IETF draft, BBRv3 — model-based:
estimate bottleneck bandwidth as windowed max delivery rate + min RTT as
windowed min, pace near BDP, phases Startup → Drain → ProbeBW → ProbeRTT).

1. **Work-stealing dynamic segmentation** — file split into small chunks in a
   shared queue; any free connection takes the next chunk; a new connection
   splits the largest in-flight chunk in half (IDM-style). No fixed segment
   assignment, no slow connection holding up the finish. Stalled chunk (no
   bytes for X sec) is killed and re-queued.
2. **BBR-style path model per download** — track windowed-max bandwidth +
   windowed-min RTT; keep in-flight near BDP (bandwidth × RTT); probe phases:
   Startup (grow fast) → Drain → Cruise/Probe (periodic small probes for more
   bandwidth, back off on loss/delay). Connections adapt to the model, not to
   a fixed number.
3. **Per-host predictive profiles** — learned model per host: speed by
   time-of-day, failure rate, range support, best connection count, server
   rate-limit behavior. Cold start from safe defaults; confidence grows with
   samples. Scheduler uses it to pick the best hour for big downloads.
4. **Content-aware priority** — media files: first segments first (fast
   preview/play while the rest downloads); archives/installers: even spread.
   File-type aware chunk sizing.
5. **Weighted fair sharing** — one device bandwidth budget shared across
   parallel downloads by priority weight; a foreground download can borrow
   from background ones.
6. **Predictive prefetch (metadata only)** — learns series/playlist patterns
   (e.g. next episode) and pre-probes links so the user taps once and it
   starts instantly. NEVER auto-downloads files without explicit user permission.
7. **Thermal + battery aware** — throttles parallelism when the device
   throttles/heats; pauses heavy work on low battery unless user overrides.
8. **Explainability** — every NIA decision shows its reason in one line
   ("8 connections — server supports it, 12 MB/s measured"). No black box.

## NIA v2 — Beyond IDM (deep research, 2026-11-26)
Full report: `~/workspace/research_notes/nia-beyond-idm-deep-research-20261126-0618/report.md`
(7 per-source notes in `notes/`). **Verdict: IDM's edge is a 1999-era
single-host, single-network TCP trick done well. NIA beats it not with a better
splitter, but with: (i) more than one source AND more than one network at once,
(ii) proving range support/file identity before spending bytes, (iii) racing
the tail, (iv) tuning network vs disk parallelism separately with a fair online
optimiser, (v) scheduling around radio/thermal state.**

**Correction to the v1 design:** BBR-style model stays as a *scheduler signal
only*, never as pacing. Vargas et al. (ACM IMC 2022) found BBR/BBRv2
underperform Cubic on low-end Android with many parallel connections (packet
pacing CPU cost). Cap parallelism on low-end devices; prefer QUIC/Cronet for
lossy paths.

### Sprint 1 — reliability IDM cannot match (all Low complexity)
- **1-byte ranged probe:** `GET Range: bytes=0-0` → `206` *proves* range support
  (HEAD/`Accept-Ranges` is misreported by CDNs). Safe resume: re-probe and
  compare `ETag`/`Last-Modified`; mismatch → restart, never splice two versions.
  Handle `416` (re-probe, restart chunk) and `If-Range`.
- **Error taxonomy + `Retry-After`:** retry with backoff+jitter only timeouts/
  resets/5xx; honour server `Retry-After` on 429/503 (cap, then demote mirror);
  NEVER retry 400/401/403/404/405/413/415/422/451 — surface the reason (feeds
  explainability). Stall (no bytes >20 s) → drop + re-queue chunk from offset.
- **Disk check + crash-safe manifest:** `StatFs` free-space check before writing;
  manifest (chunk map, validators, mirrors, hashes) fsynced on checkpoint;
  interrupted downloads restore as *paused* on relaunch.
- **Whole-file hash (user/sidecar):** `.sha256`/user-pasted hash, streaming
  `MessageDigest` (no extra read pass). Per-chunk hash in Sprint 4.
- **Radio-tail batching:** batch small downloads/metadata into one radio wake-up;
  fewer, larger chunks on cellular; coalesce retries; prefetch while radio is hot.

### Sprint 2 — speed IDM cannot match (Low–Med)
- **Multi-mirror (aria2 model):** one file, several URLs; shared chunk queue;
  `feedback` selector (fastest mirror from observed speed, skips dead mirrors)
  + persisted server-stat (mirror, EWMA speed, failures, last-seen, 24 h expiry);
  cap connections per mirror as well as per file. **Metalink (RFC 5854):**
  `.meta4` gives mirror list + whole-file/per-piece hashes in one fetch
  (opportunistic — rare outside Linux distros). Dedupe mirrors by resolved IP /
  final URL after redirects (a 302 to the same host is NOT a second source).
- **Variance-adaptive chunks + locality stealing + tail-race (iChunk,
  HotSLAW, Plexo/libtorrent endgame):** chunk size adapts to completion-time
  variance (small when variance high, large when stable, bounded 1–8 MB);
  freed worker steals from the *same mirror/network* first (warm TLS);
  tail-race: free worker duplicates the slowest in-flight chunk (time-based
  trigger, from offset, duplicate-byte budget ≤5% of file — different trigger
  from tail-split patent US 20170201566 A1, see flags).
- **Separate write queue (Marlin-lite):** bounded channel between network
  workers and 1–2 writer coroutines; pre-allocated sparse file; fsync on
  completion/checkpoint only; backpressure pauses network workers instead of
  buffering in RAM. Measure write throughput as its own signal.
- **Falcon-style online optimiser (SC'21):** every ~2–5 s evaluate (throughput,
  retransmits/timeouts, CPU, fairness) and hill-climb concurrency ±1–2;
  per-host profile (3) seeds the search. Academic gains (2–6×) are from
  10–100 Gbps research networks — direction, not magnitude, on Android.

### Sprint 3 — mobile-only wins (Med)
- **App-level Wi-Fi + cellular bonding (shippable multipath):**
  `ConnectivityManager.requestNetwork` per transport + per-`Network` OkHttp
  clients (`network.socketFactory`) feeding one chunk queue. Opt-in "Boost with
  mobile data". Small chunks on the slow/metered path; `onLost` re-queues that
  network's in-flight chunks from byte offset. NEVER `bindProcessToNetwork()`.
  Energy gate (eMPTCP policy, CoNEXT 2015): don't bring up cellular for small
  files or until Wi-Fi is proven insufficient.
- **Signal-aware defer/advance (Bartendr MobiCom 2010, EnVi CellNet 2013):**
  self-calibrating signal threshold from local history (no GPS); non-urgent
  downloads pause below threshold, resume above, with a deadline; urgent ones
  burst while signal is good. (Academic: up to 60% / avg 20.7% radio-energy
  saving in simulations — must be measured on-device.)
- **Thermal headroom shaping:** `PowerManager` thermal status + headroom forecast
  (guard by SDK level); shrink chunks/drop a connection at MODERATE, pause
  non-urgent at SEVERE, defer to charging/idle `WorkManager` at CRITICAL;
  spend budget aggressively when headroom is high and user is waiting.
- **QUIC/HTTP-3 via Cronet, raced vs OkHttp:** OkHttp has NO HTTP/3. Cronet
  gives 0/1-RTT, per-stream recovery, connection migration, Network Quality
  Estimator. Deliver via Play Services first (no APK cost), embedded Cronet
  (~8 MB) fallback, HttpEngine API 34+ where available. Race probe over both;
  mandatory fallback to HTTP/2/1.1 when UDP/443 blocked.

### Sprint 4 — feature gaps (Med)
- **HLS/DASH grabber + native mux:** detect `.m3u8`/`.mpd`, parse variants,
  segments through the chunk queue, mux with Android `MediaMuxer` (NO ffmpeg,
  NO yt-dlp in Play build — GPL/ToS risk). Biggest FOSS feature gap per 2026 survey.
- **LinkGrabber-lite + batch/wildcard + partial-ZIP:** clipboard/page links →
  size/online check → tick/untick packages (JDownloader-style); wildcard/batch
  URL patterns; partial-ZIP via one Range fetch of the central directory, then
  fetch only chosen entries.
- **Per-chunk integrity:** Metalink piece hashes / BitTorrent piece hashes;
  `Want-Repr-Digest: sha-256` (RFC 9530, ask opportunistically — server support
  rare); re-fetch only the bad chunk from a different mirror, flag the bad one.

### Sprint 5 — research / Phase 2 (High)
- **Offline-trained small predictor (not on-device training):** throughput
  prediction (LSTM/BiLSTM + uncertainty, NeUA-style) or joint PPO optimiser
  (EDT arXiv 2511.06159, AutoMDT arXiv 2508.05546) trained offline in a
  simulator, shipped as a distilled table/decision-tree/tiny TFLite model;
  on-device only inference + Falcon hill-climb as safety net. Lab gains (up to
  9.5×, 68% faster) are testbed results — A/B-measure in NeoDM.
- **BitTorrent via libtorrent (BSD):** swarm as another mirror class, piece-hash
  integrity, web seeds (BEP-19). Wi-Fi-only default, behind a feature flag,
  no seeding by default. Phase 2.

### Do NOT build
- **Kernel MPTCP:** not on stock Android (needs custom kernel/root + MPTCP server).
- **Multipath QUIC (RFC 10069, Nov 2026):** standard just published; no
  Cronet/OkHttp/server support. Track only; per-network worker abstraction
  (Sprint 3) lets a future MPQUIC transport slot in.
- **JDownloader-style hoster plugins + captcha solving:** ToS / Play policy /
  anti-circumvention risk. Not first; if ever, user-driven + legally reviewed.

### Patent / licence flags (not legal advice — proper check before launch)
- IDM "dynamic segmentation": Tonec claims patented; **no Tonec patent found** —
  implement from first principles / prior art (aria2, Plexo), don't copy IDM
  wording. Tail-split patent US 20170201566 A1 (Guangzhou UC) exists in the
  same space — tail-race uses a different trigger (see Sprint 2).
- **GPL (do not embed):** aria2, FDM, Gopeed, JDownloader, XDM — reimplement
  ideas only. **Permissive (study/reuse with attribution):** AB Download Manager
  (Apache-2.0, Kotlin+Compose — safest reference codebase), Motrix (MIT),
  libtorrent (BSD), Cronet (BSD). **Risky in Play build:** ffmpeg/yt-dlp
  (GPL/ToS) — prefer `MediaMuxer`; `okcronet` third-party bridge unvetted —
  prefer Google's `cronet-transport-for-okhttp` or direct Cronet.
- **Measurement discipline:** every technique A/B-measured in NeoDM on real
  hosts (completion time, bytes re-fetched, battery, thermal) before claiming
  a win. All quoted academic/vendor figures are testbed or vendor claims, not
  mobile-download-manager measurements.

## What it does NOT do
- No LLM, no cloud AI calls, no model download.
- No settings changes without the user (same rule as MCP: settings access is
  user-only).
- No data leaves the device — learning stats stay in local Room DB.
- No auto-delete, no auto-spend of mobile data — both need explicit user opt-in.

## Build order
Phases 1–3: engine adaptive behaviors + retry + resume (core of automation).
Phase 4–5: scheduler/queue + auto-organization + link intelligence.
Phase 6: Doctor/self-heal hardening. Phase 7: MCP module (separate).
Every behavior ships with a harness scenario or unit test proving it.

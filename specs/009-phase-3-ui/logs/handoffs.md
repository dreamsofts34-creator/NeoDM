# Cross-phase handoffs — Phase 3 (gate record, T110)

Consolidated from the Phase 3 spec, contracts, and lane close-out
logs. Nothing is invented here; each handoff names its source and
its state at the combined Phase 3+4 gate (2026-11-28).

## H-1 — Phase 4 browser: intake ramps + LinkRefresher host
- Source: spec 009 (3.1 intake ramps), spec 010 FR-483 / contracts
  §4.6, lane 4B final report.
- Phase 3 delivered: the add flow probes before creating a row
  (contracts §1.1); `ACTION_VIEW` filters cover downloadable types
  only; the expired-link refresh trigger exists in the engine
  (`launchRefreshAwait`, `LinkExpiredNotifier`).
- Phase 4 delivered: `BrowserLinkRefresher` (LinkRefreshFlow.kt,
  T051) and the `CompositeLinkRefresher` router in `:app` (T054).
- OPEN at the gate: the composite is bound with BOTH slots null
  (`AppModule.provideLinkRefresher`, T054 KDoc). The browser slot
  waits on lane 4A's `BrowserBridge` (T031 — the forwarded
  listener-event flow the browser implementor suspends on); the
  extractor slot waits on Phase 5 T133. Until then a refresh
  returns null and the download stays FAILED with LINK_EXPIRED —
  the same outcome as no binding, with the routing live in the
  graph. The combined gate records this; it does not silently
  re-bind anything.

## H-2 — Phase 5 extractor: no stream resolution in 3.11 preview
- Source: spec 009 (3.11 preview), spec 010 (Phase 5).
- Phase 3 delivered: `PreviewGate`/`PreviewScreen` (Media3,
  prefix-snapshot copy, never reads `.part`); a 50%-downloaded MP4
  in sequential mode plays from the start while the download
  continues.
- Phase 5 owns: stream resolution (HLS/DASH manifests, playlist
  segments) — the preview never resolves a stream itself. A
  finished MP4 previews with play/pause/seek; an unfinished one
  previews only the downloaded prefix, never a resolved stream.

## H-3 — Phase 6 automation (NIA)
- Source: spec 009 (3.5 scheduler, 3.7 away, 3.14 power), spec 011
  (Phase 6).
- `nia_enabled`: NIA reads this EngineSettings key; the toggle is
  "Neo Intelligence Algorithm (NIA)", default OFF (first-run
  onboarding offers it). OFF = safe fixed defaults; ON = full
  adaptive intelligence. No LLM, no cloud, nothing leaves the
  device (owner decision 2026-11-26).
- `hash_index`: 6.3 builds it (per-host learned limits read it).
- `host_history`: 6.1 reads it READ-ONLY (spec 011 D6-2). The
  table is owned by Phase 2.6; 6.1 never writes it, never resets
  learned limits, and never emits evidence.
- BBR is a scheduler signal only, never pacing (spec 011 D6-3).

## H-4 — Phase 7 MCP (Muse-connect)
- Source: spec 009 (DownloadCommands as the single write path),
  spec 011 (Phase 7).
- Phase 3 delivered: `DownloadCommands` (`list/add/pause/resume/
  remove/startQueue/stopQueue`) in `:automation` — the UI's single
  write path, with no settings access (contracts §8.3) and no
  engine/Room import from UI files (architecture test).
- Phase 7 exposes `DownloadCommands` over MCP (one server, two
  transports — LAN direct + Cloudflare relay — one pairing/token
  scheme, one tool registry, one permission check, one audit log).
  No rebuild of the command layer: the 7 baseline tools +
  queue/scheduler surface map onto the commands as specced in 011.
- OPEN (owner decision needed before Phase 7.4 implement): relay
  ownership — whose Cloudflare account, relay hostname/URL,
  deployment procedure (spec 011 FR-738). Local `wrangler dev`
  unblocks development.

## H-5 — Phase 9 torrent: same list / queues / scheduler
- Source: spec 008 handoff (`logs/phase9-arbiter-handoff.md`),
  spec 012 (Phase 9).
- The 008 handoff still stands: the global speed cap is HTTP-only
  until the Phase 9 arbiter; torrent rows are downloads rows;
  libtorrent resume data is a session cache, never a second truth;
  the arbiter owns the ONE global bucket; guaranteed torrent share
  max(64 KiB/s, 10% of cap), 1 s recompute; seeding OFF, Wi-Fi-only
  default, feature flag OFF until the 9.1 gate passes.
- Torrent joins the same list, the same queues, and the same
  scheduler — no second list, no second queue, no second ladder.

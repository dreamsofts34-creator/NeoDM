# Phase 9 arbiter handoff — speed limiter (2.5 → Phase 9)

**Date:** 2026-11-27 (spec 008, T029)

## Torrent audit (T029)

Grep over `:feature-torrent` for `tokenbucket|speedlimiter|throttledsource|speed_limit|speedlimit`
(case-insensitive) returns **zero matches**. The module is still the
Phase 0 empty placeholder (one file: `TorrentPlaceholderTest.kt`); no
bucket reference exists there. Contracts §1.10 holds: no bucket
reference in `:feature-torrent`.

## The global cap is HTTP-only until the arbiter exists

The 2.5 global bucket lives in `SpeedLimiter` (`:core-network`) and is
acquired only from the engine's two HTTP read sites
(`EngineImpl.streamIntoSegment` and `EngineImpl.downloadAttempt`, via
`ThrottledSource`). Torrent traffic (Phase 9, libtorrent) does not pass
through it and is not capped by it.

## What Phase 9 must build

A single token-bucket arbiter shared by HTTP and torrent, so one
global cap governs both transports:

- The arbiter owns the global bucket. The HTTP `SpeedLimiter`'s global
  bucket hands over to it (or is replaced by it) — there must never be
  two global buckets (§1.10: "no second limiter").
- Per-download buckets stay HTTP-side; torrent per-download caps, if
  any, are the arbiter's concern, not `SpeedLimiter`'s.
- Torrent must never acquire from `SpeedLimiter` directly; it acquires
  from the arbiter, which is the only global gate.
- The full-speed-when-away bypass (`SpeedLimiter.isBypassed`) must
  keep working through the arbiter — presence + toggle still gate the
  global cap, for both transports.

## Throttled flag (FR-514, for 2.6)

The limiter exposes whether a download was throttled on the worker
handle: `EngineImpl.WorkerHandle.wasThrottled` (`@Volatile var`,
default `false`), set in the `onWaitSlice` callback of
`EngineImpl.throttledSource` the first time any read of the download
waits for throttle tokens. 2.6's completion path reads it and passes
`null` throughput to `HostHistory.recordCompletion` for a throttled
download, so throttled segments are excluded from `avgThroughput`.

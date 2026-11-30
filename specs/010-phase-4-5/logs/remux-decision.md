# FR-532 decision point — remux (Phase 5.4)

Date: 2026-11-28 (Chunk 3, 5.4).

## Decision (record only — no code)

**No custom TS→MP4 remuxer is built in Phase 5.** The remux pipeline
is framework APIs only (`MediaExtractor` → `MediaMuxer`, FR-527/FR-533),
with the honest fallback (FR-529/FR-530): an unholdable codec or a
remux failure keeps the original container with a clear reason, never
an empty or corrupt file.

## The trigger for revisiting

If the Phase 5 verification gate (or the Phase 8.2 on-device gate)
proves `MediaMuxer`'s limits too narrow — i.e. a real, lawful,
non-DRM HLS/DASH stream whose tracks the planner accepts (H.264/HEVC/
AAC) still fails to remux on a real device, with the failure recorded
as a `RemuxFinished(remuxed = false, reason = "REMUX_FAILED: …")`
event and the published file kept in its original container — then a
small own TS→MP4 remuxer becomes a **separate micro-phase**, decided
by that gate evidence.

## What does NOT trigger it

- A JVM/stub failure (`UNSUPPORTED_CONTAINER: Stub!`): the framework
  is a stub on the JVM by design; the step degrades to the original
  container there. Not evidence.
- An unholdable codec (`CODEC_NOT_HELD: audio/mpeg`, `audio/opus`, …):
  the planner refuses by design (FR-529); the file saves in its
  original container with the reason. Not evidence.
- A malformed manifest or a non-media file: the extractor/parser
  refuses by design. Not evidence.
- A single anecdotal failure with no event + no published-file record:
  the gate must show the event and the kept file.

## Evidence required (gate)

1. The device + Android version + the stream's track list (from the
   `RemuxFinished` reason and the manifest).
2. The exact `MediaMuxer` failure (exception + message) from the
   reason string.
3. That the same stream's segments download and join correctly (the
   published original-container file plays).
4. That the failure is in `MediaMuxer`'s limits, not in the input
   (a corrupt segment, a truncated body, a wrong MIME).

## Status

**OPEN — no gate evidence yet.** The Phase 5 verification gate runs
the playlist tests on the JVM (where the step degrades by design) and
the harness tests (placeholder bodies, not real media). Real-media
remux → plays is a Phase 8.2 on-device leg. This file is the record
of the decision point, not a design for the remuxer — the remuxer is
never pre-built here.

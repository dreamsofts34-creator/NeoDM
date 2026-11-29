# Handoff: `host_history` table for Phase 6.1 (T037)

Phase 2.6 (spec 008, US-6.1–6.3) created the one host-learning store.
Phase 6.1 reads it and adds **no table of its own**.

## The table

`host_history`, Room schema v3 (`MIGRATION_2_3`, created by the
migration; also built on a fresh v3 create). Verified against
`core-data/schemas/com.dreamsofts.neodm.data.NeoDMDatabase/3.json`
(T036 schema test in `MigrationTest.kt`):

| Column | Type | Meaning |
|---|---|---|
| `host` | TEXT PRIMARY KEY | Lower-cased URL host. One row per host. |
| `learnedConnectionLimit` | INTEGER NOT NULL | Current learned limit. Starts at the tier default; −1 on evidence (floor 1); +1 per completed download (ceiling = tier max, or 128 with many-connections on). |
| `avgThroughput` | REAL NOT NULL | EWMA bytes/sec over completed downloads (newest sample 25%). Unthrottled segments only. 0 until the first unthrottled completion. |
| `lastOutcome` | TEXT NOT NULL | `SUCCESS` / `LIMITED` / `FAILED` — the last event that touched the row. |
| `updatedAt` | INTEGER NOT NULL | Epoch ms of the last write. |

Access: `HostHistoryDao` (`get` / `upsert` / `delete`, in
`core-data/.../data/HostHistoryEntity.kt`); logic in
`core-engine/.../engine/HostHistory.kt`.

## What 6.1 may use

- `learnedConnectionLimit` — the current per-host cap, already clamped
  to the live ceiling by `HostHistory.startingLimit` / `knownLimit`.
- `avgThroughput` — the per-host speed history for the live
  marginal-gain controller (research Decision 2.6-2: the controller
  reads this table; it must not invent a second store).
- `lastOutcome` / `updatedAt` — staleness and health signals for the
  controller's decisions.

## Rules for 6.1

1. **No new table.** The controller adds only the live marginal-gain
   logic on top of this table (research Decisions 2.6-1 / 2.6-2,
   spec FR-601 / FR-607, contracts §2.6).
2. **No new writers of `learnedConnectionLimit`.** The limit moves only
   by the 2.4 evidence rule (−1 per evidence event, FR-603) and by
   completed downloads (+1, FR-604, suppressed for runs that shed
   connections on evidence — SC-6.1). 6.1 must not write the limit
   directly; if it needs a different cap for a run, it does so through
   the engine's per-run cap, never by editing the row.
3. **A slow host is not a limited host.** Only the 2.4 evidence rule
   lowers the limit. Throughput alone never lowers it.
4. **Host keys are lower-cased** (`Locale.ROOT`) everywhere; never
   write a `""` host row (the engine guards malformed URLs).
5. **Throttled samples are excluded** from `avgThroughput` by
   construction (2.6's completion consumer passes null for throttled
   runs). 6.1 reads the EWMA as-is; it must not re-derive throughput
   from throttled segments.

## Proven behaviour (2.6, combined-gate tests in `HostLimitsHarnessTest.kt`)

- A limit-4 host refusing connections 5–8 records limit 4; the next
  download starts at 4 with zero 403s (T031).
- A healthy host earns +1 per completed download (2→3→4); the ceiling
  holds at 32 (MID) and 128 (many-connections on); the row survives an
  engine restart over the same store (T034).
- A healthy-host completion emits no `HostLimitEvidence` and moves the
  limit by exactly +1 (T036 heal leg). The chaos-set leg (injected
  stall → supervisor reduce → same assertions) is added with the 2.12
  chaos set, when the heal ladder and its `FaultInjector` hooks exist.

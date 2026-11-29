# Relay facts — FR-738 (T004)

**Date**: 2026-11-29 (Lane 6) | **Status**: all items OPEN — owner decision pending.

Per the task, quickstart.md §2 is NOT edited here (spec artifacts are not edited by
implement lanes); this file is the record, and the combined-gate readiness task
(T097) fills quickstart §2 once the owner confirms. Nothing below is invented.

| Item | Value |
|---|---|
| Cloudflare account owner | **OPEN** — whose account hosts the relay |
| Relay hostname / URL | **OPEN** — no hostname invented |
| Deployment procedure | **OPEN** — who runs `wrangler deploy`, from where, with what credentials |
| Cost / limits ownership | **OPEN** — who owns the Workers plan |

## What is already decided (do not re-decide)

- Relay = own Cloudflare Worker + Durable Objects (one DO per device); no managed-realtime third party.
- Durable Objects are free on the Workers Free plan within limits (100k requests/day,
  hibernating idle DOs not billed, SQLite 5M rows read/day, 100k written/day, 5 GB
  stored; free-plan SQLite-backed DOs only; exceeding a free limit fails with an
  error, no surprise charges). Paid starts $5/month.
- Development proceeds without the decision: local Worker + DO via `wrangler dev` /
  Miniflare (echo → pairing → forwarding, contract §9.6). T078 proceeds on local
  dev regardless; T081 documents the real deployment once the owner confirms.

## Action for the parent

Ask the owner for the FR-738 decision before Chunk 8 (7.4) starts — it is the only
owner decision that gates a chunk's deployment (development is unblocked).

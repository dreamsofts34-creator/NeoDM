# Harness inventory — Phase 6–7 (T001)

**Date**: 2026-11-29 (Lane 6 GO re-verification) | **Spec**: 011-phase-6-7

## Registry today

- `ScenarioRegistry.EXPECTED_COUNT = 28` (`harness/.../ScenarioRegistry.kt:36`).
- `FIRST_LIST` (28, spec order) — the full list, verified from the file:
  1. `rangeOk` (RangeScenarios) — clean ranged download
  2. `noRange` (RangeScenarios) — server ignores Range
  3. `slow` (FaultScenarios) — throttled stream
  4. `slowRange` (FaultScenarios) — throttled only on a matching Range start
  5. `droppedConnection` (FaultScenarios) — drop mid-stream
  6. `resetConnection` (FaultScenarios) — RST mid-stream
  7. `resetOnConnect` (FaultScenarios) — RST on connect
  8. `midDownloadChange` (ChangeScenarios) — file changes mid-download
  9. `weakEtag` (RangeScenarios) — weak ETag validator
  10. `http2Only` (RangeScenarios) — h2-only (negative control for the HTTP/1.1-only client)
  11. `gzipRange` (ChangeScenarios) — gzip + Range
  12. `chunked` (ChangeScenarios) — chunked transfer encoding
  13. `head405` (RangeScenarios) — HEAD → 405
  14. `range200` (RangeScenarios) — Range answered with 200, not 206
  15. `outOfRange416` (RangeScenarios) — 416 on out-of-range
  16. `truncatedBody` (FaultScenarios) — short body vs Content-Length
  17. `rateLimited429` (ErrorScenarios) — 429 with Retry-After
  18. `unavailable503` (ErrorScenarios) — 503 with Retry-After
  19. `connectionLimit` (ErrorScenarios) — 403/429/RST on new connections
  20. `forbiddenFirstRequest` (ErrorScenarios) — 403 on first request only
  21. `forbiddenAllConnections` (ErrorScenarios) — 403 on every request
  22. `signedUrlExpiry` (SignedUrl) — signed URL expires mid-download
  23. `redirectChain` (RedirectChain) — multi-hop redirects
  24. `redirectLoop` (RedirectLoop) — redirect loop
  25. `diskFull` (ErrorScenarios) — ENOSPC simulation
  26. `wifiMobileSwitch` (RangeScenarios) — network switch mid-download
  27. `corruptedByte` (VerifyScenarios) — one byte flipped (hash proof)
  28. `captivePortal` (NetworkScenarios) — portal HTML trap
- `MediaScenarios` is a special-case handler in `ScenarioEngine.kt`, NOT a counted registry scenario.

## Extra scenarios (registered in `harness/.../Main.kt:133` `extraScenarios`, never in `FIRST_LIST`)

`EXPECTED_COUNT` stays 28. Current extras (7):
- `MediaScenarios.cookieGatedPage()`, `.directMp4Page()`, `.hlsPage()`, `.mseBlobPage()` (Phase 4.2/4.3)
- `ManifestScenarios.hlsManifests()`, `.dashManifests()` (Phase 5.2)
- `SignedPlaylistScenarios.signedPlaylist()` (Phase 5.5)

## New scenarios this spec needs

| Scenario | File | Purpose | Task |
|---|---|---|---|
| Weak host (6.1 A/B) | `harness/.../scenarios/NiaScenarios.kt` | Slow/throttled host with 429s on excess connections — adaptive must win over fixed-32 | T038 |
| Fast host (6.1 A/B) | `harness/.../scenarios/NiaScenarios.kt` | Clean fast host — adaptive must be equal-or-better than fixed-32 | T038 |
| Killed link (6.4) | `harness/.../scenarios/NiaScenarios.kt` | URL that answers 404/gone after being queued — health worker must flag DEAD | T042 (hosts in the same file per plan §2 Chunk 4) |
| Dropped relay connection (7.4) | `harness/.../scenarios/RelayScenarios.kt` | Relay drops mid-command — client must reconnect with back-off, no duplicated commands | T077 |
| Reset relay connection (7.4) | `harness/.../scenarios/RelayScenarios.kt` | Relay resets — same assertions as dropped | T077 |
| Slow relay (7.4) | `harness/.../scenarios/RelayScenarios.kt` | Relay answers slowly — no duplicate command on retry | T077 |

All six register via the `extra` pattern in `Main.kt` (`extraScenarios = listOf(...)` append-only).
`EXPECTED_COUNT` stays 28 — the new scenarios are extras, never first-list entries.

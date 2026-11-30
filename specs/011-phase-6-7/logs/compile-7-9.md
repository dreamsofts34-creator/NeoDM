# Compile gate 7.9 — Chunk 9 (7.9 OAuth bridge) — relay side GREEN, Android gate pending

Date: 2026-11-29 ~04:05 UTC (09:05 PKT). Lane 7C. Tasks T087–T090.
Spec 011: 74/100 (Chunk 8's T076–T082 still unticked — T082 Android gate blocked on host memory, see `compile-7-4.md`).

## Relay side — GREEN

### `npm test` (Miniflare) — 16/16 PASS, ~4 s (5 relay + 11 OAuth)
```
✔ discovery document
✔ DCR register rejects a non-https redirect_uri
✔ full flow: read grant lists, phone sees the phone token
✔ read grant refuses a write tool before any phone round-trip
✔ write grant allows a write tool
✔ wrong PKCE verifier fails the exchange
✔ an auth code is single-use
✔ refresh rotates the token; the old refresh dies
✔ no offline_access scope means no refresh token
✔ revoked access token no longer works
✔ wrong pairing key cannot authorize
✔ health + echo / pairing / MCP round-trip / origin+auth / rate limit (5)
ℹ pass 16, fail 0
```
Run: `cd relay && npm test` (exit 0). `npx tsc --noEmit` TYPECHECK-OK.

### What was built (T088)
- `relay/src/oauth.ts` — the authorization server: discovery,
  DCR register (+ CIMD fetch), authorize GET (approval form) /
  POST (pairing-key check → code → 302), token (PKCE S256 exchange
  + refresh rotation), revoke. Access 1 h, refresh 30 d
  (`offline_access` only), codes single-use 10 min.
- `relay/src/device-do.ts` — SQLite grant store (3 tables,
  `CREATE TABLE IF NOT EXISTS` in the constructor) + one `oauth`
  action with `client_put/get`, `code_put/consume`,
  `token_put/get/delete`. Tokens stored by SHA-256 hash only.
- `relay/src/mcp.ts` — `ndm_at_` tokens resolve to a grant (one DO
  lookup); the grant's stored phone token is forwarded instead, and
  the tier is enforced: a read-only grant refuses every write tool
  (`WRITE_TOOLS`) with JSON-RPC -32003 before any phone round-trip.
  Muse phone tokens keep the opaque-forward path unchanged.
- `relay/src/index.ts` — routes `/.well-known/oauth-authorization-server`
  + `/oauth/*` to the bridge.

### Design decisions (owner-delegated, recorded honestly)
- **Tier is user-declared, not verified**: the relay cannot verify a
  ChatGPT plan against OpenAI (no such API). The user picks the tier
  on the approval page; default is read-only (fail-closed). Recorded
  in `oauth.ts`, `relay/README.md`, and the client guide.
- **Tokens embed their device id** (`ndm_at_<device>.<random>`):
  ChatGPT's token call carries no device field, so the code /
  refresh token must carry it for the DO lookup. Device ids are
  routing info, not secrets. The MCP lookup additionally requires
  the embedded device to match the `X-NeoDM-Device` header.
- **The pairing key is the ownership proof**: the approval page asks
  for it; the relay forwards it to the phone and only a valid key
  yields the phone token the grant stores. The key is never stored.
- **Miniflare needs `useSQLite: true`** on the DO binding, or
  `ctx.storage.sql` is undefined and the DO constructor fails (500
  on the phone WS upgrade — caught by the relay tests, fixed in
  both test files).
- **Wrong-token MCP semantics re-confirmed**: a tool error returns a
  result with `isError: true` (status 200), not a JSON-RPC error.

### T089 — client guide — DONE
- `mcp/src/main/assets/mcp-clients.md`: new §5 ChatGPT via the relay
  (web-only — mobile apps cannot add a custom MCP server; approval
  flow; plan-tier table; revocation note; relay hostname placeholder
  — FR-738 OPEN). "Exactly 7 tools" → "Exactly 11 tools" + the 4
  browser tools added to the table; the intro "same 7 tools" → 11.
- `relay/README.md`: OAuth bridge section (endpoints, tiers, token
  lifetimes, storage, separability FR-785).

## Still open (Chunk 9)
- **T087 `OAuthBridgeTest.kt`** — WRITTEN (`mcp/src/test/.../OAuthBridgeTest.kt`):
  regression net on the phone side — still exactly 11 tools (same
  names as the relay's `TOOLS` + the guide), all categories OFF
  refuse all 11 tools (permission reason, audit-logged DENIED),
  pairing still key-gated (wrong key → null, no row). The registry
  is built exactly as `McpModule` builds it, including
  `BrowserTools(engine = null)` (T085). APIs mirrored from
  `McpPermissionsTest` / `McpBrowserTest` / `PairingTest`; the file
  is NOT yet compile-proven — that is the T090 gate's job.
- **T090 gate** — Android compile + relay typecheck, after T087.
- **T082 + T086 Android gates** — still BLOCKED on host memory
  (available 567 MB at 04:10 UTC vs the ≥ 3.5 GB threshold;
  see `compile-7-4.md`). Launch only when the cell frees up.

## Stage-1 Android gate — GREEN (split-gate decision, 2026-11-29 ~12:40 UTC)

Owner-delegated split-gate (see `compile-7-4.md` for the full
reasoning): the modules 7C touched are proven NOW at reduced heap
(daemon 1024m / Kotlin daemon 512m), full-app `assembleDebug` +
combined gate remain the mandatory final pass.

- Attempt 1 (`logs/stage1-modules-attempt1.log`, FAILED 3m 24s):
  `:feature-browser` main+test + `:harness` GREEN;
  `:mcp:compileDebugKotlin` FAILED — `RelayTransport.kt:62`
  nullable `const val` (fixed `const` → `val`).
- Attempt 2 (`logs/stage1-modules-attempt2.log`, FAILED 2m 19s):
  `:mcp:compileDebugKotlin` GREEN; `:mcp:compileDebugUnitTestKotlin`
  FAILED — em-dash backtick test names in `OAuthBridgeTest.kt`
  (`:116` + `:150`) unmappable in the container's filesystem
  encoding (fixed both to ASCII hyphens in the same batch).
- Attempt 3 (`logs/stage1-modules-attempt3.log`): **BUILD
  SUCCESSFUL in 1m 26s** — `:mcp:compileDebugUnitTestKotlin`
  executed green. `OAuthBridgeTest.kt` is now compile-proven.
- Relay re-verified at the current tree state (this session):
  `cd relay && npm test` — **pass 16, fail 0** (~4 s);
  `npx tsc --noEmit` — **TYPECHECK-OK**.

**Tasks T087–T090 TICKED on this Stage-1 green.** Still unproven
(final pass): full-app `assembleDebug` (D8 dexing) + all test
execution (incl. `OAuthBridgeTest` live legs) in the combined
Phase 6–7 gate.

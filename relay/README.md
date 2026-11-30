# NeoDM relay

The phone cannot be reached from the internet (NAT, mobile data), so
Muse talks to this relay and the relay talks to the phone. The relay
is the **own Cloudflare Worker + Durable Objects** (one DO per
device) — no managed-realtime third party (FR-731).

## What it does

- `GET /` — health (`{"status":"ok"}`).
- `GET /echo` (WebSocket) — echo socket (build order step 1).
- `POST /pair` — pairing (step 2): `{device, key, displayName}` →
  the device DO forwards the key to the phone; the phone validates it
  (`PairingManager.completePairing`) and the token comes back.
  401 is one generic message — never whether the key existed, was
  used, or expired.
- `POST /mcp` — MCP Streamable HTTP (step 3): JSON-RPC 2.0
  (`initialize`, `tools/list`, `tools/call`, `ping`). The relay
  forwards tool calls to the device DO, which forwards them over the
  phone's live WebSocket; results return the same path.
- `GET /device/<id>` (WebSocket) — the phone's outbound WSS to its
  own DO. One DO per device; the URL path carries the device id.

## What it never does

- Never stores download content or file bytes — commands + results
  only (FR-737). Never logs a token or pairing key.
- Never validates a token itself — the token is forwarded opaquely
  and the **phone** checks it per call (`PairingManager.authenticate`).
  A revoked token is refused by the phone, not by the relay.
- Never overrides the phone's permission check (FR-767): the relay
  routes; the phone's registry gates.
- No E2E encryption in v1.2 (later hardening), no server-side
  download storage, no second pairing scheme (FR-739).

## Rate limits + validation (FR-734)

- Per device, in the DO (sliding window): 60 tool calls/min,
  5 pairing attempts/min. Over the limit → 429.
- Origin/Host validation in the Worker: a present `Origin` whose
  host is neither the request `Host` nor localhost is rejected (403).
  A missing Origin is allowed — native/bridge clients send none.
  Host pinning to the real relay hostname lands with FR-738.
- Tool calls time out after 30 s (the caller sees a relay error,
  never a silent hang). A dropped phone socket rejects pending calls
  at once — the phone never resends a possibly-executed command.

## Protocol notes (phone side)

- The phone opens one outbound WSS to `wss://<relay>/device/<id>`
  (`RelayClient` + `RelayTransport` in `:mcp`). Frames are JSON:
  `tool_call` / `tool_result` / `tool_error`, `pair` / `pair_result` /
  `pair_error`, `ping` / `pong`. The phone answers `ping` with `pong`.
- The MCP endpoint is hand-rolled JSON-RPC, not the TS MCP SDK: the
  SDK's Streamable HTTP transport is built on Node's `http` server
  objects, which do not exist in a Worker's fetch handler. The
  surface is exactly `initialize`, `tools/list`, `tools/call`,
  `ping` + notifications, answered as plain JSON. The combined gate's
  MCP Inspector run is the interop proof.
- **Schema drift risk**: the 11 tool schemas in `src/tools.ts` MUST
  match the phone's registry (`McpToolRegistry` + `BrowserTools`).
  There is no shared schema artifact between Kotlin and the Worker —
  if a schema drifts, the phone rejects the call with a validation
  error. The gate's Inspector run proves parity; update both files
  together when a tool changes.

## ChatGPT OAuth bridge (7.9, separable)

ChatGPT (web only) connects through the same relay with OAuth —
the phone runs no OAuth code. Endpoints: discovery at
`/.well-known/oauth-authorization-server`, `POST /oauth/register`
(DCR; CIMD also accepted — a client_id that is an `https://` URL is
fetched as its own metadata document), `GET/POST /oauth/authorize`
(approval page), `POST /oauth/token` (PKCE S256 code exchange +
refresh rotation), `POST /oauth/revoke`.

- The approval page asks for the **pairing key** — the relay forwards
  it to the phone, and only a valid key yields the phone token the
  grant stores. The key is never stored.
- **Plan tiers** (Plus/Pro read-only; Business/Enterprise/Edu full
  write) are what the user declares on the approval page — the relay
  cannot verify a ChatGPT plan against OpenAI. Default is read-only
  (fail-closed); a read-only grant refuses every write tool
  (`WRITE_TOOLS` in `src/tools.ts`) before any phone round-trip.
- Access tokens live 1 hour, refresh tokens 30 days (only with the
  `offline_access` scope); refresh tokens rotate on use. Tokens are
  stored by SHA-256 hash in the device DO's SQLite; auth codes are
  single-use, 10-minute, and embed their device id (the token
  endpoint receives no device field from ChatGPT).
- The bridge never changes the tool surface, pairing, or permissions
  (FR-783). Muse-only v1.2 ships without it; the bridge follows
  without redesign (FR-785).

## Development

```bash
cd relay
npm install        # wrangler 4.169.0 (pinned, see package.json)
npm run typecheck  # tsc --noEmit
npm test           # node --test, real Worker + DO in Miniflare
npm run dev        # wrangler dev — local Worker + DO on :8787
```

Smoke check (T082): with `wrangler dev` running, `GET /` answers
`{"status":"ok"}`, the `/echo` socket echoes, and a tool call
round-trips Worker → DO → phone WSS (see `logs/compile-7-4.md`).

## Deployment — OPEN (FR-738)

**Not decided, do not deploy.** The owner must confirm before any
real deployment:

- **Account owner**: OPEN — whose Cloudflare account hosts the relay.
- **Hostname/URL**: OPEN — the relay URL the app + Muse connect to.
- **Deploy procedure**: OPEN — who runs `wrangler deploy`, from
  where, with what credentials. (The command itself is
  `cd relay && npx wrangler deploy` once the account is set.)
- **Cost/limits**: free at Alpha scale within the Workers Free plan
  (100k requests/day; hibernating idle DOs not billed; SQLite 5M
  rows read/day, 100k written/day, 5 GB stored; exceeding a free
  limit fails with an error, never a surprise charge). Paid starts
  at $5/month.

## When the relay is down (user-facing wording)

The phone shows "relay disconnected" (from `RelayTransport.state`)
and every command fails with a clear relay error. The phone
reconnects with back-off on its own; the user does nothing. The LAN
server is unaffected — the relay being down never stops LAN mode.

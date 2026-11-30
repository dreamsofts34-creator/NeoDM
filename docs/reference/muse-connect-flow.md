# Muse-Connect Flow (Phase 7 design)

Decided with owner 2026-11-26. Relay: Cloudflare Worker + Durable Objects.
MCP default OFF + auto-off. In-app AI assistant (v2) is separate.

## User flow (simple — no technical knowledge needed)
1. NeoDM → Settings → "Connect to Muse" (Muse se Connect).
2. App generates a link + key (e.g. `https://<relay>/connect?device=<id>&key=<pairing-key>`), shown as text + QR.
3. User pastes the link + key to Muse in chat.
4. Muse connects to the relay itself; phone shows "Muse connected".
5. User asks Muse in plain words ("pause my downloads") — Muse sends the command through the relay; phone executes and returns the result.

## Technical flow
1. Phone opens an **outbound secure WebSocket** to the relay on pairing/connect (no inbound ports, works behind NAT / on mobile data).
2. Relay = Cloudflare Worker (public HTTP entry) + **one Durable Object per device** — that DO is the user's "space"; it holds the live WebSocket.
3. Muse calls the relay's public URL (MCP, Streamable HTTP / WebSocket) → Worker routes to the device's DO → DO forwards over the phone's WebSocket.
4. In-app MCP server maps the call to the app's commands → result returns along the same path.
5. Pairing key is single-use for pairing only; afterwards a per-device token is used. Token stored encrypted on the phone (EncryptedSharedPreferences / DataStore).

## Module (owner decision 2026-11-26)
**MCP system is a SEPARATE module** — not folded into `:automation`. Module name
to be finalized in the Phase 7 spec (natural candidate: `:mcp`); a new top-level
module extends the fixed 10-module set from the Phase 0.3 spec (FR-002), so the
spec must be updated when the module is created. The module owns: MCP server,
relay WebSocket client, pairing, tool registry, permission checks, audit log.

## Tool surface (owner decision 2026-11-26) — FULL access, user-gated
After MCP connection the AI can **fully use the browser and downloads**:
- **Download management** — the 7 baseline tools (`list/add/pause/resume/remove/
  start_queue/stop_queue`) plus queue/scheduler control as specced in Phase 7.
- **Browser** — drive the in-app browser (`:feature-browser` engine): open/navigate,
  extract download links and media. Exact browser tool list defined in Phase 7 spec.
- **No settings access via remote/MCP** (unchanged) — the AI can never change
  settings or its own permissions.

## Permissions — user selects in Settings (owner decision 2026-11-26)
Settings gets an AI-access section with **per-category toggles** the user controls:
Browser, Download management, etc. (full category list in Phase 7 spec).
- Everything default OFF; MCP itself default OFF + auto-off timer (unchanged).
- A tool only runs if its category toggle is ON; otherwise the call is refused.
- The AI cannot change these toggles — only the user, in the app.
- Sensitive actions keep their guards: remove deletes files only on explicit
  instruction; running download paused first. Audit log records every AI action.

## Tools (7 baseline, per Rev 3 docs)
`list_downloads`, `add_download`, `pause_downloads`, `resume_downloads`,
`remove_downloads` (deletes files only on explicit instruction; running download paused first),
`start_queue`, `stop_queue`. **No settings access via remote/MCP.**

## Security
- MCP default OFF + auto-off timer.
- Per-device token; pairing key single-use.
- Rate limits, audit log, Origin/Host validation on the relay.
- Relay can see traffic (no E2E yet — later hardening).
- HTTPS/WSS only. Private-address binding for LAN mode.

## Build plan (in order)
1. Relay: Worker + DO — echo first, then pairing + message forwarding.
2. Phone: NEW separate MCP module (`:mcp` candidate) — MCP server + relay WebSocket client + pairing + tool registry + permission checks + audit log.
3. Pairing UI: link/key/QR generate + connected state + disconnect.
4. Wire the 7 download tools to `DownloadCommands` + browser tools to `:feature-browser`.
5. Security layer: token, auto-off, rate limit, audit log.
6. Testing: local relay + MCP Inspector end-to-end; harness scenarios for dropped/reset connections.
7. Phase 7 spec + docs update.

## Why a relay is unavoidable (owner question 2026-11-26)
Phone is on a private IP behind NAT — cloud Muse cannot reach it directly.
A public endpoint must exist. Alternatives to building our own relay:
managed realtime (Supabase Realtime / Firebase / Ably) — no server to build,
but third-party dependency, their limits/pricing, traffic passes through them.
Decision: own Cloudflare relay (free at Alpha scale, $5/mo later).
LAN-only direct connect works only on the same Wi-Fi (Claude Code etc.) —
never for cloud Muse. Port forwarding is not viable (CGNAT on mobile data,
security risk).

## Other AI clients (owner question 2026-11-26, verified via web research)
MCP is an open protocol — the same relay serves any MCP client, not just Muse.
- **ChatGPT: YES, but with 2 catches.** Remote MCP via web → Plugins → "Add custom
  MCP server" (or Developer mode), Streamable HTTP/SSE, remote HTTPS only.
  Catch 1 — plans: custom MCP on Plus/Pro/Business/Enterprise/Edu, NOT Free/Go;
  full write actions (pause/add/remove) only on Business/Enterprise/Edu per
  OpenAI help center — Plus/Pro are read/fetch-only. Catch 2 — auth: ChatGPT
  CANNOT send a fixed API key or custom headers (OAuth or no-auth only), so our
  link+key does NOT work directly — the relay needs an OAuth bridge (PKCE S256,
  CIMD/DCR, redirect `chatgpt.com/connector_platform_oauth_redirect`,
  `offline_access` for refresh tokens). Also: custom MCP servers cannot be added
  from ChatGPT mobile apps — web only.
- **Muse: link+key works directly** (per-device token in header) — simplest path.
- **Other MCP clients** (Cursor, VS Code Copilot, Codex, Gemini CLI, Claude web/
  desktop): same relay URL; auth support varies (Claude supports static headers
  beta + OAuth).
- **No AI at all: in-app assistant (v2)** — PARKED with the local-LLM drop below;
  no engine now. Only if the owner revives it.

## Local LLM option — ❌ DROPPED by owner (2026-11-26)
Owner: "Dfa kro ye ni chahiye. Mcp system hi theek hai." Do NOT pursue on-device
LLM or the v2 in-app assistant. MCP (Muse-connect via relay) is the only AI
path. (Research done 2026-11-26 for reference: Qwen2.5-1.5B-Instruct Q4 ~1 GB
via LiteRT-LM/llama.cpp was the recommendation; rules-first hybrid; 6 GB RAM
gate; optional Wi-Fi download — all parked, not to be built.)

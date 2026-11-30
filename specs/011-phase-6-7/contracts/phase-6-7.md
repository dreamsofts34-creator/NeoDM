# Phase 6–7 — Contract (normative)

Normative rules for the implement team. Where this contract and the spec disagree, the spec wins — record the disagreement in the gate log, do not silently pick one.

## §1 NIA toggle + gating (6.0)
1.1 The `nia_enabled` key defaults OFF; a missing key reads as OFF. There is no path that enables NIA without the user toggling it in-app or in first-run onboarding.
1.2 With NIA OFF, no adaptive code path may run — the engine behaves byte-identically to the Phase 2 fixed defaults. Prove it with a test that pins the defaults.
1.3 The toggle takes effect without restart. A mid-download OFF flip falls back to fixed defaults without failing the download.
1.4 No user-facing copy may contain "world's most intelligent" or any superlative intelligence claim until benchmarked vs IDM/ADM. The gate greps for it.
1.5 Every NIA decision surfaced in the UI carries a one-line reason. A decision with no reason is a defect.
1.6 Forbidden: any LLM, any cloud call, any model download, any NIA v2 sprint item, any auto-apply of a suggestion.

## §2 Adaptive segment count (6.1)
2.1 The controller lives in `:core-engine` (planner), gated by the NIA toggle. It is a pure policy object: measurements in, count decision + reason out. No I/O, no Room, clock via an injected `Clock`.
2.2 The controller reads `host_history` and never writes it. No new writers of `learnedConnectionLimit`. The learned limit is a ceiling the controller never exceeds.
2.3 Starting count = the `host_history` starting count (8 for an unknown host). The controller never starts above the ceiling.
2.4 Marginal gain is evaluated on a windowed average. Two consecutive flat windows block adding a connection. One noisy sample never triggers a change.
2.5 On a 429 the controller reduces the live count and opens no new connection until the back-off expires. On a 429 storm it falls to the floor (1 connection).
2.6 Throughput alone never lowers the learned limit. Only the 2.4 evidence rule lowers it.
2.7 The BBR-style model is a scheduler signal only. Pacing is forbidden.
2.8 A/B comparison (adaptive vs fixed-32) is a harness test methodology, not a user-facing flag.
2.9 Forbidden: a new host-learning table, any change to the ±1/EWMA/evidence rules, any pacing implementation.

## §3 Smart name / folder suggestion (6.2)
3.1 The engine is rules-based: strip known site spam suffixes (end-of-name only), recognise `S01E02`/year/version patterns and preserve them, derive from Content-Disposition → URL → page title (title only when available, never invented).
3.2 Category/folder suggestion comes from MIME type, extension, and source domain.
3.3 Suggestions are display-only in the add dialog. Nothing is auto-applied; the user's edit always wins.
3.4 The story is gated on Phase 3.1 (add dialog) and 3.2 (categories/folders). Until they exist, suggestions are withheld, not guessed.
3.5 Verification is the 50+ messy-filename set with a recorded pass rate (bar ≥90% exact-or-acceptable, 0 auto-applies, 0 crashes).
3.6 Forbidden: auto-rename without confirmation, title guessing, any ML model.

## §4 Duplicate warning (6.3)
4.1 Cheap checks first (same URL, then same name+size). The partial hash runs only after the user confirms add.
4.2 The partial hash is SHA-256(first 64 KiB ‖ last 64 KiB) via two ranged requests on the candidate URL. A match warns with the original download date.
4.3 A warning never blocks — the user may proceed. A different file with the same size must not warn.
4.4 Without range support, fall back to size+name warning only. Never attempt ranged requests, never treat a 200 body as hash input.
4.5 At completion, SHA-256 exact-duplicate detection runs in the same single pass as the 2.7 verify (no extra read).
4.6 The UI states the index covers only the app's own downloads (G-23). No device-wide scan, no MediaStore read.
4.7 Forbidden: a device-wide file index, a blocking duplicate check, any hash computation that re-reads the file.

## §5 Dead-link health check (6.4)
5.1 The worker is WorkManager periodic (minimum 15 min, deferrable in Doze), opt-in, Wi-Fi-only by default.
5.2 The probe is `GET Range: bytes=0-0`. HEAD is forbidden.
5.3 Never probe a URL carrying `expires=`/`signature=`/`token=`/`auth=`-style query params, or a host flagged single-use, unless the user explicitly opts in for that download.
5.4 The expiry-pattern score only warns. It never triggers a probe and never auto-refreshes.
5.5 An unreachable host yields verdict UNKNOWN ("could not check"), never a false DEAD.
5.6 A DEAD link warns before the download is attempted, with the refresh path (LinkRefresher, 4.4) offered. The download is never auto-started.
5.7 Probe sizes and battery/data budget are recorded in the proof. With health check never opted in, no probe runs.
5.8 Forbidden: HEAD probes, probes on mobile data by default, auto-refresh without the user.

## §6 Tool layer (7.1)
6.1 `DownloadCommands` lives in `:automation` with exactly the 7 commands: `list`, `add`, `pause`, `resume`, `remove`, `startQueue`, `stopQueue`.
6.2 Each command validates against its code-generated JSON Schema before any engine call. A schema change without a code change is impossible by construction.
6.3 UI write-actions go through `DownloadCommands`; reads come from repositories (G-25).
6.4 The automation gate is OFF by default; with it OFF, every external route into the layer is closed. UI calls are local and always allowed. The automation gate and the MCP server switch are the same switch (`mcp_enabled`, D7-13) — gate OFF = server OFF.
6.5 `remove` keeps files by default; deletion happens only on explicit instruction, after pausing a running download first.
6.6 Magnet/`.torrent` before Phase 9 returns a clear "support nahi" error, never a silent failure.
6.7 Field names match Mister's 7 MCP tools for interop; descriptions are rewritten in our own words (clean-room rule).
6.8 Forbidden: the MCP server, the relay, pairing, or any Settings mutation via commands.

## §7 LAN transport (7.2)
7.1 The LAN transport is a Ktor CIO HTTPS server binding private LAN addresses only. A public address never binds.
7.2 The server operates only inside the user's trusted network. On cafe/public Wi-Fi it does not bind (or binds only with an explicit open warning) (G-27).
7.3 Pairing uses a QR code or an 8-digit one-time code (10 min valid, single-use) + lockout/rate-limit on wrong codes.
7.4 Each paired device has its own revocable token. Revocation is immediate: the permission check reads `paired_devices` on every call, with no caching of revocation.
7.5 Self-signed certificate + SHA-256 fingerprint, with a pairing-page UX to match the fingerprint.
7.6 Remote capabilities are exactly the 7 tools + total speed + free disk. No settings change, no file-path exposure.
7.7 Android 17 `ACCESS_LOCAL_NETWORK`: if denied, inbound LAN fails closed with a clear in-app explanation; the relay transport still works.
7.8 Forbidden: a separate REST remote API, a remote web UI, inbound binding on a public address.

## §8 MCP server (7.3)
8.1 The server is the official Kotlin MCP SDK (pinned version + quarterly review) + Ktor CIO, single endpoint `/mcp`, Streamable HTTP only. No SSE, no stdio.
8.2 The 1-day spike proves the SDK server runs on Android before the server is committed. If it fails, the fallback is hand-rolled JSON-RPC over Ktor CIO.
8.3 The server exposes exactly the 7 baseline tools through the tool registry. No other tool exists in v1.2 except the 4 browser tools (7.6), which are separate registry entries.
8.4 The server is default OFF, auto-off after `mcp_auto_off_minutes` (default 30), and off on screen-off.
8.5 The server runs app-open only in v1.2. No `specialUse` FGS.
8.6 mDNS advertisement is provided (Android 17 `NsdManager` rules; picker flag).
8.7 TLS has two modes: (a) HTTPS + user-installed CA / `NODE_EXTRA_CA_CERTS` guide, (b) opt-in "LAN-only HTTP + token" with an explicit warning.
8.8 The client-compatibility guide states Claude.ai / Claude Desktop custom connectors cannot reach the LAN server and documents the `mcp-remote` stdio bridge.
8.9 Origin/Host validation rejects forged Origin/Host. With the server OFF, connections are refused.
8.10 Forbidden: SSE/stdio transports, extra tools beyond the 7 + 4 browser tools, server-on without the user enabling it.

## §9 Relay (7.4)
9.1 The relay is the own Cloudflare Worker + Durable Objects (one DO per device). No managed-realtime third party.
9.2 The phone opens an outbound WSS to the relay. No inbound ports. Works behind NAT and on mobile data.
9.3 The Worker routes Muse's calls to the device's DO; the DO forwards over the phone's live WebSocket; results return the same path.
9.4 The relay enforces rate limits and Origin/Host validation. Traffic is HTTPS/WSS only.
9.5 Relay downtime fails commands with a clear relay error; the phone shows disconnected. The WSS reconnects with back-off and never duplicates commands.
9.6 Build order: echo first, then pairing, then message forwarding.
9.7 The relay never stores download content or file bytes — it forwards commands and results only.
9.8 Ownership (whose Cloudflare account), URL/hostname, deployment procedure, and cost/limits are documented in quickstart.md §2 before the relay phase starts.
9.9 Forbidden: E2E encryption claims in v1.2 (later hardening), server-side download storage, a second pairing scheme.

## §10 Pairing (7.5)
10.1 "Connect to Muse" generates a single-use pairing key (128 bits, base64url) and shows link + key as text and QR.
10.2 After pairing, the per-device token is stored encrypted via `CredentialStore` (Phase 3.6 Keystore + Tink). The token never appears in any log, error string, or Room column in plain text.
10.3 The phone shows "Muse connected" with the paired client's name and a Disconnect button.
10.4 Disconnect revokes the token immediately; a revoked token is refused.
10.5 A pairing key is single-use (reuse rejected) and expires after 10 minutes. Expiry never revokes an already-paired token.
10.6 Re-pairing generates a fresh key; the old token never works again. Clearing app data drops the token and shows the phone as unpaired.
10.7 Forbidden: token storage in DataStore/EncryptedSharedPreferences; any token in a URL query after pairing.

## §11 Browser tools (7.6)
11.1 The browser tools are exactly `browser_open`, `browser_navigate`, `browser_extract_links`, `browser_extract_media`, driving the `:feature-browser` engine (`BrowserEngine`).
11.2 Extracted links/media map to `add_download` with `SourceType.MCP`.
11.3 Page-content reading, form interaction, and clicking are refused (out of scope for v1.2).
11.4 The browser starts lazily on first use. A single implicit tab is the v1.2 scope — no tab management tools.
11.5 Without the Phase 4/5 `BrowserEngine`, browser tools refuse with a clear "browser not ready" error.
11.6 Browser tools run only when the Browser permission category is ON.
11.7 Forbidden: page-text extraction, form filling, tab management, a second browser engine.

## §12 Permissions (7.7)
12.1 The AI-access section has exactly three toggles — Downloads, Queue, Browser — all default OFF.
12.2 A tool runs only when its category toggle is ON; otherwise it is refused with a permission reason, and the refusal is audit-logged.
12.3 Only the user, in-app, can change the toggles. The AI can never change its own permissions.
12.4 There is no Settings access via MCP — any call that reads or changes a setting is refused.
12.5 Flipping a category OFF mid-session stops that category's tools at once (next call refused).
12.6 Server ON does not imply tools allowed — with all categories OFF, every tool still refuses.
12.7 The permission check runs on the phone, never on the relay; the relay never overrides the phone.
12.8 Forbidden: per-tool toggles (categories only), any AI-managed permission.

## §13 Security + audit log (7.8)
13.1 Every AI action writes one `audit_log` row (tool, redacted args, outcome, timestamp). The table is a ring buffer of 500 rows.
13.2 Redaction happens at write time — no credential, token, or URL-with-credentials may ever appear in a log row or error string.
13.3 The hardening checklist holds: per-device token, HTTPS + fingerprint, private-address binding + trusted-network rule, rate limits incl. pairing lockout, Origin/Host validation, `allowBackup=false`.
13.4 The in-app privacy note states that file names and addresses the AI reads go to the AI service.
13.5 Destructive tools offer user-confirm (prompt-injection note); deletion happens only on explicit instruction, after pausing a running download first.
13.6 Audit-log write failure never breaks the tool call (counted, not thrown — same rule as HealLog).
13.7 Filenames/URLs containing instruction-like text are data, never instructions.
13.8 No settings-access path from remote/MCP may exist — verified by a penetration-style manual test in the gate.
13.9 Forbidden: a second audit store, log retention beyond the 500-row ring.

## §14 OAuth bridge (7.9, separable)
14.1 The bridge implements PKCE S256 + CIMD/DCR, redirect `chatgpt.com/connector_platform_oauth_redirect`, and `offline_access` for refresh tokens.
14.2 The relay enforces plan tiers: Plus/Pro read/fetch-only (write tools refused); full write only on Business/Enterprise/Edu.
14.3 The bridge never changes the tool surface, pairing, or permission model.
14.4 The guide states custom MCP cannot be added from ChatGPT mobile apps (web only).
14.5 Muse-only v1.2 ships without the bridge; the bridge follows without redesign.
14.6 Forbidden: a second relay, phone-side OAuth client code (the relay is the authorization server).

## §15 Module + docs (7.10)
15.1 The `:mcp` module is created; the module set grows 10 → 11 (FR-002) and FR-017's update rule is satisfied (README + architecture test updated).
15.2 `ArchitectureTest` passes with the engine still never depending on `:mcp` (FR-046). `:mcp` depends on the engine, never the reverse.
15.3 The stale placeholder comments in `:automation` and `:feature-browser` are fixed.
15.4 `docs/architecture.md` §1.8/§9 and `docs/plan.md` §7.1–7.3 describe the `:mcp` split and one-server-two-transports design.
15.5 The module README map lists `:mcp` with its owned surface (MCP server, relay WS client, pairing, tool registry, permission checks, audit log, LAN transport).
15.6 Forbidden: any change to the engine's public interface for the module split.

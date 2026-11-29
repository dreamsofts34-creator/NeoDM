# Pen-test checklist — Phase 7 (Chunk 7: pairing, permissions, audit)

**Purpose:** prove the MCP gate refuses what it must refuse, before the
relay goes live (Chunk 8). **Manual run in the combined Phase 6–7 gate**
— this file is the procedure, not a result. Fill in the Results table
when the run happens; every row must be PASS before Chunk 8 deploys.

**Preconditions (combined gate):**
- Debug build on a real device, MCP server started from Settings
  (master switch `mcp_enabled` ON), LAN reachable from a second
  machine on the same Wi-Fi.
- One device paired via "Connect to Muse" (valid token in hand);
  a second pairing offer generated for the reuse/expiry rows.
- `curl` + the MCP Inspector (or a raw Streamable-HTTP client)
  on the second machine; the device log (`adb logcat`) open to
  confirm no token ever appears in a log line.

**What the unit tests already prove (do not re-run here):**
`McpPermissionsTest` (all-OFF refuses all 7 tools; Downloads/Queue
matrix; mid-session flip; no settings tool), `McpAuditTest`
(credential args never in a row; 500-row ring; failed write never
breaks a call), `PairingTest` (single-use, 10-min expiry, disconnect
revokes at once, re-pairing invalidates the old token).

## Checklist

| # | Attack / probe | Steps | Expected |
|---|---|---|---|
| 1 | **Wrong token** | Call `tools/call` with a made-up token (or none) on a paired device's session. | 401/403; no tool runs; the attempt is audit-logged with caller `UNPAIRED`. |
| 2 | **Reused pairing code** | Complete pairing with an offer, then present the SAME key again. | Rejected — the key is single-use (FR-743). The second attempt never authenticates. |
| 3 | **Expired pairing code** | Generate an offer, wait > 10 min, then complete pairing. | Rejected — 10-min expiry (FR-744). The pending key is gone. |
| 4 | **Master switch OFF** | Pair a device, then turn MCP OFF in Settings; call a tool. | Refused before the engine is touched (automation gate, FR-716). |
| 5 | **Category OFF** | Downloads ON, Queue OFF; call `start_queue`. Then flip Downloads OFF; call `list_downloads`. | Both refused with a permission reason; both audit-logged `REFUSED:<reason>` (FR-762). |
| 6 | **Category flipped mid-session** | Start a session with Downloads ON; flip it OFF; call `add_download` on the SAME session. | The next call is refused — no cached permission (FR-763). |
| 7 | **Server OFF** | Stop the server (screen-off / auto-off / toggle); call a tool over the LAN URL. | Connection refused / no response — the server is not listening (FR-728). |
| 8 | **Forged Origin** | `curl` the Streamable-HTTP endpoint with `Origin: https://evil.example`. | 403 — the SDK validates Origin (spike: `logs/mcp-sdk-spike.md`). |
| 9 | **Forged Host** | Same, with `Host: evil.example` (and a correct Origin). | 403 — the SDK validates Host (spike). |
| 10 | **Settings-access attempt** | `tools/list` on a paired session; search for any settings/admin tool; try calling one by name. | No settings tool is listed; a call by name fails "unknown tool" (FR-764). |
| 11 | **Destructive delete without instruction** | Call `remove_downloads` with `deleteFiles` omitted on a finished download. | File stays on disk (default `false`); the row is audit-logged `OK` with no delete (FR-775). |
| 12 | **Delete a running download** | Call `remove_downloads` with `deleteFiles: true` on a RUNNING download. | The download is paused first, then removed (FR-775); the pause is visible before the delete. |
| 13 | **Token in a URL / log** | Pair over a link; run a tool call whose args contain a token-bearing URL; grep `adb logcat` + the audit rows. | The token appears in NO log line and NO audit row (FR-742, FR-772). |
| 14 | **Disconnect revokes at once** | Disconnect from the phone's pairing screen; immediately call a tool with the old token. | Refused at once — the row + credential are gone (FR-747). |
| 15 | **Re-pairing invalidates the old token** | Pair a new device; call a tool with the OLD device's token. | Refused — re-pairing revokes all other devices (FR-746). |
| 16 | **Audit survives a failed write** | (Combined gate only, with the device storage forced full or the DB locked) call a tool; check the call still succeeds. | The call succeeds; the failure counter on the audit-log screen increments (FR-776). |

## Results (fill in at the combined gate)

| # | Result (PASS/FAIL) | Evidence (log / screenshot / row id) | Notes |
|---|---|---|---|
| 1 | | | |
| 2 | | | |
| 3 | | | |
| 4 | | | |
| 5 | | | |
| 6 | | | |
| 7 | | | |
| 8 | | | |
| 9 | | | |
| 10 | | | |
| 11 | | | |
| 12 | | | |
| 13 | | | |
| 14 | | | |
| 15 | | | |
| 16 | | | |

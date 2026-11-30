# Data Safety Form — Draft (spec 012, US-8.8 / FR-821)

**Date:** 2026-11-30 | **Lane:** 8.3/8.5 (T031) | **Status:** DRAFT for the
Play Console form — not yet submitted. Reviewed against the permissions
audit (T030, `play-permissions-audit.md`): every permission that touches
user data maps to a declared data type below; no data type the app
touches is missing.

**Grounding:** no analytics SDK, no crash SDK, no ads SDK, and no billing
SDK is present in the version catalog (grep 2026-11-30). Data leaves the
device only in the four ways listed in §2. Everything else is stored
locally in Room / DataStore / app-private storage and never leaves the
device.

## 1. Top-level answers (Play's questions)

| Question | Answer |
|---|---|
| Does the app collect or share any of the required user data types? | **Yes** — the types in §2. |
| Is all of the user data collected by the app encrypted in transit? | **Yes** — downloads use the host's HTTPS where the host offers it; MCP/remote traffic is TLS (relay WSS / LAN HTTPS). Plain-HTTP downloads are the user's explicit choice of host; the bytes are the file the user asked for, not app telemetry. |
| Does the app provide a way for users to request that their data be deleted? | **Yes** — all local data (history, queue, settings) is deleted in-app (clear history / clear data); nothing is held on a Dreamsofts server, so there is nothing server-side to delete. |
| Does the app collect data from children? | **No.** |

## 2. Data types collected / shared / sent

Play's categories. "Collected" = the app reads it; "shared" = it goes to
a third party. Nothing is sold, and nothing goes to a data broker.

### App activity — App interactions, Other actions

| Field | Collected | Shared | Purpose |
|---|---|---|---|
| Download history (URLs, file names, sizes, hashes, states) | Yes — stored locally in Room | No | The product itself: show the queue, resume downloads, publish finished files. Never leaves the device except as §2.4/§2.5. |
| In-app browser history / visited URLs | Yes — stored locally | No | Browser history + back/forward. Never leaves the device. |

### App info and performance — Crash logs, Diagnostics

| Field | Collected | Shared | Purpose |
|---|---|---|---|
| Crash logs / ANR (via Play vitals) | Yes — by Google Play, from the first beta | Yes — to Google Play (Play Console) | Crash-free-sessions record (FR-832). No in-app crash SDK exists; no crash data is sent to Dreamsofts. The in-app `crashReportingOptIn` flag exists in Settings but no reporter reads it yet — it is dormant and collects nothing. |
| Diagnostics (local heal log, Doctor reports) | Yes — stored locally | No | Self-heal + diagnostics export the user triggers. The export is a file the user chooses to share; the app never uploads it. |

### Device or other IDs — Device or other IDs

| Field | Collected | Shared | Purpose |
|---|---|---|---|
| Device ID / advertising ID | **No** | **No** | The app reads no device identifier and no advertising ID. |

### Personal info — Name, Email, Address, Phone, Other personal info

| Field | Collected | Shared | Purpose |
|---|---|---|---|
| Name / email / address / phone | **No** | **No** | The app has no account, no sign-in, and never asks for personal info. |

### Files and docs — Files and docs

| Field | Collected | Shared | Purpose |
|---|---|---|---|
| Files the user downloads | Yes — the file bytes the user asked for | Yes — to the host the user chose (§2.4) | The product itself. The request (URL, Range) goes to the host serving the file. |
| File names the AI service reads (MCP/remote, v1.2) | Yes — when the user connects Muse | Yes — to the AI service (§2.5) | Remote control: Muse lists/adds/pauses downloads. Opt-in, default OFF, user-paired. In-app wording: "File names and addresses Muse reads go to the AI service." |

### Location — Approximate / Precise location

| Field | Collected | Shared | Purpose |
|---|---|---|---|
| Precise / approximate location | **Only when a website asks** | Yes — to that website, only if the user grants it | In-app browser site permission (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`). The app itself never reads location; a website the user visits can request it, and the user grants or denies per site. If never granted, nothing is collected. |

### Audio — Voice or sound recordings; Photos and videos — Photos / Videos

| Field | Collected | Shared | Purpose |
|---|---|---|---|
| Camera / microphone (in-app browser) | **Only when a website asks** | Yes — to that website, only if the user grants it | Browser site permissions (`CAMERA`, `RECORD_AUDIO`). The app itself never records audio or takes photos; a website can request access and the user grants or denies per site. |

### Messages, Contacts, Calendar, Health — all

| Field | Collected | Shared | Purpose |
|---|---|---|---|
| Messages / contacts / calendar / health data | **No** | **No** | The app never touches these. |

## 3. The four ways data leaves the device (plain words)

1. **To the host the user downloads from.** The URL + Range request goes
   to the host serving the file. That is the download itself.
2. **To the AI service, only when the user connects Muse (v1.2).**
   "File names and addresses Muse reads go to the AI service." Opt-in,
   default OFF, paired by the user in-app.
3. **To a website the user visits in the in-app browser, only what the
   user grants.** Camera / microphone / location only when a site asks
   and the user allows it, per site.
4. **To Google Play (crash reports only).** Crash/ANR data goes to Play
   vitals from the first beta. Nothing goes to Dreamsofts.

## 4. v2 — torrent peer traffic (NOT in this release)

When torrent ships (v2, behind the `torrent_enabled` flag, default OFF),
peers in a torrent swarm will see the torrent info-hash and the user's
IP address — that is inherent to BitTorrent. Tracker announces go to the
tracker's host. Seeding is OFF by default (no upload traffic after
completion). This section is declared here so the form is updated at the
v2 release; it is **not** collected or shared by the Alpha/v1.0 build.

## 5. Review against the audit (T030 cross-check)

| Audit permission | Data type above | Match |
|---|---|---|
| `INTERNET` | §2 files + §3.1 (host traffic) | Yes |
| `ACCESS_NETWORK_STATE` | No user data (network state only) | N/A — no data type |
| `FOREGROUND_SERVICE_DATA_SYNC` | No user data (download execution) | N/A — no data type |
| `CAMERA` / `RECORD_AUDIO` | §2 camera/microphone (per-site grant) | Yes |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | §2 location (per-site grant) | Yes |
| `POST_NOTIFICATIONS` | No user data | N/A |
| `RECEIVE_BOOT_COMPLETED` / `RUN_USER_INITIATED_JOBS` / `SCHEDULE_EXACT_ALARM` | No user data | N/A |
| MCP/remote (no permission) | §2 file names to the AI service | Yes — declared although no permission gates it |

**Verdict:** every data type the app touches is declared; no data type
is missing from the form. The form is ready to be copied into the Play
Console when the Play account exists (OQ-1 — the account decision
blocks the submission, not the form).

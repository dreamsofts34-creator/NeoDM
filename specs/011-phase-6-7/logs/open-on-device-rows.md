# Open on-device rows (SC-7.11, T099)

**Date**: 2026-11-29 (combined Phase 6–7 gate) · **Owner rule** (2026-11-26): all verification happens on the owner's side — the owner tests on his own device after the full plan is built. No APK is sent for phone testing until the full plan is built, and no intermediate build is ever put on his phone.

Every row below is OPEN because it needs a real phone (or two), a real network, or a real power event that no JVM/Robolectric/harness run can produce. Nothing here is claimed as done. Phase 8.2 owns the on-device gate; the rows carry forward from Phases 2–7.

## Rows from Phases 6–7 (this spec)

| # | Row | Needs (device / Android) | Why a phone is required |
|---|---|---|---|
| 1 | Two-phone LAN test (7.2) | Second phone + laptop (Claude Code) | QR pair → add → pause → remove across two real devices on one LAN; mDNS + self-signed TLS + fingerprint trust cannot be proven by one JVM. |
| 2 | Real Muse-through-relay test (7.4) | Owner's phone on **mobile data** (NAT, no Wi-Fi) | Phone outbound WSS to the relay + one Durable Object per device + Muse driving the 7 tools in plain words; the relay has no deployed hostname yet (FR-738 open), so this row is blocked on the relay deploy too. |
| 3 | Public-Wi-Fi / captive-portal trusted-network behaviour (7.2) | Phone on a real public Wi-Fi (captive portal) | Trusted-network detection against a real portal; the harness has no portal. |
| 4 | 6.1 A/B on a real weak host (not localhost) | Phone on a slow real host | Adaptive vs fixed-32 segment counts, errors + time; localhost is too fast to separate them. |
| 5 | 6.4 on a real phone | Phone, real Doze + battery | Doze deferral, Wi-Fi-only behaviour, battery budget of the health checker; WorkManager/Doze cannot be proven on the JVM. |
| 6 | MCP Inspector + Claude Code end-to-end (7.3/7.4) | Laptop + phone + deployed relay | Inspector + Claude Code call all 7 tools over the relay; negatives (wrong token, reused code, gate OFF, category OFF, server off) all refuse. Blocked on FR-738 (relay hostname). |
| 7 | MCP server + NIA toggle stay OFF after reboot | Phone, reboot | Neither may auto-start; the owner enables them by hand. |

## Carried rows (Phases 2–5, still open)

| # | Row | Needs | Why a phone is required |
|---|---|---|---|
| 8 | True kill -9 / reboot (2.3) | Phone, literal `kill -9` + true power-cycle | Crash-safe recovery: a `RUNNING` download must rest at `PAUSED` after a real kill/reboot (T048 option B); a JVM kill is not the same as the OS killing the app. |
| 9 | LOW-tier bound (2.x) | Low-end phone (or LOW tier forced) | Segment/connection ceilings on a genuinely constrained device; the harness cannot emulate device-tier memory pressure. |
| 10 | 1 GiB benchmark (2.1/2.2/2.3) | Phone, 1 GiB file | Full-size throughput + memory on device; not re-run under delta testing until the on-device gate. |
| 11 | SC-5.3 pause playback on-device | Phone | Pause/resume timing on a real device (the harness leg is green; playback is the proof). |
| 12 | Portal-transfer resume stall playback | Phone | The stall is a known intermittent (reproduced twice historically, not reproduced in the lab since); only a real portal transfer on device can close it. |
| 13 | Eight-connections timing on device | Phone | Wall-clock speedup assertion is host-sensitive (it flipped pass→fail between two identical gate runs on this VM); the device is the arbiter. |

## Not on-device rows (closed in the lab — for contrast)

- SC-003a/b connection counts, FTPS, proxy fail-fast legs, SpeedLimiter stored-caps: closed in this gate (PEM fix + isolated runs). The five proxy **data-transfer** legs are NOT closed — they fail in this VM for an environmental reason (sandbox TCP egress policy intercepts proxied transfers; see `proof.md` §4) and must be re-run on the VPS or CI, where that policy does not apply. That re-run is a lab run, not a phone row.

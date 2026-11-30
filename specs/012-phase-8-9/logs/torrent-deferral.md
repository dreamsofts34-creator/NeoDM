# Torrent deferral — owner decision (2026-11-30 09:24 PKT)

Owner: "Torrent ko. Abhi k liye skip krdo, ye alpha release k baad dekh len ge."

- **Deferred:** 9.1 decision gate (T049–T054) + 9.2 torrent engine (T055–T080) — 32 tasks.
- **Revisit:** after the Alpha release. The v5→v6 Room migration (9.2) is deferred with it; no migration lands in Phase 8.
- **Not done, not dropped:** the tasks stay unticked in tasks.md (they are deferred, not complete). Do not tick them.
- **Alpha scope now:** 8.1 (T001–T020) + T037–T040 + 8.2 on-device gate (T043–T048) + combined 8–9 verification gate + proof + final push to main + CI.
- **Consistent with the release train:** torrent was always v2 (Alpha → v1.0 → v1.1 → v1.2 → v2 torrent), so deferring it past Alpha changes no release-train commitment.

## Device gate — owner-handled (2026-11-30 09:27 PKT)

Owner: "Device gate ki fikr tum ne ni krni" + "Build krke release dedo baki ma khud dekh longa" + "Sara coding complete krke."

- **Order:** complete ALL coding first, THEN build the release and hand it over. No release build from a half-edited tree.
- **Device gate (8.2, T043–T048) + device checks (T039, T040) are OWNER-HANDLED.** The owner tests on his own device and runs the gate himself. Do not block the handover on them and do not chase him for device results.
- **Agent scope for Alpha:** 8.1 coding (T001–T020) + T038 edge-to-edge fix (code) + T037 16 KB check (needs the release AAB) + release build (assembleRelease/bundleRelease, dev-signed) + handover. Push to main + CI wait for the owner's device verdict (the gate is his).

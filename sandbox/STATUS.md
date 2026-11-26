# Sandbox STATUS (Project Neo / NeoDM local build sandbox)

Last updated: 2026-11-26 ~09:05 PKT — Sandbox Builder started.

## Goal
Local virtual-environment sandbox on this VM where the NeoDM project can be
built and tested, so more bugs get caught locally instead of only via GitHub
Actions CI.

## Known blocker (to beat)
Gradle cannot run on this VM: Java loopback traffic is corrupted (test sent
byte 42, received 109; Python loopback intact) and Java HTTPS through the
proxy fails in HttpURLConnection.doTunneling. Even `gradle --no-daemon`
fails with the daemon IPC error.

## Progress
- [x] Task started; reading earlier verification scripts (~/toolchain-scratch/verify-java, verify-gradle).
- [ ] Re-confirm blocker with minimal Java loopback test.
- [ ] Investigate why (LD_PRELOAD, JVM opts, iptables/nft, /etc/hosts, IPv4 vs IPv6, proxy vars).
- [ ] Try mitigations + sandbox approaches (systemd-nspawn first).
- [ ] Success = `gradle --version` works AND real NeoDM build completes in sandbox.
- [ ] If success: save reproducible setup + run full local check, report bugs found.
- [ ] If failure: report exactly what was tried + evidence; CI remains only build path.

## Current state
Investigating. Nothing built yet.

# Open on-device rows — Phases 4–5 (gate record, T151)

Everything in this file is OPEN after the Phase 5 verification gate
(2026-11-28; the Phase 3+4 gate's rows carried forward, plus the
Phase 5 rows below). WebView behaviour is never proven by the
JVM/harness gate (spec 010 quickstart §3). Only a phone proves what
a phone does. The owner tests on his device after the full plan
(owner rule).

Reference device: a low-end Android phone, ≈2 GB RAM, A53-class
SoC, Android 14 (API 34) unless the row says otherwise. A row is
DONE only with a measurement + evidence on that device.

## Phase 4 rows (all WebView behaviour)

### 1. SC-4.1 — tabs restore after `:browser` kill
- Needs: the reference device; kill the `:browser` process
  (force-stop / swipe-away), reopen.
- Why a phone: the JVM gate proves the tab state machine
  (`Tabs.kt`) and the persistence shape; only a real process kill
  proves the tabs come back with their URLs, history, and scroll
  state.
- Evidence needed: N tabs open → kill → reopen → same N tabs,
  same URLs, same back stacks.

### 2. SC-4.2 — incognito isolation
- Needs: the reference device.
- Why a phone: the JVM gate proves the incognito gate seam and the
  filtering in FTS/history queries; cookie/storage isolation lives
  in the real WebView profile, which Robolectric cannot host.
- Evidence needed: an incognito session leaves no cookie, no
  history row, no FTS entry, no recents entry after close.

### 3. SC-4.8 — 30 tabs, LOW tier memory
- Needs: the reference device (LOW tier), 30 tabs open.
- Why a phone: tab suspension policy (`TabSuspensionPolicy`) is
  proven as pure logic on the JVM; WebView memory per tab is a
  device property.
- Evidence needed: 30 tabs open, no OOM, suspended tabs restore
  on tap, memory within the LOW-tier budget.

### 4. SC-4.9 — 50k-history latency
- Needs: the reference device, 50,000 history rows.
- Why a phone: the JVM gate proves the query plan (`EXPLAIN QUERY
  PLAN` in `HistoryPerfTest`); wall-clock latency on flash is a
  device measurement.
- Evidence needed: history query + scroll latency on the device.

### 5. SC-4.10 — web-compat table
- Needs: the reference device, the compat site list.
- Why a phone: rendering, JS, and media behaviour differ per
  WebView version and device; the JVM gate proves only the runner
  + table shape (T145).
- Evidence needed: the table filled from the device (site × works /
  broken / notes).

### 6. SC-4.11 — intent / cert / HTTPS-only (release gate)
- Needs: the reference device; the 4.11 release gate (web-compat +
  perf + chaos) runs on-device.
- Why a phone: intent handling, certificate errors, and HTTPS-only
  enforcement involve the real WebView + real network.
- Evidence needed: the release gate run on the device, green.

### 7. SC-4.12 — bookmark round-trip on device, Autofill
- Needs: the reference device.
- Why a phone: the JVM gate proves the `browser.db` bookmark CRUD;
  Autofill is a system service.
- Evidence needed: bookmark created on the device, survives kill,
  round-trips; Autofill offers saved logins in the browser.

### 8. SC-4.13 — reader on 20 sites, lite-mode data
- Needs: the reference device, 20 sites.
- Why a phone: readability extraction quality and lite-mode data
  savings are measured against the live web on a real WebView.
- Evidence needed: reader output per site; lite-mode bytes vs
  full-page bytes.

### 9. SC-4.14 — 500-image gallery smooth on LOW tier
- Needs: the reference device (LOW tier), a 500-image gallery page.
- Why a phone: the JVM gate proves the grabber parses the gallery;
  smooth scrolling of 500 thumbnails is a device property.
- Evidence needed: the gallery scrolls without jank over the 5%
  budget on LOW tier.

### 10. SC-4.15 — release gate
- Needs: the reference device; the full 4.11 release gate.
- Evidence needed: the gate run on the device, green.

## Phase 5 rows

### 11. SC-5.3 / SC-5.4 — default-player playback
- Needs: the reference device.
- Why a phone: the JVM gate proves HLS/DASH parsing against
  recorded fixtures and the remux shape; actual playback uses the
  device player.
- Evidence needed: an extracted HLS/DASH stream plays in the
  default player with correct audio/video sync.

## Carried rows (from spec 008, joined here)

### 12. 2.0 spike measurements, 1 GiB benchmark, LOW-tier
### checkpoint bound, true kill -9 / reboot / power-cycle
- Same rows as spec 009 `logs/open-on-device-rows.md` §7–§10 —
  carried, not re-proven here. The browser/extractor work adds no
  new evidence for them.

# Settings copy review (Phase 3.6, FR-3.6-04, T049)

Owner rule (2026-11-07): no extra labels/comment lines, no long
explanations; minimal professional English.

## Reviewed 2026-11-28 (initial pass — SettingsScreen, 3.6)

| Copy | Verdict |
|---|---|
| "Speed limit" | OK — short name, no explanation. |
| "KiB/s, empty means unlimited" | OK — one short hint, states the empty state. |
| "Unlimited" / "Limit: N KiB/s" | OK — state text, not a label. |
| "Full speed when away" | OK — short name (honest-adaptation line added in T057). |
| "Proxy" / "Proxy type" / "HTTP" / "SOCKS" | OK — names only. |
| "Host" / "Port" / "Credential reference" | OK — field names only. |
| "Network" | OK — group name. |
| "Wi-Fi only" / "Allow metered" / "Charging only" / "Many connections" | OK — short names. |

## Still to review (after 3.13 / 3.14 land)

- PowerScreen sections (headers, site rules, profiles, DoH rows).
- StorageScreen auto-delete choice text (must show the choice every run,
  without an explanatory paragraph).
- Diagnostics / Help copy (3.9).
- Any `strings.xml` entry added by later stories — append-only, same rule.

## Rule applied

Every label is a short name (≤ 4 words, no `:` explanation pairs). A
row that needs a state shows the state as its own line, never as a
second label under the name.

## Second pass — 2026-11-28 ~04:10 PKT (T049, lane C)

Screens landed since the first pass: PowerScreen (3.14), StorageScreen
(3.10), DiagnosticsScreen (3.9), HelpScreen (3.9), plus the SettingsScreen
T105 rows (bandwidth profiles, DoH) and the new strings.xml entries.

- PowerScreen: one 5-word section header found ("If a file already
  exists") — shortened to "If the file exists" (4 words). All other
  labels ≤4 words. The "−"/"+" stepper texts are single glyphs, not
  copy. Conflict-policy chips derive their labels from the policy
  names ("Rename"/"Overwrite"/"Skip") — computed, not literals.
  Mirror note is one honest sentence; backup note states the
  no-secrets / never-auto-starts rule plainly.
- StorageScreen: auto-delete copy is honest ("Only completed
  downloads older than 30 days are listed.") and the button names
  its count. No hardcoded literals remain in the file.
- DiagnosticsScreen / HelpScreen: no hardcoded literals remain;
  the honest-limit line ("NeoDM cannot keep itself alive…") is in
  strings.xml.
- SettingsScreen T105 rows: "Bandwidth profiles", "Night cap
  (KiB/s)", "Night window", "Private DNS (DoH)" — all short, no
  colons, no explanations.
- Lane B's 3 hardcoded strings (DownloadDetailScreen
  contentDescriptions, SegmentMap) are still lane B's to fix — not
  re-checked here.

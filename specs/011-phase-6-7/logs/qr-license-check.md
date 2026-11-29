# QR library licence check — Phase 7.5 (T003)

**Date**: 2026-11-29 (Lane 6) | **Verified**: 2026-11-29 via Maven Central listings + mvnrepository + ZXing NOTICE

## Pin

- **Library**: `com.google.zxing:core` **3.5.4** (released Nov 11, 2025)
- **Licence**: **Apache License 2.0** — confirmed from the Maven Central artifact listing (core 3.5.4, Apache 2.0), the ZXing `core/NOTICE` (Apache License Version 2.0, January 2004), and downstream licence references (zxing-core listed as Apache License Version 2.0 in third-party licence documents).
- **Use**: QR generation only — `QRCodeWriter` → `BitMatrix` → `Bitmap` rendered manually in the app. No other ZXing artifact.
- **Do NOT add**: `com.google.zxing:javase` (Java SE `BufferedImage` helpers — not for Android).

## Record

- Pin `zxing = "3.5.4"` + `com.google.zxing:core` library entry in `gradle/libs.versions.toml` when the `:mcp` module lands (Chunk 6/7, T056/T065) — not in this lane.
- The resolved-POM re-check happens at that time (the task requires verifying from the resolved POM at implement time); this file is the licence decision, the POM check is the confirmation.
- No alternative needed: the pin passes the licence check. If the resolved POM ever disagrees with this record, the lane records the alternative instead of substituting silently.

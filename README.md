# NeoDM — Neo Download Manager

Android-only native Kotlin download manager by Dreamsofts
(`com.dreamsofts.neodm`). Clean-room reimplementation inspired by
Mister Download Manager (blueprint only — no code port, no GPL).

**No YouTube downloader, no NewPipe, no yt-dlp** — by owner decision.

## What it does

- **Fast downloads** — multi-connection segmented downloads with
  resume, retry, and crash-safe recovery.
- **In-app browser** — a Chrome-class browser in its own process,
  with download capture and link grabbing.
- **Media extractor** — HLS/DASH stream extraction from pages
  (own code only, no third-party extractors).
- **Muse-connect (MCP)** — connect an AI assistant over LAN or relay
  to manage downloads, with pairing, permissions, and an audit log.
- **NIA** — Neo Intelligence Algorithm: on-device adaptive tuning
  (off by default).

## Build

```sh
./gradlew assembleDebug      # debug APK
./gradlew assembleRelease    # release APK + AAB (dev-signed unless the owner key is set)
./gradlew testDebugUnitTest  # unit tests
```

Requires JDK 17 and Android SDK API 36 (compileSdk / targetSdk 36,
minSdk 29). The Gradle wrapper pins the Gradle version.

## Status

Alpha — **1.0.0-alpha.1** (2026-11-30). See
[`docs/CHANGELOG.md`](docs/CHANGELOG.md) for what changed.

## Docs

- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — modules,
  engine, execution model, and design principles.
- [`docs/UI-DESIGN.md`](docs/UI-DESIGN.md) — colors, type, shape,
  and components.
- [`docs/reference/`](docs/reference/) — the full design record
  (plan, architecture Rev 3, features, automation, Muse-connect
  flow, review).

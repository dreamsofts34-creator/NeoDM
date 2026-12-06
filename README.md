# NeoDM — Neo Download Manager

Android-only native Kotlin download manager by Dreamsofts
(`com.dreamsofts.neodm`). Clean-room reimplementation inspired by
Mister Download Manager (blueprint only — no code port, no GPL).

Fast segmented downloads with resume, retry and crash-safe recovery,
plus an in-app browser with download capture.

**No YouTube downloader, no NewPipe, no yt-dlp.**

## Build

```sh
./gradlew assembleDebug      # debug APK
./gradlew assembleRelease    # release APK (dev-signed)
./gradlew testDebugUnitTest  # unit tests
```

Requires JDK 17 and Android SDK API 36 (compileSdk / targetSdk 36,
minSdk 29).

## Status

Beta — **1.0.0-beta.6**. See
[`docs/CHANGELOG.md`](docs/CHANGELOG.md) for what changed.

## Docs

- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — modules,
  engine, execution model, and design principles.
- [`docs/UI-DESIGN.md`](docs/UI-DESIGN.md) — colors, type, shape,
  and components.

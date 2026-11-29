# kotlinx.serialization license check (2.12, T087)

Date: 2026-11-27. Chunk 9 of the Phase 2 combined build (spec 008).

## Question

The spec's "zero new shipped dependencies except Apache Commons Net
3.12.x for 2.9 and work-runtime for 2.8" conflicts with data-model
§1.4 + T087, which explicitly require kotlinx.serialization for the
journal snapshot. The chunk follows T087/data-model (specific beats
general) and adds `kotlinx-serialization-json` 1.9.0 + the
`org.jetbrains.kotlin.plugin.serialization` plugin (version.ref kotlin
2.4.21). This file records the license verification for that new
dependency.

## Verification (from the artifact the build actually resolved)

The sandbox compile gate resolved the dependency from Maven Central
through the sandbox proxy. The cached POM is at:

```
~/toolchain-scratch/sandbox/gradle-home/caches/modules-2/files-2.1/
  org.jetbrains.kotlinx/kotlinx-serialization-json/1.9.0/
  ae01f8e58429803ba2182a0aa0c0d47ddec48dbd/kotlinx-serialization-json-1.9.0.pom
```

Its `<licenses>` block reads:

```xml
<licenses>
  <license>
    <name>Apache-2.0</name>
    <url>https://www.apache.org/licenses/LICENSE-2.0.txt</url>
    <distribution>repo</distribution>
```

The Gradle plugin `org.jetbrains.kotlin.plugin.serialization`
(version 2.4.21, same as the Kotlin version) also resolved from the
same cache (`org.jetbrains.kotlin/kotlin-serialization/2.4.21`).

## Verdict: CLEAR

- `kotlinx-serialization-json` 1.9.0 is **Apache License 2.0** —
  permissive, no copyleft, no attribution beyond the license text
  itself. Safe to ship in NeoDM (no LICENSE-file bundling duty
  beyond the usual NOTICE practice; the dependency carries no
  additional obligations for a closed-source Play app).
- No GPL/AGPL component is introduced. The NIA v2 research's
  licence rule (GPL ideas only, never embed) is unaffected.
- The "zero new dependencies" line in spec.md is stale with respect
  to T087/data-model §1.4 — the specific requirement wins, and this
  is the only new shipped dependency this chunk adds.

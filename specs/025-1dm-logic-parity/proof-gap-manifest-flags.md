# Proof — §24 manifest flags remainder (`largeHeap` / `hardwareAccelerated`)

Spec 025, §24 row "Manifest flags" (line ~597 of `1dm-parity.md`), 2026-12-03.
Closes the remainder of the row: the F-APP-CHROME lane had already fixed the
`configChanges` part; this lane adds the two application-level flags.

## Gap (verified before the fix)

A grep of `app/src/main/AndroidManifest.xml` confirmed the manifest declared
NEITHER `android:largeHeap` NOR `android:hardwareAccelerated` (grep exit 1),
while 1DM (FEATURE_MAP §24) declares both. The checklist row stood at
"partial — 2026-12-03: `configChanges` exact on both browser activities;
`largeHeap` / `hardwareAccelerated` still to verify".

## Fix

`app/src/main/AndroidManifest.xml` — on the `<application>` element only:

```xml
android:hardwareAccelerated="true"
android:largeHeap="true"
```

(with an in-manifest comment recording the tradeoff — see below). No other
manifest element touched; no other file touched except the test, the
checklist row, and this proof file.

- `hardwareAccelerated` defaults `true` at application level since API 14,
  so declaring it is 1DM parity with no behaviour change.
- `largeHeap` defaults `false` — not declaring it was a real parity gap.
  A larger heap cap only raises the ceiling (the app uses what it needs),
  and a browser hosting WebView is exactly the case largeHeap exists for.

### largeHeap tradeoff (recorded here and in the manifest comment)

Not free: a larger heap can delay GC pauses and mask leaks that a smaller
heap would surface sooner. The owner's phone verdict (Poco M3) is the
verification step for the tradeoff — if the phone shows worse GC behaviour
or memory pressure, the flag is revisited. Nothing in this lane can verify
that on-device; the code gate only pins the declaration.

## Test

Extended the existing `ManifestConfigChangesTest` (not renamed) with one new
test, `application declares largeHeap and hardwareAccelerated exactly`,
which parses the source manifest and asserts both attributes are exactly
`"true"` on the single `<application>` element (string equality, not a
subset check). No test was weakened, deleted, or skipped.

File: `app/src/test/java/com/dreamsofts/neodm/neo/ManifestConfigChangesTest.kt`

## Verification

Scoped run only — the manifest test class:

```
./gradlew :app:testDebugUnitTest \
  --tests "com.dreamsofts.neodm.neo.ManifestConfigChangesTest" \
  -Dorg.gradle.jvmargs="-Xmx2048m" \
  -Djava.io.tmpdir=/home/hatch/workspace/tmp
JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"
```

Full log: `specs/025-1dm-logic-parity/logs/manifest-flags-run1.log`

| Run | Result | Note |
|-----|--------|------|
| Attempt 1 (00:17:16 UTC) | BUILD FAILED in 1m 10s | Journal-lock contention — daemon PID 7273 (sibling lane) held `~/.gradle/caches/journal-1` |
| Attempt 2 (00:18:47 UTC) | BUILD FAILED | Same journal-lock timeout |
| Attempt 3 (00:20:48 UTC) | BUILD FAILED in 1m 3s | Same journal-lock timeout |
| Attempt 4 (00:22:12 UTC) | BUILD FAILED | Same journal-lock timeout |
| Attempt 5 (00:25:30 UTC) | **BUILD SUCCESSFUL in 40s** | Sibling build finished; shared daemon reused |

Counts parsed from the JUnit XML with ElementTree (never regex), freshness
verified by mtime (XML mtime 2026-12-03 00:26:10 UTC, checked 00:26:15 UTC):

- `TEST-com.dreamsofts.neodm.neo.ManifestConfigChangesTest.xml`:
  **tests 2, failures 0, errors 0, skipped 0**
  - `application declares largeHeap and hardwareAccelerated exactly` — pass
  - `every browser activity declares exactly 1DM configChanges set` — pass
    (pre-existing test, still green — the manifest edit did not regress it)

## Checklist

§24 "Manifest flags" row in `specs/025-1dm-logic-parity/1dm-parity.md`
ticked to **"done — 2026-12-03"** with the largeHeap tradeoff + phone-verdict
note recorded in the row.

## Files changed

- `app/src/main/AndroidManifest.xml` — two attributes + tradeoff comment on `<application>`
- `app/src/test/java/com/dreamsofts/neodm/neo/ManifestConfigChangesTest.kt` — one new test + KDoc
- `specs/025-1dm-logic-parity/1dm-parity.md` — §24 row → done
- `specs/025-1dm-logic-parity/proof-gap-manifest-flags.md` — this file
- `specs/025-1dm-logic-parity/logs/manifest-flags-run1.log` — run log

No push to GitHub, no CI, no SSH/VPS used. Scope respected: none of the
forbidden files were touched.

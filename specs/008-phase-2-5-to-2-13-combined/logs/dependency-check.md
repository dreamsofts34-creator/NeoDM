# Dependency check (T012) — 2026-11-27

## Okio `ForwardingSource` — VERIFIED on the classpath

OkHttp BOM 5.4.0 brings Okio **3.17.0** (jar in the Gradle cache:
`com.squareup.okio:okio-jvm:3.17.0`). API verified by `javap` against that jar:

```
public abstract class okio.ForwardingSource implements okio.Source {
  public okio.ForwardingSource(okio.Source);
  public final okio.Source delegate();
  public long read(okio.Buffer, long) throws java.io.IOException;
  public okio.Timeout timeout();
  public void close() throws java.io.IOException;
}
```

No new dependency needed for the `ThrottledSource` wrap (T005).

## Apache Commons Net — PINNED 3.12.0 (spec line 3.12.x)

- Coordinate: `commons-net:commons-net:3.12.0` (Apache-2.0).
- Research.md said 3.12.0 (July 2025) was the expected latest. Verified
  2026-11-27 against the official Apache release notes
  (commons.apache.org/proper/commons-net/changes.html): **3.13.0 was released
  2026-03-15** and is now the newest stable.
- Per the task rule ("record the actual version — do not silently
  substitute") and contract §5.5 ("Apache Commons Net 3.12.x"): the pin
  stays **3.12.0**, the version inside the spec's 3.12.x line. The 3.13.0
  release is flagged here for the 2.9 implement task (T048) to confirm at
  implement time — it must not be taken silently, and it must not be taken
  without re-checking the contract line.
- License: Apache-2.0 (Apache Commons project; also shown as "Apache 2.0"
  on mvnrepository for commons-net). No license issue.

## WorkManager — PINNED 2.12.0, COORDINATE CORRECTION

- Stable release **2.12.0** (September 23, 2026), per developer.android.com
  WorkManager release notes. License: Apache-2.0 (AndroidX).
- **Correction vs research.md / tasks T012/T075 wording:** since WorkManager
  2.9.0, `androidx.work:work-runtime-ktx` is an **empty artifact** —
  `CoroutineWorker` and the other Kotlin utilities moved into the main
  `androidx.work:work-runtime` artifact. The dependency to add in T075 is
  therefore `androidx.work:work-runtime:2.12.0`, NOT `work-runtime-ktx`.
  Adding the `-ktx` artifact would add nothing. This is recorded here, not
  silently substituted.
- minSdk is not a concern: WorkManager 2.x requires minSdk 23 at most;
  NeoDM minSdk is 29.

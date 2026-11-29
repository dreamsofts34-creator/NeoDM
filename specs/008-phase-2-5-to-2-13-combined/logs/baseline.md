# Baseline (T001) — 2026-11-27 ~03:10 PKT

Command (sandbox recipe, compile checks only — no suite execution):

```
./sandbox/refresh-truststore.sh
./sandbox/run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin \
  :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin \
  :app:compileDebugKotlin assembleDebug
```

Result: **BUILD SUCCESSFUL in 1m 17s, 332 actionable tasks (31 executed, 301 up-to-date),
exit 0.** Full log: `t001-baseline.log`.

Side effect: the baseline KSP run did not regenerate the schema JSON (tasks
were up-to-date; Gradle tracks content, not mtime — a bare `touch` does not
invalidate KSP). A forced rerun (`:core-data:kspDebugKotlin --rerun-tasks`,
log `t001-ksp-forced.log`, BUILD SUCCESSFUL in 59s, 17 executed) produced the
missing v2 schema JSON, verified (version 2, `downloads` carries
`queueRetryCount`, identityHash `dd5e55586b3d8e53…`) and copied into the real
tree at `core-data/schemas/com.dreamsofts.neodm.data.NeoDMDatabase/2.json`.
The v2 JSON is a 2.4 close-out gap, closed here — not a new design.

# Known discrepancies — lane 4A setup (T005)

**Date**: 2026-11-27 (Phase B, lane 4A). Research Decisions 4-0 / 4-1.

## 1. Stale build-order line in `docs/automation-design.md` (Decision 4-0)

`docs/automation-design.md` says "Phase 4–5: scheduler/queue". That
conflicts with `docs/plan.md` Rev 3, which governs: **Phase 4 = Browser
module (4.1–4.11), Phase 5 = Extractor module (5.1–5.7)**. The
automation-design doc was NOT edited (it is a design doc, not a spec
artifact) — the discrepancy is recorded here and in spec 010's research
(Decision 4-0, OQ-5). Scheduler/queue work lives in Phase 3 (3.4/3.5),
not in Phases 4–5.

## 2. Four swapped phase labels (Decision 4-1) — fixed by T007, not here

| File | Was | Fixed to (T007) |
|---|---|---|
| `feature-browser/.../browser/BrowserFeature.kt` | "arrives in Phase 5" | "arrives in Phase 4" |
| `feature-extractor/.../extractor/ExtractorFeature.kt` | "arrives in Phase 4" | "arrives in Phase 5" |
| `core-runtime/.../runtime/DeviceProfile.kt` (`browserTabs`) | "(Phase 5 consumer)" | "(Phase 4 consumer)" |
| `core-runtime/.../runtime/DeviceProfile.kt` (`hlsParallelSegments`) | "(Phase 4 consumer)" | "(Phase 5 consumer)" |

KDoc/comment text only; no behaviour change.

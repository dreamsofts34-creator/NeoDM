#!/usr/bin/env python3
"""Enforce the budgets in perf-budgets.md against Macrobenchmark output.

Phase 2.13 (T108, FR-1307, contracts §9.7). Invoked by
`.github/workflows/perf.yml` only — never run in the local combined
build.

Rules:
- `perf-budgets.md` is the single source of budgets (the machine-readable
  table at the bottom of the file). `TBD` rows are reported OPEN, never
  enforced.
- Measured values come from `benchmarkData.json` under
  `macrobenchmark/build/` (the newest file wins). The script searches the
  JSON recursively for the documented metric names:
    cold_start_ms <- `timeToInitialDisplayMs` median (StartupBenchmark)
    jank_pct      <- per-frame `frameDurationCpuMs` runs: % of frames > 16 ms
- A budget whose measurement is MISSING fails the build — a missing
  measurement is never a silent pass. The exact metric keys are
  calibrated on the first reference-device run; if the schema drifts,
  this script fails loudly with the missing metric's name.
- Exit 0 only when every enforced budget passes.
"""

import glob
import json
import os
import re
import sys

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BUDGETS_MD = os.path.join(REPO_ROOT, "perf-budgets.md")

# budget id -> metric keys to search for, in order, in benchmarkData.json.
METRIC_KEYS = {
    "cold_start_ms": ["timeToInitialDisplayMs"],
    "jank_pct": ["frameDurationCpuMs"],
    # install_size_mb / idle_memory_mb have no Macrobenchmark metric yet:
    # they are measured on the device by the gate run and recorded in
    # perf-budgets.md; until then their rows are TBD (OPEN).
}


def parse_budgets(path):
    """Return {budget_id: (operator, number) | None} from the md table."""
    budgets = {}
    with open(path) as f:
        text = f.read()
    for line in text.splitlines():
        m = re.match(r"\|\s*`([^`]+)`\s*\|\s*`([^`]+)`\s*\|", line.strip())
        if not m:
            continue
        budget_id, target = m.group(1), m.group(2).strip()
        if target.upper() == "TBD":
            budgets[budget_id] = None
            continue
        op = re.match(r"(<=|>=|<|>)\s*([\d.]+)", target)
        if not op:
            raise SystemExit(f"perf-budgets.md: cannot parse target {target!r} for {budget_id}")
        budgets[budget_id] = (op.group(1), float(op.group(2)))
    return budgets


def find_json(obj, key):
    """All values stored under `key`, anywhere in the JSON tree."""
    found = []
    if isinstance(obj, dict):
        for k, v in obj.items():
            if k == key:
                found.append(v)
            found.extend(find_json(v, key))
    elif isinstance(obj, list):
        for v in obj:
            found.extend(find_json(v, key))
    return found


def median(values):
    s = sorted(values)
    n = len(s)
    return s[n // 2] if n % 2 else (s[n // 2 - 1] + s[n // 2]) / 2


def measure(data, budget_id):
    """Measured value for a budget, or None when it cannot be derived."""
    for key in METRIC_KEYS.get(budget_id, []):
        for value in find_json(data, key):
            if budget_id == "cold_start_ms":
                # timeToInitialDisplayMs: {"runs": [...], "median": ...}
                if isinstance(value, dict) and "median" in value:
                    return float(value["median"])
                if isinstance(value, (int, float)):
                    return float(value)
            if budget_id == "jank_pct":
                # frameDurationCpuMs: per-frame runs -> % of frames > 16 ms.
                runs = value.get("runs") if isinstance(value, dict) else None
                if isinstance(runs, list) and runs and all(
                    isinstance(r, (int, float)) for r in runs
                ):
                    over = sum(1 for r in runs if r > 16.0)
                    return 100.0 * over / len(runs)
    return None


def main():
    budgets = parse_budgets(BUDGETS_MD)
    if not budgets:
        print("FAIL: no machine-readable budget table found in perf-budgets.md")
        return 1

    json_files = glob.glob(
        os.path.join(REPO_ROOT, "macrobenchmark", "build", "**", "benchmarkData.json"),
        recursive=True,
    )
    if not json_files:
        print("FAIL: no benchmarkData.json under macrobenchmark/build/ — the scenarios did not run")
        return 1
    newest = max(json_files, key=os.path.getmtime)
    with open(newest) as f:
        data = json.load(f)

    failures = []
    for budget_id, target in budgets.items():
        if target is None:
            print(f"OPEN {budget_id}: target TBD in perf-budgets.md (not enforced)")
            continue
        op, limit = target
        measured = measure(data, budget_id)
        if measured is None:
            failures.append(f"budget={budget_id} measurement MISSING (no metric found in {newest})")
            print(f"FAIL {budget_id}: measurement missing — cannot enforce target {op} {limit}")
            continue
        ok = {"<=": measured <= limit, "<": measured < limit,
              ">=": measured >= limit, ">": measured > limit}[op]
        if ok:
            print(f"PASS {budget_id}: measured {measured} {op} {limit}")
        else:
            failures.append(f"budget={budget_id} measured={measured} target={op} {limit}")
            print(f"FAIL {budget_id}: measured {measured} exceeds target {op} {limit}")
    if failures:
        print("\nBudget gate FAILED:")
        for failure in failures:
            print(f"  - {failure}")
        return 1
    print("Budget gate PASSED.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

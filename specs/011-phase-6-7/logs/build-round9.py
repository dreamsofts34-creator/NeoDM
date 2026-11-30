#!/usr/bin/env python3
"""Round 3: build the 294-entry stable-ids file + values XMLs for the
:feature-downloads Robolectric resource APK.

Reads the fd stub R.jar (javap -constants on every R$string class),
extracts verbatim <string> values from each package's resolved AAR,
checks name collisions, emits:
  - stable-ids-294.txt  (267 existing + 27 new, all under
    com.dreamsofts.neodm.downloads:string/)
  - extra3-res/values/values.xml  (the 27 new strings, verbatim)
"""
import re
import subprocess
import sys
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

HOME = Path.home()
RJAR = (HOME / "toolchain-scratch/sandbox-test-7c/feature-downloads/build"
        / "intermediates/compile_and_runtime_r_class_jar/debugUnitTest"
        / "generateDebugUnitTestStubRFile/R.jar")
CACHE = (HOME / "toolchain-scratch/sandbox/gradle-home/caches"
         / "modules-2/files-2.1")
WORK = HOME / "toolchain-scratch/fd-aapt2-round9"
JAVAP = HOME / ".local/jdk17/bin/javap"

# R$string class (jar path) -> (AAR path, version note)
PACKAGES = {
    "androidx/compose/foundation/R$string.class": (
        CACHE / "androidx.compose.foundation/foundation-android/1.11.0"
        / "d503b220f844a05dca204a80dae91dd5d7e2d741/foundation.aar"),
    "androidx/core/R$string.class": (
        CACHE / "androidx.core/core/1.18.0"
        / "ff046a9f2725d94c2eaaa82e08674bb761c17792/core-1.18.0.aar"),
    "androidx/media3/exoplayer/R$string.class": (
        CACHE / "androidx.media3/media3-exoplayer/1.11.1"
        / "dbd6edc8c5eb12e6ef2ff119d9580b0b5eca221f/media3-exoplayer-1.11.1.aar"),
    "androidx/autofill/R$string.class": (
        CACHE / "androidx.autofill/autofill/1.0.0"
        / "d95a6e3b895ad8f037dd01d88c87138b6d5eb507/autofill-1.0.0.aar"),
    "androidx/customview/R$string.class": (
        CACHE / "androidx.customview/customview/1.0.0"
        / "30f5ff6075d112f8076e733b24410e68159735b6/customview-1.0.0.aar"),
    "androidx/dynamicanimation/R$string.class": (
        CACHE / "androidx.dynamicanimation/dynamicanimation/1.0.0"
        / "e980497a58fb319d471f3bb78d066b926a08ba8e/dynamicanimation-1.0.0.aar"),
    "androidx/legacy/coreutils/R$string.class": (
        CACHE / "androidx.legacy/legacy-support-core-utils/1.0.0"
        / "9b9570042115da8629519090dfeb71df75da59fc/legacy-support-core-utils-1.0.0.aar"),
    "androidx/loader/R$string.class": (
        CACHE / "androidx.loader/loader/1.0.0"
        / "8af8b6cec0da85c207d03e15840e0722cbc71e70/loader-1.0.0.aar"),
    "androidx/startup/R$string.class": (
        CACHE / "androidx.startup/startup-runtime/1.2.0"
        / "db6080018fb5afc5f1f74243f418fadcfb3e874a/startup-runtime-1.2.0.aar"),
    "androidx/viewpager/R$string.class": (
        CACHE / "androidx.viewpager/viewpager/1.0.0"
        / "1f90e13820f96c2fb868f9674079a551678d68b2/viewpager-1.0.0.aar"),
}

STRING_RE = re.compile(
    r"public static int (\w+) = (\d+);")


def javap_class(cls_path):
    """Return {name: id-int} for one R$string class via javap -constants."""
    cls = cls_path[:-len(".class")].replace("/", ".")
    out = subprocess.run(
        [str(JAVAP), "-constants", "-classpath", str(RJAR), cls],
        capture_output=True, text=True, check=True).stdout
    result = {}
    for m in STRING_RE.finditer(out):
        result[m.group(1)] = int(m.group(2), 10)
    return result


def aar_strings(aar_path):
    """Return {name: raw-inner-xml} for <string> entries in the AAR's
    res/values/values.xml, preserving inner markup verbatim."""
    with zipfile.ZipFile(aar_path) as z:
        if "res/values/values.xml" not in z.namelist():
            return {}
        raw = z.read("res/values/values.xml").decode("utf-8")
    result = {}
    # Non-greedy match of <string ...>...</string>, DOTALL for safety.
    pat = re.compile(r'<string\s+name="([^"]+)"([^>]*)>(.*?)</string>',
                     re.DOTALL)
    for m in pat.finditer(raw):
        result[m.group(1)] = (m.group(2), m.group(3))
    return result


def main():
    # 1. All R$string classes in the stub jar.
    out = subprocess.run(
        ["jar", "tf", str(RJAR)], capture_output=True, text=True,
        check=True, env={"PATH": str(HOME / ".local/jdk17/bin") + ":/usr/bin:/bin"},
    ).stdout.splitlines()
    classes = [l for l in out if l.endswith("R$string.class")]
    print(f"R$string classes: {len(classes)}")
    for c in classes:
        print("  ", c)

    # 2. javap every class; skip the test duplicate (same 181 IDs as fd).
    all_ids = {}   # name -> (id, class)
    per_class = {}
    for cls in classes:
        if "/test/" in cls:
            print(f"SKIP duplicate test class: {cls}")
            continue
        entries = javap_class(cls)
        per_class[cls] = entries
        for name, rid in entries.items():
            if name in all_ids and all_ids[name][0] != rid:
                print(f"!! ID CONFLICT name={name}: "
                      f"{all_ids[name][0]:#x} vs {rid:#x}")
            all_ids.setdefault(name, (rid, cls))
    total = sum(len(v) for v in per_class.values())
    print(f"total R$string entries (excl. test dup): {total}")
    print(f"distinct names: {len(all_ids)}")
    # ID uniqueness check
    ids = [v[0] for v in all_ids.values()]
    assert len(set(ids)) == len(ids), "DUPLICATE IDs in stub jar!"

    # 3. Extract values for the 10 missing packages (fd/ui/m3 already done).
    new_strings = {}  # name -> (id, raw_attrs, raw_inner, pkg)
    for cls, aar in PACKAGES.items():
        assert aar.exists(), f"AAR missing: {aar}"
        want = per_class[cls]
        have = aar_strings(aar)
        print(f"{cls}: R has {len(want)}, AAR values.xml has "
              f"{len(have)} <string> entries")
        for name, rid in sorted(want.items(), key=lambda kv: kv[1]):
            if name not in have:
                print(f"  !! MISSING VALUE in AAR: {name} ({rid:#x})")
                continue
            attrs, inner = have[name]
            new_strings[name] = (rid, attrs, inner, cls)

    print(f"new strings with values: {len(new_strings)}")

    # 4. Collision check across ALL names (existing 267 + 27 new).
    base = WORK / "stable-ids-extended2.txt"
    # The durable copy lives in logs/; work dir may hold it too.
    if not base.exists():
        base = (HOME / "workspace/project-neo/specs/009-phase-3-ui/logs"
                / "fd-stable-ids-extended2.txt")
    existing = {}
    for line in base.read_text().splitlines():
        m = re.match(r"com\.dreamsofts\.neodm\.downloads:string/(\w+) = (0x[0-9a-f]+)",
                     line.strip())
        if m:
            existing[m.group(1)] = int(m.group(2), 16)
    print(f"existing stable-ids entries: {len(existing)}")
    collisions = set(existing) & set(new_strings)
    if collisions:
        print(f"!! NAME COLLISIONS with existing 267: {sorted(collisions)}")
        for name in sorted(collisions):
            print(f"   {name}: existing {existing[name]:#x} vs "
                  f"new {new_strings[name][0]:#x}")
    else:
        print("no name collisions with existing 267")

    # 5. Emit stable-ids-N.txt from the CURRENT stub jar (all_ids).
    # Round 9 fix: the old stable-ids file carries STALE fd IDs
    # (strings.xml changed 2026-11-28 23:43, after the .ap_ was built
    # 10:50 — detail_downloaded shifted 0x7f14003d -> 0x7f140045, so
    # the old .ap_ returns "Export diagnostics" for it). Merging with
    # the old file would re-bake the shift. Current javap IDs are truth.
    merged = {name: rid for name, (rid, _cls) in all_ids.items()}
    # Diagnostic: what changed vs the old file?
    changed = {n: (existing[n], merged[n]) for n in existing
               if n in merged and existing[n] != merged[n]}
    print(f"IDs changed vs old stable-ids file: {len(changed)}")
    for n, (old, new) in sorted(changed.items(), key=lambda kv: kv[1][1])[:25]:
        print(f"   {n}: {old:#x} -> {new:#x}")
    print(f"names in old file absent from current jar: "
          f"{[n for n in existing if n not in merged]}")
    print(f"names in current jar absent from old file: "
          f"{sorted(n for n in merged if n not in existing)}")
    out_lines = [
        f"com.dreamsofts.neodm.downloads:string/{name} = {rid:#x}"
        for name, rid in sorted(merged.items(), key=lambda kv: kv[1])]
    sid_path = WORK / f"stable-ids-{len(out_lines)}.txt"
    sid_path.write_text("\n".join(out_lines) + "\n")
    print(f"{sid_path.name}: {len(out_lines)} entries")

    # 6. Emit extra3 values.xml (verbatim inner content + attrs).
    res_dir = WORK / "extra3-res" / "values"
    res_dir.mkdir(parents=True, exist_ok=True)
    parts = ['<?xml version="1.0" encoding="utf-8"?>', "<resources>"]
    for name in sorted(new_strings, key=lambda n: new_strings[n][0]):
        rid, attrs, inner, cls = new_strings[name]
        parts.append(
            f'    <!-- {cls} {rid:#x} -->\n'
            f'    <string name="{name}"{attrs}>{inner}</string>')
    parts.append("</resources>")
    (res_dir / "values.xml").write_text("\n".join(parts) + "\n")
    print(f"extra3-res/values/values.xml: {len(new_strings)} strings")

    # 7. Per-package inventory for the report.
    for cls in sorted(per_class):
        print(f"  {cls}: {len(per_class[cls])} entries")


if __name__ == "__main__":
    main()

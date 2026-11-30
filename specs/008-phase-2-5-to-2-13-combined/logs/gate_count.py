import glob, os, sys, xml.etree.ElementTree as ET
from datetime import datetime
mods = {
 "core-data": "testDebugUnitTest", "core-network": "testDebugUnitTest",
 "core-runtime": "testDebugUnitTest", "app": "testDebugUnitTest",
 "core-engine": "testDebugUnitTest", "harness": "test",
}
base = "/home/hatch/toolchain-scratch/sandbox-test"
only = sys.argv[1:] if len(sys.argv) > 1 else None
for mod, sub in mods.items():
    if only and mod not in only: continue
    pat = f"{base}/{mod}/build/test-results/{sub}/TEST-*.xml"
    files = sorted(glob.glob(pat))
    if not files:
        print(f"{mod}: NO XMLs"); continue
    tot=fail=err=skip=0; failures=[]
    newest=0
    for f in files:
        newest=max(newest, os.path.getmtime(f))
        try: root=ET.parse(f).getroot()
        except Exception as e: print(f"  PARSE FAIL {f}: {e}"); continue
        for tc in root.iter("testcase"):
            tot+=1
            if tc.find("failure") is not None: fail+=1; failures.append((tc.get("classname","?"), tc.get("name","?"), (tc.find("failure").get("message") or "")[:200]))
            elif tc.find("error") is not None: err+=1; failures.append((tc.get("classname","?"), tc.get("name","?"), "ERROR: "+((tc.find("error").get("message") or "")[:200])))
            if tc.find("skipped") is not None: skip+=1
    print(f"{mod}: total={tot} failed={fail} errors={err} skipped={skip} files={len(files)} newest={datetime.fromtimestamp(newest).strftime('%H:%M:%S')}")
    for cls, name, msg in failures:
        print(f"  FAIL {cls} > {name} :: {msg}")

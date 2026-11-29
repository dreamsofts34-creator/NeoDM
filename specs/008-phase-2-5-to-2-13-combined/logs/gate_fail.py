import glob, sys, xml.etree.ElementTree as ET
base = "/home/hatch/toolchain-scratch/sandbox-test"
mods = {"core-data":"testDebugUnitTest","core-network":"testDebugUnitTest","core-runtime":"testDebugUnitTest","app":"testDebugUnitTest","core-engine":"testDebugUnitTest","harness":"test"}
want = sys.argv[1:] or list(mods)
for mod in want:
    sub = mods[mod]
    for f in sorted(glob.glob(f"{base}/{mod}/build/test-results/{sub}/TEST-*.xml")):
        root = ET.parse(f).getroot()
        for tc in root.iter("testcase"):
            for kind in ("failure","error"):
                el = tc.find(kind)
                if el is not None:
                    print("="*100)
                    print(f"{mod} :: {tc.get('classname')} > {tc.get('name')}")
                    print(f"[{kind}] {(el.get('message') or '')[:400]}")
                    print((el.text or "")[:4000])

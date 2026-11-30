#!/usr/bin/env bash
# Rebuild the Java truststore from the CURRENT Hatch Egress CA.
# The egress CA rotates (observed 2026-11-26: fingerprint changed from
# C0:6D:... to F1:24:... within hours). A stale truststore makes every
# Java HTTPS download fail with "signature check failed", so this MUST run
# right before every sandbox build (run-build.sh does it automatically).
# Source: the live CA bundle the proxy itself publishes.
set -euo pipefail

SCRATCH="$HOME/toolchain-scratch/sandbox"
TS="$SCRATCH/truststore/cacerts"
BUNDLE="/run/hatch/egress-tls/ca-bundle.pem"
JDK="$HOME/.local/jdk17"

# Extract the Hatch CA (the cert whose subject contains "Hatch") and rebuild.
python3 - "$BUNDLE" "$SCRATCH/truststore/bundle-hatch-ca.pem" <<'PY'
import re, subprocess, sys, tempfile, os
data = open(sys.argv[1]).read()
certs = re.findall(r'-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----', data, re.S)
for c in certs:
    with tempfile.NamedTemporaryFile('w', suffix='.pem', delete=False) as f:
        f.write(c + '\n'); path = f.name
    try:
        subj = subprocess.run(['openssl', 'x509', '-in', path, '-noout', '-subject'],
                              capture_output=True, text=True).stdout
    finally:
        os.unlink(path)
    if 'Hatch' in subj:
        open(sys.argv[2], 'w').write(c + '\n')
        print("hatch CA extracted from live bundle:", subj.strip())
        break
else:
    print("ERROR: no Hatch CA found in live bundle", file=sys.stderr)
    sys.exit(1)
PY

cp "$JDK/lib/security/cacerts" "$TS"
"$JDK/bin/keytool" -importcert -noprompt -trustcacerts \
  -alias hatch-egress-ca -file "$SCRATCH/truststore/bundle-hatch-ca.pem" \
  -keystore "$TS" -storepass changeit >/dev/null
echo "truststore rebuilt: $( "$JDK/bin/keytool" -list -keystore "$TS" -storepass changeit -alias hatch-egress-ca 2>/dev/null | grep -i fingerprint )"

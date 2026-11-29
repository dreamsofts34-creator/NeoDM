#!/usr/bin/env bash
# NeoDM sandbox — one-time setup.
# Builds the container rootfs (Ubuntu 24.04.3 base, SHA256-verified) and the
# Java truststore skeleton. Run once; re-run is safe (idempotent).
# Requires: curl (host, proxy-aware), keytool (host JDK).
set -euo pipefail

SB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRATCH="$HOME/toolchain-scratch/sandbox"
ROOTFS="$SCRATCH/rootfs"
TARBALL="$SCRATCH/ubuntu-base-24.04.3-amd64.tar.gz"
TARBALL_URL="https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.3-base-amd64.tar.gz"
TARBALL_SHA256="6bc2cde3930ad088b3bb46fa45279e96d25bc3810f209850ecbe4722711874f9"
CA_BUNDLE="/run/hatch/egress-tls/ca-bundle.pem"

mkdir -p "$SCRATCH/truststore" "$SCRATCH/gradle-home"

# 1. Rootfs tarball (download only if missing or checksum mismatches).
if [ ! -f "$TARBALL" ] || [ "$(sha256sum "$TARBALL" | awk '{print $1}')" != "$TARBALL_SHA256" ]; then
  echo "Downloading Ubuntu base rootfs..."
  curl -sfL --max-time 300 -o "$TARBALL" "$TARBALL_URL"
fi
echo "$TARBALL_SHA256  $TARBALL" | sha256sum -c -

# 2. Extract (fresh) with --no-same-owner: this cell cannot chown to
# unmapped uids/gids, which makes plain tar extraction fail.
if [ ! -f "$ROOTFS/etc/os-release" ]; then
  echo "Extracting rootfs..."
  rm -rf "$ROOTFS"
  mkdir -p "$ROOTFS"
  tar --no-same-owner -xzf "$TARBALL" -C "$ROOTFS"
fi

# 3. Truststore: JDK cacerts + the CURRENT Hatch Egress CA.
# The CA rotates (observed 2026-11-26), so this is rebuilt on every
# run-build.sh invocation too; setup only creates the first copy.
"$SB_DIR/refresh-truststore.sh"

echo "Sandbox setup done."
echo "Rootfs: $ROOTFS"
echo "Next: $SB_DIR/run-build.sh [gradle task...]   (default: assembleDebug)"

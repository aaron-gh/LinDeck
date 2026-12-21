#!/bin/bash
# Builds the guest side of LinDeck's VM: the kernel (kernel/build.sh) and the initramfs with
# lindeck-agent (initramfs/build.sh), to ~/Developer/lindeck-ios-build or OUTPUT_DIR.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${1:-$HOME/Developer/lindeck-ios-build}
"$HERE/kernel/build.sh" "$OUT/kernel"
cp "$OUT/kernel/Image" "$OUT/Image"
"$HERE/initramfs/build.sh" "$OUT"

#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -lt 1 ]; then
  echo "Usage: $0 <path-to-apk>"
  exit 1
fi

APK="$1"
BUILD_TOOLS="/opt/android/sdk/build-tools/36.0.0"

echo "=== 1. ZIP Integrity (unzip -t) ==="
unzip -t "$APK" >/dev/null && echo "unzip -t: OK"

echo "=== 2. ZipAlign 4B + 16KB Check (zipalign -c -P 16 -v 4) ==="
"$BUILD_TOOLS/zipalign" -c -P 16 -v 4 "$APK"

echo "=== 3. apksigner Verify ==="
"$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$APK"

echo "=== 4. aapt2 Badging ==="
"$BUILD_TOOLS/aapt2" dump badging "$APK" | awk 'NR <= 30 { print }'

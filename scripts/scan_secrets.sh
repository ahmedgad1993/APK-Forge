#!/usr/bin/env bash
set -euo pipefail

echo "=== APK Forge Secret & Unexpected Endpoint Scan ==="
FAIL=0

# Scan Kotlin, XML, Gradle, and JSON sources (excluding test files, build outputs, docs, and git)
PATTERN='(AIza[0-9A-Za-z_-]{35}|ghp_[0-9A-Za-z]{36}|github_pat_[0-9A-Za-z_]{22,}|AKIA[0-9A-Z]{16}|-----BEGIN (RSA |EC |DSA |OPENSSH )?PRIVATE KEY-----)'
if grep -rnIE "$PATTERN" app/src/main engine/src/main app/build.gradle.kts 2>/dev/null; then
  echo "FAIL: Potential hardcoded secret or private key material found!"
  FAIL=1
else
  echo "PASS: No hardcoded API keys, GitHub tokens, or private key headers found."
fi

# Check for unexpected HTTP (cleartext) URLs in app/engine main sources (allow XML namespaces)
if grep -rnIE 'http://[a-zA-Z0-9.-]+' app/src/main engine/src/main 2>/dev/null \
  | grep -vE 'schemas\.android\.com|www\.w3\.org|ns\.adobe\.com|localhost|127\.0\.0\.1'; then
  echo "FAIL: Unexpected cleartext http:// URL found in source!"
  FAIL=1
else
  echo "PASS: No unexpected cleartext http:// URLs in main sources."
fi

# Check emails (only developer contact email allowed)
EMAILS=$(grep -rhoE '[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}' app/src/main engine/src/main 2>/dev/null | sort -u || true)
if [ -n "$EMAILS" ]; then
  UNEXPECTED=$(echo "$EMAILS" | grep -vE '^wekagad1993@gmail\.com$|^example@' || true)
  if [ -n "$UNEXPECTED" ]; then
    echo "WARN: Unexpected email(s): $UNEXPECTED"
  else
    echo "PASS: Only allowlisted contact email found ($EMAILS)."
  fi
fi

# Optionally scan an APK archive if passed as argument
if [ "${1:-}" != "" ] && [ -f "$1" ]; then
  echo "Scanning APK: $1"
  APK_HITS=$(python3 - "$1" <<'PY'
import re, sys, zipfile
pat = re.compile(rb'(AIza[0-9A-Za-z_-]{35}|ghp_[0-9A-Za-z]{36}|AKIA[0-9A-Z]{16}|-----BEGIN (?:RSA |EC )?PRIVATE KEY-----)')
hits = []
with zipfile.ZipFile(sys.argv[1]) as z:
    for info in z.infolist():
        if info.filename.endswith(('.dex', '.arsc', '.xml', '.json', '.properties')):
            data = z.read(info)
            m = pat.search(data)
            if m:
                hits.append(f"{info.filename}: {m.group(0)[:20].decode('utf-8','ignore')}")
for h in hits:
    print(h)
PY
)
  if [ -n "$APK_HITS" ]; then
    echo "FAIL: Secret patterns found in APK:"
    echo "$APK_HITS"
    FAIL=1
  else
    echo "PASS: No secret patterns found inside $1."
  fi
fi

if [ "$FAIL" -ne 0 ]; then
  exit 1
fi
echo "=== Secret Scan Complete: CLEAN ==="

#!/usr/bin/env bash
set -euo pipefail
export CI="${CI:-true}"

cd "$(dirname "$0")/.."
PROJECT_ROOT="$(pwd)"
TMP_DIR="$PROJECT_ROOT/.agentdesk-tmp/gate"
APK="app/build/outputs/apk/release/app-release.apk"
GATE_PHASE="${AGENTDESK_GATE_PHASE:-2}"   # set to 2 from Phase 2 onward

fail() { echo "FAIL: $*" >&2; exit 1; }

for tool in apksigner aapt2 unzip sha256sum; do
  command -v "$tool" >/dev/null 2>&1 || fail "missing tool '$tool' (add Android SDK build-tools to PATH)"
done

for var in AGENTDESK_KEYSTORE_PATH AGENTDESK_KEYSTORE_PASSWORD AGENTDESK_KEY_ALIAS AGENTDESK_KEY_PASSWORD; do
  [ -n "${!var:-}" ] || fail "$var is not set. Release signing reads credentials from environment variables only."
done

mkdir -p "$TMP_DIR"

if [ "${SKIP_UNIT_TESTS:-false}" != "true" ]; then
  echo "[1/6] Lint and unit tests"
  ./gradlew --no-daemon --project-dir "$PROJECT_ROOT" lintDebug testDebugUnitTest
else
  echo "[1/6] Lint and unit tests (skipped: already verified in Stage 1)"
fi

echo "[2/6] Signed release build"
./gradlew --no-daemon --project-dir "$PROJECT_ROOT" assembleRelease
[ -f "$APK" ] || fail "release APK not found at $APK"

echo "[3/6] APK signature"
apksigner verify --verbose "$APK"

echo "[4/6] Permissions"
aapt2 dump permissions "$APK" > "$TMP_DIR/permissions.txt"
if grep -Eq 'android\.permission\.(INTERNET|ACCESS_NETWORK_STATE|USE_FINGERPRINT|PACKAGE_USAGE_STATS|READ_SMS|READ_CALL_LOG|CALL_PHONE|MANAGE_EXTERNAL_STORAGE|SYSTEM_ALERT_WINDOW|BIND_ACCESSIBILITY_SERVICE)' "$TMP_DIR/permissions.txt"; then
  cat "$TMP_DIR/permissions.txt"
  fail "forbidden or deprecated permission present in release APK"
fi

echo "[5/6] Packaging hygiene and DEX secret scan"
unzip -o -q "$APK" -d "$TMP_DIR/apk"

[ -z "$(find "$TMP_DIR/apk" -name 'DebugProbesKt.bin' -print -quit)" ] \
  || fail "DebugProbesKt.bin leaked into release APK"

if [ "$GATE_PHASE" -ge 2 ]; then
  [ -n "$(find "$TMP_DIR/apk/lib" -name 'libsqlcipher.so' -print -quit 2>/dev/null)" ] \
    || fail "libsqlcipher.so missing (required from Phase 2)"
fi

DEX_FILES=("$TMP_DIR"/apk/classes*.dex)
[ -e "${DEX_FILES[0]}" ] || fail "no DEX files found in APK"
if grep -aq 'AGENTDESK_AUDIT_CHAIN_HMAC_KEY' "${DEX_FILES[@]}"; then
  fail "hardcoded audit HMAC key string found in release DEX"
fi

echo "[6/6] Checksum"
sha256sum "$APK" > SHA256SUMS.txt
echo "ALL RELEASE GATES PASSED"
cat SHA256SUMS.txt

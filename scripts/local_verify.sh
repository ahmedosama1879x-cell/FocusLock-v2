#!/usr/bin/env bash
set -u

# FocusLock-v2 local verification wrapper for Antigravity Linux VMs.
# Modes:
#   bash scripts/local_verify.sh fast     -> compileReleaseKotlin (mid-edit check)
#   bash scripts/local_verify.sh release  -> focuslock_audit.py + assembleRelease (pre-push gate)

MODE="${1:-release}"
LOG_FILE="/tmp/focuslock_gradle.log"
ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
export ANDROID_HOME

cleanup() {
  rm -rf .gradle app/build
}
trap cleanup EXIT

case "$MODE" in
  fast)
    TASK="compileReleaseKotlin"
    ;;
  release)
    TASK="assembleRelease"
    ;;
  *)
    echo "Usage: bash scripts/local_verify.sh [fast|release]"
    exit 2
    ;;
esac

if [ "$MODE" = "release" ] && [ -f "scripts/focuslock_audit.py" ]; then
  echo "[1/2] Running scripts/focuslock_audit.py..."
  if ! python3 scripts/focuslock_audit.py; then
    echo "AUDIT_FAILED: fix scripts/focuslock_audit.py errors before running Gradle."
    exit 1
  fi
fi

GRADLE_BIN=""
if command -v /usr/share/gradle/bin/gradle >/dev/null 2>&1; then
  GRADLE_BIN="/usr/share/gradle/bin/gradle"
elif [ -x "./gradlew" ]; then
  GRADLE_BIN="./gradlew"
elif command -v gradle >/dev/null 2>&1; then
  GRADLE_BIN="$(command -v gradle)"
fi

if [ -z "$GRADLE_BIN" ]; then
  echo "LOCAL_GRADLE_UNAVAILABLE: skipping local Gradle; verify via GitHub Actions CI."
  exit 0
fi

echo "[2/2] Running ${TASK} via ${GRADLE_BIN} (full log: ${LOG_FILE})..."
"$GRADLE_BIN" "$TASK" --no-daemon --console=plain --warning-mode=none >"$LOG_FILE" 2>&1
RC=$?
echo "GRADLE_RC=${RC}"

if [ "$RC" -ne 0 ]; then
  echo "--- Compressed Errors (max 30 lines; full log at ${LOG_FILE}) ---"
  grep -E "e:|ERROR|FAILURE|Lint|R8|\.kt:[0-9]+" "$LOG_FILE" | head -n 30 || tail -n 30 "$LOG_FILE"
  exit "$RC"
fi

echo "LOCAL_VERIFY_PASS (${MODE})"
exit 0

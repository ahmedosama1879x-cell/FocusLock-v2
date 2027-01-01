#!/usr/bin/env bash
set -uo pipefail

# Offline domain unit-test & audit harness for FocusLock-v2.
# Usage: bash scripts/run_domain_tests.sh [--base <rev>]

BASE="HEAD~1"
while [ "$#" -gt 0 ]; do
  case "$1" in
    --base)
      if [ "$#" -lt 2 ]; then
        echo "ERROR: --base requires a revision argument"
        exit 2
      fi
      BASE="$2"
      shift 2
      ;;
    *)
      echo "Usage: bash scripts/run_domain_tests.sh [--base <rev>]"
      exit 2
      ;;
  esac
done

GRADLE_LIB="/usr/share/gradle-8.8/lib"
STDLIB_JAR="${GRADLE_LIB}/kotlin-stdlib-1.9.22.jar"
JUNIT_JAR="${GRADLE_LIB}/junit-4.13.2.jar"
HAMCREST_JAR="${GRADLE_LIB}/hamcrest-core-1.3.jar"
OUT_DIR="/tmp/focuslock_domain_tests"
COMPILE_LOG="/tmp/focuslock_domain_compile.log"
TEST_LOG="/tmp/focuslock_domain_junit.log"
AUDIT_LOG="/tmp/focuslock_domain_audit.log"

for jar in "$STDLIB_JAR" "$JUNIT_JAR" "$HAMCREST_JAR"; do
  if [ ! -f "$jar" ]; then
    echo "DOMAIN_TESTS=FAIL (missing offline jar: $jar)"
    exit 1
  fi
done

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"

shopt -s nullglob
MAIN_KT=(app/src/main/java/com/focuslock/app/domain/*.kt)
TEST_KT=(app/src/test/java/com/focuslock/app/domain/*.kt)
shopt -u nullglob

if [ "${#MAIN_KT[@]}" -eq 0 ] || [ "${#TEST_KT[@]}" -eq 0 ]; then
  echo "DOMAIN_TESTS=FAIL (no domain main or test .kt files found)"
  exit 1
fi

java -cp "${GRADLE_LIB}/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib \
  -cp "${STDLIB_JAR}:${JUNIT_JAR}:${HAMCREST_JAR}" \
  -d "$OUT_DIR" \
  "${MAIN_KT[@]}" "${TEST_KT[@]}" >"$COMPILE_LOG" 2>&1
COMPILE_RC=$?

if [ "$COMPILE_RC" -ne 0 ]; then
  echo "DOMAIN_TESTS=FAIL (compile error)"
  grep -E "error:|exception:|\.kt:[0-9]+:" "$COMPILE_LOG" | head -n 40 || tail -n 20 "$COMPILE_LOG"
  exit "$COMPILE_RC"
fi

TEST_CLASSES=()
while IFS= read -r cls_file; do
  base_name="$(basename "$cls_file" .class)"
  case "$base_name" in
    *\$*) continue ;;
    *Test) TEST_CLASSES+=("com.focuslock.app.domain.${base_name}") ;;
  esac
done < <(find "${OUT_DIR}/com/focuslock/app/domain" -maxdepth 1 -name '*Test.class' | sort)

if [ "${#TEST_CLASSES[@]}" -eq 0 ]; then
  echo "DOMAIN_TESTS=FAIL (no compiled *Test classes found)"
  exit 1
fi

java -cp "${OUT_DIR}:${STDLIB_JAR}:${JUNIT_JAR}:${HAMCREST_JAR}" \
  org.junit.runner.JUnitCore "${TEST_CLASSES[@]}" >"$TEST_LOG" 2>&1
TEST_RC=$?

if [ "$TEST_RC" -ne 0 ]; then
  echo "DOMAIN_TESTS=FAIL"
  python3 - "$TEST_LOG" <<'PY'
import re, sys
lines = open(sys.argv[1], encoding="utf-8", errors="replace").read().splitlines()
blocks = []
cur = None
for ln in lines:
    if re.match(r"^\d+\)\s+", ln):
        if cur is not None:
            blocks.append(cur)
        cur = [ln]
    elif cur is not None:
        if ln.startswith("FAILURES!!!") or re.match(r"^Tests run:", ln):
            blocks.append(cur)
            cur = None
        else:
            cur.append(ln)
if cur is not None:
    blocks.append(cur)
if blocks:
    for b in blocks:
        for out_ln in b[:16]:
            print(out_ln)
else:
    for out_ln in lines[-20:]:
        print(out_ln)
PY
  exit "$TEST_RC"
fi

TEST_COUNT="$(grep -oE 'OK \([0-9]+ tests?\)' "$TEST_LOG" | grep -oE '[0-9]+' | tail -n 1 || true)"
TEST_COUNT="${TEST_COUNT:-0}"

python3 scripts/focuslock_audit.py --base "$BASE" >"$AUDIT_LOG" 2>&1
AUDIT_RC=$?

if [ "$AUDIT_RC" -ne 0 ]; then
  echo "DOMAIN_TESTS=PASS (${TEST_COUNT} tests)"
  echo "AUDIT=FAIL"
  grep -E "^(FAIL:|WARN:|RESULT:)" "$AUDIT_LOG" | head -n 30 || tail -n 20 "$AUDIT_LOG"
  exit "$AUDIT_RC"
fi

echo "DOMAIN_TESTS=PASS (${TEST_COUNT} tests)"
echo "AUDIT=PASS"
exit 0

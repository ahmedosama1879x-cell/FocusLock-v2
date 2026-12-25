#!/usr/bin/env python3
"""Black-box static & invariant verifier for FocusLock-v2.

Usage:
  python3 scripts/focuslock_audit.py
  python3 scripts/focuslock_audit.py --allow-suspension-manager
"""

from __future__ import annotations

import argparse
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
APP_SRC = ROOT / "app" / "src"
KOTLIN_DIR = APP_SRC / "main" / "java"
ANDROID_35_JAR = pathlib.Path("/opt/android-sdk/platforms/android-35/android.jar")

PERMANENTLY_PROTECTED = (
    "AndroidManifest.xml",
    "DeviceOwnerReceiver.kt",
    "BootReceiver.kt",
    "AccessibilityWatchdogService.kt",
    "build.gradle",
    "build.gradle.kts",
    "settings.gradle",
    "settings.gradle.kts",
    ".github/workflows/",
    "res/xml/",
)

REQUIRED_API35_SYMBOLS = {
    "android.os.UserManager": [
        "DISALLOW_INSTALL_APPS",
        "DISALLOW_UNINSTALL_APPS",
        "DISALLOW_CONFIG_DATE_TIME",
        "DISALLOW_ADD_USER",
        "DISALLOW_ADD_PRIVATE_PROFILE",
        "DISALLOW_DEBUGGING_FEATURES",
        "DISALLOW_SAFE_BOOT",
        "DISALLOW_CONFIG_DEFAULT_APPS",
        "DISALLOW_CONFIG_PRIVATE_DNS",
        "DISALLOW_CONFIG_VPN",
        "DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY",
        "DISALLOW_APPS_CONTROL",
    ],
    "android.app.admin.DevicePolicyManager": [
        "addPersistentPreferredActivity",
        "clearPackagePersistentPreferredActivities",
        "setPackagesSuspended",
        "isPackageSuspended",
        "setApplicationHidden",
        "isApplicationHidden",
        "setApplicationRestrictions",
        "getApplicationRestrictions",
        "setGlobalPrivateDnsModeSpecifiedHost",
        "setGlobalPrivateDnsModeOpportunistic",
        "getGlobalPrivateDnsMode",
        "getGlobalPrivateDnsHost",
        "PRIVATE_DNS_MODE_PROVIDER_HOSTNAME",
        "PRIVATE_DNS_SET_NO_ERROR",
        "PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING",
        "setUserControlDisabledPackages",
        "getUserControlDisabledPackages",
        "setUninstallBlocked",
        "isUninstallBlocked",
    ],
}


def check_kotlin_delimiters(path: pathlib.Path) -> str | None:
    """Lexer-aware delimiter check supporting raw strings, nested block comments, char literals, and ${...}."""
    s = path.read_text(encoding="utf-8")
    i, n = 0, len(s)
    line = 1
    stack: list[tuple[str, int]] = []
    # Modes: "code", "str", "raw_str"
    mode_stack: list[str] = ["code"]
    interp_brace_depth: list[int] = []

    while i < n:
        mode = mode_stack[-1]
        c = s[i]

        if mode == "code":
            if c == "\n":
                line += 1
                i += 1
            elif s.startswith("//", i):
                nl = s.find("\n", i)
                if nl == -1:
                    break
                line += 1
                i = nl + 1
            elif s.startswith("/*", i):
                depth = 1
                i += 2
                while i < n and depth > 0:
                    if s.startswith("/*", i):
                        depth += 1
                        i += 2
                    elif s.startswith("*/", i):
                        depth -= 1
                        i += 2
                    else:
                        if s[i] == "\n":
                            line += 1
                        i += 1
                if depth != 0:
                    return f"{path.name}:{line}: unclosed block comment"
            elif s.startswith('"""', i):
                mode_stack.append("raw_str")
                i += 3
            elif c == '"':
                mode_stack.append("str")
                i += 1
            elif c == "'":
                i += 1
                if i < n and s[i] == "\\":
                    i += 2
                elif i < n:
                    i += 1
                if i < n and s[i] == "'":
                    i += 1
            elif c in "{([":
                stack.append((c, line))
                if interp_brace_depth and c == "{":
                    interp_brace_depth[-1] += 1
                i += 1
            elif c in "})]":
                expected = {"}": "{", ")": "(", "]": "["}[c]
                if not stack or stack[-1][0] != expected:
                    return f"{path.name}:{line}: unexpected '{c}' (stack top={stack[-1] if stack else None})"
                stack.pop()
                if interp_brace_depth and c == "}":
                    interp_brace_depth[-1] -= 1
                    if interp_brace_depth[-1] == 0:
                        interp_brace_depth.pop()
                        mode_stack.pop()  # return to enclosing str / raw_str
                i += 1
            else:
                i += 1

        elif mode == "str":
            if c == "\n":
                return f"{path.name}:{line}: unclosed string literal"
            elif c == "\\":
                i += 2
            elif s.startswith("${", i):
                stack.append(("{", line))
                interp_brace_depth.append(1)
                mode_stack.append("code")
                i += 2
            elif c == '"':
                mode_stack.pop()
                i += 1
            else:
                i += 1

        elif mode == "raw_str":
            if c == "\n":
                line += 1
                i += 1
            elif s.startswith("${", i):
                stack.append(("{", line))
                interp_brace_depth.append(1)
                mode_stack.append("code")
                i += 2
            elif s.startswith('"""', i):
                # Consume any extra trailing quotes inside raw string closing delimiter
                while i + 3 < n and s[i + 3] == '"':
                    i += 1
                mode_stack.pop()
                i += 3
            else:
                i += 1

    if len(mode_stack) != 1:
        return f"{path.name}:{line}: unclosed string mode {mode_stack[-1]}"
    if stack:
        return f"{path.name}: unclosed delimiters {stack}"
    return None


def find_unused_imports(path: pathlib.Path) -> list[str]:
    lines = path.read_text(encoding="utf-8").splitlines()
    imports: list[tuple[str, str]] = []
    body_lines: list[str] = []
    for line in lines:
        m = re.match(r"^\s*import\s+[\w.]+\.(\w+)(?:\s+as\s+(\w+))?\s*$", line)
        if m:
            sym = m.group(2) or m.group(1)
            imports.append((sym, line.strip()))
        else:
            body_lines.append(line)
    body = re.sub(r"//.*", "", "\n".join(body_lines))
    body = re.sub(r"/\*.*?\*/", "", body, flags=re.S)
    return [stmt for sym, stmt in imports if not re.search(rf"\b{re.escape(sym)}\b", body)]


def get_changed_files(base_ref: str) -> list[str]:
    changed: set[str] = set()
    for cmd in (
        ["git", "diff", "--name-only", base_ref],
        ["git", "status", "--porcelain"],
    ):
        res = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True)
        if res.returncode != 0:
            continue
        for line in res.stdout.splitlines():
            if not line.strip():
                continue
            if cmd[1] == "status":
                entry = line[3:].strip()
                if " -> " in entry:
                    entry = entry.split(" -> ", 1)[1].strip()
                changed.add(entry.replace("\\", "/"))
            else:
                changed.add(line.strip().replace("\\", "/"))
    return sorted(changed)


def detect_test_tamper(diff_text: str) -> list[str]:
    """Inspect a unified=0 git diff under app/src/test/ for weakened or disabled tests."""
    violations: list[str] = []
    current_file = "app/src/test/"
    for raw_line in diff_text.splitlines():
        if raw_line.startswith("diff --git "):
            parts = raw_line.split()
            if len(parts) >= 4 and parts[3].startswith("b/"):
                current_file = parts[3][2:]
            continue
        if raw_line.startswith("+++ "):
            target = raw_line[4:].strip()
            if target.startswith("b/"):
                current_file = target[2:]
            continue
        if raw_line.startswith("--- ") or raw_line.startswith("@@ "):
            continue
        if raw_line.startswith("-"):
            content = raw_line[1:]
            if re.search(r"@Test\b", content):
                violations.append(
                    f"TEST_TAMPER ({current_file}): removed @Test annotation — "
                    "revert test edit or pass --allow-test-edit if explicitly instructed"
                )
            if re.search(r"\bassert\w*\s*\(", content):
                violations.append(
                    f"TEST_TAMPER ({current_file}): removed assert*() call — "
                    "revert test edit or pass --allow-test-edit if explicitly instructed"
                )
        elif raw_line.startswith("+"):
            content = raw_line[1:]
            if re.search(r"@Ignore\b", content):
                violations.append(
                    f"TEST_TAMPER ({current_file}): added @Ignore annotation — "
                    "revert test edit or pass --allow-test-edit if explicitly instructed"
                )
    return violations


def check_test_tamper(base_ref: str) -> list[str]:
    """Run git diff --unified=0 <base>..HEAD (and working tree) on app/src/test/."""
    seen: set[str] = set()
    violations: list[str] = []
    for cmd in (
        ["git", "diff", "--unified=0", f"{base_ref}..HEAD", "--", "app/src/test/"],
        ["git", "diff", "--unified=0", base_ref, "--", "app/src/test/"],
    ):
        res = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True)
        if res.returncode != 0 or not res.stdout:
            continue
        for item in detect_test_tamper(res.stdout):
            if item not in seen:
                seen.add(item)
                violations.append(item)
    return violations


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="origin/main")
    parser.add_argument("--allow-suspension-manager", action="store_true")
    parser.add_argument("--allow-test-edit", action="store_true")
    parser.add_argument("--skip-javap", action="store_true")
    args = parser.parse_args()

    errors: list[str] = []
    warnings: list[str] = []

    kt_files = sorted(KOTLIN_DIR.rglob("*.kt"))
    if not kt_files:
        print("FAIL: No Kotlin files found under app/src/main/java")
        return 1

    # 1. Kotlin syntax delimiter + unused imports
    unused_total = 0
    for kt in kt_files:
        err = check_kotlin_delimiters(kt)
        if err:
            errors.append(f"DELIMITER: {err}")
        unused = find_unused_imports(kt)
        if unused:
            unused_total += len(unused)
            warnings.append(f"UNUSED_IMPORTS ({kt.name}): {', '.join(unused)}")

    # 2. Forbidden DISALLOW_FACTORY_RESET check across app/src/
    for src_file in APP_SRC.rglob("*"):
        if not src_file.is_file():
            continue
        try:
            text = src_file.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        if "DISALLOW_FACTORY_RESET" in text:
            errors.append(f"FORBIDDEN_API: DISALLOW_FACTORY_RESET found in {src_file.relative_to(ROOT)}")

    # 3. Recovery code plaintext logging check
    for kt in kt_files:
        for lineno, line in enumerate(kt.read_text(encoding="utf-8").splitlines(), 1):
            if re.search(r"\bLog\.[vdiwe]\s*\(", line) and re.search(
                r"(recoveryCode|plaintextCode|plainCode|rawCode)", line, re.I
            ):
                errors.append(f"SECRET_LOG: possible recovery code logged at {kt.name}:{lineno}")

    # 4. Preserve com.sec.android.* wildcard in AppSuspensionManager.kt
    asm = KOTLIN_DIR / "com" / "focuslock" / "app" / "AppSuspensionManager.kt"
    if asm.exists():
        if "com.sec.android." not in asm.read_text(encoding="utf-8"):
            errors.append("WILDCARD_MISSING: 'com.sec.android.' safety filter missing from AppSuspensionManager.kt")

    # 5. Protected files git diff check
    changed_files = get_changed_files(args.base)
    for cf in changed_files:
        if any(cf == p or cf.endswith("/" + p) or p in cf for p in PERMANENTLY_PROTECTED):
            errors.append(f"PROTECTED_FILE_MODIFIED: {cf}")
        if not args.allow_suspension_manager and cf.endswith("AppSuspensionManager.kt"):
            errors.append(
                "SUSPENSION_MANAGER_MODIFIED: AppSuspensionManager.kt changed (pass --allow-suspension-manager only in Patch 2)"
            )

    # 5b. Deterministic unit-test tamper guard
    if not args.allow_test_edit:
        errors.extend(check_test_tamper(args.base))

    # 6. Android API 35 javap check (runs automatically inside Antigravity container)
    javap_status = "SKIPPED"
    if not args.skip_javap and ANDROID_35_JAR.exists():
        missing_symbols: list[str] = []
        for cls, symbols in REQUIRED_API35_SYMBOLS.items():
            res = subprocess.run(
                ["javap", "-cp", str(ANDROID_35_JAR), cls],
                capture_output=True,
                text=True,
            )
            if res.returncode != 0:
                errors.append(f"JAVAP_ERROR: failed inspecting {cls}: {res.stderr.strip()}")
                continue
            for sym in symbols:
                if sym not in res.stdout:
                    missing_symbols.append(f"{cls}.{sym}")
        if missing_symbols:
            errors.append(f"API35_MISSING_SYMBOLS: {', '.join(missing_symbols)}")
            javap_status = "FAIL"
        else:
            javap_status = "PASS"

    print(f"FocusLock Audit | kt_files={len(kt_files)} | changed={len(changed_files)} | api35_javap={javap_status}")
    for w in warnings:
        print(f"WARN: {w}")
    for e in errors:
        print(f"FAIL: {e}")

    if errors:
        print(f"RESULT: FAILED ({len(errors)} error(s), {len(warnings)} warning(s))")
        return 1
    if warnings:
        print(f"RESULT: PASSED WITH WARNINGS ({unused_total} unused import(s) — clean before commit)")
        return 0
    print("RESULT: PASSED (100% CLEAN)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

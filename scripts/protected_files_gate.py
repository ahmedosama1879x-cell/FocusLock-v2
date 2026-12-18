#!/usr/bin/env python3
"""Antigravity PreToolUse safety gate for FocusLock-v2.

Hard-blocks edits to permanently protected Device Owner / CI files and
blocks introducing DISALLOW_FACTORY_RESET anywhere under app/src/.
Always exits 0 with valid JSON on stdout so the gate fails closed.
"""

import json
import sys

PROTECTED_SUFFIXES = (
    # "AndroidManifest.xml",
    "DeviceOwnerReceiver.kt",
    "BootReceiver.kt",
    "AccessibilityWatchdogService.kt",
    "build.gradle",
    "build.gradle.kts",
    "settings.gradle",
    "settings.gradle.kts",
    ".agents/hooks.json",
    "scripts/protected_files_gate.py",
)

PROTECTED_CONTAINS = (
    ".github/workflows/",
    # "/res/xml/",
)


def emit(decision: str, reason: str = "") -> None:
    payload = {"decision": decision}
    if reason:
        payload["reason"] = reason
    sys.stdout.write(json.dumps(payload) + "\n")
    sys.stdout.flush()


def normalize_path(raw: str) -> str:
    path = raw.replace("\\", "/").strip()
    while path.startswith("./"):
        path = path[2:]
    return path


def extract_path(args: dict) -> str:
    for key in ("Path", "path", "TargetFile", "target_file", "file_path", "FilePath"):
        val = args.get(key)
        if isinstance(val, str) and val.strip():
            return normalize_path(val)
    return ""


def extract_written_texts(args: dict) -> list[str]:
    texts: list[str] = []
    for key in ("Content", "content", "Replacement", "replacement", "CodeContent", "ReplacementContent"):
        val = args.get(key)
        if isinstance(val, str):
            texts.append(val)
    chunks = args.get("ReplacementChunks")
    if isinstance(chunks, list):
        for chunk in chunks:
            if isinstance(chunk, dict):
                rc = chunk.get("ReplacementContent")
                if isinstance(rc, str):
                    texts.append(rc)
    return texts


def is_protected_path(path: str) -> bool:
    if not path:
        return False
    for suffix in PROTECTED_SUFFIXES:
        if path == suffix or path.endswith("/" + suffix):
            return True
    for marker in PROTECTED_CONTAINS:
        if marker in path or path.startswith(marker.lstrip("/")):
            return True
    return False


def main() -> None:
    try:
        raw = sys.stdin.read()
        data = json.loads(raw) if raw.strip() else {}
        tool_call = data.get("toolCall") if isinstance(data, dict) else {}
        if not isinstance(tool_call, dict):
            tool_call = {}
        args = tool_call.get("args")
        if not isinstance(args, dict):
            args = {}

        path = extract_path(args)
        if is_protected_path(path):
            emit(
                "deny",
                f"HARD-PROTECTED FILE BLOCKED: '{path}' is off-limits in FocusLock-v2.",
            )
            return

        if "app/src/" in path or path.startswith("app/src/"):
            for text in extract_written_texts(args):
                if "DISALLOW_FACTORY_RESET" in text:
                    emit(
                        "deny",
                        "FORBIDDEN API BLOCKED: DISALLOW_FACTORY_RESET is strictly banned in FocusLock app/src/.",
                    )
                    return

        emit("allow")
    except Exception as exc:
        emit("deny", f"FocusLock safety gate failed closed on error: {exc}")


if __name__ == "__main__":
    main()

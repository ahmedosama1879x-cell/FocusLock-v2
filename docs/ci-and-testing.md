# CI, Testing & Offline VM Rules

Read this reference before modifying `domain/`, `app/src/test/`, `app/build.gradle.kts`, or `.github/workflows/build.yml`.

## 1. Pure Kotlin `domain/` Testing Seam
- **Location:**
  - Production domain logic: `app/src/main/java/com/focuslock/app/domain/` (`CooldownMath.kt`, `RecoveryMath.kt`).
  - JVM unit tests: `app/src/test/java/com/focuslock/app/domain/` (`CooldownMathTest.kt`, `RecoveryMathTest.kt`).
- **Framework:** JUnit 4 (`junit:junit:4.13.2`).
- **Strict Purity:**
  - Zero `android.*` imports inside `domain/`.
  - Pass timestamps, sets, and primitives explicitly so tests are 100% deterministic on the JVM.
- **No Robolectric & No `isReturnDefaultValues`:**
  - Do **not** add Robolectric dependencies.
  - Never enable `testOptions { unitTests.isReturnDefaultValues = true }` in `app/build.gradle.kts` — silent default return values hide broken Android framework assumptions instead of enforcing clean domain extraction.

## 2. Offline VM Verification Rules
- **Audit Script Only:**
  - Run `python3 scripts/focuslock_audit.py` locally before committing.
  - Do **not** run local `gradle` or `local_verify.sh` on this VM.
- **Protected Files Gate:**
  - `scripts/focuslock_audit.py` flags `PROTECTED_FILE_MODIFIED` when protected files (such as `app/build.gradle.kts`, `.github/workflows/build.yml`, or `AndroidManifest.xml`) are modified.
  - This failure is expected **only** when intentionally updating `app/build.gradle.kts` or `.github/workflows/build.yml` under explicit user instruction; never ignore it on unrelated tasks.

## 3. GitHub Actions CI Dispatch
- **Manual Dispatch (when code/Gradle changes need CI):**
  ```bash
  gh workflow run build.yml --ref <branch>
  ```
- **No Polling:**
  - Never poll `gh run list` or `gh run watch` in a loop after dispatching CI.
  - Dispatch once and report the branch/commit to the user (or inspect a completed run ID if requested).
- **Docs-Only Branches:**
  - Skip CI dispatch entirely on Markdown-only branches (`GEMINI.md`, `docs/*.md`).
  - Run `python3 scripts/focuslock_audit.py` and confirm only Markdown files are staged before pushing.

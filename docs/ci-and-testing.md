# CI, Testing & Offline VM Rules

Read this reference before modifying `domain/`, `app/src/test/`, `app/build.gradle.kts`, or `.github/workflows/build.yml`.

## 1. Pure Kotlin `domain/` Testing Seam
- **Locations:**
  - Production domain logic: `app/src/main/java/com/focuslock/app/domain/`
  - JVM unit tests: `app/src/test/java/com/focuslock/app/domain/`
- **Current Pure-JVM Domain Suite:**
  - `AkrasiaRuleMath.kt` -> `AkrasiaRuleMathTest.kt` (asymmetric 7-day rule-change horizon & budgeted emergency override)
  - `BingeVelocityMath.kt` -> `BingeVelocityMathTest.kt` (rolling-window binge-velocity circuit breaker)
  - `CooldownMath.kt` -> `CooldownMathTest.kt` (monotonic + wall-clock fallback cooldowns & upward ratchets)
  - `DarkRoomGuardMath.kt` -> `DarkRoomGuardMathTest.kt` (tilt/lux/debounce state machine)
  - `NotificationDigestMath.kt` -> `NotificationDigestMathTest.kt` (quiet-window batching & critical bypass rules)
  - `PrivateDnsPolicyMath.kt` -> `PrivateDnsPolicyMathTest.kt` (RFC 1123/7858 DoT validation & 30-day bounded lock reconciliation)
  - `QuickBlockMath.kt` -> `QuickBlockMathTest.kt` (extend-only Quick Block engine & codec)
  - `QuickBlockReconcileMath.kt` -> `QuickBlockReconcileMathTest.kt` (non-clobbering suspension reconciler & hard denylist)
  - `RecoveryMath.kt` -> `RecoveryMathTest.kt` (Crockford Base32 recovery codes & lockout math)
  - `ResetTimerMath.kt` -> `ResetTimerMathTest.kt` (reset timer & 4-4-4-4 box-breathing cue math)
  - `ScheduleCodec.kt` -> `ScheduleCodecTest.kt` (schedule wire codec)
  - `ScheduleMath.kt` -> `ScheduleMathTest.kt` (DST-aware schedule window evaluation)
  - `UsageDigestMath.kt` -> `UsageDigestMathTest.kt` (pseudonymized daily usage digests & rolling baselines)
  - `UsageQuotaMath.kt` -> `UsageQuotaMathTest.kt` (active-only daily quotas & circadian 04:30 quota-day windows; legacy quota assertions also live in `UsageSessionReconstructorTest.kt`)
  - `UsageSessionReconstructor.kt` -> `UsageSessionReconstructorTest.kt` (dual-bucket active/passive usage reconstruction)
  - `ZenRulePolicyMath.kt` -> `ZenRulePolicyMathTest.kt` (Zen schedule union, strictest-tier selection & alarm/emergency invariants)
- **Framework:** JUnit 4 (`junit:junit:4.13.2`).
- **Strict Purity:**
  - Zero `android.*` imports inside `domain/`.
  - Pass timestamps, offsets, sets, and primitives explicitly so tests are 100% deterministic on the JVM.
- **No Robolectric & No `isReturnDefaultValues`:**
  - Do **not** add Robolectric dependencies.
  - Never enable `testOptions { unitTests.isReturnDefaultValues = true }` in `app/build.gradle.kts` — silent default return values hide broken Android framework assumptions instead of enforcing clean domain extraction.

## 2. Offline VM Verification Harness
- **Domain Unit-Test & Audit Runner (`scripts/run_domain_tests.sh`):**
  ```bash
  bash scripts/run_domain_tests.sh --base <base-rev>
  ```
  - Compiles every `app/src/main/java/com/focuslock/app/domain/*.kt` and `app/src/test/java/com/focuslock/app/domain/*.kt` offline using the preinstalled Kotlin compiler (`org.jetbrains.kotlin.cli.jvm.K2JVMCompiler`) and offline JARs (`kotlin-stdlib`, `junit-4.13.2`, `hamcrest-core-1.3`) under `/usr/share/gradle-8.8/lib`.
  - Discovers and runs every compiled `*Test` class via `org.junit.runner.JUnitCore`, printing truncated failure blocks on error or `DOMAIN_TESTS=PASS (<N> tests)` on success.
  - Automatically chains `python3 scripts/focuslock_audit.py --base <base-rev>` (default `--base HEAD~1`) and reports `AUDIT=PASS` or truncated `FAIL:`/`WARN:` diagnostics.
- **Static & Invariant Verifier (`scripts/focuslock_audit.py`):**
  ```bash
  python3 scripts/focuslock_audit.py --base <base-rev>
  ```
  - **Syntax & Hygiene:** Lexer-aware Kotlin delimiter validation (`check_kotlin_delimiters`) and unused import detection (`find_unused_imports`) across `app/src/main/java/**/*.kt`.
  - **Device Owner Safety Invariants:** Hard-blocks `DISALLOW_FACTORY_RESET`, checks for plaintext recovery-code logging (`Log.*`), and verifies the `com.sec.android.` wildcard safety filter remains intact in `AppSuspensionManager.kt` (`--allow-suspension-manager` only when explicitly permitted).
  - **Protected Files Gate:** Flags `PROTECTED_FILE_MODIFIED` when protected files (`AndroidManifest.xml`, `DeviceOwnerReceiver.kt`, `BootReceiver.kt`, `AccessibilityWatchdogService.kt`, `build.gradle*`, `settings.gradle*`, `.github/workflows/`, `res/xml/`) appear in the diff against `--base`. Expected **only** when explicitly instructed; never ignore on unrelated tasks.
  - **Unit-Test Tamper Guard (`detect_test_tamper`):** Inspects `git diff --unified=0` under `app/src/test/` against `--base` and fails with `TEST_TAMPER` if any existing `@Test` annotation or `assert*(` call is removed, or if `@Ignore` is added. Strictly additive `@Test` methods pass cleanly; `--allow-test-edit` is reserved for explicit test-editing instructions.
  - **Android API 35 Symbol Verification (`api35_javap`):** Runs `javap` against `/opt/android-sdk/platforms/android-35/android.jar` (when present, unless `--skip-javap` is passed) to verify every required `UserManager` and `DevicePolicyManager` symbol in `REQUIRED_API35_SYMBOLS` exists in API 35.
- **Offline VM Guardrails:**
  - Run `bash scripts/run_domain_tests.sh --base <base-rev>` and `python3 scripts/focuslock_audit.py --base <base-rev>` locally before committing.
  - Do **not** run local `gradle` or `local_verify.sh` on this VM.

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

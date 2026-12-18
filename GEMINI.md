# FocusLock Engineering & Safety Rules

## Target Environment
- Device: Samsung Galaxy A14 (SM-A145F), Android 15 (One UI 7.0), Device Owner mode.
- Language/UI: Kotlin + Jetpack Compose.

## Scope & Anti-Hallucination Rules
1. Make minimal, surgical edits only. Never refactor unrelated files, rename packages, or alter existing UI fonts/styling unless explicitly requested.
2. Never edit `.github/workflows/`, Gradle signing configs, or `AndroidManifest.xml` components/permissions unless explicitly instructed.
3. Never add new third-party dependencies to `build.gradle` / `build.gradle.kts` without explicit approval.
4. Use only standard Android API <= 35 methods verified in this codebase; never invent Samsung-private APIs.
5. Never commit or push directly to `main`. Always work on a new branch named `ai/<short-task-name>`.

## Device Owner Hard Invariants (NEVER VIOLATE)
1. **Lock Task / Boot Shield (`startLockTask`)**:
   - Must verify `dpm.isLockTaskPermitted(packageName)` before entering Lock Task.
   - Must include a hard failsafe timeout (<= 15 seconds) or guaranteed escape trigger that calls `stopLockTask()`.
   - Must never trap the user in an infinite boot/lock loop if the app crashes or the screen unlocks.
2. **App Freezing (`setApplicationHidden`)**:
   - Must check a hard denylist before hiding any package.
   - NEVER allow hiding: `android`, `com.android.systemui`, `com.android.settings`, `com.google.android.gms`, `com.android.vending`, `com.focuslock.app`, Samsung launcher/system UI (`com.sec.android.*`), the active IME keyboard, the active WebView provider, or any package required by `AccessibilityWatchdogService`.
   - Every hide operation must be reversible via an explicit unhide method.

## Required End-of-Task Report
After editing, always output:
1. Exact files modified (1-line reason each).
2. Every `DevicePolicyManager`, `AccessibilityService`, or `BroadcastReceiver` call added or changed (or state "None").
3. Exact manual test steps and the `adb logcat` tag to verify on the Galaxy A14.

## Verified Baseline & Hardware Testing Rules
- **Verified Baseline (M4B Step 1)**: Manual 10-second Lock Task (auto-release at 10s, cross-tab manual exit, and screen-off >10s safe release on unlock) is verified working on Samsung Galaxy A14 (SM-A145F) running Android 15 / One UI 7.0.
- **PC/ADB Mandatory Pre-Flight Rule**: Any build modifying `BootReceiver.kt` or boot-triggered Lock Task MUST NOT be tested phone-only. It requires a PC with live `adb devices` confirmed before APK installation, and `adb shell am force-stop com.focuslock.app` ready as the USB escape hatch.

## Verification Tooling
- A `PreToolUse` hook (`.agents/hooks.json` -> `scripts/protected_files_gate.py`) hard-blocks edits to protected files and `DISALLOW_FACTORY_RESET`.
- Before committing, run `python3 scripts/focuslock_audit.py` (or `python3 scripts/focuslock_audit.py --allow-suspension-manager` ONLY if Patch 2 requires a helper in `AppSuspensionManager.kt`) instead of writing ad-hoc inline Python verification scripts. Fix all `FAIL` and `WARN` items before pushing.

## Milestone 6 (Patch 1 of 2) Snapshot
- `BrowserDnsPolicyManager.kt` owns `browser_lock` (Chrome http/https persistent preferred + 4-probe generic browser discovery/suspension + foreground auto-sweep), `chrome_policy_lock` (`setApplicationRestrictions` with typed `IncognitoModeAvailability=1`, `DnsOverHttpsMode="off"`, `ForceGoogleSafeSearch`, `ForceYouTubeRestrict`, `String[] URLBlocklist/URLAllowlist`), and `dns_lock` (RFC 7858 validation + atomic DoT host before `DISALLOW_CONFIG_PRIVATE_DNS`/`DISALLOW_CONFIG_VPN`).
- `CooldownManager.kt` & `WatchdogPreferences.kt` (Direct-Boot `focuslock_watchdog_de`) register all 6 keys (`launcher_lock`, `default_apps_lock`, `recents_lock`, `browser_lock`, `chrome_policy_lock`, `dns_lock`) with `30s`-`7d` presets; `SAFE_BATCH_EXCLUDED_LOCK_KEYS` skips `adb_lock`, `install_lock`, `recents_lock`, `default_apps_lock`, `dns_lock`.
- `launcher_lock` <-> `recents_lock` bidirectional interlock (UI + IO): `recents_lock` requires `com.focus.launcher` installed, ready, and pinned via `launcher_lock` before suspending `com.sec.android.app.launcher` (`setPackagesSuspended` only); `launcher_lock` refuses unlock cooldown & completion while `recents_lock` is armed.
- Ownership isolation: `browserLockSuspendedPackages` tracks only newly `browser_lock`-suspended browsers and never unsuspends `userSuspendedPackages` or `hiddenPackages`; `chrome_policy_lock` stores JSON config in `DE_KEY_CHROME_POLICY_CONFIG_JSON` and enforces strict monotonic one-way updates while armed or cooling down.


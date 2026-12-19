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

## FocusLock Vault v1 Final Architecture
- **Duration Ladder & Upward-Only Ratchet (`CooldownManager.kt`, `LockControlsUi.kt`)**:
  - 9 standard presets (`30s`, `1h`, `6h`, `12h`, `24h`, `2d`, `3d`, `5d`, `7d`) in a 3x3 grid (`86_400_000L` formats as `24h`, `2L * 86_400_000L` as `2d`); 6 high-security presets (`12h`-`7d`) in a 2x3 grid (`adb_lock`, `safe_boot_lock`, `recovery_key_lock`).
  - `ratchetArmedDurationUp` enforces monotonic increases strictly in domain logic (rejects `<= existingArmedMs` and enforces minimum durations), atomically cancels any active unlock cooldown when extending, persists via Direct-Boot synchronous `commit()`, and drives both single-card `↑` chips and **Batch Arm & Ratchet Up**.
- **Universal Per-App `SUSPEND` Dialer (`SuspendControlsUi.kt`, `CooldownManager.kt`, `WatchdogPreferences.kt`)**:
  - Independent `app_suspend:<pkg>` and `app_freeze:<pkg>` keys (separate from system lock keys), Direct-Boot `defaultAppLockDurationMs` (default `30s`), one-time `30s` upgrade backfill for pre-existing suspended/hidden packages not exclusively held by `browser_lock`, inline expandable 3x3 timer/ratchet pills, collapsible Universal App Dialer card (default timer + batch lock/ratchet), and bulk unlock replaced with **Start Cooldown for All Locked Apps**.
  - Mutual ownership isolation with `browser_lock`: `SUSPEND` cannot suspend `com.android.chrome` or unsuspend `browser_lock`-held browsers while `browser_lock` is armed; unlocking `browser_lock` never unsuspends a browser that has an active `app_suspend:<pkg>` lock.
- **Companion Shield, Sideload & Apps Control (`SystemPolicyManager.kt`)**:
  - `companion_shield_lock`: protects user-selected companion apps (e.g., `com.focus.launcher`) via unified `reconcileUserControlDisabledPackages()` (API 30+ guard) and per-package `setUninstallBlocked`; monotonic one-way additions while armed; unlocking never strips FocusLock itself while `user_control_lock` or `uninstall_lock` is armed.
  - `unknown_sources_lock`: `UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY` (API 29+ guard), excluded from Select All Safe.
  - `apps_control_lock`: `UserManager.DISALLOW_APPS_CONTROL`, mandatory confirmation dialog at any duration (including `30s`) and on upward ratchet, excluded from Select All Safe.
  - `AppSuspensionManager.kt` remains untouched with its broad `com.sec.android.*` safety filter intact.
- **Offline Emergency Recovery Vault (`EmergencyRecoveryManager.kt`, `WatchdogPreferences.kt`, `LockControlsUi.kt`)**:
  - 100% offline 16-char Crockford Base32 (`XXXX-XXXX-XXXX-XXXX`) generated with `SecureRandom`, stored only as 16-byte salt + `PBKDF2WithHmacSHA256` (100,000 iterations, iterated SHA-256 fallback) via Direct-Boot `commit()`, verified with `MessageDigest.isEqual`.
  - Direct-Boot persistent brute-force lockout (5 consecutive failures -> 15-minute lockout across kill/reboot).
  - Anti-tamper `recovery_key_lock` (`>= 12h`): disabling or rotating requires either the current valid code or completing the cooldown.
  - Strict reverse-order teardown (`recents_lock` strictly before `launcher_lock`; DNS restrictions cleared before `setGlobalPrivateDnsModeOpportunistic`); supports High-Impact Only or All System Locks scope.
- **Patch 1 DNS & UI Hotfixes (`BrowserDnsPolicyManager.kt`, `LockControlsUi.kt`, `MainActivity.kt`)**:
  - Header updated to `FOCUSLOCK // VAULT v1`; DNS preset chips shortened to `AdGuard`, `Cloudflare`, `Custom` with explicit `dnsCustomMode` so unlocked selections never snap back to `livePrivateDnsHost` on refresh/recomposition.
  - `armDnsLock` checks verified manual Private DNS fallback (`dpm.getGlobalPrivateDnsMode/Host` and `Settings.Global` `private_dns_mode/specifier`) when `setGlobalPrivateDnsModeSpecifiedHost` fails/throws on port-853 probe; if matching host is already configured, locks `DISALLOW_CONFIG_PRIVATE_DNS` + `DISALLOW_CONFIG_VPN`. Unlock always clears restrictions first and logs opportunistic reset status without failing unlock.

## M7.5 Watchdog & Overlay Guard Hardening
- Dedicated `SettingsGuardAccessibilityService.kt` (`res/xml/settings_guard_accessibility_config.xml`, `res/values/strings.xml`, registered in `AndroidManifest.xml` + `proguard-rules.pro`) guards Settings/Device Care with XML package scoping, `OnSharedPreferenceChangeListener` caching (zero disk I/O per event), multi-window `windows` scan (`<= 120` nodes, depth `<= 10`), stale-class freshness protection, and debounced `GLOBAL_ACTION_BACK` -> single `GLOBAL_ACTION_HOME` escalation (`AccessibilityWatchdogService.kt` untouched).
- `watchdog_lock` (`30s`–`7d` + upward ratchet, All-Locks recovery teardown): monotonically locks `WATCHDOG` tab Stop/uncheck (UI + `WatchdogPreferences`), auto-guards `SettingsGuardAccessibilityService` for self-healing via `WRITE_SECURE_SETTINGS`, and guards Accessibility Settings + Samsung Device Care sleeping rules targeting FocusLock.
- `overlay_guard_lock` (`30s`–`7d` + upward ratchet, High-Impact + All-Locks recovery teardown): surgically guards `"Appear on top"` Settings screens (`Block Entire Screen` default vs monotonic `Protected Apps Only`) without touching `UserManager.DISALLOW_APPS_CONTROL` or general App Info.
- **Reminder:** Re-lock `"AndroidManifest.xml"` and `"/res/xml/"` / `"res/xml/"` in `scripts/protected_files_gate.py` and `scripts/focuslock_audit.py` after M7.5 merges.

## M8A Anti-Race & Tier-1 Hardening
- `SettingsGuardAccessibilityService.kt` anti-race hardening: runtime `notificationTimeout = 0L` + `TYPE_VIEW_CLICKED` pre-emptive row intercept (`Appear on top` in `App info` without blocking normal `App info`, plus FocusLock rows in Accessibility/Device Care), instant opaque touch-eating `TYPE_ACCESSIBILITY_OVERLAY` shield (`350ms` non-Settings/Home dismiss + `1_500ms` hard TTL + lifecycle/disarm teardown), and direct `GLOBAL_ACTION_HOME` at `120ms` throttle.
- `chrome_policy_lock` v2 (`BrowserDnsPolicyManager.kt`): 22 Android-verified Chrome policies (zero Desktop-only keys), JSON-encoded `URLBlocklist` (`<= 1,000`) merging user rules with proxy/archive/alt-search/`chrome://flags|inspect|net-internals|net-export`/non-HTTP-scheme defaults, and Chrome Clear-Data protection via `reconcileUserControlDisabledPackages()` while `chrome_policy_lock` or `browser_lock` is armed.
- `webview_shield_lock` (`WebViewPolicySyncManager.kt`, `M8HardeningUi.kt`): pushes `com.android.browser:URLBlocklist`, `URLAllowlist`, and `DnsOverHttpsMode="off"` (stripping `chrome://*`) across installed user apps + verified system WebView hosts (`captiveportallogin`, Gmail, Samsung Account, Settings), with manual Re-Sync, auto-resync on Chrome URL updates, and isolated `Bundle()` disarm cleanup.
- Android 15 DPM & One UI 7 reinforcements (`SystemPolicyManager.kt`, `M8HardeningUi.kt`, `EmergencyRecoveryManager.kt`): `DISALLOW_NETWORK_RESET` in `dns_lock` (preserving M7 manual Private DNS fallback), `ADB_ENABLED=0` in `adb_lock`, `POST_NOTIFICATIONS` grant + best-effort `setPermittedAccessibilityServices` in `watchdog_lock`, `assist_keyguard_lock` (`DISALLOW_ASSIST_CONTENT` API 35+, `DISALLOW_USER_SWITCH` API 28+, `KEYGUARD_DISABLE_SHORTCUTS_ALL` API 34+, secondary-user audit), opt-in monotonic `oem_escape_lock` (19 curated One UI 7 escape packages, isolated from `SUSPEND`), and `OneUiPersistenceChecklistCard` in `WATCHDOG`.
- M8B-Lite safety & tamper closure: `WebViewPolicySyncManager` read-modify-write `Bundle` merge/cleanup + `WEBVIEW_HARD_DENYLIST` (no system host clobbering), `DISALLOW_SAFE_BOOT` in `watchdog_lock`, `DISALLOW_ADD_USER` in `assist_keyguard_lock`, `chrome://download-internals|chrome-urls` + domain-only `URLBlocklist` `http(s)://` stripping (preserving `chrome://policy`), and `googlequicksearchbox` <-> Gemini warning.

## Local Verification & Build Hygiene
- Check `command -v /usr/share/gradle/bin/gradle >/dev/null 2>&1` first (if missing on a bare VM, print `LOCAL_GRADLE_UNAVAILABLE` and fall back to GitHub Actions CI).
- Fast mid-edit check: `ANDROID_HOME=/opt/android-sdk /usr/share/gradle/bin/gradle compileReleaseKotlin --no-daemon --console=plain --warning-mode=none > /tmp/focuslock_gradle.log 2>&1`
- Mandatory pre-push gate: `ANDROID_HOME=/opt/android-sdk /usr/share/gradle/bin/gradle assembleRelease --no-daemon --console=plain --warning-mode=none > /tmp/focuslock_gradle.log 2>&1`
- On failure, inspect only compressed errors (<=30 lines): `grep -E "e:|ERROR|FAILURE|Lint|R8|\.kt:[0-9]+" /tmp/focuslock_gradle.log | head -n 30`
- Always run `rm -rf .gradle app/build` before committing.
- Monolith read discipline: for files >350 LOC (`MainActivity.kt`, `LockControlsUi.kt`, `SystemPolicyManager.kt`, `BrowserDnsPolicyManager.kt`), use `rg -n --max-count 20` + <=100-line slices instead of full-file reads.
- Cap remote CI retry loops at 2 rounds max before escalating.

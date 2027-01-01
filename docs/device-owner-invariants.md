# Device Owner Invariants & Android 15 / One UI 7.0 Traps

Read this reference before modifying `SystemPolicyManager.kt`, `WebViewPolicySyncManager.kt`, `BrowserDnsPolicyManager.kt`, `BootReceiver.kt`, or `AndroidManifest.xml`.

## 1. Hard Denylists (Never Bypass)
- **`WEBVIEW_HARD_DENYLIST` (`WebViewPolicySyncManager.kt`):**
  - Never push managed WebView restrictions (`com.android.browser:URLBlocklist`, `URLAllowlist`, `DnsOverHttpsMode`) to `com.android.vending` (Google Play Store) or critical system hosts that break billing, updates, or auth.
  - Always use read-modify-write `Bundle` merges and isolated cleanup on disarm so unrelated app restrictions are never clobbered.
- **`OEM_ESCAPE_HARD_DENYLIST` (`SystemPolicyManager.kt`):**
  - Keep `com.google.android.googlequicksearchbox` in `OEM_ESCAPE_HARD_DENYLIST` (suspending it breaks Gemini / system search dependencies).
  - Keep `oem_escape_lock` strictly opt-in, monotonic while armed, and isolated from `SUSPEND` (`userSuspendedPackages`).
- **App Freezing / Suspension (`AppSuspensionManager.kt`):**
  - Never hide or suspend `android`, `com.android.systemui`, `com.android.settings`, `com.google.android.gms`, `com.android.vending`, `com.focuslock.app`, `com.sec.android.*` (except explicit `recents_lock` suspension of `com.sec.android.app.launcher` when `com.focus.launcher` is pinned), the active IME keyboard, or the active WebView provider.
  - Every hide/suspend operation must be reversible via an explicit unhide/unsuspend path.
- **Factory Reset:**
  - Never set `UserManager.DISALLOW_FACTORY_RESET`.

## 2. Direct Boot & Scheduling Rules
- **Device-Encrypted Storage (`focuslock_watchdog_de`):**
  - All lock states, cooldown deadlines, ratchets, and recovery vault hashes live in Direct-Boot SharedPreferences (`focuslock_watchdog_de`) via `createDeviceProtectedStorageContext()`.
  - Never read credential-encrypted storage (`PreferenceManager` default or `DataStore` on CE context) inside `BootReceiver` before `ACTION_USER_UNLOCKED`.
- **No `WorkManager` in Direct Boot:**
  - `WorkManager` relies on credential-encrypted SQLite storage and will crash or stall during Direct Boot (`LOCKED_BOOT_COMPLETED`).
  - Use `AlarmManager` with `directBootAware="true"` receivers for lock/cooldown schedules that must survive reboots before unlock.
- **Lock Task Failsafe:**
  - Verify `dpm.isLockTaskPermitted(packageName)` before calling `startLockTask()`.
  - Always enforce a hard failsafe timeout (<= 15s) or guaranteed escape calling `stopLockTask()`.

## 3. Android 15 (API 35) & One UI 7.0 Traps
- **Static `ACTION_PACKAGE_ADDED` Ignored on API 35:**
  - Implicit manifest-declared `ACTION_PACKAGE_ADDED` receivers are ignored on modern Android / API 35.
  - Do not rely on static manifest registration for new-package sweeps; use foreground/runtime sweeps or dynamic registration instead.
- **Time & Timezone Tamper Protection:**
  - Combine `dpm.setAutoTimeEnabled(admin, true)` and `dpm.setAutoTimeZoneEnabled(admin, true)` with `UserManager.DISALLOW_CONFIG_DATE_TIME` so cooldown timers cannot be bypassed by clock manipulation.
- **Profile Creation Bypass (API 35 / One UI 7.0):**
  - Guard against secondary/private profile escapes using `UserManager.DISALLOW_ADD_PRIVATE_PROFILE` (API 35+), `UserManager.DISALLOW_ADD_USER`, and `UserManager.DISALLOW_USER_SWITCH` (`UserManager.DISALLOW_ADD_CLONE_PROFILE` is `@hide` in AOSP, not in the public API 35 SDK, and is automatically enforced by Android for Device Owner).
- **Private DNS (`dns_lock`):**
  - `setGlobalPrivateDnsModeSpecifiedHost` can fail on port-853 probe; preserve the verified manual Private DNS fallback check (`getGlobalPrivateDnsMode`/`Host` + `Settings.Global`) before locking `DISALLOW_CONFIG_PRIVATE_DNS`, `DISALLOW_CONFIG_VPN`, and `DISALLOW_NETWORK_RESET`.
- **Teardown Ordering:**
  - Always tear down `recents_lock` strictly before `launcher_lock`, and clear DNS restrictions before resetting Private DNS to opportunistic mode.

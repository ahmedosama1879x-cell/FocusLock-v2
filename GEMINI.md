# FocusLock-v2 Agent Harness (`GEMINI.md`)

## 1. Project & Pinned Stack
- **App ID / Namespace:** `com.focuslock.app` (Device Owner mode, Kotlin + Jetpack Compose)
- **Target Hardware:** Samsung Galaxy A14 (`SM-A145F/DS`, 4 GB RAM, Android 15 / API 35, One UI 7.0)
- **SDK & Build (`build.gradle.kts`, `app/build.gradle.kts`):**
  - `compileSdk = 35`
  - `targetSdk = 34`
  - `minSdk = 26`
  - Java / `jvmTarget = 17`
  - Release build: `isMinifyEnabled = true`, `isShrinkResources = true`
- **Pinned Plugin & Library Versions:**
  - Android Gradle Plugin (`com.android.application`): `8.5.2`
  - Kotlin (`org.jetbrains.kotlin.android` & `org.jetbrains.kotlin.plugin.compose`): `2.0.21`
  - Jetpack Compose BOM (`androidx.compose:compose-bom`): `2024.10.01`
  - Unit Testing (`junit:junit`): `4.13.2`
  - AndroidX & Coroutines: `core-ktx:1.13.1`, `lifecycle-runtime-{ktx,compose}:2.8.6`, `activity-compose:1.9.3`, `datastore-preferences:1.1.1`, `kotlinx-coroutines-android:1.8.1`

## 2. Module & File Map
All main sources live under `app/src/main/java/com/focuslock/app/` and JVM tests under `app/src/test/java/com/focuslock/app/`:
- **UI (Jetpack Compose):**
  - `MainActivity.kt` — Top-level shell, tab navigation, state orchestration.
  - `LockControlsUi.kt` — System lock cards, 3x3/2x3 duration/ratchet grids, recovery vault UI.
  - `SuspendControlsUi.kt` — Universal per-app `SUSPEND` dialer, inline timers, batch cooldowns.
  - `M8HardeningUi.kt` — WebView shield, assist/keyguard, OEM escape, One UI persistence checklist.
  - `ResetTimerUi.kt` — COCKPIT Monotonic Core Timer & box-breathing UI.
  - `ui/CockpitOverviewSection.kt` — Cockpit status overview & Quick Block launcher.
  - `ui/QuickBlockSection.kt`, `ui/ShieldsControlSection.kt`, & `ui/BehaviorGuardSection.kt` — Modular Tactical Pixel HUD sections (`ui/theme/TacticalTokens.kt`, `ui/components/TacticalChrome.kt`, `ui/components/PixelHudSprites.kt`).
  - `ui/ShieldCardTimerBar.kt` — Unified per-card `CooldownManager` timer bar (`30s`–`7d`, upward-only) shared across Vault & Behavior Guard cards.
  - `ui/PrivateDnsCard.kt`, `ui/HistoryAccountabilityCard.kt`, `ui/CustomUrlBlocklistCard.kt`, `ui/ZenGrayscaleCard.kt` (Greyscale Lock), `ui/DarkRoomGuardCard.kt`, `ui/AkrasiaHorizonCard.kt`, & `ui/SelfUpdatePanel.kt` — Modular Tactical HUD cards.
- **Policy & Core Logic:**
  - `SystemPolicyManager.kt` — DPM restrictions, companion shield, assist/keyguard, OEM escape locks, split install/uninstall/sideload locks.
  - `AppStoreLockManager.kt` — Legacy app-store lock restoration & Play Store unhide safety helper (card dropped in M18B).
  - `BrowserDnsPolicyManager.kt` — `browser_lock`, `chrome_policy_lock` v2, History Accountability Lock, Custom URL Blocklist, Chrome download policy, Private DNS (`dns_lock`).
  - `PrivateDnsManager.kt` — API 35 Device Owner Private DNS DoT manager (`PrivateDnsPolicyMath`).
  - `ZenRuleManager.kt` — Direct Samsung Colour Correction Greyscale (`Settings.Secure` daltonizer `mode 0`) + legacy Zen teardown manager (`ZenRulePolicyMath`).
  - `DarkRoomGuardManager.kt` — Calibrated Galaxy A14 (`STK33512` `2.0 lx / 6.0 lx`) screen-ON-only Dark-Room Guard runtime manager.
  - `UsageBehaviorMonitor.kt` — Live `PACKAGE_USAGE_STATS` monitor feeding `BingeVelocityMath` and `04:30` circadian `UsageQuotaMath`.
  - `UsageTelemetryEngine.kt`, `UsageTelemetryStore.kt`, & `UsageDigestUploader.kt` — API 35 `UsageEventsQuery` telemetry capture, Direct-Boot store, and pseudonymized digest uploader.
  - `SelfUpdateManager.kt` — Signed anti-downgrade APK verifier & async Device Owner `PackageInstaller` self-updater (`SelfUpdateVerifyMath`).
  - `ScheduleManager.kt` — Direct-Boot `AlarmManager` schedule engine.
  - `QuickBlockManager.kt` — Direct-Boot Quick Block engine & non-clobbering suspension reconciler.
  - `WebViewPolicySyncManager.kt` — Managed WebView URL/DoH restrictions across installed apps.
  - `WatchdogPreferences.kt` — Direct-Boot (`focuslock_watchdog_de`) persistent state & preferences.
  - `CooldownManager.kt` — Lock states, upward-only ratchets, cooldown timers, bidirectional interlocks, per-card shield timers.
  - `EmergencyRecoveryManager.kt` — Offline Crockford Base32 recovery vault & reverse-order teardown.
  - `AppSuspensionManager.kt` — App suspension/hiding with `com.sec.android.*` safety filter.
- **Pure Kotlin Domain (`domain/` — zero `android.*` imports, verified via `scripts/run_domain_tests.sh`):**
  - `domain/AppStoreLockMath.kt` — Explicit known app-store classification & ownership-safe release math (`AppStoreLockMathTest.kt`).
  - `domain/CooldownMath.kt` — Pure duration, ratchet, and cooldown math (`CooldownMathTest.kt`).
  - `domain/RecoveryMath.kt` — Pure recovery code & lockout math (`RecoveryMathTest.kt`).
  - `domain/ScheduleMath.kt` & `domain/ScheduleCodec.kt` — Schedule window evaluation & wire codec (`ScheduleMathTest.kt`, `ScheduleCodecTest.kt`).
  - `domain/ResetTimerMath.kt` — Reset timer & 4-4-4-4 box-breathing cue math (`ResetTimerMathTest.kt`).
  - `domain/QuickBlockMath.kt` & `domain/QuickBlockReconcileMath.kt` — Extend-only Quick Block engine, denylist, & reconcile math (`QuickBlockMathTest.kt`, `QuickBlockReconcileMathTest.kt`).
  - `domain/DarkRoomGuardMath.kt` — Calibrated Galaxy A14 `STK33512` (`2.0 lx / 6.0 lx`, last-seen lux hold) & tilt/lux/debounce Dark-Room Guard math (`DarkRoomGuardMathTest.kt`).
  - `domain/GoogleAppGuardMath.kt` — History Accountability, Gemini-safe Google App guard, & Colour Correction screen matching (`GoogleAppGuardMathTest.kt`).
  - `domain/SelfUpdateVerifyMath.kt` — APK signature/version verification & Chrome download policy (`github.com`/`githubusercontent.com` exemption) math (`SelfUpdateVerifyMathTest.kt`).
  - `domain/ShieldCardLockMath.kt` — Per-card `CooldownManager` + Core Timer OR-gating math (`ShieldCardLockMathTest.kt`).
  - `domain/UrlBlocklistMath.kt` — Custom URL blocklist & Adult-Game Hubs normalization math (`UrlBlocklistMathTest.kt`).
  - `domain/UsageSessionReconstructor.kt`, `domain/UsageQuotaMath.kt`, & `domain/UsageDigestMath.kt` — Dual-bucket usage sessions, active-only quotas & 04:30 circadian reset, & pseudonymized digests (`UsageSessionReconstructorTest.kt`, `UsageQuotaMathTest.kt`, `UsageDigestMathTest.kt`).
  - `domain/PrivateDnsPolicyMath.kt` — DoT hostname validation, 30-day bounded lock, & drift reconciliation (`PrivateDnsPolicyMathTest.kt`).
  - `domain/ZenRulePolicyMath.kt` — Zen schedule union, strictest-tier selection, & alarm/emergency safety invariants (`ZenRulePolicyMathTest.kt`).
  - `domain/NotificationDigestMath.kt` — Quiet-window notification batching & critical bypass rules (`NotificationDigestMathTest.kt`).
  - `domain/AkrasiaRuleMath.kt` — Asymmetric 7-day rule-loosening horizon & 1-per-7-day emergency override token math (`AkrasiaRuleMathTest.kt`).
  - `domain/BingeVelocityMath.kt` — Rolling-window binge-velocity circuit breaker & cooldown/grayscale recommendation math (`BingeVelocityMathTest.kt`).
- **Services & Receivers:**
  - `SettingsGuardAccessibilityService.kt` — Anti-race Settings/Device Care, Colour Correction, & overlay guard (with 60s Usage Access exemption).
  - `AccessibilityWatchdogService.kt` — Accessibility self-healing watchdog.
  - `ScheduleAlarmReceiver.kt` — Direct-Boot schedule transition alarm receiver.
  - `BootReceiver.kt` — Direct-Boot & boot-completed policy re-enforcement.
  - `DeviceOwnerReceiver.kt` — `DeviceAdminReceiver` entry point.

## 3. Non-Negotiable Invariants
1. **Zero root** and **zero Samsung Knox SDK** — use only standard Android API <= 35 Device Owner APIs.
2. **Zero `DISALLOW_FACTORY_RESET`** — never block factory reset (hard-blocked by `focuslock_audit.py`).
3. **Zero full-packet `VpnService`** — enforce filtering via Private DNS + Chrome/WebView managed policies.
4. **Zero `FOREVER` permanent locks** — every lock must have a bounded cooldown and preserve friend-held offline emergency recovery (`EmergencyRecoveryManager`).
5. **Hard Denylists:**
   - Keep `com.google.android.googlequicksearchbox` in `OEM_ESCAPE_HARD_DENYLIST`.
   - Keep `com.android.vending` free of WebView managed restrictions (`WEBVIEW_HARD_DENYLIST`).
6. **Pure Kotlin Domain Seam:**
   - `app/src/main/java/com/focuslock/app/domain/` must remain pure Kotlin with **zero `android.*` imports**.
7. **Direct-Boot Storage:**
   - Preserve device-encrypted SharedPreferences (`focuslock_watchdog_de`) for all lock, cooldown, and recovery state.

## 4. Workflow & Scoped Docs Routing Table
- **Locate-then-read:** Use `rg -n` and bounded `sed -n` slices (<= 100 lines) instead of full-file reads on large files.
- **Branch discipline:** Always work on and push only to `ai/<short-task-name>` branches; never commit or push directly to `main`.
- **Offline VM & CI hygiene:** Run `bash scripts/run_domain_tests.sh` and `python3 scripts/focuslock_audit.py` locally. Never run local `gradle` or `local_verify.sh`, and never poll GitHub Actions CI in a loop.
- **Docs-only branches:** Skip CI dispatch when only Markdown files are modified.

| When editing... | Read first |
| :--- | :--- |
| `SystemPolicyManager.kt`, `WebViewPolicySyncManager.kt`, `BrowserDnsPolicyManager.kt`, `BootReceiver.kt`, or `AndroidManifest.xml` | [docs/device-owner-invariants.md](docs/device-owner-invariants.md) |
| `domain/`, `app/src/test/`, `app/build.gradle.kts`, or `.github/workflows/build.yml` | [docs/ci-and-testing.md](docs/ci-and-testing.md) |

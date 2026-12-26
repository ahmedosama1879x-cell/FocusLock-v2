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
  - `ui/QuickBlockSection.kt`, `ui/ShieldsControlSection.kt`, `ui/BehaviorGuardSection.kt`, & `ui/CircadianUsageListUi.kt` — Modular Tactical Pixel HUD sections (`ui/theme/TacticalTokens.kt`, `ui/components/TacticalChrome.kt`, `ui/components/PixelHudSprites.kt`).
  - `ui/ShieldCardTimerBar.kt` — Unified per-card `CooldownManager` timer bar (`30s`–`7d`, upward-only) shared across Vault & Behavior Guard cards.
  - `ui/PrivateDnsCard.kt`, `ui/HistoryAccountabilityCard.kt`, `ui/CustomUrlBlocklistCard.kt`, `ui/ZenGrayscaleCard.kt` (Greyscale Lock), `ui/DarkRoomGuardCard.kt`, `ui/DarkRoomExtrasUi.kt`, `ui/AkrasiaHorizonCard.kt`, & `ui/SelfUpdatePanel.kt` — Modular Tactical HUD cards.
- **Policy & Core Logic:**
  - `SystemPolicyManager.kt` — DPM restrictions, companion shield, assist/keyguard, OEM escape locks, split install/uninstall/sideload locks.
  - `AppStoreLockManager.kt` — Legacy app-store lock restoration & Play Store unhide safety helper (card dropped in M18B).
  - `BrowserDnsPolicyManager.kt` — `browser_lock`, `chrome_policy_lock` v2, History Accountability Lock, Custom URL Blocklist, Chrome download policy, Private DNS (`dns_lock`).
  - `PrivateDnsManager.kt` — API 35 Device Owner Private DNS DoT manager (`PrivateDnsPolicyMath`).
  - `ZenRuleManager.kt` — Direct Samsung Colour Correction Greyscale (`Settings.Secure` daltonizer `mode 0`) + legacy Zen teardown manager (`ZenRulePolicyMath`).
  - `DarkRoomGuardManager.kt`, `DarkRoomGuardStore.kt`, & `DarkRoomEnforcementHelper.kt` — M18D 3-layer Dark-Room Guard runtime manager (`STK33512`, screen-ON-only), Direct-Boot store (`focuslock_watchdog_de`), 10s heads-up warning (2s light-to-cancel only — no free cancel), 1h upward-only Greyscale Timer Lock, optional 15m QuickBlock routing (`QuickBlockManager.activateExternalQuickBlock`), legacy M18C standalone suspension cleanup, Timer Lock add-only apps & tightening-only sub-toggles, and bounded self-calibration.
  - `UsageBehaviorMonitor.kt` — Live `PACKAGE_USAGE_STATS` monitor feeding `BingeVelocityMath`, `04:30 AM` `CircadianUsageEventsMath` top-apps usage, and incremental live foreground package resolution.
  - `UsageTelemetryEngine.kt`, `UsageTelemetryStore.kt`, & `UsageDigestUploader.kt` — API 35 `UsageEventsQuery` telemetry capture, Direct-Boot store, and pseudonymized digest uploader.
  - `SelfUpdateManager.kt` — Signed anti-downgrade APK verifier & async Device Owner `PackageInstaller` self-updater (`SelfUpdateVerifyMath`).
  - `ScheduleManager.kt` — Direct-Boot `AlarmManager` schedule engine, QuickBlock reconciliation, & legacy M18C Dark-Room cleanup.
  - `QuickBlockManager.kt` & `QuickBlockStorageAlarmHelper.kt` — Direct-Boot Quick Block engine with `AlarmManager` (`ELAPSED_REALTIME_WAKEUP`) expiry scheduling, upward-only external merge (`activateExternalQuickBlock`), truly additive extend (`extendActiveQuickBlock`), live `stateVersion` flow, and non-clobbering suspension reconciler.
  - `WebViewPolicySyncManager.kt` — Managed WebView URL/DoH restrictions across installed apps.
  - `WatchdogPreferences.kt` — Direct-Boot (`focuslock_watchdog_de`) persistent state & preferences.
  - `CooldownManager.kt` — Lock states, upward-only ratchets, cooldown timers, bidirectional interlocks, per-card Timer Locks.
  - `EmergencyRecoveryManager.kt` — Offline Crockford Base32 recovery vault & reverse-order teardown (including QuickBlock & Dark-Room cleanup).
  - `AppSuspensionManager.kt` — App suspension/hiding with `com.sec.android.*` safety filter.
- **Pure Kotlin Domain (`domain/` — zero `android.*` imports, verified via `scripts/run_domain_tests.sh`):**
  - `domain/AppStoreLockMath.kt` — Explicit known app-store classification & ownership-safe release math (`AppStoreLockMathTest.kt`).
  - `domain/CircadianUsageEventsMath.kt` — Exact `04:30 AM` logical-day `UsageEvents` foreground duration reconstructor, open-session clamping, overlap deduplication, and `Xh Ym` formatting (`CircadianUsageEventsMathTest.kt`).
  - `domain/CooldownMath.kt` — Pure duration, ratchet, additive deadline extend, and cooldown math (`CooldownMathTest.kt`).
  - `domain/RecoveryMath.kt` — Pure recovery code & lockout math (`RecoveryMathTest.kt`).
  - `domain/ScheduleMath.kt` & `domain/ScheduleCodec.kt` — Schedule window evaluation & wire codec (`ScheduleMathTest.kt`, `ScheduleCodecTest.kt`).
  - `domain/ResetTimerMath.kt` — Reset timer & 4-4-4-4 box-breathing cue math (`ResetTimerMathTest.kt`).
  - `domain/QuickBlockMath.kt`, `domain/QuickBlockSessionCodec.kt`, & `domain/QuickBlockReconcileMath.kt` — Upward-only external merge, truly additive extend Quick Block engine, wire codec, denylist, & reconcile math (`QuickBlockMathTest.kt`, `QuickBlockReconcileMathTest.kt`).
  - `domain/DarkRoomGuardMath.kt` & `domain/DarkRoomLegacyTiltMath.kt` — M18D 3-layer Dark-Room Guard state machine (distraction-app gate, 20s dwell + 10s warning with 2s light-to-cancel, `22:00–06:00` night window, Timer Lock add-only apps & tightening-only sub-toggle guards, upward-only 1h Greyscale Timer Lock) & legacy tilt/lux evaluators (`DarkRoomGuardMathTest.kt`).
  - `domain/DarkRoomCalibrationMath.kt` — Bounded on-device self-calibration (30-entry ring buffer, 7d `>= 3` / `> 40%` over `5+` false-alarm trigger, immutable clamps `dwell [15, 45]s`, `enterLux [1.0, 4.0]`, `exitLux [enter+3.0, 12.0]`, no auto-apply, deterministic rollback & Galaxy A14 defaults reset) (`DarkRoomCalibrationMathTest.kt`).
  - `domain/GoogleAppGuardMath.kt` — History Accountability, Gemini-safe Google App guard, & Colour Correction screen matching (`GoogleAppGuardMathTest.kt`).
  - `domain/SelfUpdateVerifyMath.kt` — APK signature/version verification & Chrome download policy (`github.com`/`githubusercontent.com` exemption) math (`SelfUpdateVerifyMathTest.kt`).
  - `domain/ShieldCardLockMath.kt` — Per-card Timer Lock + Core Timer OR-gating math (`ShieldCardLockMathTest.kt`).
  - `domain/UrlBlocklistMath.kt` — Custom URL blocklist & Adult-Game Hubs normalization math (`UrlBlocklistMathTest.kt`).
  - `domain/UsageSessionReconstructor.kt`, `domain/UsageQuotaMath.kt`, & `domain/UsageDigestMath.kt` — Dual-bucket usage sessions, active-only quotas & 04:30 circadian reset, & pseudonymized digests (`UsageSessionReconstructorTest.kt`, `UsageQuotaMathTest.kt`, `UsageDigestMathTest.kt`).
  - `domain/PrivateDnsPolicyMath.kt` — DoT hostname validation, 30-day bounded lock, additive lock extension, & drift reconciliation (`PrivateDnsPolicyMathTest.kt`).
  - `domain/ZenRulePolicyMath.kt` — Zen schedule union, strictest-tier selection, & alarm/emergency safety invariants (`ZenRulePolicyMathTest.kt`).
  - `domain/NotificationDigestMath.kt` — Quiet-window notification batching & critical bypass rules (`NotificationDigestMathTest.kt`).
  - `domain/AkrasiaRuleMath.kt` — Asymmetric 7-day rule-loosening horizon & 1-per-7-day emergency override token math (`AkrasiaRuleMathTest.kt`).
  - `domain/BingeVelocityMath.kt` — Rolling-window binge-velocity circuit breaker & cooldown/grayscale recommendation math (`BingeVelocityMathTest.kt`).
- **Services & Receivers:**
  - `SettingsGuardAccessibilityService.kt` — Anti-race Settings/Device Care, Colour Correction, & overlay guard (with 60s Usage Access exemption).
  - `AccessibilityWatchdogService.kt` — Accessibility self-healing watchdog.
  - `ScheduleAlarmReceiver.kt` — Direct-Boot schedule transition, QuickBlock expiry (`ACTION_QUICK_BLOCK_EXPIRE`), & legacy M18C Dark-Room cleanup alarm receiver.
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
   - Preserve device-encrypted SharedPreferences (`focuslock_watchdog_de`) for all lock, cooldown, Dark-Room calibration, and recovery state.
8. **M18C/M18D Dark-Room, QuickBlock Routing, Timer Lock & Additive-Extend Invariants:**
   - Calibration clamps are hard-coded and immutable: `dwellSeconds in [15, 45]`, `enterLux in [1.0f, 4.0f]`, `exitLux in [enterLux + 3.0f, 12.0f]`.
   - Self-calibration can **never** auto-apply silently, can **never** shorten or disable the 1-hour upward-only Greyscale Timer Lock or 15-minute QuickBlock routing, and must always support one-tap deterministic rollback + reset to Galaxy A14 defaults (`2.0 lx / 6.0 lx / 20s`).
   - Dark-Room 15m distraction app blocking routes exclusively through `QuickBlockManager.activateExternalQuickBlock` (`max(existingQuickBlockExpiryMs, nowMs + 15m)` + package union + `AlarmManager` expiry), with startup/upgrade cleanup releasing any legacy M18C standalone suspensions.
   - Dark-Room `WARNING` has **zero free cancel in dark** and aborts only on `lux >= exitLux` for 2 consecutive seconds (feeding `DarkRoomCalibrationMath` only on immediate brief-dip light recoveries).
   - Standardize all copy to **Timer Lock** (never "Card Lock"). While Dark-Room Guard's Timer Lock is active: Distraction Apps are strictly add-only (UI + `DarkRoomGuardStore`), `"Block distraction apps in QuickBlock (15m)"` is ON-only, and `"NIGHT WINDOW (22:00–06:00)"` is OFF-only (24/7 tightening).
   - Every active timed **Extend** action (`QuickBlockEngine.extendActiveAdditive`, `PrivateDnsPolicyMath.extendLockUntilMillis`, `CooldownMath.computeAdditiveEndMs`) is strictly additive: `min(max(existingEndMs, nowMs) + addedDurationMs, nowMs + maxCapMs)` (never resetting to `nowMs + addedDurationMs`, and always capped — zero `FOREVER`).
   - Keep every modular UI, manager, and domain `.kt` file `<= 350` LOC and keep temporary verification artifacts strictly under `build/tmp/` (never `/tmp/`, always deleted before commit).
9. **M18F QuickBlock Ownership Isolation & Zero-Tap Auto-Unblock (`applyDpmSuspensionOnly`):**
   - `AppSuspensionManager.applyDpmSuspensionOnly(context, packages, suspended)` enforces `QuickBlockReconcileMath.HARD_DENYLIST`, `com.sec.android.*`, and dynamic protected-package filters while calling `dpm.setPackagesSuspended` **without** touching `userSuspendedPackages` or Shields manual-suspend state.
   - All `QuickBlockManager` operations (`startOrExtendQuickBlock`, `activateExternalQuickBlock`, `extendActiveQuickBlock`, `reconcileActiveQuickBlocks`, `emergencyClearAll`) route exclusively through `applyDpmSuspensionOnly` (never `setPackageSuspended`).
   - `MainActivity.reconcileSuspendLocksOnIo` and `SuspendControlsUi` exclude QuickBlock-only (and active schedule-only) packages from `userSuspendedPackages` backfill, `CooldownManager` manual keys, bulk manual cooldowns, and `MANUAL | SUSPENDED` badges so Dark-Room 15m and QuickBlock sessions live strictly in QuickBlock and auto-unblock with zero manual tap.
   - Four redundant auto-unblock triggers guarantee `00:00` release: explicit `AlarmManager` (`ACTION_QUICK_BLOCK_EXPIRE` -> `ScheduleAlarmReceiver`), zero-I/O cached `nextQuickBlockExpiryMs` check in `SettingsGuardAccessibilityService` (screen-ON / window events / handler timer), live `QuickBlockSection` countdown expiry, and lifecycle reconciliation (`MainActivity.onResume`, boot, `ScheduleManager`).

## 4. Workflow & Scoped Docs Routing Table
- **Locate-then-read:** Use `rg -n` and bounded `sed -n` slices (<= 100 lines) instead of full-file reads on large files.
- **Branch discipline:** Always work on and push only to `ai/<short-task-name>` branches; never commit or push directly to `main`.
- **Offline VM & CI hygiene:** Run pure-JVM domain tests, `K2JVM_API35_TYPECHECK`, and `python3 scripts/focuslock_audit.py` locally (placing any temporary outputs under `build/tmp/` and deleting them before commit). Never run local `gradle` or `local_verify.sh`, and never poll GitHub Actions CI in a loop.
- **Docs-only branches:** Skip CI dispatch when only Markdown files are modified.

| When editing... | Read first |
| :--- | :--- |
| `SystemPolicyManager.kt`, `WebViewPolicySyncManager.kt`, `BrowserDnsPolicyManager.kt`, `BootReceiver.kt`, or `AndroidManifest.xml` | [docs/device-owner-invariants.md](docs/device-owner-invariants.md) |
| `domain/`, `app/src/test/`, `app/build.gradle.kts`, or `.github/workflows/build.yml` | [docs/ci-and-testing.md](docs/ci-and-testing.md) |

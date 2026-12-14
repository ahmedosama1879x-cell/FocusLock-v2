# FocusLock — Milestone 2 (M2 v2 Audited)

R8-optimized Release build + lag-free scrolling + Surgical App Suspension (`DevicePolicyManager.setPackagesSuspended`).

## Audit Hardening in v2
- Serialized `Channel(Channel.CONFLATED)` watchdog worker on `Dispatchers.IO` (zero main-thread IPC or lock contention).
- Safe `startForegroundSafely()` guard to prevent Android 14/15 boot crash loops.
- Dynamic protection against accidentally suspending your active Home launcher or dialer.
- Eliminated duplicate launch refreshes and stale state overwrite races.
- Forced dark system bar icons (`SystemBarStyle.dark`) for One UI Light Mode compatibility + `imePadding()` for keyboard scrolling.
- Resilient DataStore `IOException` recovery.

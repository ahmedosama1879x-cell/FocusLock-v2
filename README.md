# FocusLock — Milestone 1 (M1)

Minimal Device Owner base + `WRITE_SECURE_SETTINGS` Accessibility Watchdog with an in-app service picker.

## Build via GitHub Actions
1. Upload all files in this archive to a new GitHub repository.
2. Open the **Actions** tab and wait for **Build FocusLock M1 APK** to finish.
3. Download **FocusLock-M1-Debug-APK** from the workflow artifacts and install `app-debug.apk`.

## Test Milestone 1 (No Need to Remove OwnDroid Yet)
1. Grant `WRITE_SECURE_SETTINGS` via ADB:
   ```bash
   adb shell pm grant com.focuslock.app android.permission.WRITE_SECURE_SETTINGS
   ```
2. Open **FocusLock**, check the Accessibility services you want locked **ON**, and tap **Start Watchdog**.
3. Open **Settings → Accessibility → Installed apps** and try turning a checked service **OFF** — it should snap right back **ON**.

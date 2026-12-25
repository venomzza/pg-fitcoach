# PG FitCoach — Android App (with Live APK OTA Updates)

Personal PG fat-loss diet tracker & coach built for **24M, 5'11", 90 kg → 76 kg**, kettle-only, non-veg, Indian PG menu.

## Direct Download (Phone)
* **Latest APK:** https://github.com/venomzza/pg-fitcoach/releases/latest/download/PGFitCoach-v1.0.0.apk
* **All Releases:** https://github.com/venomzza/pg-fitcoach/releases
* **Live OTA Manifest URL (pre-baked in app):**
  ```
  https://raw.githubusercontent.com/venomzza/pg-fitcoach/main/update.json
  ```

## Features
* **Offline-First Android App** (`app/src/main/assets/index.html`) — 0 external CDN dependencies, instant launch!
* **Native Self-Updating APK OTA** (`OtaUpdater.kt`) — tap **Check for Update** inside the app to pull new APK releases over HTTPS with live download progress bar, SHA-256 checksum verification, Android 8+ install permission prompt, and in-place Package Installer launch (preserves all diet & weight data!).
* **Native Share & Backup** (`WebAppBridge.kt`) — 1-tap Share Sheet for your Weekly Coach Sync Report & `FileProvider` JSON backup export/import.
* **Adaptive Dark/Light Theme** — follows your Android system theme automatically.

## Publishing Future OTA Updates (When We Fix Bugs / Add Features)
1. Bump `versionCode` (`1` → `2`) and `versionName` (`"1.0.0"` → `"1.0.1"`) in `app/build.gradle.kts`.
2. Build with the **same signing keystore** (required by Android for in-place updates without losing data):
   ```bash
   gradle --no-daemon assembleDebug
   ```
3. Compute SHA-256:
   ```bash
   sha256sum app/build/outputs/apk/debug/PGFitCoach-v1.0.1.apk
   ```
4. Create a new GitHub Release (`v1.0.1`) and upload `PGFitCoach-v1.0.1.apk`.
5. Update `update.json` on `main` with the new `versionCode`, `versionName`, `apkUrl`, `sha256`, and `releaseNotes` and push.
6. On the phone, open PG FitCoach → **Check for Update** → **Download & Install**!

# PG FitCoach — Android App (with Silent Live Bundle OTA)

Personal PG fat-loss diet tracker & multimodal AI coach built for **24M, 5'11", 90 kg → 76 kg**, kettle-only, non-veg, Indian PG menu.

## Direct Download (Phone)
* **Download APK (`v1.4.0`):** https://raw.githubusercontent.com/venomzza/pg-fitcoach/main/releases/PGFitCoach-v1.4.0.apk
* **GitHub Releases Page:** https://github.com/venomzza/pg-fitcoach/releases
* **Live Silent Bundle Manifest:** `https://raw.githubusercontent.com/venomzza/pg-fitcoach/main/bundle.json`
* **Native APK Manifest (rare native updates only):** `https://raw.githubusercontent.com/venomzza/pg-fitcoach/main/update.json`

## Dual-Layer OTA Updates (Zero Auto Blocker for Everyday Updates!)
1. **Silent Live Bundle OTA (`bundle.json` → `ota/index.html`):**
   * Covers UI polish, themes, PG diet menu, Coach logic, calorie/protein fixes, and new modals.
   * Downloads ~70 KB into private app storage, verifies SHA-256, and reloads instantly **without** launching Android Package Installer or tripping Samsung Auto Blocker / Play Protect!
   * Preserves `file:///android_asset/index.html` origin so 100% of existing `localStorage` data stays intact.
2. **Native APK OTA (`update.json` → `.apk`):**
   * Only needed when Kotlin code, Android permissions, or the app launcher icon change.

## Publishing Everyday Updates (Instant, No APK Rebuild!)
1. Edit `app/src/main/assets/index.html` and copy to `ota/index.html`.
2. Compute checksum: `sha256sum ota/index.html`.
3. Bump `bundleVersion` and `bundleName` + update `sha256` & `releaseNotes` in `bundle.json`.
4. Commit & push to `main`.
5. On phone: **Profile → App Updates → `Check`** → updates silently in 1 second!

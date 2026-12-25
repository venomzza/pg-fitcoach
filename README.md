# PG FitCoach — Android App (with Live APK OTA Updates)

Personal PG fat-loss diet tracker & multimodal AI coach built for **24M, 5'11", 90 kg → 76 kg**, kettle-only, non-veg, Indian PG menu.

## Direct Download (Phone)
* **Download APK (`v1.1.0`):** https://raw.githubusercontent.com/venomzza/pg-fitcoach/main/releases/PGFitCoach-v1.1.0.apk
* **GitHub Releases Page:** https://github.com/venomzza/pg-fitcoach/releases
* **Live OTA Manifest URL (pre-baked in app):**
  ```
  https://raw.githubusercontent.com/venomzza/pg-fitcoach/main/update.json
  ```

## What's New in `v1.1.0`
* **Redesigned UI:** Hero Calorie Ring, sleek mini progress bars (protein, water, walk), custom SVG icons, dark/light theme bar sync, and smooth bottom sheets.
* **Multimodal Coach:**
  * **Photo:** Capture from Camera or pick from Gallery (auto-analyzed when Gemini AI key is configured, or instant tag-picker offline).
  * **Menu Picker:** Searchable PG + Kettle + Cheats sheet with quantity steppers (`+`/`-`) and 1-tap `Log & Tell Coach`.
  * **Voice Note:** Native Android `SpeechRecognizer` (`en-IN` / `hi-IN`) that auto-parses Hinglish speech (e.g. `"2 paratha 3 ande 500ml paani"`) and logs directly with Undo.
  * **AI Coach Setup Sheet:** Paste your personal free Google AI Studio Gemini key (`gemini-helium`) stored strictly locally on your phone (never pushed to GitHub).
* **OTA Check Cache-Buster:** Ensures `Check for Update` fetches fresh `update.json` immediately.

## Publishing Future OTA Updates
1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Build with the **same signing keystore**: `gradle --no-daemon assembleDebug`.
3. Copy APK into `releases/` and update `update.json` with new `sha256` & `releaseNotes`.
4. Commit, push to `main`, and tag a GitHub Release.
5. In the app on your phone: tap **Update** → **Check for App Update** → **Download & Install**!

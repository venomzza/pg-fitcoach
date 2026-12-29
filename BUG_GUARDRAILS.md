# PG FitCoach — Bug & Regression Guardrails

> **Rule:** Before editing ANY code in `PGFitCoach`, read this file to make sure none of the issues below are reintroduced. After fixing any new bug, append an entry here AND add an automated assertion in [`scripts/pre_release_check.py`](scripts/pre_release_check.py) if automatable.

---

## Mandatory Pre-Push Checklist

1. Never run parallel `replace_file_content` calls on overlapping ranges of `app/src/main/assets/index.html`.
2. Run `python3 scripts/pre_release_check.py` (passes DOM ID, `innerHTML` ID-wipe, JS syntax, Gemini model, secret scan, and regression assertions).
3. For **UI / diet / JS-only changes**, ALWAYS ship via **Silent Live Bundle OTA** (`ota/index.html` + `bundle.json`), NOT a new APK — avoids Samsung Auto Blocker prompts.
4. For **Kotlin / native changes**, keep signing with the exact same `~/.android/debug.keystore` (cert SHA-256: `dc25bf3ede2bd63757051a25ef79cad572f02d59072d80965b9f14eec43668b2`) so in-place updates preserve all user data and API keys.
5. After editing `app/src/main/assets/index.html`, always copy it to `ota/index.html`, update `bundle.json` SHA-256 + bump `bundleVersion`, push, and run `python3 scripts/pre_release_check.py --check-ota`.

---

## Known Past Bugs & Permanent Guardrails

### BUG-001 — Missing HTML Block Crashed JS Initialization (`v1.5.0` → fixed in `v1.5.1`)
- **Symptom:** Coach tab completely broken — Photo add, Send chat, Voice mic, Menu Picker, Theme switcher, and `Check` OTA button stopped responding.
- **Root Cause:** Parallel edits to `index.html` dropped the `Daily Reminders` HTML block (`rem-water`, `rem-lunch`, `rem-walk`, `btn-test-notif`). At startup, `.addEventListener(...)` on `null` threw a `TypeError` before registering Coach/OTA listeners.
- **Guardrail:**
  - Never perform parallel edits on `app/src/main/assets/index.html`.
  - Wrap optional element listener attachments with null checks (`if (el) el.addEventListener(...)`).
  - `pre_release_check.py` verifies **every** `getElementById('...')` in JS exists in HTML (`0` missing IDs).

### BUG-002 — `innerHTML` Wiped Static IDs, Freezing Calorie Deduction & Meal Ticks (`v1.5.0–1.5.3` → fixed in `v1.5.4 / OTA #6`)
- **Symptom:** Removing logged food didn't deduct calories or update the eaten list; tapping Planned Meals only showed the tick after restarting the app.
- **Root Cause:** Inside `renderToday()`, `splitLine.innerHTML = '<span>Est. Carbs: <b>...</b>...</span>'` overwrote and **deleted** `id="m-carbs"` and `id="m-fats"` after the first render. On every subsequent render, `document.getElementById('m-carbs').textContent = ...` threw a `TypeError` *before* redrawing `eaten-list`, `planned-list`, smart card, or widget.
- **Guardrail:**
  - Never replace a container's `innerHTML` if it contains static `id="..."` elements queried elsewhere unless those exact IDs are preserved inside the replacement template.
  - `pre_release_check.py` checks `splitLine.innerHTML` preserves `id="m-carbs"` and `id="m-fats"`, and scans for any `.innerHTML =` that might drop referenced IDs.

### BUG-003 — Faint Remove Cross & Fragile Index-Based Deletion (`v1.3.0–1.5.3` → fixed in `v1.5.4 / OTA #6`)
- **Symptom:** Hard to see/tap `×` button in `Aaj Kya Khaya`, and removing duplicate logged foods relied on array index.
- **Root Cause:** Tiny `26×26px` faint `×` button; delete handler used `log.extras.splice(idx, 1)` instead of unique `uid`.
- **Guardrail:**
  - Always use the visible red dustbin button (`.del-btn`, `34×34px`, `TRASH_SVG`) and delete extras by `uid` (`findIndex(e => e.uid === uid)`), with 4-second **Undo** toast support.
  - Keep generous `36×36px` `.chk-hit` tap area around Planned Meal checkboxes.

### BUG-004 — `localStorage` Photo Quota Overflow (`v1.5.0` → fixed in `v1.5.1`)
- **Symptom:** Sending multiple meal photos silently stopped persisting Coach chat state.
- **Root Cause:** Base64 chat photos accumulated unboundedly in `localStorage`.
- **Guardrail:**
  - `saveState()` must keep only the 3 most recent chat photos and include a quota-error fallback dropping old photos.

### BUG-005 — Gemini HTTP 503 Single-Model Failure & Misleading Error Text (`v1.5.1–1.5.2` → fixed in `v1.5.3 / OTA #5`)
- **Symptom:** Coach showed raw `HTTP 503: gemini-helium is currently experiencing high demand`, then misleadingly told the user *"Add a free Gemini key in Profile → AI Coach"* even though their key was already set. No Retry button.
- **Root Cause:** `WebAppBridge.kt` only called `gemini-helium` once; `offlineAdvice()` didn't distinguish `aiFailed === true` from missing API key.
- **Guardrail:**
  - Keep multi-model fallback chain in `WebAppBridge.kt` (`gemini-helium` → `gemini-3.5-flash-lite` → `gemini-4-hydrogen` → `gemini-3.1-flash-lite`) for HTTP `404`/`429`/`500`/`502`/`503`/`504` and timeouts.
  - Never use deprecated models (`gemini-2.5-*`, `gemini-2.0-*`, `gemini-1.5-*`).
  - Keep `aiFailed` flag in `offlineAdvice()` and the one-tap **`↻ Retry AI`** button on failed replies.

### BUG-006 — Existing Users Didn't Get Menu Updates on OTA (`v1.5.2 / OTA #4`)
- **Symptom:** Updating `buildDefaultConfig().weekPlan` alone doesn't update devices that already have `localStorage` state saved.
- **Root Cause:** `loadState()` returned the saved `p.config.weekPlan` unconditionally.
- **Guardrail:**
  - Whenever changing default PG menu items, bump `configVersion` in `buildDefaultConfig()` and add a targeted migration in `loadState()` that updates only the changed menu slots while preserving user logs, profile, API settings, and custom edits to other meals.

### BUG-007 — OTA Cache & "No Update" False Negatives (`v1.0.0–1.2.0` → fixed in `v1.1.0 / v1.4.0`)
- **Symptom:** App showed "No update" right after pushing a new `update.json` / `bundle.json`.
- **Root Cause:** GitHub `raw.githubusercontent.com` caches for ~300s (`max-age=300`) and early builds lacked `?t=<timestamp>` / `useCaches = false`.
- **Guardrail:**
  - Always keep `?t=<timestamp>` cache-buster and `useCaches = false` in `OtaUpdater.kt`.
  - Keep `bundle.json` `sha256` strictly matching `ota/index.html`.
  - Never change `loadDataWithBaseURL("file:///android_asset/index.html", ...)` — changing that base URL breaks `localStorage` origin and wipes user data!

### BUG-008 — Unnecessary Samsung Auto Blocker Prompts (`v1.0.0–1.3.1` → fixed in `v1.4.0`)
- **Symptom:** Every UI/diet tweak forced installing an APK and turning off Samsung Auto Blocker.
- **Guardrail:**
  - Prefer **Silent Live Bundle OTA** (`ota/index.html` + `bundle.json`) for every HTML/CSS/JS/diet change. Only build a native APK when Kotlin/XML/Manifest/Gradle changes are strictly required.

### BUG-009 — Android 15 Edge-to-Edge Status Bar Overlap (`v1.1.0` → fixed in `v1.2.0`)
- **Symptom:** Top header / Profile button overlapped Android status bar.
- **Guardrail:**
  - Keep `WindowInsetsCompat` system-bar padding listener in `MainActivity.kt`.

### BUG-010 — Coach Voice/Audio Failed on Samsung & Stop Discarded Speech (`v1.1.0–1.5.4` → fixed in `v1.5.5`)
- **Symptom:** Tapping the Coach mic / Quick Voice action failed silently or errored on Samsung/Android 14–15, and tapping Stop discarded what was spoken.
- **Root Cause:**
  1. `AndroidManifest.xml` lacked `<intent><action android:name="android.speech.action.RECOGNIZE_SPEECH" /></intent>` package visibility query.
  2. `MainActivity.kt` had no fallback to the system voice popup (`RecognizerIntent.ACTION_RECOGNIZE_SPEECH`) when inline `SpeechRecognizer` failed (`ERROR_CLIENT`, `ERROR_RECOGNIZER_BUSY`, `ERROR_LANGUAGE_UNAVAILABLE`, `ERROR_SERVER`, etc.).
  3. `stopNativeVoiceInput()` called `cancel()` + `destroy()` immediately instead of `stopListening()`, throwing away spoken words instead of finalizing `onResults()`.
- **Guardrail:**
  - Keep `<action android:name="android.speech.action.RECOGNIZE_SPEECH" />` in `AndroidManifest.xml`.
  - Keep `launchSystemVoiceDialog()` + `REQ_VOICE_RECOGNIZE` fallback, `lastPartialVoice` preservation, and `finishNativeVoiceInput()` (called by `WebAppBridge.stopVoiceInput()`).
  - Never call `cancel()`/`destroy()` directly in response to the user tapping Stop.

### BUG-011 — Bare Calorie Numbers, Missing Grams/Editable Portions & Plan Math Mismatch (`v1.0.0–1.5.5` → fixed in `v1.5.6 / OTA #8`)
- **Symptom:** Meal rows showed bare numbers (`430`, `230`) without `kcal`; users couldn't see/edit weight (`g`) or piece count (e.g., poha grams or roti pieces) when logging or after logging; `weekPlan` meal totals drifted from `FOOD_CATALOG` ingredient sums.
- **Guardrail:**
  - Always display explicit `kcal` and `g P` units in `Aaj Kya Khaya`, `Planned Meals`, and `Plan` tab rows (`${en.cal} kcal`, `${m.cal} kcal`).
  - Keep `grams` field on every `FOOD_CATALOG` item, inline weight editor (`data-qg`) in Menu Picker, and `#edit-logged-sheet` (`openEditLogged`) for tap-to-edit on `Aaj Kya Khaya` items.
  - Keep `configVersion` bumped (`2026-12-26.2`+) whenever `weekPlan` meal numbers change so existing users auto-migrate.
  - Keep `stopVoice._t` cleared in `startVoice()` and `__onVoiceState` idle/error states.

### BUG-012 — HTML5 `stepMismatch` Silently Blocked `Save Changes` in `#edit-logged-sheet` (caught pre-release by `qa_guardrail` in `v1.5.6`)
- **Symptom:** `#el-qty` (`min="0.25" step="0.5"`), `#el-grams` (`min="5" step="5"`), and `#el-pro` (`step="0.5"`) silently failed form validation on real values like `1`, `1.5`, `33g`, `118g`, `6.3g`, preventing users from saving edited portions.
- **Guardrail:**
  - Always use `step="any"` on fractional qty inputs (`#el-qty`), `step="1" min="1"` on gram weight inputs (`#el-grams`, `data-qg`), and `step="0.1"` on decimal protein inputs (`#el-pro`).
  - `pre_release_check.py` asserts these attributes stay intact.

### BUG-013 — Flat `Aaj Kya Khaya` List, No One-Tap Photo `Add to Log`, & Stale Home View (`v1.5.7 / OTA #9`)
- **Symptom:** Logged items appeared in a single flat list without Breakfast/Lunch/Snack/Dinner grouping; meal photo estimates in Coach required manual re-logging; Home tab didn't support slide-down refresh or jump to today when logging from Coach.
- **Guardrail:**
  - Stamp `slot` (`breakfast`/`lunch`/`snack`/`dinner`) and `time` on every new `log.extras` entry (`parseVoiceOrText`, `logCatalogItems`, `addSuggestedLog`) and keep `#picker-slot` + `#el-slot` intact.
  - Keep `<!--LOG:...-->` stripped inside `renderMarkdown()` and parsed inside `extractLogSuggestion()`, preserving `+ Add to Log` (`.log-cta-btn`) and live two-way sync status (`Removed from Log` / `Synced`).
  - Keep `selectedDateISO = todayISO()` when logging from Coach and keep passive pull-to-refresh (`#ptr-bar`, `refreshTodayData`) on `#scroll-area`.

### BUG-014 — Missing Water/Walk Subtract Controls & Plain Progress Bars (`v1.5.8 / OTA #10`)
- **Symptom:** Mistakenly tapped `+250 ml` water or `+15 min` walk had no subtract (`−`) button once the Undo toast disappeared; Home progress bars were thin flat lines.
- **Guardrail:**
  - Keep `#btn-wat-minus`, `#btn-wat-plus`, `#btn-wlk-minus`, `#btn-wlk-plus` using `adjustWater()` / `adjustWalk()` with `Math.max(0, ...)` floor clamping and Undo toast.
  - Toggle `.over` class on `#hero-fill` and `#hero-pct` instead of overwriting `hero-fill.style.background` inline, preserving the gradient pill bars (`pro`, `wat`, `wlk`, `over`).

---

## Domain & Security Rules
- **Diet facts:** Daily target = `1,800 kcal`, **`80g protein`**. **Tuesday & Thursday = NO EGGS (pure veg default — soya, real paneer, sprouts, dahi, roasted chana)**. Tuesday = Pasta (B, ~180g). Saturday = Poha (B), Fried Rice (L), Analog Paneer (D — palm oil + starch, NOT real protein). Sunday = Chole Bhature (B), Chole Chawal (L), Aloo Gobhi (D). Weekday outside lunches: Chicken Biryani (2 pcs), Naan + Chole, Puri Sabji. Never combine roti + rice.
- **Secrets:** Never hardcode Gemini API keys (`AIza...`), tokens, `local.properties`, or `*.jks`/`*.keystore` into the repo.
- **Hosting:** Release APKs go in `releases/PGFitCoach-v*.apk` (GitHub Release asset upload endpoint returns 401 in this environment).

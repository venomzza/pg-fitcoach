# Project Rules — PG FitCoach

## Mandatory Rule: Check Bug Guardrails Before & After Every Edit

1. **Before editing any code or fixing any bug**, ALWAYS read [`BUG_GUARDRAILS.md`](./BUG_GUARDRAILS.md) and review all rules related to the file/feature you are modifying (`index.html`, `WebAppBridge.kt`, `MainActivity.kt`, `OtaUpdater.kt`, `bundle.json`, `update.json`, etc.).
2. **Never run parallel `replace_file_content` calls** on overlapping or nearby sections of `app/src/main/assets/index.html`. Edit sequentially.
3. **After every code edit (and before committing/pushing/building)**, ALWAYS run:
   ```bash
   python3 scripts/pre_release_check.py
   ```
   (Add `--check-ota` when publishing a silent OTA bundle or release.) Do NOT commit or publish if any check fails.
4. **When fixing a new bug**, ALWAYS:
   - Document it in `BUG_GUARDRAILS.md` with Symptom, Root Cause, and Guardrail.
   - Add an automated assertion in `scripts/pre_release_check.py` when possible so it can never regress silently.
5. **OTA-first delivery:** Ship UI/JS/diet/Coach-prompt fixes via **Silent Live Bundle OTA** (`ota/index.html` + `bundle.json`) to avoid Samsung Auto Blocker APK installs. Only rebuild an APK when native Kotlin/XML/Manifest/Gradle code changes.
6. **Keep `loadDataWithBaseURL("file:///android_asset/index.html", ...)` intact** and **always sign APKs with the same keystore** (`dc25bf3ede2bd63757051a25ef79cad572f02d59072d80965b9f14eec43668b2`) so user data is never lost.
7. **Dedicated QA agent gate:** Before every commit, Silent OTA push, or APK release, invoke the **`qa_guardrail`** subagent (spec in [`.agents/qa_guardrail.md`](./.agents/qa_guardrail.md)) and wait for `VERDICT: PASS` before publishing.

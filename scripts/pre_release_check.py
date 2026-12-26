#!/usr/bin/env python3
"""Automated regression guardrail checker for PG FitCoach.

Run before every commit, silent OTA bundle push, or APK build:
    python3 scripts/pre_release_check.py
    python3 scripts/pre_release_check.py --check-ota
"""
import argparse
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
INDEX = ROOT / "app" / "src" / "main" / "assets" / "index.html"
OTA_INDEX = ROOT / "ota" / "index.html"
BUNDLE_JSON = ROOT / "bundle.json"
BRIDGE_KT = ROOT / "app" / "src" / "main" / "java" / "com" / "pgfitcoach" / "app" / "WebAppBridge.kt"
MAIN_KT = ROOT / "app" / "src" / "main" / "java" / "com" / "pgfitcoach" / "app" / "MainActivity.kt"

ERRORS = []
WARNINGS = []


def ok(msg):
    print(f"  [OK] {msg}")


def fail(msg):
    print(f"  [FAIL] {msg}")
    ERRORS.append(msg)


def warn(msg):
    print(f"  [WARN] {msg}")
    WARNINGS.append(msg)


def check_index_html():
    html = INDEX.read_text(encoding="utf-8")
    scripts = re.findall(r"<script[^>]*>([\s\S]*?)</script>", html)
    js = "\n".join(scripts)

    # BUG-001: Every getElementById('...') must exist in HTML
    html_ids = set(re.findall(r'\bid=["\']([^"\']+)["\']', html))
    ref_ids = set(re.findall(r'getElementById\(["\']([^"\']+)["\']\)', js))
    missing = sorted(ref_ids - html_ids)
    if missing:
        fail(f"BUG-001 Missing DOM IDs referenced by JS: {missing}")
    else:
        ok(f"BUG-001 DOM IDs verified ({len(html_ids)} HTML IDs, 0 missing)")

    # BUG-001: Daily Reminders markup must stay present
    for rid in ["rem-water", "rem-lunch", "rem-walk", "btn-test-notif"]:
        if rid not in html_ids:
            fail(f"BUG-001 Missing Daily Reminders element id='{rid}'")

    # BUG-002: splitLine.innerHTML must preserve id="m-carbs" and id="m-fats"
    m = re.search(r"splitLine\.innerHTML\s*=\s*`([^`]+)`", js)
    if not m or 'id="m-carbs"' not in m.group(1) or 'id="m-fats"' not in m.group(1):
        fail("BUG-002 splitLine.innerHTML does not preserve id='m-carbs' and id='m-fats'")
    else:
        ok("BUG-002 macro-split-line preserves m-carbs/m-fats IDs")

    # BUG-002 (general): warn if any innerHTML template mentions a static id queried by getElementById
    # Check containers whose innerHTML is replaced don't silently drop required IDs
    for cid in ["hero-left", "hero-eaten", "hero-goal", "eaten-list", "planned-list"]:
        if cid not in html_ids:
            fail(f"BUG-002 Core Today element id='{cid}' missing")

    # BUG-003: Dustbin delete button, uid deletion, and bigger planned tick hit target
    if "TRASH_SVG" in js and 'class="del-btn"' in js:
        ok("BUG-003 Dustbin delete button present")
    else:
        fail("BUG-003 Missing TRASH_SVG / .del-btn in Aaj Kya Khaya")

    if "findIndex(e => e.uid === uid)" in js:
        ok("BUG-003 uid-based extra deletion present")
    else:
        fail("BUG-003 Extra deletion is not uid-based")

    if 'class="chk-hit"' in js:
        ok("BUG-003 Larger .chk-hit tap target present for Planned Meals")
    else:
        fail("BUG-003 Missing .chk-hit tap target for Planned Meals")

    # BUG-004: Photo quota guard in saveState()
    if "saveState" in js and re.search(r"slice\s*\(|photo", js):
        if "catch" in js[js.index("function saveState"):js.index("function saveState") + 1500]:
            ok("BUG-004 saveState() quota guard present")
        else:
            warn("BUG-004 Verify saveState() still has localStorage quota fallback")

    # BUG-005: Retry AI + aiFailed handling
    if "retryCoachMessage" in js and "aiFailed" in js and "data-retry" in js:
        ok("BUG-005 Retry AI and aiFailed photo-fallback logic present")
    else:
        fail("BUG-005 Missing Retry AI / aiFailed handling in index.html")

    # BUG-006: Weekend menu configVersion check
    if "pg: 'Poha + 3 eggs'" in html and "pg: 'Fried rice + chicken'" in html and "pg: '1 Bhature + chole'" in html and "pg: 'Chole chawal + salad'" in html:
        ok("BUG-006 Weekend menu (Sat Poha/Fried Rice, Sun Chole Bhature/Chawal) present")
    else:
        warn("BUG-006 Weekend menu strings changed — verify configVersion migration in loadState()")

    # BUG-011: Explicit kcal labels, portion grams, and tap-to-edit logged sheet
    if "${en.cal} kcal" in js and "${m.cal} kcal" in js:
        ok("BUG-011 Explicit 'kcal' unit labels present across Today & Plan views")
    else:
        fail("BUG-011 Bare calorie numbers found (missing 'kcal' suffix)")

    if "openEditLogged" in js and "edit-logged-sheet" in html_ids and "data-qg=" in js:
        ok("BUG-011 Editable portion grams/pieces (Menu Picker + Aaj Kya Khaya) present")
    else:
        fail("BUG-011 Missing editable portion/grams UI (openEditLogged / edit-logged-sheet / data-qg)")

    if "grams:" in html and "clearTimeout(stopVoice._t)" in js:
        ok("BUG-011 Catalog gram weights & stopVoice._t cleanup present")
    else:
        fail("BUG-011 Missing FOOD_CATALOG grams or stopVoice._t cleanup")

    # BUG-012: Prevent HTML5 stepMismatch blocking form submission on real portion values
    if (
        re.search(r'id="el-qty"[^>]*step="any"', html)
        and re.search(r'id="el-grams"[^>]*step="1"', html)
        and re.search(r'id="el-pro"[^>]*step="0\.1"', html)
    ):
        ok("BUG-012 #edit-logged-sheet numeric input steps valid (no stepMismatch)")
    else:
        fail("BUG-012 Invalid step attribute on #el-qty, #el-grams, or #el-pro")

    # BUG-013: Meal-slot grouping, Coach Add-to-Log + two-way sync, Home pull-to-refresh
    if "SLOT_ORDER" in js and "meal-grp-head" in js and "picker-slot" in html_ids and "el-slot" in html_ids:
        ok("BUG-013 Meal-slot grouping (Breakfast/Lunch/Snack/Dinner) & slot editors present")
    else:
        fail("BUG-013 Missing meal-slot grouping or #picker-slot / #el-slot")

    if "extractLogSuggestion" in js and "addSuggestedLog" in js and "data-add-sug" in js and "Removed from Log" in js:
        ok("BUG-013 Coach one-tap Add to Log & two-way sync receipt present")
    else:
        fail("BUG-013 Missing Coach Add-to-Log or two-way sync logic")

    if "ptr-bar" in html_ids and "refreshTodayData" in js and "wirePullToRefresh" in js:
        ok("BUG-013 Home pull-to-refresh (#ptr-bar / refreshTodayData) present")
    else:
        fail("BUG-013 Missing Home pull-to-refresh implementation")

    # BUG-014: Water/Walk subtract steppers & gradient progress bars
    if all(i in html_ids for i in ["btn-wat-minus", "btn-wat-plus", "btn-wlk-minus", "btn-wlk-plus", "hero-pct"]):
        ok("BUG-014 Water/Walk subtract/add steppers & #hero-pct pill present")
    else:
        fail("BUG-014 Missing Water/Walk stepper buttons or #hero-pct")

    if "adjustWater" in js and "adjustWalk" in js and "hf.classList.toggle('over'" in js:
        ok("BUG-014 adjustWater/adjustWalk helpers & gradient .over toggle present")
    else:
        fail("BUG-014 Missing adjustWater/adjustWalk or .over class toggle")

    # JS syntax validation via node --check
    with tempfile.NamedTemporaryFile("w", suffix=".js", delete=False, encoding="utf-8") as tf:
        tf.write(js)
        tmp_path = pathlib.Path(tf.name)
    try:
        res = subprocess.run(["node", "--check", str(tmp_path)], capture_output=True, text=True)
        if res.returncode != 0:
            fail(f"JS syntax error:\n{res.stderr.strip()}")
        else:
            ok("JS syntax check passed (node --check)")
    finally:
        tmp_path.unlink(missing_ok=True)


def check_native_files():
    bridge = BRIDGE_KT.read_text(encoding="utf-8")
    main_kt = MAIN_KT.read_text(encoding="utf-8")

    # BUG-005: Multi-model fallback & no deprecated models
    for legacy in ["gemini-2.5-", "gemini-2.0-", "gemini-1.5-"]:
        if legacy in bridge:
            fail(f"BUG-005 Deprecated model prefix '{legacy}' found in WebAppBridge.kt")
    if "gemini-helium" in bridge and "gemini-3.5-flash-lite" in bridge:
        ok("BUG-005 Gemini fallback chain present (no deprecated models)")
    else:
        fail("BUG-005 Missing Gemini fallback chain in WebAppBridge.kt")

    # BUG-007: Preserve WebView origin for localStorage
    if 'loadDataWithBaseURL("file:///android_asset/index.html"' in main_kt:
        ok("BUG-007 WebView base URL preserved (localStorage origin safe)")
    else:
        fail("BUG-007 MainActivity.kt changed loadDataWithBaseURL base origin!")

    # BUG-009: Edge-to-edge WindowInsetsCompat
    if "WindowInsetsCompat" in main_kt:
        ok("BUG-009 WindowInsetsCompat edge-to-edge padding present")
    else:
        fail("BUG-009 Missing WindowInsetsCompat padding in MainActivity.kt")

    # BUG-010: Voice recognition manifest query, system dialog fallback, non-destructive Stop
    manifest = (ROOT / "app" / "src" / "main" / "AndroidManifest.xml").read_text(encoding="utf-8")
    if "android.speech.action.RECOGNIZE_SPEECH" in manifest:
        ok("BUG-010 AndroidManifest.xml includes RECOGNIZE_SPEECH query")
    else:
        fail("BUG-010 Missing RECOGNIZE_SPEECH intent query in AndroidManifest.xml")

    if "launchSystemVoiceDialog" in main_kt and "REQ_VOICE_RECOGNIZE" in main_kt and "finishNativeVoiceInput" in main_kt:
        ok("BUG-010 MainActivity.kt has system voice fallback & non-destructive Stop")
    else:
        fail("BUG-010 Missing voice fallback or finishNativeVoiceInput in MainActivity.kt")

    if "activity.finishNativeVoiceInput()" in bridge:
        ok("BUG-010 WebAppBridge.stopVoiceInput calls finishNativeVoiceInput()")
    else:
        fail("BUG-010 WebAppBridge.stopVoiceInput must call finishNativeVoiceInput()")


def check_secrets():
    pat = re.compile(r"AIza[0-9A-Za-z_\-]{30,}")
    allowed_firebase_key = None
    fb_cfg = ROOT / "firebase-applet-config.json"
    if fb_cfg.exists():
        try:
            allowed_firebase_key = json.loads(fb_cfg.read_text(encoding="utf-8")).get("apiKey")
        except Exception:
            allowed_firebase_key = None
    hits = []
    for path in [INDEX, OTA_INDEX, BRIDGE_KT, MAIN_KT, BUNDLE_JSON, ROOT / "update.json"]:
        if path.exists():
            txt = path.read_text(encoding="utf-8", errors="ignore")
            for m in pat.findall(txt):
                if allowed_firebase_key and m == allowed_firebase_key and path in (INDEX, OTA_INDEX):
                    continue
                hits.append(f"{path.relative_to(ROOT)} ({m[:8]}...)")
    if hits:
        fail(f"SECURITY Hardcoded Gemini API key pattern found in: {hits}")
    else:
        ok("Security scan clean (no hardcoded Gemini API keys; public Firebase Web App key allowed in HTML)")


def check_ota_sync(strict=False):
    src_hash = hashlib.sha256(INDEX.read_bytes()).hexdigest()
    ota_hash = hashlib.sha256(OTA_INDEX.read_bytes()).hexdigest()
    bundle = json.loads(BUNDLE_JSON.read_text(encoding="utf-8"))
    if src_hash != ota_hash:
        msg = "BUG-007 ota/index.html differs from app/src/main/assets/index.html"
        fail(msg) if strict else warn(msg)
    elif bundle.get("sha256") != ota_hash:
        msg = f"BUG-007 bundle.json sha256 ({bundle.get('sha256')}) != ota/index.html ({ota_hash})"
        fail(msg) if strict else warn(msg)
    else:
        ok(f"BUG-007 OTA bundle synced (bundleVersion={bundle.get('bundleVersion')}, sha256={ota_hash[:12]}...)")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check-ota", action="store_true", help="Fail if ota/index.html or bundle.json SHA-256 is out of sync")
    args = parser.parse_args()

    print("Running PG FitCoach Regression Guardrail Checks...")
    check_index_html()
    check_native_files()
    check_secrets()
    check_ota_sync(strict=args.check_ota)

    print("")
    if WARNINGS:
        print(f"Warnings: {len(WARNINGS)}")
    if ERRORS:
        print(f"FAILED ({len(ERRORS)} issue(s)). Fix before committing or publishing!")
        sys.exit(1)
    print("ALL GUARDRAIL CHECKS PASSED.")


if __name__ == "__main__":
    main()

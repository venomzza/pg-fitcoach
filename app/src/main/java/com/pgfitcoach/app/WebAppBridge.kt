package com.pgfitcoach.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class WebAppBridge(
    private val activity: MainActivity,
    private val webView: WebView,
    private val otaUpdater: OtaUpdater
) {
    private val prefs = activity.getSharedPreferences("pg_fitcoach_prefs", Context.MODE_PRIVATE)
    private val aiExecutor = Executors.newSingleThreadExecutor()

    @JavascriptInterface
    fun getAppInfo(): String {
        val systemDark = (activity.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val themeMode = prefs.getString("theme_mode", "dark") ?: "dark"
        val isDark = when (themeMode) {
            "light" -> false
            "dark" -> true
            else -> systemDark
        }
        val otaUrl = prefs.getString("ota_url", BuildConfig.DEFAULT_OTA_URL) ?: ""
        return JSONObject().apply {
            put("isNativeAndroid", true)
            put("versionName", BuildConfig.VERSION_NAME)
            put("versionCode", BuildConfig.VERSION_CODE)
            put("bundleVersion", otaUpdater.getBundleVersion())
            put("bundleName", otaUpdater.getBundleName())
            put("packageName", BuildConfig.APPLICATION_ID)
            put("otaUrl", otaUrl)
            put("themeMode", themeMode)
            put("isDark", isDark)
        }.toString()
    }

    @JavascriptInterface
    fun setThemeMode(mode: String) {
        val safe = if (mode in listOf("system", "dark", "light")) mode else "dark"
        prefs.edit().putString("theme_mode", safe).apply()
        activity.runOnUiThread {
            activity.applySavedTheme()
        }
    }

    @JavascriptInterface
    fun setOtaUrl(url: String) {
        prefs.edit().putString("ota_url", url.trim()).apply()
    }

    @JavascriptInterface
    fun checkForUpdate(urlOverride: String) {
        val url = urlOverride.trim().ifEmpty {
            prefs.getString("ota_url", BuildConfig.DEFAULT_OTA_URL) ?: ""
        }
        if (url.isNotEmpty()) {
            prefs.edit().putString("ota_url", url).apply()
        }
        otaUpdater.checkForUpdate(
            apkManifestUrl = url,
            onStatus = { status ->
                val escaped = JSONObject.quote(status)
                activity.runOnUiThread {
                    webView.evaluateJavascript("window.__onNativeOtaStatus && window.__onNativeOtaStatus($escaped);", null)
                }
            },
            onBundleApplied = {
                activity.runOnUiThread {
                    activity.loadActiveAppBundle()
                }
            }
        )
    }

    @JavascriptInterface
    fun getCoachConfig(): String {
        val key = prefs.getString("gemini_api_key", "") ?: ""
        val backendUrl = prefs.getString("backend_url", "") ?: ""
        val masked = if (key.length > 8) "${key.take(4)}••••${key.takeLast(4)}" else if (key.isNotEmpty()) "••••" else ""
        return JSONObject().apply {
            put("hasGeminiKey", key.isNotEmpty())
            put("keyMasked", masked)
            put("backendUrl", backendUrl)
            put("model", "gemini-helium")
        }.toString()
    }

    @JavascriptInterface
    fun saveCoachConfig(apiKey: String, backendUrl: String, clearKey: Boolean) {
        val ed = prefs.edit()
        if (clearKey) {
            ed.remove("gemini_api_key")
        } else if (apiKey.trim().isNotEmpty()) {
            ed.putString("gemini_api_key", apiKey.trim())
        }
        ed.putString("backend_url", backendUrl.trim())
        ed.apply()
    }

    @JavascriptInterface
    fun startVoiceInput(langCode: String) {
        activity.runOnUiThread {
            activity.startNativeVoiceInput(langCode.ifBlank { "en-IN" })
        }
    }

    @JavascriptInterface
    fun stopVoiceInput() {
        activity.runOnUiThread {
            activity.finishNativeVoiceInput()
        }
    }

    @JavascriptInterface
    fun pickPhoto(source: String) {
        activity.runOnUiThread {
            if (source == "camera") activity.openCameraForCoach()
            else activity.openGalleryForCoach()
        }
    }

    /**
     * Calls either the user's backend endpoint OR directly calls Gemini Interactions API
     * (v1/interactions with gemini-helium) using the key stored locally on this phone.
     * Supports optional base64 JPEG meal image for multimodal photo coaching.
     */
    @JavascriptInterface
    fun askCoachAI(requestId: String, payloadJson: String) {
        aiExecutor.execute {
            val resultJson = try {
                val payload = JSONObject(payloadJson)
                val backendUrl = prefs.getString("backend_url", "")?.trim() ?: ""
                val apiKey = prefs.getString("gemini_api_key", "")?.trim() ?: ""

                if (backendUrl.isNotEmpty() && backendUrl.startsWith("https://", ignoreCase = true)) {
                    val reply = callBackendEndpoint(backendUrl, payload)
                    JSONObject().put("ok", true).put("mode", "backend").put("reply", reply)
                } else if (apiKey.isNotEmpty()) {
                    val (reply, usedModel) = callGeminiInteractions(apiKey, payload)
                    JSONObject().put("ok", true).put("mode", "gemini").put("model", usedModel).put("reply", reply)
                } else {
                    JSONObject().put("ok", false).put("error", "NO_CONFIG")
                }
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message ?: "Request failed")
            }

            val idQ = JSONObject.quote(requestId)
            val resQ = JSONObject.quote(resultJson.toString())
            activity.runOnUiThread {
                webView.evaluateJavascript("window.__onCoachAiResult && window.__onCoachAiResult($idQ, $resQ);", null)
            }
        }
    }

    private fun callBackendEndpoint(endpoint: String, payload: JSONObject): String {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 45_000
            setRequestProperty("Content-Type", "application/json")
        }
        return try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IllegalStateException("Backend HTTP $code")
            val obj = JSONObject(body)
            obj.optString("reply", obj.optString("text", body))
        } finally {
            conn.disconnect()
        }
    }

    private val geminiModelChain = listOf(
        "gemini-helium",
        "gemini-3.5-flash-lite",
        "gemini-4-hydrogen",
        "gemini-3.1-flash-lite"
    )

    private fun callGeminiInteractions(apiKey: String, payload: JSONObject): Pair<String, String> {
        val message = payload.optString("message", "")
        val systemInstruction = payload.optString("systemInstruction", "")
        val imageBase64 = payload.optString("imageBase64", "")
        val imageMime = payload.optString("imageMime", "image/jpeg")

        val inputArr = JSONArray().apply {
            if (message.isNotEmpty()) {
                put(JSONObject().put("type", "text").put("text", message))
            } else {
                put(JSONObject().put("type", "text").put("text", "Analyze this meal photo and tell me approx calories, protein, and what I should eat next."))
            }
            if (imageBase64.isNotEmpty()) {
                put(
                    JSONObject()
                        .put("type", "image")
                        .put("data", imageBase64)
                        .put("mime_type", imageMime)
                )
            }
        }

        var lastError: Exception? = null
        for (modelId in geminiModelChain) {
            try {
                val reply = callSingleGeminiModel(apiKey, modelId, systemInstruction, inputArr)
                return reply to modelId
            } catch (e: RetryableGeminiException) {
                lastError = e
                // Automatically try next model in fallback chain on 404/429/5xx/timeout
            }
        }
        throw lastError ?: IllegalStateException("All Gemini models temporarily unavailable.")
    }

    private class RetryableGeminiException(message: String) : IllegalStateException(message)

    private fun callSingleGeminiModel(
        apiKey: String,
        modelId: String,
        systemInstruction: String,
        inputArr: JSONArray
    ): String {
        val bodyObj = JSONObject().apply {
            put("model", modelId)
            if (systemInstruction.isNotEmpty()) {
                put("system_instruction", systemInstruction)
            }
            put("input", inputArr)
        }

        val conn = (URL("https://generativelanguage.googleapis.com/v1/interactions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 25_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        return try {
            conn.outputStream.use { it.write(bodyObj.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respText = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val errMsg = try {
                    JSONObject(respText).optJSONObject("error")?.optString("message", respText) ?: respText
                } catch (_: Exception) {
                    respText.take(200)
                }
                val fullMsg = "Gemini HTTP $code ($modelId): $errMsg"
                if (code in setOf(404, 429, 500, 502, 503, 504)) {
                    throw RetryableGeminiException(fullMsg)
                }
                throw IllegalStateException(fullMsg)
            }

            val root = JSONObject(respText)
            val direct = root.optString("output_text", "")
            if (direct.isNotEmpty()) return direct

            val steps = root.optJSONArray("steps") ?: JSONArray()
            val sb = StringBuilder()
            for (i in 0 until steps.length()) {
                val step = steps.optJSONObject(i) ?: continue
                if (step.optString("type") == "model_output") {
                    val content = step.optJSONArray("content") ?: continue
                    for (j in 0 until content.length()) {
                        val item = content.optJSONObject(j) ?: continue
                        if (item.optString("type") == "text") {
                            if (sb.isNotEmpty()) sb.append("\n")
                            sb.append(item.optString("text", ""))
                        }
                    }
                }
            }
            sb.toString().ifBlank { "No text response received from Gemini." }
        } catch (e: java.net.SocketTimeoutException) {
            throw RetryableGeminiException("Gemini timeout ($modelId)")
        } finally {
            conn.disconnect()
        }
    }

    @JavascriptInterface
    fun syncWidgetStats(calLeft: Int, pro: Float, proTarget: Int, waterL: Float) {
        prefs.edit()
            .putInt("w_cal_left", calLeft)
            .putFloat("w_pro", pro)
            .putInt("w_pro_tgt", proTarget)
            .putFloat("w_water", waterL)
            .apply()
        PGFitCoachWidget.updateAll(activity)
    }

    @JavascriptInterface
    fun consumePendingWidgetWater(): Float {
        val delta = prefs.getFloat("w_pending_water_delta", 0f)
        if (delta > 0f) {
            prefs.edit().putFloat("w_pending_water_delta", 0f).apply()
        }
        return delta
    }

    @JavascriptInterface
    fun getReminderSettings(): String {
        return JSONObject().apply {
            put("water", prefs.getBoolean("rem_water", false))
            put("lunch", prefs.getBoolean("rem_lunch", false))
            put("walk", prefs.getBoolean("rem_walk", false))
        }.toString()
    }

    @JavascriptInterface
    fun setReminderSettings(water: Boolean, lunch: Boolean, walk: Boolean) {
        activity.runOnUiThread {
            if (water || lunch || walk) {
                activity.ensureNotificationPermission()
            }
            ReminderScheduler.setSettings(activity, water, lunch, walk)
        }
    }

    @JavascriptInterface
    fun sendTestNotification() {
        activity.runOnUiThread {
            activity.ensureNotificationPermission()
            val intent = Intent(activity, ReminderReceiver::class.java).apply {
                putExtra("id", 399)
                putExtra("title", "PG FitCoach Reminder Active")
                putExtra("body", "Daily water, lunch & post-dinner walk nudges are working!")
            }
            ReminderReceiver().onReceive(activity, intent)
        }
    }

    @JavascriptInterface
    fun vibrateTimerDone() {
        try {
            val vib = activity.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                vib?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 220, 120, 220, 120, 320), -1))
            } else {
                @Suppress("DEPRECATION")
                vib?.vibrate(400)
            }
        } catch (_: Exception) {}
    }

    @JavascriptInterface
    fun copyText(text: String): Boolean {
        return try {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("PG FitCoach", text))
            true
        } catch (_: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun shareText(title: String, text: String) {
        activity.runOnUiThread {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, text)
            }
            activity.startActivity(Intent.createChooser(sendIntent, title))
        }
    }

    @JavascriptInterface
    fun exportBackupFile(fileName: String, jsonContent: String) {
        activity.runOnUiThread {
            try {
                val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val dir = File(activity.filesDir, "backups").apply { mkdirs() }
                val file = File(dir, safeName)
                file.writeText(jsonContent, Charsets.UTF_8)
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.startActivity(Intent.createChooser(share, "Save or Share Backup"))
            } catch (e: Exception) {
                Toast.makeText(activity, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    @JavascriptInterface
    fun showToast(message: String) {
        activity.runOnUiThread {
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        }
    }
}

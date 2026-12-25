package com.pgfitcoach.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

class WebAppBridge(
    private val activity: Activity,
    private val webView: WebView,
    private val otaUpdater: OtaUpdater
) {
    private val prefs = activity.getSharedPreferences("pg_fitcoach_prefs", Context.MODE_PRIVATE)

    @JavascriptInterface
    fun getAppInfo(): String {
        val isDark = (activity.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val otaUrl = prefs.getString("ota_url", BuildConfig.DEFAULT_OTA_URL) ?: ""
        return JSONObject().apply {
            put("isNativeAndroid", true)
            put("versionName", BuildConfig.VERSION_NAME)
            put("versionCode", BuildConfig.VERSION_CODE)
            put("packageName", BuildConfig.APPLICATION_ID)
            put("otaUrl", otaUrl)
            put("isDark", isDark)
        }.toString()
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
        otaUpdater.checkForUpdate(url) { status ->
            val escaped = JSONObject.quote(status)
            activity.runOnUiThread {
                webView.evaluateJavascript("window.__onNativeOtaStatus && window.__onNativeOtaStatus($escaped);", null)
            }
        }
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

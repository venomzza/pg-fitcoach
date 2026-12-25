package com.pgfitcoach.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Native self-updating APK OTA manager.
 *
 * Expects an HTTPS JSON manifest shaped like:
 * {
 *   "versionCode": 2,
 *   "versionName": "1.0.1",
 *   "apkUrl": "https://example.com/releases/PGFitCoach-v1.0.1.apk",
 *   "sha256": "optional-lowercase-hex-checksum",
 *   "releaseNotes": "Bug fixes and improvements"
 * }
 */
class OtaUpdater(private val activity: Activity) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var pendingApkFile: File? = null

    fun checkForUpdate(manifestUrl: String, onStatus: ((String) -> Unit)? = null) {
        val trimmed = manifestUrl.trim()
        if (trimmed.isEmpty()) {
            val msg = "OTA Manifest URL set nahi hai. App update server/GitHub Releases URL daal kar dubara Check karo."
            onStatus?.invoke(msg)
            mainHandler.post {
                AlertDialog.Builder(activity)
                    .setTitle("OTA Update URL Required")
                    .setMessage(
                        "Current version: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n\n" +
                            "Real APK OTA update ke liye apne release ka HTTPS update.json URL save karo " +
                            "(e.g., GitHub Releases ya Google Cloud pe hosted)."
                    )
                    .setPositiveButton("OK", null)
                    .show()
            }
            return
        }

        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            val msg = "Sirf HTTPS URL allowed hai security ke liye."
            onStatus?.invoke(msg)
            mainHandler.post { Toast.makeText(activity, msg, Toast.LENGTH_LONG).show() }
            return
        }

        onStatus?.invoke("Checking server for new APK...")
        executor.execute {
            try {
                val sep = if (trimmed.contains("?")) "&" else "?"
                val freshUrl = "${trimmed}${sep}t=${System.currentTimeMillis()}"
                val jsonText = fetchText(freshUrl)
                val obj = JSONObject(jsonText)
                val remoteCode = obj.getInt("versionCode")
                val remoteName = obj.optString("versionName", "code $remoteCode")
                val apkUrl = obj.getString("apkUrl").trim()
                val sha256 = obj.optString("sha256", "").trim().lowercase()
                val notes = obj.optString("releaseNotes", "Bug fixes & performance improvements.")

                if (!apkUrl.startsWith("https://", ignoreCase = true)) {
                    throw IllegalStateException("APK download URL must use HTTPS.")
                }

                mainHandler.post {
                    if (remoteCode > BuildConfig.VERSION_CODE) {
                        val msg = "Update available: v$remoteName (code $remoteCode)"
                        onStatus?.invoke(msg)
                        showUpdateAvailableDialog(remoteCode, remoteName, apkUrl, sha256, notes, onStatus)
                    } else {
                        val msg = "Already up to date (v${BuildConfig.VERSION_NAME})."
                        onStatus?.invoke(msg)
                        AlertDialog.Builder(activity)
                            .setTitle("Up to Date")
                            .setMessage("Tu already latest version (v${BuildConfig.VERSION_NAME}) pe hai!")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            } catch (e: Exception) {
                val err = "Update check failed: ${e.message ?: "Network error"}"
                mainHandler.post {
                    onStatus?.invoke(err)
                    AlertDialog.Builder(activity)
                        .setTitle("Update Check Failed")
                        .setMessage(err)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(
        remoteCode: Int,
        remoteName: String,
        apkUrl: String,
        expectedSha256: String,
        notes: String,
        onStatus: ((String) -> Unit)?
    ) {
        AlertDialog.Builder(activity)
            .setTitle("Update Available: v$remoteName")
            .setMessage(
                "Installed: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n" +
                    "Latest: v$remoteName (code $remoteCode)\n\n" +
                    "What's New:\n$notes\n\n" +
                    "Tera diet data aur weight logs safe rahenge."
            )
            .setPositiveButton("Download & Install") { _, _ ->
                downloadAndInstall(remoteName, apkUrl, expectedSha256, onStatus)
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun downloadAndInstall(
        remoteName: String,
        apkUrl: String,
        expectedSha256: String,
        onStatus: ((String) -> Unit)?
    ) {
        val padding = (20 * activity.resources.displayMetrics.density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding / 2)
        }
        val statusText = TextView(activity).apply {
            text = "Connecting..."
            gravity = Gravity.START
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = true
        }
        container.addView(statusText)
        container.addView(progressBar)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Downloading v$remoteName")
            .setView(container)
            .setCancelable(false)
            .create()
        dialog.show()

        executor.execute {
            try {
                val updatesDir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val targetFile = File(updatesDir, "PGFitCoach-update.apk")
                if (targetFile.exists()) targetFile.delete()

                val conn = openConnectionFollowingRedirects(apkUrl)
                val totalBytes = conn.contentLengthLong
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L

                conn.inputStream.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read

                            if (totalBytes > 0) {
                                val pct = ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100)
                                val mbDone = downloaded / (1024.0 * 1024.0)
                                val mbTotal = totalBytes / (1024.0 * 1024.0)
                                mainHandler.post {
                                    progressBar.isIndeterminate = false
                                    progressBar.progress = pct
                                    statusText.text = String.format("%.1f / %.1f MB (%d%%)", mbDone, mbTotal, pct)
                                }
                            } else {
                                val mbDone = downloaded / (1024.0 * 1024.0)
                                mainHandler.post {
                                    statusText.text = String.format("%.1f MB downloaded...", mbDone)
                                }
                            }
                        }
                    }
                }
                conn.disconnect()

                if (downloaded < 50_000L) {
                    throw IllegalStateException("Downloaded file too small or invalid APK.")
                }

                if (expectedSha256.isNotEmpty()) {
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actualHash != expectedSha256) {
                        targetFile.delete()
                        throw SecurityException("APK SHA-256 checksum mismatch! Update cancelled.")
                    }
                }

                mainHandler.post {
                    dialog.dismiss()
                    onStatus?.invoke("Download complete. Opening installer...")
                    launchApkInstaller(targetFile)
                }
            } catch (e: Exception) {
                val err = "Download failed: ${e.message ?: "Error"}"
                mainHandler.post {
                    dialog.dismiss()
                    onStatus?.invoke(err)
                    AlertDialog.Builder(activity)
                        .setTitle("Download Failed")
                        .setMessage(err)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            pendingApkFile = apkFile
            AlertDialog.Builder(activity)
                .setTitle("Allow App Updates")
                .setMessage(
                    "Android security ke liye ek baar \"Install unknown apps\" permission allow karni hogi PG FitCoach ke liye. " +
                        "Setting on karte hi update automatic resume hoga."
                )
                .setPositiveButton("Open Settings") { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                    activity.startActivity(intent)
                }
                .setNegativeButton("Cancel") { _, _ -> pendingApkFile = null }
                .show()
            return
        }

        val apkUri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(installIntent)
    }

    fun resumePendingInstall() {
        val file = pendingApkFile ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            activity.packageManager.canRequestPackageInstalls() &&
            file.exists()
        ) {
            pendingApkFile = null
            launchApkInstaller(file)
        }
    }

    private fun fetchText(urlString: String): String {
        val conn = openConnectionFollowingRedirects(urlString)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Server returned HTTP $code")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnectionFollowingRedirects(urlString: String, maxRedirects: Int = 5): HttpURLConnection {
        var current = urlString
        repeat(maxRedirects) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "PGFitCoach/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("Redirect without Location")
                conn.disconnect()
                current = URL(URL(current), loc).toString()
                if (!current.startsWith("https://", ignoreCase = true)) {
                    throw SecurityException("Redirect blocked: non-HTTPS target.")
                }
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects")
    }
}

package com.pgfitcoach.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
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
 * Dual-Layer OTA Updater:
 * 1) Silent Live Bundle OTA (bundle.json -> index.html): Updates UI, diet plans, Coach logic & bugfixes
 *    in under 1 second WITHOUT downloading an APK or triggering Android Auto Blocker / Installer!
 * 2) Native APK OTA fallback (update.json -> .apk): Used rarely when native Kotlin permissions or
 *    launcher icons change.
 */
class OtaUpdater(private val activity: Activity) {

    private val prefs = activity.getSharedPreferences("pg_fitcoach_prefs", Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var pendingApkFile: File? = null

    private fun bundleFile(): File {
        val dir = File(activity.filesDir, "web").apply { mkdirs() }
        return File(dir, "index.html")
    }

    /** Returns the downloaded live OTA HTML if valid & newer than this APK's bundled baseline. */
    fun getActiveBundleHtml(): String? {
        val savedForAppCode = prefs.getInt("bundle_for_app_code", -1)
        // If a newer native APK was installed, clear older bundle so new APK assets take effect
        if (savedForAppCode != BuildConfig.VERSION_CODE) {
            return null
        }
        val f = bundleFile()
        if (!f.exists() || f.length() < 2000L) return null
        return try {
            val html = f.readText(Charsets.UTF_8)
            if (html.contains("</html>", ignoreCase = true)) html else null
        } catch (_: Exception) {
            null
        }
    }

    fun getBundleVersion(): Int {
        val savedForAppCode = prefs.getInt("bundle_for_app_code", -1)
        return if (savedForAppCode == BuildConfig.VERSION_CODE) prefs.getInt("bundle_version", 0) else 0
    }

    fun getBundleName(): String {
        val savedForAppCode = prefs.getInt("bundle_for_app_code", -1)
        return if (savedForAppCode == BuildConfig.VERSION_CODE) {
            prefs.getString("bundle_name", BuildConfig.VERSION_NAME) ?: BuildConfig.VERSION_NAME
        } else {
            BuildConfig.VERSION_NAME
        }
    }

    fun checkForUpdate(
        apkManifestUrl: String,
        onStatus: ((String) -> Unit)? = null,
        onBundleApplied: (() -> Unit)? = null
    ) {
        val apkUrlClean = apkManifestUrl.trim()
        val bundleUrlClean = BuildConfig.BUNDLE_OTA_URL.trim()

        onStatus?.invoke("Checking for updates...")
        executor.execute {
            // 1) Try silent Live Bundle OTA first (instant, zero Auto Blocker!)
            if (bundleUrlClean.startsWith("https://", ignoreCase = true)) {
                try {
                    val freshBundleJson = fetchText(withCacheBuster(bundleUrlClean))
                    val bObj = JSONObject(freshBundleJson)
                    val remoteBundleVer = bObj.optInt("bundleVersion", 0)
                    val remoteBundleName = bObj.optString("bundleName", "v$remoteBundleVer")
                    val minAppCode = bObj.optInt("minAppCode", 1)
                    val bundleHtmlUrl = bObj.optString("bundleUrl", "").trim()
                    val expectedSha = bObj.optString("sha256", "").trim().lowercase()
                    val notes = bObj.optString("releaseNotes", "Instant UI & diet improvements.")

                    if (remoteBundleVer > getBundleVersion() &&
                        BuildConfig.VERSION_CODE >= minAppCode &&
                        bundleHtmlUrl.startsWith("https://", ignoreCase = true)
                    ) {
                        mainHandler.post { onStatus?.invoke("Installing instant update $remoteBundleName...") }
                        val htmlBytes = fetchBytes(withCacheBuster(bundleHtmlUrl))
                        if (htmlBytes.size < 2000) throw IllegalStateException("Bundle file invalid")

                        if (expectedSha.isNotEmpty()) {
                            val actual = MessageDigest.getInstance("SHA-256")
                                .digest(htmlBytes).joinToString("") { "%02x".format(it) }
                            if (actual != expectedSha) throw SecurityException("Bundle checksum mismatch")
                        }

                        val htmlStr = String(htmlBytes, Charsets.UTF_8)
                        if (!htmlStr.contains("</html>", ignoreCase = true)) {
                            throw IllegalStateException("Incomplete HTML bundle")
                        }

                        // Atomic write so app can never load a half-written file
                        val tmp = File(bundleFile().parentFile, "index.html.tmp")
                        tmp.writeBytes(htmlBytes)
                        if (!tmp.renameTo(bundleFile())) {
                            bundleFile().writeBytes(htmlBytes)
                            tmp.delete()
                        }

                        prefs.edit()
                            .putInt("bundle_version", remoteBundleVer)
                            .putString("bundle_name", remoteBundleName)
                            .putInt("bundle_for_app_code", BuildConfig.VERSION_CODE)
                            .apply()

                        mainHandler.post {
                            val msg = "Updated silently to $remoteBundleName!"
                            onStatus?.invoke(msg)
                            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                            onBundleApplied?.invoke()
                            AlertDialog.Builder(activity)
                                .setTitle("Updated to $remoteBundleName")
                                .setMessage("Instant OTA update complete (bina kisi install popup ke!).\n\n$notes")
                                .setPositiveButton("Awesome", null)
                                .show()
                        }
                        return@execute
                    }
                } catch (_: Exception) {
                    // Fall through to APK manifest check if bundle.json missing or unreachable
                }
            }

            // 2) Fallback: check native APK manifest (only when native code/permissions/icon changed)
            if (apkUrlClean.isEmpty() || !apkUrlClean.startsWith("https://", ignoreCase = true)) {
                val msg = "Up to date (${getBundleName()})."
                mainHandler.post {
                    onStatus?.invoke(msg)
                    Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                }
                return@execute
            }

            try {
                val jsonText = fetchText(withCacheBuster(apkUrlClean))
                val obj = JSONObject(jsonText)
                val remoteCode = obj.getInt("versionCode")
                val remoteName = obj.optString("versionName", "code $remoteCode")
                val apkUrl = obj.getString("apkUrl").trim()
                val sha256 = obj.optString("sha256", "").trim().lowercase()
                val notes = obj.optString("releaseNotes", "Native app improvements.")

                if (!apkUrl.startsWith("https://", ignoreCase = true)) {
                    throw IllegalStateException("APK URL must use HTTPS.")
                }

                mainHandler.post {
                    if (remoteCode > BuildConfig.VERSION_CODE) {
                        val msg = "Native update available: v$remoteName"
                        onStatus?.invoke(msg)
                        showUpdateAvailableDialog(remoteCode, remoteName, apkUrl, sha256, notes, onStatus)
                    } else {
                        val msg = "Up to date (v${getBundleName()})"
                        onStatus?.invoke(msg)
                        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                val err = "Check failed: ${e.message ?: "Network error"}"
                mainHandler.post {
                    onStatus?.invoke(err)
                    Toast.makeText(activity, err, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun withCacheBuster(url: String): String {
        val sep = if (url.contains("?")) "&" else "?"
        return "$url${sep}t=${System.currentTimeMillis()}"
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
            .setTitle("Native Update: v$remoteName")
            .setMessage(
                "Installed: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n" +
                    "Latest: v$remoteName (code $remoteCode)\n\n" +
                    "What's New:\n$notes\n\n" +
                    "Yeh update native features ke liye APK install karega (data safe rahega)."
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
                            }
                        }
                    }
                }
                conn.disconnect()

                if (downloaded < 50_000L) throw IllegalStateException("Invalid APK download.")
                if (expectedSha256.isNotEmpty()) {
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actualHash != expectedSha256) {
                        targetFile.delete()
                        throw SecurityException("APK checksum mismatch!")
                    }
                }

                mainHandler.post {
                    dialog.dismiss()
                    onStatus?.invoke("Opening installer...")
                    launchApkInstaller(targetFile)
                }
            } catch (e: Exception) {
                val err = "Download failed: ${e.message ?: "Error"}"
                mainHandler.post {
                    dialog.dismiss()
                    onStatus?.invoke(err)
                    Toast.makeText(activity, err, Toast.LENGTH_LONG).show()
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
                .setMessage("Android security ke liye ek baar \"Install unknown apps\" allow karo.")
                .setPositiveButton("Open Settings") { _, _ ->
                    activity.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                    )
                }
                .setNegativeButton("Cancel") { _, _ -> pendingApkFile = null }
                .show()
            return
        }

        val apkUri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apkFile)
        activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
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

    private fun fetchText(urlString: String): String = String(fetchBytes(urlString), Charsets.UTF_8)

    private fun fetchBytes(urlString: String): ByteArray {
        val conn = openConnectionFollowingRedirects(urlString)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnectionFollowingRedirects(urlString: String, maxRedirects: Int = 5): HttpURLConnection {
        var current = urlString
        repeat(maxRedirects) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", "PGFitCoach/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("Redirect without Location")
                conn.disconnect()
                current = URL(URL(current), loc).toString()
                if (!current.startsWith("https://", ignoreCase = true)) {
                    throw SecurityException("Non-HTTPS redirect blocked.")
                }
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects")
    }
}

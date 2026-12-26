package com.pgfitcoach.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var otaUpdater: OtaUpdater
    private var speechRecognizer: SpeechRecognizer? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingCameraFile: File? = null
    private var pendingVoiceLang: String = "en-IN"
    private var lastPartialVoice: String = ""
    private var voiceFallbackAttempted: Boolean = false
    private val imgExecutor = Executors.newSingleThreadExecutor()

    private companion object {
        const val REQ_FILE_CHOOSER = 1001
        const val REQ_CAMERA_CAPTURE = 1002
        const val REQ_GALLERY_PHOTO = 1003
        const val REQ_VOICE_RECOGNIZE = 1004
        const val REQ_PERM_AUDIO = 2001
        const val REQ_PERM_CAMERA = 2002
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        otaUpdater = OtaUpdater(this)
        rootContainer = FrameLayout(this)
        webView = WebView(this)
        rootContainer.addView(
            webView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(rootContainer)

        // Properly respect status bar, camera cutout, gesture nav bar & keyboard on Android 15 edge-to-edge
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottom = maxOf(bars.bottom, ime.bottom)
            view.setPadding(bars.left, bars.top, bars.right, bottom)
            val kbOpen = ime.bottom > bars.bottom
            webView.evaluateJavascript("window.__onKeyboardChange && window.__onKeyboardChange($kbOpen);", null)
            WindowInsetsCompat.CONSUMED
        }

        applySavedTheme()

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = true
            textZoom = 100
        }

        val bridge = WebAppBridge(this, webView, otaUpdater)
        webView.addJavascriptInterface(bridge, "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                return if (uri.scheme == "http" || uri.scheme == "https") {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } else {
                    false
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                syncThemeToWeb()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val isImage = fileChooserParams?.acceptTypes?.any { it.contains("image") } == true
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = if (isImage) "image/*" else "application/json"
                    }
                    startActivityForResult(
                        Intent.createChooser(intent, if (isImage) "Select Meal Photo" else "Select Backup JSON"),
                        REQ_FILE_CHOOSER
                    )
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            loadActiveAppBundle()
        }
    }

    fun loadActiveAppBundle() {
        val bundleHtml = otaUpdater.getActiveBundleHtml()
        if (bundleHtml != null) {
            // Keep exact baseUrl so existing localStorage origin & user logs remain 100% intact
            webView.loadDataWithBaseURL("file:///android_asset/index.html", bundleHtml, "text/html", "UTF-8", null)
        } else {
            webView.loadUrl("file:///android_asset/index.html")
        }
    }

    // ---- Native Speech-to-Text Voice Notes (with Samsung/System Fallback) ----

    fun startNativeVoiceInput(langCode: String) {
        pendingVoiceLang = langCode
        lastPartialVoice = ""
        voiceFallbackAttempted = false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_PERM_AUDIO)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            launchSystemVoiceDialog(langCode)
            return
        }
        try {
            cancelVoiceRecognizer()
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        notifyVoiceState("listening", "Sun raha hoon... bolo kya khaya!")
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        notifyVoiceState("processing", "Note kar raha hoon...")
                    }
                    override fun onError(error: Int) {
                        val partial = lastPartialVoice.trim()
                        if (partial.isNotEmpty() && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                            lastPartialVoice = ""
                            cancelVoiceRecognizer()
                            deliverVoiceResult(partial)
                            return
                        }
                        val shouldFallback = error in setOf(
                            SpeechRecognizer.ERROR_AUDIO,
                            SpeechRecognizer.ERROR_SERVER,
                            SpeechRecognizer.ERROR_CLIENT,
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                            10 // ERROR_TOO_MANY_REQUESTS
                        )
                        if (shouldFallback && !voiceFallbackAttempted) {
                            voiceFallbackAttempted = true
                            cancelVoiceRecognizer()
                            launchSystemVoiceDialog(pendingVoiceLang)
                            return
                        }
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH -> "Kuch sunai nahi diya, dubara bolo."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Aawaz nahi aayi, dubara mic dabao."
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Internet slow hai voice ke liye."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission allow karo."
                            else -> "Voice error ($error), dubara try karo."
                        }
                        cancelVoiceRecognizer()
                        notifyVoiceState("error", msg)
                    }
                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull().orEmpty().ifBlank { lastPartialVoice }
                        lastPartialVoice = ""
                        cancelVoiceRecognizer()
                        deliverVoiceResult(text)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull().orEmpty()
                        if (text.isNotBlank()) {
                            lastPartialVoice = text
                            val q = JSONObject.quote(text)
                            runOnUiThread {
                                webView.evaluateJavascript("window.__onVoicePartial && window.__onVoicePartial($q);", null)
                            }
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langCode)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langCode)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Bolo aaj kya khaya (e.g. 2 paratha aur 3 ande)")
            }
            notifyVoiceState("listening", "Mic ready ho raha hai...")
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            voiceFallbackAttempted = true
            cancelVoiceRecognizer()
            launchSystemVoiceDialog(langCode)
        }
    }

    private fun launchSystemVoiceDialog(langCode: String) {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langCode)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Bolo aaj kya khaya (e.g. 2 paratha aur 3 ande)")
            }
            notifyVoiceState("idle", "")
            startActivityForResult(intent, REQ_VOICE_RECOGNIZE)
        } catch (_: Exception) {
            notifyVoiceState("error", "Is phone pe Google/System voice service nahi mili — keyboard mic use karo!")
        }
    }

    /** Called when user taps Stop: finalize listening so onResults delivers spoken words. */
    fun finishNativeVoiceInput() {
        val sr = speechRecognizer
        if (sr == null) {
            val partial = lastPartialVoice.trim()
            lastPartialVoice = ""
            if (partial.isNotEmpty()) deliverVoiceResult(partial) else notifyVoiceState("idle", "")
            return
        }
        try {
            notifyVoiceState("processing", "Note kar raha hoon...")
            sr.stopListening()
        } catch (_: Exception) {
            val partial = lastPartialVoice.trim()
            lastPartialVoice = ""
            cancelVoiceRecognizer()
            if (partial.isNotEmpty()) deliverVoiceResult(partial) else notifyVoiceState("idle", "")
        }
    }

    fun stopNativeVoiceInput() {
        cancelVoiceRecognizer()
    }

    private fun cancelVoiceRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private fun deliverVoiceResult(text: String) {
        notifyVoiceState("idle", "")
        if (text.isNotBlank()) {
            val q = JSONObject.quote(text.trim())
            runOnUiThread {
                webView.evaluateJavascript("window.__onVoiceResult && window.__onVoiceResult($q);", null)
            }
        }
    }

    private fun notifyVoiceState(state: String, msg: String) {
        val sQ = JSONObject.quote(state)
        val mQ = JSONObject.quote(msg)
        runOnUiThread {
            webView.evaluateJavascript("window.__onVoiceState && window.__onVoiceState($sQ, $mQ);", null)
        }
    }

    // ---- Native Camera & Gallery Meal Photos ----

    fun openCameraForCoach() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQ_PERM_CAMERA)
            return
        }
        try {
            val dir = File(cacheDir, "photos").apply { mkdirs() }
            val file = File(dir, "meal_${System.currentTimeMillis()}.jpg")
            pendingCameraFile = file
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            startActivityForResult(intent, REQ_CAMERA_CAPTURE)
        } catch (e: Exception) {
            Toast.makeText(this, "Camera open failed: ${e.message}", Toast.LENGTH_SHORT).show()
            openGalleryForCoach()
        }
    }

    fun openGalleryForCoach() {
        try {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            startActivityForResult(Intent.createChooser(intent, "Pick Meal Photo"), REQ_GALLERY_PHOTO)
        } catch (e: Exception) {
            Toast.makeText(this, "Gallery open failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun processPhotoUri(uri: Uri) {
        imgExecutor.execute {
            try {
                val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("Cannot read image")
                val bytes = input.use { it.readBytes() }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                val maxDim = 960
                while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    ?: throw IllegalStateException("Invalid image format")
                val scale = minOf(1f, maxDim.toFloat() / maxOf(bmp.width, bmp.height).coerceAtLeast(1))
                val finalBmp = if (scale < 0.99f) {
                    val m = Matrix().apply { postScale(scale, scale) }
                    Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                } else {
                    bmp
                }
                val out = ByteArrayOutputStream()
                finalBmp.compress(Bitmap.CompressFormat.JPEG, 78, out)
                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                if (finalBmp !== bmp) finalBmp.recycle()
                bmp.recycle()

                val b64Q = JSONObject.quote(b64)
                val dataUrlQ = JSONObject.quote("data:image/jpeg;base64,$b64")
                runOnUiThread {
                    webView.evaluateJavascript("window.__onPhotoSelected && window.__onPhotoSelected($dataUrlQ, $b64Q, 'image/jpeg');", null)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Photo load failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_PERM_AUDIO -> {
                if (granted) startNativeVoiceInput(pendingVoiceLang)
                else notifyVoiceState("error", "Mic permission deny ho gayi. Settings se allow kar do.")
            }
            REQ_PERM_CAMERA -> {
                if (granted) openCameraForCoach()
                else {
                    Toast.makeText(this, "Camera denied — gallery se choose kar le.", Toast.LENGTH_SHORT).show()
                    openGalleryForCoach()
                }
            }
        }
    }

    fun ensureNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2003)
        }
    }

    override fun onResume() {
        super.onResume()
        otaUpdater.resumePendingInstall()
        syncThemeToWeb()
        webView.evaluateJavascript("window.__onWidgetSync && window.__onWidgetSync();", null)
    }

    override fun onDestroy() {
        stopNativeVoiceInput()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncThemeToWeb()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_FILE_CHOOSER -> {
                val result = if (resultCode == RESULT_OK && data?.data != null) arrayOf(data.data!!) else null
                filePathCallback?.onReceiveValue(result)
                filePathCallback = null
            }
            REQ_CAMERA_CAPTURE -> {
                val file = pendingCameraFile
                pendingCameraFile = null
                if (resultCode == RESULT_OK && file != null && file.exists()) {
                    processPhotoUri(Uri.fromFile(file))
                }
            }
            REQ_GALLERY_PHOTO -> {
                if (resultCode == RESULT_OK && data?.data != null) {
                    processPhotoUri(data.data!!)
                }
            }
            REQ_VOICE_RECOGNIZE -> {
                if (resultCode == RESULT_OK && data != null) {
                    val matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    val text = matches?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) deliverVoiceResult(text)
                    else notifyVoiceState("error", "Kuch sunai nahi diya, dubara bolo.")
                } else {
                    notifyVoiceState("idle", "")
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        webView.evaluateJavascript("window.__onAndroidBack ? window.__onAndroidBack() : false") { result ->
            if (result != "true") {
                runOnUiThread {
                    @Suppress("DEPRECATION")
                    super.onBackPressed()
                }
            }
        }
    }

    fun applySavedTheme() {
        val prefs = getSharedPreferences("pg_fitcoach_prefs", Context.MODE_PRIVATE)
        val systemDark = (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val mode = prefs.getString("theme_mode", "dark") ?: "dark"
        val isDark = when (mode) {
            "light" -> false
            "dark" -> true
            else -> systemDark
        }
        val bg = Color.parseColor(if (isDark) "#09090B" else "#F6F6F4")
        val navBg = Color.parseColor(if (isDark) "#0D0D10" else "#FFFFFF")
        if (::rootContainer.isInitialized) rootContainer.setBackgroundColor(bg)
        window.statusBarColor = bg
        window.navigationBarColor = navBg
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
        if (::webView.isInitialized) {
            webView.setBackgroundColor(bg)
            webView.evaluateJavascript("window.__applyTheme && window.__applyTheme($isDark, '$mode');", null)
        }
    }

    private fun syncThemeToWeb() {
        applySavedTheme()
    }
}

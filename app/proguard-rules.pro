# Keep JS bridge methods accessible to WebView
-keepclassmembers class com.pgfitcoach.app.WebAppBridge {
    @android.webkit.JavascriptInterface <methods>;
}

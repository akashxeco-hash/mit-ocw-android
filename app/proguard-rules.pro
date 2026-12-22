# Keep WebView JavaScript interfaces if added in future
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Preserve WebKit / ChromeClient callbacks
-keep class edu.mit.ocw.app.MainActivity { *; }
-dontwarn android.webkit.**

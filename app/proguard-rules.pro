# Keep JNI bridge methods for adblock-rust
-keep class com.provia.browser.adblock.AdblockNative {
    native <methods>;
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# WebView JS bridge (sniffer only; Home is pure native XML with NO JS bridge)
-keepclassmembers class com.provia.browser.browser.SnifferBridge {
    @android.webkit.JavascriptInterface <methods>;
}

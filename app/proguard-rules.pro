# Production R8 rules for VDM (ARM64 Samsung Galaxy A55 5G)
# Aggressive shrinking enabled — keep ONLY reflection, JNI, JS bridges, and serialization contracts.

# Preserve WebView JavaScript interfaces used by BrowserTabs
-keepclassmembers class com.misterdownloadmanager.android.BrowserTabs$Shield {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.misterdownloadmanager.android.BrowserTabs$StartPageBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Preserve custom JNI bridge for high-speed streaming engine
-keepclasseswithmembernames class com.misterdownloadmanager.android.engine.NativeStreamEngine {
    native <methods>;
}

# Preserve libtorrent4j native bindings & SWIG callbacks
-keep class org.libtorrent4j.swig.** { *; }
-keepclasseswithmembernames class org.libtorrent4j.** {
    native <methods>;
}
-keepclassmembers class org.libtorrent4j.** {
    <init>(...);
}

# Preserve youtubedl-android & FFmpeg initialization and Jackson-mapped DTOs
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
-keep class com.yausername.youtubedl_common.** { *; }
-keepattributes *Annotation*
-keepclassmembers class * {
    @com.fasterxml.jackson.annotation.* <fields>;
    @com.fasterxml.jackson.annotation.* <methods>;
}

# Preserve Room entities & enums persisted by name
-keepclassmembers enum com.misterdownloadmanager.android.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Strip verbose debug/trace logging in release bytecode
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Optional desktop/server classes referenced by transitive libraries
-dontwarn com.fasterxml.jackson.**
-dontwarn org.apache.commons.compress.**
-dontwarn org.apache.commons.io.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.naming.**
-dontwarn java.beans.**
-dontwarn java.lang.management.**
-dontwarn org.slf4j.**
-dontwarn org.libtorrent4j.**
-dontwarn com.yausername.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

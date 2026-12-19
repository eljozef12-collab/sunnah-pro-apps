# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# ══════════════════════════════════════════════════
# قواعد حماية التحديث الساخن (الويب) من المسح والتشويش!
# ══════════════════════════════════════════════════

# 1. ممنوع تغيير أو مسح الدوال المربوطة بالجافاسكريبت
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# 2. ممنوع اللعب في كلاس WebAppInterface نفسه عشان الويب يشوفه
-keep class com.yousef.sunnahpro.WebAppInterface {
    public *;
}

# 3. لحماية دوال الـ AdhanJSInterface
-keepclassmembers class com.yousef.sunnahpro.adhan.AdhanActivity$AdhanJSInterface {
    public *;
}
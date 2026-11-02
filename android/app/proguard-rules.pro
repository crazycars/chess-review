# Keep Chaquopy / Python bridge entry points and Kotlin pipeline callable from reflection.
-keep class com.chaquo.python.** { *; }
-keep class com.mission9lab.chessreview.py.PythonBridge { *; }
-keepclassmembers class com.mission9lab.chessreview.py.PythonBridge { *; }

# OkHttp / SSE
-dontwarn okhttp3.**
-dontwarn okio.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# EncryptedSharedPreferences / Tink
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

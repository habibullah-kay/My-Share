# My Share release (R8) keep rules
# Play Services Nearby: keep its public API and internal entry points
-keep class com.google.android.gms.nearby.** { *; }
-keep interface com.google.android.gms.nearby.** { *; }
-dontwarn com.google.android.gms.**
# ZXing core (QR encode/decode)
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
# Keep line numbers for readable crash reports (Play deobfuscation)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

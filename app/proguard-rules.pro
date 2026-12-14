# R8 / ProGuard keep rules for CleanDraft

# Preserve source file and line numbers for clear crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# PdfBox-Android uses reflection for standard font metrics, security handlers,
# COS streams, and optional desktop/BouncyCastle classes that do not exist on Android.
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn com.tom_roush.harmony.**
-dontwarn org.bouncycastle.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.swing.**
-dontwarn org.apache.commons.logging.**

# Google ML Kit Text Recognition (on-device OCR)
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_common.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# Room entities, DAOs, and generated database implementation
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keepclassmembers @androidx.room.Entity class * { *; }

# AndroidX Biometric & CameraX reflection targets
-keep class androidx.biometric.** { *; }
-keep class androidx.camera.camera2.** { *; }

# R8 full-mode rules for WZH 2 APK.
#
# This file only protects the Android/Kotlin "wrapper" code (MainActivity, plugin glue). It does
# NOT touch your Dart logic -- that lives in libapp.so and is only obfuscated by building with
# `flutter build apk --release --obfuscate --split-debug-info=<path>` (see DEX_RUNTIME_PROTECTION.md).
#
# Flutter's own engine classes must never be obfuscated or stripped, or the app won't start.
-keep class io.flutter.app.** { *; }
-keep class io.flutter.plugin.**  { *; }
-keep class io.flutter.util.**  { *; }
-keep class io.flutter.view.**  { *; }
-keep class io.flutter.**  { *; }
-keep class io.flutter.plugins.**  { *; }
-dontwarn io.flutter.embedding.**

# Your own MethodChannel handlers (MainActivity) -- keep names so the channel calls from Dart
# ("wzh/native_tools", "wzh/termux") keep resolving. Replace the package below with your real
# applicationId if it differs.
-keep class com.wzh.builder.MainActivity { *; }

# Plugins that use reflection / native bindings and break under full obfuscation without a keep rule.
-keep class com.google.firebase.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.firebase.**
-dontwarn com.google.android.gms.**

-keep class androidx.lifecycle.DefaultLifecycleObserver

-keepclassmembers class * {
    @io.flutter.plugin.common.MethodChannel.MethodCallHandler <methods>;
}

# video_player / ExoPlayer
-keep class com.google.android.exoplayer2.** { *; }
-dontwarn com.google.android.exoplayer2.**

# Supabase / Ktor / kotlinx.serialization (reflection-based serializers break without this)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class com.wzh.builder.**$$serializer { *; }
-keepclassmembers class com.wzh.builder.** {
    *** Companion;
}
-keepclasseswithmembers class com.wzh.builder.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class kotlinx.serialization.** { *; }
-dontwarn kotlinx.serialization.**
-dontwarn io.ktor.**
-dontwarn okhttp3.**
-dontwarn okio.**

# PointyCastle / crypto are pure Dart (no Java keep needed); file_picker, photo_manager, open_filex
# ship their own consumer-rules.pro bundled in the AAR, so R8 picks those up automatically -- no
# action needed here for them.

# Keep line numbers for readable stack traces in crash reports, but hide real file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

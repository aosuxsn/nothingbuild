# Keep Kotlinx Serialization classes and serializers across BOTH domain.model and data packages!
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# CRITICAL FIX: Keep ALL @Serializable models and $$serializer classes in domain.model and data
-keep,includedescriptorclasses class com.aiscreentranslator.domain.model.** { *; }
-keep,includedescriptorclasses class com.aiscreentranslator.data.** { *; }

# Keep OkHttp / Kotlinx Coroutines reflection safety
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep ML Kit classes
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

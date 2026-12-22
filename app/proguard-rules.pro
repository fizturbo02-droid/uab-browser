# Universal Automation Browser (UAB) — Release R8 / ProGuard Configuration

# Preserve stack trace line numbers while hiding raw file paths
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve Kotlinx Serialization metadata, Companion objects, and generated serializers across all modules
-keepattributes *Annotation*,InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.uab.**$$serializer { *; }
-keepclassmembers class com.uab.** {
    *** Companion;
}
-keepclasseswithmembers class com.uab.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclassmembers class com.example.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers enum com.uab.** { *; }

# Room Database, Entities, DAOs, and TypeConverters
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class com.uab.storage.** { *; }
-keep @androidx.room.Dao interface com.uab.storage.** { *; }

# AndroidX WebKit multi-profile reflection/boundary classes
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**

# Google ML Kit Text Recognition (bundled Latin recognizer)
-keep class com.google.mlkit.vision.text.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_common.** { *; }
-dontwarn com.google.mlkit.**

# Strip verbose debug/verbose logs in R8 release builds (UAB uses zero android.util.Log calls)
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

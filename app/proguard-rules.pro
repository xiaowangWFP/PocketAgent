# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.pocketagent.**$$serializer { *; }
-keepclassmembers class com.pocketagent.** {
    *** Companion;
}
-keepclasseswithmembers class com.pocketagent.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Room
-keep class * extends androidx.room.RoomDatabase {
    void <init>();
}
-keep @androidx.room.Entity class * { *; }
-dontwarn androidx.room.paging.**

# PDFBox Android
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }
-dontwarn com.tom_roush.**
-dontwarn org.apache.commons.**
-dontwarn java.awt.**

# Google ML Kit (bundled offline Chinese OCR)
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.tasks.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
-dontwarn javax.annotation.**

# Google LiteRT-LM (on-device LLM inference)
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**
-keep class com.google.gson.** { *; }
-dontwarn com.google.gson.**

# Shizuku UserService & AIDL
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class com.pocketagent.tools.system.ShizukuShellUserService { *; }
-keep class com.pocketagent.tools.system.IShizukuShellService** { *; }

# FFmpegKit 16KB (JNI callbacks)
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class com.arthenica.smartexception.** { *; }
-dontwarn com.arthenica.ffmpegkit.**

# Chaquopy embedded Python runtime
-keep class com.chaquo.python.** { *; }
-dontwarn com.chaquo.python.**

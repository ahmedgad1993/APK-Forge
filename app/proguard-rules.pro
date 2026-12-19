# APK Forge Hardened Release R8 Rules

# Optimize & obfuscate aggressively while keeping release diagnostics minimal
-repackageclasses 'o'
-allowaccessmodification
-renamesourcefileattribute ''
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# Strip debug Log calls and Kotlin null-check parameter string literals in release
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static boolean isLoggable(java.lang.String, int);
}
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
}

# Kotlinx Serialization
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.apkforge.**$$serializer { *; }
-keepclassmembers class com.example.apkforge.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.apkforge.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room Database & Entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keepclassmembers @androidx.room.Entity class * { <init>(...); <fields>; }
-dontwarn androidx.room.paging.**

# WorkManager Workers instantiated via reflection
-keepclassmembers class com.example.apkforge.worker.ApkBuildWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keepclassmembers class com.example.apkforge.updater.UpdateCheckWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keepclassmembers class com.example.apkforge.updater.UpdateDownloadWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ARSCLib (targeted reflection keeps for Block/Chunk/Spec constructors instead of global *; keep)
-keepclassmembers class com.reandroid.** extends com.reandroid.arsc.chunk.Chunk {
    public <init>(...);
}
-keepclassmembers class com.reandroid.** extends com.reandroid.arsc.item.BlockItem {
    public <init>(...);
}
-dontwarn com.reandroid.**

# apksig (targeted keep for verification/signing API entry points)
-keep class com.android.apksig.ApkSigner { *; }
-keep class com.android.apksig.ApkVerifier { *; }
-dontwarn com.android.apksig.**

# BouncyCastle (dynamic JCA Provider & algorithm class lookup)
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
-keep class org.bouncycastle.jcajce.provider.** { public <init>(); }
-keep class org.bouncycastle.crypto.** { public <init>(); }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn javax.security.**

# Apache Commons Compress (optional native codecs not bundled)
-dontwarn org.apache.commons.compress.**
-dontwarn com.github.luben.**
-dontwarn org.tukaani.**
-dontwarn org.brotli.**

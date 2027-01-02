-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class org.etg.migration.model.** { *; }
-keepclassmembers class org.etg.migration.model.** {
    *** Companion;
}
-keepclasseswithmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-dontwarn kotlinx.serialization.**
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }
-keep class org.etg.migration.data.adb.WifiDump { public static void main(java.lang.String[]); }
-keep class io.github.muntashirakon.crypto.spake2.** { *; }

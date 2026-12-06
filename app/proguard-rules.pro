-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keep,includedescriptorclasses class com.englishcoach.app.**$$serializer { *; }
-keepclassmembers class com.englishcoach.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.englishcoach.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-dontwarn okhttp3.**
-dontwarn okio.**

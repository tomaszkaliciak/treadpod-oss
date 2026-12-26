# kotlinx.serialization
-keepattributes *Annotation*,InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.treadpod.**$$serializer { *; }
-keepclassmembers class com.treadpod.** {
    *** Companion;
}
-keepclasseswithmembers class com.treadpod.** {
    kotlinx.serialization.KSerializer serializer(...);
}

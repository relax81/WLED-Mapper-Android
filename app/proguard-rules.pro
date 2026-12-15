# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class com.wledmapper.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.wledmapper.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

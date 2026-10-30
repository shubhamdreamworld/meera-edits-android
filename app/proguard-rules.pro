# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.meera.edits.**$$serializer { *; }
-keepclassmembers class com.meera.edits.** { *** Companion; }
-keepclasseswithmembers class com.meera.edits.** { kotlinx.serialization.KSerializer serializer(...); }

# Media3 ships its own consumer rules; these only silence optional references.
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

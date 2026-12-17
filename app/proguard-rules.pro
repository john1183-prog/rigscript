# L0.3 staging build (release-like): R8 shrinking and optimisation, resource shrinking, not debuggable.
# Names stay readable on purpose: a crash dialog or a log from the phone must be legible without a mapping file
# (Room finds its generated classes and kotlinx.serialization its serializers by name, too). Obfuscation saves
# little size; if the apkMb budget ever needs it, remove -dontobfuscate and keep the mapping artifact of that build.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,InnerClasses,EnclosingMethod,Signature

# kotlinx.serialization: the library ships consumer rules; these are the documented extras for our own classes.
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclassmembers class com.example.** { *** Companion; }
-keepclasseswithmembers class com.example.** { kotlinx.serialization.KSerializer serializer(...); }

# Room: the generated *_Impl classes are found by name.
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

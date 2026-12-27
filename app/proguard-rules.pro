# Keep app models, entry points, and generic Gson metadata stable across backups and upgrades.
# Shrink unused library code (especially unreferenced extended Material icons).
-keep class cn.mist.reader.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class * extends com.google.gson.reflect.TypeToken { *; }

# R8 rules for LocalSync
# Gson uses reflection over data classes (wire protocol + sync entities),
# so all project classes keep their names and fields. Third-party libraries
# (Compose, AndroidX, coroutines) are still shrunk aggressively.

# Keep the whole project surface: wire models, sync entities, settings keys
-keep class io.localsync.** { *; }

# Gson generic type tokens
-keep class * extends com.google.gson.reflect.TypeToken
-keep class com.google.gson.reflect.TypeToken { *; }
-keep,allowobfuscation,allowshrinking interface com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken { <fields>; }

# Gson serialized field names for classes it touches via Class<T> lookups
-keepclassmembers,allowshrinking,allowobfuscation class * {
  @com.google.gson.annotations.SerializedName <fields>;
}

# Kotlin metadata (keeps gson/kotlin interop and reflection on data classes)
-keep class kotlin.Metadata { *; }

# ZXing is invoked directly (no reflection), default shrinking is fine.
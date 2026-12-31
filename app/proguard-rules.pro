# FlowVoice R8/ProGuard rules
# Room, Hilt, and OkHttp consumer rules are merged automatically from their AARs.

# Keep line numbers for crash retracing against mapping.txt without leaking source filenames.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Explicit safety net for Room database subclass
-keep class * extends androidx.room.RoomDatabase

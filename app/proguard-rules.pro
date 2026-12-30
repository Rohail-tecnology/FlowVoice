# FlowVoice minimal R8/ProGuard keep rules

# Keep Room entities/DAOs generated implementations safe under R8
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# OkHttp optional platform integrations not bundled on Android
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

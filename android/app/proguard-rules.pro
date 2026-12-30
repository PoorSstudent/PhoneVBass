# Keep JNI native bridge methods intact for libphone_vbass.so symbol lookup
-keep class com.phonevbass.audio.NativeDsp { *; }

# Keep Shizuku UserService stub & pure-Kotlin Binder interface
-keep class com.phonevbass.audio.SessionDumpUserService { *; }
-keep class com.phonevbass.audio.ISessionDumpService { *; }
-keep class com.phonevbass.audio.ISessionDumpService$* { *; }

# Keep Shizuku API, provider, and binder IPC classes
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-keep class moe.shizuku.** { *; }
-dontwarn moe.shizuku.**

# Keep AudioPlaybackConfiguration reflection access (Android 10-17)
-keepclassmembers class android.media.AudioPlaybackConfiguration {
    public int getClientUid();
    public int getSessionId();
    public int getPlayerState();
    public android.media.AudioAttributes getAudioAttributes();
    public android.media.AudioPlaybackConfiguration$FormatInfo getFormatInfo();
    public *** getFormatInfo();
}
-keepclassmembers class android.media.AudioPlaybackConfiguration$FormatInfo {
    public int getChannelMask();
    public int getSampleRate();
}

# Preserve line numbers for readable crash diagnostics
-keepattributes SourceFile,LineNumberTable
-dontwarn kotlin.reflect.**
-dontwarn android.media.AudioPlaybackConfiguration$FormatInfo

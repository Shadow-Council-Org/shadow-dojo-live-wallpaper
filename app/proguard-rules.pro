# Manifest-declared entrypoints only; let R8 aggressively inline & shrink all internal math/renderer classes
-keep class com.shadowcouncildojo.livewallpaper.MainActivity { <init>(); }
-keep class com.shadowcouncildojo.livewallpaper.DojoWallpaperService { <init>(); }

# Strip debug/verbose logs from release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

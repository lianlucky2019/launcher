# 2D Launcher

Minimalist offline Android Home launcher (`com.android.launcher2d`) built in pure Kotlin using the standard Android SDK (API 24–34) with no third-party dependencies or network permissions.

## Highlights

- **2D Free-Grid Desktop**: Drag to reposition apps and folders anywhere on the grid, drop icons onto each other to form folders, or drag up to hide apps from Home.
- **Auto-Organized Folders**: Groups installed apps by category on initial setup, with in-folder rename, reorder, and extract actions.
- **System Integration**: Transparent edge-to-edge system bars, wallpaper/live-wallpaper sync with bundled fallback, and system-native rotation (`user`).
- **Quick Home Menu**: Long-press blank space on Home to open Wallpaper, Live Wallpaper, and Restore Apps.

## Build

Requires **JDK 17+**, **Android SDK Platform 36**, and **Build-Tools 36.0.0** (with `ANDROID_HOME` configured; `cwebp` is optional for WebP icon compression).

```bash
# Build signed & aligned release APK (outputs ./launcher.apk)
./build.sh

# Or build directly with Gradle
./gradlew assembleRelease
```

Install onto a connected device:

```bash
adb install -r launcher.apk
```

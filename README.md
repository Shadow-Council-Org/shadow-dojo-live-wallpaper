# Shadow Council Dojo — Aurora Oni Live Wallpaper

Native Android OpenGL ES 3.0 Live Wallpaper combining the official Shadow Council Dojo sanctuary artwork (`shadowcouncildojo.com`) with procedural Aurora Borealis curtains that condense directly into the Dojo Oni mask, volumetric smoke rising behind crisp jet-black silhouettes, optional Satsui no Hadou dark-ki aura, and gimbal-lock-free 3D gyro depth parallax.

## Features

- **Aurora-Formed Oni Mask:** 18-step interleaved-gradient jittered upward geomagnetic Aurora curtains condense directly into the canonical lossless RGB-packed Dojo mask stencil with twinkling sky visibility and steady purple socket/iris glow.
- **Clean Silhouette Occlusion:** Volumetric purple smoke billows strictly from behind the black foreground temple, stone lanterns, trees, and monoliths (`openBehindSil` matte), keeping bottom silhouettes razor-clean.
- **Gimbal-Lock-Free 3D Depth Parallax:** Quaternion local-frame tilt tracker (`GyroTiltTracker` on `TYPE_GAME_ROTATION_VECTOR`) smoothly shifts stars, backdrop, sky aurora, smoke, drifting leaves, and counter-parallax mask across upright viewing postures (`60°–120°`) without Euler gimbal lock, gently re-centering over `4.0 s`.
- **Smart Single-Screen & Multi-Screen Centering:** `WallpaperOffsetMapper` automatically keeps single-screen launchers (including Pixel Launcher's `MIN_PARALLAX_PAGE_SPAN = 4`) dead-center on the Dojo temple while gliding symmetrically on multi-page setups.
- **Battery & Material You Native:** Dedicated `EGL14` render thread (no wasted depth/stencil buffers) pauses GPU work and unregisters sensors whenever hidden or screen-off; `0` per-frame Binder IPCs; `Surface.setFrameRate()` LTPO ARR `60 fps` / `30 fps` Battery Saver pacing; Material You `onComputeColors()` harmonization.
- **Zero-Dependency Settings Studio:** Pure Android SDK Material Dark UI (`0` third-party runtime libraries, `0` permissions) with embedded live `GLSurfaceView` + live gyro preview, 4 presets (`Dojo Default`, `Satsui`, `Aurora`, `AMOLED`), and real-time GLSL uniform sliders.

## Locked Default Parameters (`v1.0.0`)

| Parameter | Default | Range |
|---|---|---|
| Aurora Borealis Intensity | `105%` | `0%–150%` |
| Aurora Teal-Violet Blend | `58%` | `0%–100%` |
| Aurora Mask Crispness | `30%` | `20%–150%` |
| Aurora Curtain Ray Reach | `100%` | `0%–200%` |
| Smokey Shader Density | `150%` | `0%–150%` |
| Background Satsui Aura | `0%` | `0%–150%` |
| Dojo Mask Scale | `122%` | `55%–145%` |
| Mask Vertical Position | `46%` | `32%–64%` |
| Eye Glow Intensity | `145%` | `0%–150%` |
| Website Drifting Leaves / Embers / Gyro Parallax | `ON` / `OFF` / `ON` | Boolean |

## Requirements

- Android `8.0+` (API `26+`), OpenGL ES `3.0` (`minSdk=26`, `compileSdk=34`, `targetSdk=34`).
- Build toolchain: JDK `21` (or `17`), Android SDK `34`, Gradle `8.10.2` wrapper.

## Build & Test

```bash
# Run deterministic JVM unit tests and GLSL shader contract tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Build signed R8-minified release APK (requires keystore.properties or RELEASE_* env vars)
./gradlew assembleRelease
```

### Release Signing Configuration

Create a gitignored `keystore.properties` in the repository root (or supply `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` environment variables):

```properties
storeFile=/path/to/shadow-dojo-live-wallpaper-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=shadow-dojo-release
keyPassword=YOUR_KEY_PASSWORD
```

## Install via ADB

```bash
adb install -r shadow-dojo-live-wallpaper-v1.0.0.apk
```

Open **Shadow Council Dojo** from your app drawer and tap **Set as Live Wallpaper**.

# Shadow Council Dojo — Aurora Oni Live Wallpaper

Native Android OpenGL ES 3.0 Live Wallpaper combining the official Shadow Council Dojo sanctuary artwork (`shadowcouncildojo.com`) with procedural Aurora Borealis curtains that condense directly into the Dojo Oni mask, volumetric smoke rising behind crisp jet-black silhouettes, optional Satsui no Hadou dark-ki aura, and gimbal-lock-free 3D gyro depth parallax.

## Features

- **Aurora-Formed Oni Mask:** 18-step interleaved-gradient jittered upward geomagnetic Aurora curtains condense directly into the canonical lossless RGB-packed Dojo mask stencil with twinkling sky visibility, steady purple socket/iris glow, and zero-FBM violet-teal touch/unlock ripples.
- **Clean Silhouette Occlusion & Foldable Framing:** Volumetric purple smoke billows strictly from behind the black foreground temple, stone lanterns, trees, and monoliths (`openBehindSil` matte), with aspect-safe cover framing across phones, tablets, and unfolded screens.
- **4-Rotation Gimbal-Lock-Free 3D Gyro Parallax:** Quaternion local-frame tilt tracker (`GyroTiltTracker` on `TYPE_GAME_ROTATION_VECTOR`) remaps display rotations (`0°/90°/180°/270°`) without Euler gimbal lock, smoothly shifts depth layers with adjustable `0%–200%` Parallax Strength, and gently re-centers over `4.0 s`.
- **Flagship Android System Integration:** True VSync `Choreographer` EGL render loop with automatic `EGL_CONTEXT_LOST` recovery, `directBootAware` device-protected storage for post-reboot lock-screen rendering, `onZoomChanged` depth push, `onCommand` wake/unlock flares, `PowerManager` thermal throttling (`MODERATE+` -> `30 fps`), LTPO `Surface.setFrameRate()`, dynamic Material You `onComputeColors()`, and Android 13+ Material You monochrome adaptive launcher icon.
- **Zero-Dependency Settings Studio:** Pure Android SDK Material Dark UI (`0` third-party runtime libraries, `0` permissions, `~423 KB` signed R8 APK) with embedded live `GLSurfaceView`, toggleable **Lock Guide** overlay, active preset chips, `Auto / 60 / 30 FPS` cap, tactile haptics, and real-time GLSL uniform sliders.

## Locked Default Parameters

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
| Gyro Parallax Strength | `100%` | `0%–200%` |
| Frame Rate Cap | `Auto` (`60` / `30` on Saver/Thermal) | `Auto`, `60`, `30` |
| Website Drifting Leaves / Embers / Gyro Parallax | `ON` / `OFF` / `ON` | Boolean |

## Requirements

- Android `8.0+` (API `26+`), OpenGL ES `3.0` (`minSdk=26`, `compileSdk=36`, `targetSdk=36`).
- Build toolchain: JDK `21` (or `17`), Android SDK `36`, AGP `8.9.1`, Gradle `8.11.1` wrapper (SHA-256 pinned).

## Build & Test

```bash
# Run deterministic JVM unit, shader contract, and benchmark-matrix contract tests
./gradlew testDebugUnitTest lintDebug

# Run on-device OpenGL ES 3.0 + Direct Boot + EGL recovery benchmark on any connected device
./gradlew connectedDebugAndroidTest

# Provision and benchmark across ALL 20 supported Android emulator hardware & GPU targets (API 26..36,
# low-RAM small phone, flip, rollable, resizable, tablet, desktop freeform, 16KB page-size, and
# host / swangle / swiftshader / lavapipe GPU backends + 6-ramp breaking-point stress suite)
./gradlew provisionBenchmarkEmulators
./gradlew benchmarkEmulatorMatrix

# Run only the hardware-expansion, multi-GPU, live virtual-hardware & breaking-point suite
./gradlew benchmarkHardwareExpansion

# Optional: benchmark a subset of devices
./gradlew benchmarkEmulatorMatrix -PbenchmarkDevices=api26_pixel2,hw_ps16k_flagship,gpu_swangle_api34

# Build debug APK
./gradlew assembleDebug

# Run full production release gate (0-warning lint, signed APK + AAB audit, interactive UI/a11y/overlap/recreation tests, R8 live verification, Battery Saver, thermal, Direct Boot DE & screen-off zero-burn)
./gradlew verifyProductionRelease

# Build signed Play Store Android App Bundle (.aab) and signed R8-minified release APK
./gradlew bundleRelease assembleRelease
```

Reports (`benchmark-matrix.json`, `benchmark-matrix.md`, `TEST-EmulatorBenchmarkMatrix.xml`, and per-device live screenshots) are written to `app/build/reports/emulator-benchmark/`. Heavy emulator system images and AVDs default to `D:\AndroidSdkMatrix` on Windows (override via `DOJO_BENCH_SDK_CACHE` / `DOJO_BENCH_AVD_HOME`).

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
adb install -r shadow-dojo-live-wallpaper-v1.3.0.apk
```

Open **Shadow Council Dojo** from your app drawer and tap **Set as Live Wallpaper**.

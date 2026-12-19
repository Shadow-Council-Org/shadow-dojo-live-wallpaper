# Shadow Council Dojo — Aurora Oni Live Wallpaper

<p align="left">
  <a href="https://github.com/Shadow-Council-Org/shadow-dojo-live-wallpaper/actions/workflows/android-ci.yml"><img src="https://github.com/Shadow-Council-Org/shadow-dojo-live-wallpaper/actions/workflows/android-ci.yml/badge.svg" alt="Android CI"></a>
  <a href="https://github.com/Shadow-Council-Org/shadow-dojo-live-wallpaper/releases/tag/v1.5.2"><img src="https://img.shields.io/badge/release-v1.5.2-7B2FF7?style=flat-square" alt="Release v1.5.2"></a>
  <img src="https://img.shields.io/badge/Android-API%2026%E2%80%9336%20(8.0%E2%80%9316)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android API 26-36">
  <img src="https://img.shields.io/badge/OpenGL%20ES-3.0%20%C2%B7%203--Pass%20MRT%2BSprites-12E0B0?style=flat-square" alt="OpenGL ES 3.0 3-Pass">
  <img src="https://img.shields.io/badge/30%20FPS%20Floor-Adreno%20304%20%7C%20GE8100%20%7C%20Mali--T720%20%7C%201%20GB%20RAM-6366F1?style=flat-square" alt="30 FPS Hardware Floor">
</p>
<p align="left">
  <img src="https://img.shields.io/badge/Signed%20APK-458%20KB%20%C2%B7%2016%20KB%20Aligned-8B5CF6?style=flat-square" alt="Signed APK 458 KB">
  <img src="https://img.shields.io/badge/Play%20AAB-477%20KB%20%C2%B7%20v2%2Fv3%20Signed-0EA5E9?style=flat-square" alt="Play AAB 477 KB">
  <img src="https://img.shields.io/badge/Runtime%20Deps-0%20%C2%B7%20Pure%20Android%20SDK-10B981?style=flat-square" alt="Zero Runtime Dependencies">
  <img src="https://img.shields.io/badge/Permissions-0%20Requested%20%C2%B7%20OWASP%20Hardened-22C55E?style=flat-square" alt="Zero Permissions">
  <img src="https://img.shields.io/badge/Lint%20%26%20Tests-0%20Warnings%20%C2%B7%2020--Target%20Matrix-A855F7?style=flat-square" alt="Zero Warnings and 20-Target Matrix">
  <img src="https://img.shields.io/badge/CPU--GPU%20Speedup-71.8x%20Default%20%C2%B7%20111.2x%20Satsui-EC4899?style=flat-square" alt="71.8x Default and 111.2x Satsui Speedup">
</p>

Native Android OpenGL ES 3.0 Live Wallpaper combining the official Shadow Council Dojo sanctuary artwork (`shadowcouncildojo.com`) with procedural Aurora Borealis curtains that condense directly into the Dojo Oni mask, volumetric smoke rising behind crisp jet-black silhouettes, optional Satsui no Hadou dark-ki aura, gimbal-lock-free 3D gyro depth parallax, and a **3-Pass Adaptive Potato-Proof Engine** built to lock `60 FPS` on mid-range 2-core GPUs (including Xiaomi Redmi Note 14 Pro `Mali-G57 MC2` / `Mali-G615 MC2` / `Adreno 710`) and `>= 30 FPS` down to the absolute OpenGL ES 3.0 silicon floor.

## Features

- **3-Pass Potato-Proof OpenGL ES 3.0 Pipeline:**
  - **Pass 1 (`dojo_atmos_frag.glsl` — Adaptive Half-Res `3×RGBA8` MRT FBO, `96 bpp` inside ARM Mali 128-bit tile RAM):** Renders smooth ambient aurora curtains (`2` dual-channel LUT taps/curtain, `2–4` adaptive bands), dual-channel volumetric smoke (`7`-tap or `3`-tap Potato fast mode), Satsui aura, and a zero-trig complex-phasor upward aurora curtain ray march (`0` `sin`/`exp` calls inside the loop, mip-1 L1-cached mask lookup), with `glInvalidateFramebuffer` TBDR tile discard and half-rate temporal amortization on entry-level GPUs.
  - **Pass 2 (`dojo_frag.glsl` — Zero-Loop Native/DPU Composite):** Strictly `0` `for`-loops, `0` hash functions, `0` per-pixel divisions, and `0` vignette `sqrt()` calls; composites crisp full-resolution Torii/pagoda silhouettes, Oni mask stencil & glowing eyes (with explicit `textureLod(..., 0.0)` inside non-uniform branches to eliminate mip-derivative seams), ACES filmic tone mapping, and Jimenez interleaved-gradient dither using ARM Mali TBDR fast tile-clear (`glClear(GL_COLOR_BUFFER_BIT)`).
  - **Pass 3 (`dojo_sprite_vert/frag.glsl` — Batched Hardware Particle Quads):** Draws twinkling sky stars (masked by `uBackdrop.a`), drifting dark maple leaves, and rising Satsui embers as hardware-blended `GL_TRIANGLES` quads covering `< 3.5%` of screen pixels (`0` per-frame heap allocations).
- **4-Tier GPU Classifier, Closed-Loop Governor & Hardware DPU Scaling:** `AdaptivePerformance` classifies `FLAGSHIP`, `MID_MOBILE` (Redmi Note 14 Pro 4G/5G/Pro+ at 100% native resolution, `0.375×` FBO, `60 FPS`), `LOW_MOBILE`, and `ULTRA_LOW` (`30 FPS` auto default + `SurfaceHolder.setFixedSize()` hardware DPU scaling with native touch coordinate preservation), and adapts dynamically under thermal load with hysteresis.
- **4-Rotation Gimbal-Lock-Free 3D Gyro Parallax:** Quaternion local-frame tilt tracker (`GyroTiltTracker` on `TYPE_GAME_ROTATION_VECTOR`) remaps display rotations (`0°/90°/180°/270°`) without Euler gimbal lock, smoothly shifts depth layers with adjustable `0%–200%` Parallax Strength, and gently re-centers over `4.0 s`.
- **Flagship Android System Integration:** True VSync `Choreographer` EGL render loop on `Process.THREAD_PRIORITY_DISPLAY` with automatic `EGL_CONTEXT_LOST` recovery, `directBootAware` device-protected storage for post-reboot lock-screen rendering, `onZoomChanged` depth push, `onCommand` wake/unlock flares, `PowerManager` thermal throttling (`MODERATE+` -> `30 fps`), LTPO `Surface.setFrameRate()`, dynamic Material You `onComputeColors()`, and Android 13+ monochrome adaptive launcher icon.
- **Zero-Dependency Settings Studio:** Pure Android SDK Material Dark UI (`0` third-party runtime libraries, `0` permissions, `~458 KB` signed R8 APK, `<= 60 fps` Choreographer-paced preview) with toggleable **Lock Guide** overlay, WCAG AAA `48dp` touch targets, active preset chips, `Auto / 60 / 30 FPS` cap, tactile haptics, and real-time GLSL uniform sliders.

## Performance & Minimum Hardware Requirements

### Empirical CPU-GPU Stress Proof (`1080×2400`, `0` GL Errors, `0` Crashes)

| Pipeline / Mode (`gpu_swangle_api34` Pure CPU Software GLES3) | Default Mean | Satsui Mean | Speedup vs `v1.3.0` |
|---|---:|---:|---:|
| `v1.3.0` Single-Pass `highp` | `355.3 ms` (`2.8 fps`) | `635.8 ms` (`1.6 fps`) | `1.0×` baseline |
| `v1.4.0` `MID_MOBILE` (`0.375×` FBO, 100% Native `1080×2400`) | `43.3 ms` (`23.1 fps`) | — | **`8.20×`** (+2× Mali FP16 & TBDR on silicon) |
| `v1.4.0` Potato Native (`0.18×` Half-Rate FBO, Zero-Loop Pass 2 + Sprites) | `27.1 ms` (`36.9 fps`) | `26.9 ms` (`37.1 fps`) | **`13.1×` Default / `23.6×` Satsui** |
| `v1.4.0` Potato Hardware-DPU (`432×960` `setFixedSize`) | **`4.95 ms` (`202.1 fps`)** | **`5.72 ms` (`175.0 fps`)** | **`71.8×` Default / `111.2×` Satsui** |

### Minimum & Recommended Hardware Floor

| Tier | Target FPS | OS / API | Minimum GPU Silicon | RAM / CPU |
|---|---|---|---|---|
| **Minimum (`ULTRA_LOW` / Potato)** | **`30 FPS` locked** | Android `8.0+` (API `26+`), OpenGL ES `3.0` | **Adreno 304/306**, **PowerVR GE8100**, or **Mali-T720 MP1** (`>= 0.40 GTex/s`, `>= 9 GFLOPS`) | `1 GB` RAM (`5.77 MB` static VRAM, `~30 MB` PSS), `1.1 GHz` quad Cortex-A7/A53 |
| **Entry (`LOW_MOBILE`)** | **`30 FPS` locked** | Android `8.0+` (API `26+`) | `Mali-G31 MP2`, `PowerVR GE8300/GE8320`, `Mali-T830`, `Adreno 308/4xx` | `1.5–2 GB` RAM |
| **Mid-Range (`MID_MOBILE`)** | **`60 FPS` native** | Android `10+` | **Redmi Note 14 Pro** (`Mali-G57 MC2`, `Mali-G615 MC2`, `Adreno 710`), `Mali-G52/G68`, `Adreno 505/61x–64x` | `3+ GB` RAM |
| **Flagship (`FLAGSHIP`)** | **`60 FPS` native** | Android `12–16` | `Immortalis-G7xx/G9xx`, `Mali-G710+`, `Adreno 730+/8xx`, `PowerVR DXT`, `Xclipse` | `6+ GB` RAM |

- **Build Toolchain:** JDK `21` (or `17`), Android SDK `36`, AGP `8.9.1`, Gradle `8.11.1` wrapper (SHA-256 pinned).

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
| Frame Rate Cap | `Auto` (`60` Flagship/Mid; `30` Low/Potato/Saver/Thermal) | `Auto`, `60`, `30` |
| Website Drifting Leaves / Embers / Gyro Parallax | `ON` / `OFF` / `ON` | Boolean |

## Build & Test

```bash
# Run deterministic JVM unit, shader contract, adaptive-performance, and benchmark-matrix tests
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
./gradlew benchmarkEmulatorMatrix -PbenchmarkDevices=hw_small_phone_lowram,api34_pixel8,gpu_swangle_api34,gpu_lavapipe_api34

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

## Google Play Store Deployment Kit

Production Google Play Console assets and compliance documentation live in `store/google-play/`:
- **Submission Playbook & Char-Verified Listing Copy:** `store/google-play/PLAY_STORE_DEPLOYMENT.md`
- **Play Store Graphics (24-bit RGB PNG, `<= 2:1` contract-tested):** `play-store-icon-512.png` (`512×512`), `feature-graphic-1024x500.png` (`1024×500`), 5 phone screenshots (`1080×1920`, `9:16`), and 10-inch tablet screenshot (`1920×1200`, `16:10`).
- **Privacy Policy (Zero Data / Zero Permissions):** `PRIVACY_POLICY.md` and public GitHub Pages URL [shadow-council-org.github.io/shadow-dojo-live-wallpaper/privacy-policy.html](https://shadow-council-org.github.io/shadow-dojo-live-wallpaper/privacy-policy.html) (site: [shadow-council-org.github.io/shadow-dojo-live-wallpaper](https://shadow-council-org.github.io/shadow-dojo-live-wallpaper/)).
- **Signed Release Bundle:** `./gradlew bundleRelease` -> `app/build/outputs/bundle/release/app-release.aab` (`477 KB`, `proguard.map` embedded, `0` `.so` libs, `targetSdk = 36`).

## Xiaomi / POCO / Redmi (MIUI & HyperOS) Lock Screen Note

MIUI and HyperOS (including POCO X3 Pro) restrict third-party live wallpapers on the Lock Screen via `com.android.thememanager` until MIUI's lock-screen live engine is unlocked. Open the in-app **Lock Screen Fix (POCO / Xiaomi)** button or follow:
1. Disable **Wallpaper Carousel** (*Settings -> Lock screen -> Wallpaper Carousel*) and revert Lock Screen style to the **Default** theme.
2. Open MIUI **Themes -> Wallpapers -> Live Wallpapers** and apply any stock live/video wallpaper to **Both (Home & Lock screen)** once.
3. Return to **Shadow Council Dojo** and tap **Set as Live Wallpaper**.
4. In **App Info**, set **Battery saver -> No restrictions** and enable **Autostart**.

## Install via ADB

```bash
adb install -r shadow-dojo-live-wallpaper-v1.5.2.apk
```

Open **Shadow Council Dojo** from your app drawer and tap **Set as Live Wallpaper**.

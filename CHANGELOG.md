# Changelog

All notable changes to **Shadow Council Dojo — Aurora Oni Live Wallpaper** are documented in this file.

## [1.5.2] - 2026-12-19

### Changed — Google Play Package ID Alignment & Automated Play CD Pipeline
- **Aligned `applicationId` to `com.shadowcouncildojo` (`versionCode = 8`):** Kept Kotlin `namespace = "com.shadowcouncildojo.livewallpaper"`, explicitly qualified `MainActivity` and `DojoWallpaperService` in `AndroidManifest.xml`, and updated Privacy Policy, GitHub Pages, emulator benchmark harness, and Play CD workflow to `com.shadowcouncildojo` to match the Google Play Console app slot.
- **Automated Google Play Release CD (`.github/workflows/play-store-release.yml`):** Added supply-chain-hardened CD pipeline (`permissions: {}`, Node 24 SHA-pinned `r0adkll/upload-google-play@v1.1.5`, automated `jarsigner`/`apksigner`/`zipalign -P 16`/`proguard.map` audit, ephemeral keystore shredding, and `store/google-play/whatsnew/whatsnew-en-US` release notes).

## [1.5.1] - 2026-12-19

### Fixed — POCO X3 Pro / Xiaomi MIUI & HyperOS Lock Screen Support
- **Lock-Screen Wake & Keyguard Lifecycle Hardening (`DojoWallpaperService.kt`, `WallpaperLifecycleState.kt`):**
  - Overrode `onSurfaceRedrawNeeded(SurfaceHolder)` with bounded synchronous redraw (`<= 250 ms`) and added an initial frame swap during `initializePipeline()` so Android / MIUI Keyguard never displays an uninitialized black buffer on lock-screen wake.
  - Added pure deterministic `WallpaperLifecycleReducer` to fix a sleep/wake pause deadlock when MIUI sends `android.wallpaper.goingtosleep` without a matching `onVisibilityChanged(false)` or `android.wallpaper.wakingup`, while preserving `0`-tick screen-off CPU burn.
  - Added `holder.surface.isValid` guard before EGL draw/swap so early lock-screen surface teardown triggers clean EGL recovery.
- **Zero-Permission POCO / Xiaomi / Redmi Lock Screen Fix Guide (`OemLockScreenSupport`, `MainActivity.kt`):**
  - Automatically surfaces a contextual **POCO / Xiaomi Lock Screen Fix** entry beneath *Set as Live Wallpaper* on Xiaomi/POCO/Redmi/MIUI/HyperOS devices (or on any OEM whenever a static `FLAG_LOCK` wallpaper is overriding our active home-screen live wallpaper) plus an always-accessible **Lock Screen Setup Help** button below the fold.
  - Provides the exact 4-step MIUI Themes live-engine unlock instructions with 1-tap shortcuts to **Open Wallpapers** (`ACTION_SET_WALLPAPER` / `ACTION_LIVE_WALLPAPER_CHOOSER`) and **App Battery Info** (`ACTION_APPLICATION_DETAILS_SETTINGS` for *No restrictions* + *Autostart*).
- **Regression Coverage:** Added `WallpaperLifecycleAndOemTest`, updated `DojoShaderContractTest` and `DojoMainActivityUiTest`, and bumped `versionCode = 7`.

## [1.5.0] - 2026-12-18

### Added — Official Dojo Mask Branding & Google Play Store Deployment Kit
- **Official Shadow Council Dojo Mask Launcher Icon:** Replaced the legacy pale-lavender launcher icon with the canonical crimson/white/black/violet-eyed Dojo Mask (`432×432` `xxxhdpi` lossless WebP `ic_launcher_fg.webp`), radial obsidian-violet adaptive background (`drawable/ic_launcher_bg.xml`), true-transparent `#FFFFFF` Material You monochrome layer (`ic_launcher_mono.webp`), and `android:roundIcon="@mipmap/ic_launcher"`.
- **Clean Borderless Wallpaper Picker Thumbnail:** Replaced the legacy mockup preview (`drawable-nodpi/wallpaper_thumb.webp`) with a genuine borderless `540×960` OpenGL ES 3.0 render (`0` fake camera punch-hole or gesture pill).
- **Google Play Store 2026 Storefront & Compliance Kit (`store/google-play/`):**
  - `play-store-icon-512.png` (`512×512` 24-bit RGB PNG, `< 1 MB`), `feature-graphic-1024x500.png` (`1024×500` 24-bit RGB PNG), 5 authentic `1080×1920` (`9:16`, `<= 2:1`) phone screenshots, and `1920×1200` (`16:10`) 10-inch tablet screenshot captured via `DojoStoreCaptureTest`.
  - `PRIVACY_POLICY.md`, host-ready `docs/privacy-policy.html`, `store/google-play/PLAY_STORE_DEPLOYMENT.md` (verified character limits, Data Safety, IARC Content Rating, Play App Signing & Closed Testing checklist), and `store/google-play/SHA256SUMS.txt`.
  - Added `<uses-feature android:name="android.hardware.sensor.gyroscope" android:required="false" />` to preserve Play Store device catalog eligibility on non-gyro Android devices.
  - Added automated PNG IHDR header, 24-bit RGB, `<= 2:1` aspect ratio, file-size, manifest, and Dojo Mask icon assertions to `DojoShaderContractTest.kt`.

## [1.4.0] - 2026-12-17

### Performance — 3-Pass Potato-Proof Pipeline & ARM Mali Optimization
- **71.8× faster Default (`355.3 ms -> 4.95 ms`) & 111.2× faster Satsui (`635.8 ms -> 5.72 ms`)** on CPU SWANGLE DPU floor (`13.1×` Default / `23.6×` Satsui at full native `1080×2400` without any hardware GPU; `8.20×` at Redmi Note 14 Pro `MID_MOBILE` tier before hardware Valhall FP16 & TBDR gains).
- **Pass 1 Adaptive Half-Res `3×RGBA8` MRT FBO (`dojo_atmos_frag.glsl`, `96 bpp` inside Mali 128-bit tile RAM):** Moved smooth atmospheric volume layers (ambient aurora `2` taps/curtain & `2–4` adaptive bands, dual-channel `7`-tap / Potato `3`-tap rising smoke, Satsui aura, and zero-trig complex-phasor upward aurora curtain ray march with mip-1 L1-cached mask lookup) into `mediump` FP16 with half-rate temporal amortization (`atmosUpdateDivisor = 2`) on Potato levels.
- **Pass 2 Zero-Loop Native Composite (`dojo_frag.glsl`):** Removed 100% of `for`-loops, hash functions, per-pixel divisions, and vignette/cavity `sqrt()` calls; hoisted `uBgXform`, `uMaskXform`, `uAspect`, and `uFrameAux` to CPU; guarded `valleyBand` `exp()`; added `uSkipMaskNoise` Potato fast path; switched `uBackdrop`/`uMask`/`uLeaf` from trilinear to `GL_LINEAR_MIPMAP_NEAREST`.
- **Pass 3 Batched Hardware Particle Quads (`dojo_sprite_vert/frag.glsl`):** Moved twinkling sky stars (occluded by `uBackdrop.a`), drifting dark maple leaves, and rising Satsui embers from fullscreen fragment loops into hardware-blended `GL_TRIANGLES` quads covering `< 3.5%` of screen pixels (`0` per-frame heap allocations, orphaned `GL_STREAM_DRAW` VBO).
- **4-Tier GPU Classifier, Closed-Loop Governor & Hardware DPU Scaling (`AdaptivePerformance.kt`):** Added deterministic classification from flagship down to the literal ES 3.0 floor (`Adreno 304/306`, `PowerVR GE8100`, `Mali-T720`, `Mali-G31`, `PowerVR GE8320`, and all 3 Xiaomi Redmi Note 14 Pro GPUs: `Mali-G57 MC2`, `Mali-G615 MC2`, `Adreno 710`), closed-loop frame-time governor with hysteresis, tier-aware `FPS_AUTO` (`30 FPS` default on low/potato GPUs), and `SurfaceHolder.setFixedSize()` hardware DPU scaling strictly on low/potato levels with physical touch coordinate mapping.
- **ARM Mali TBDR & HyperOS Responsiveness:** Added `glInvalidateFramebuffer` on Pass 1 FBO and `glClear(GL_COLOR_BUFFER_BIT)` fast tile-clear on Pass 2 (eliminating `13.2 MB/frame` DRAM readback on 1.5K screens), promoted `DojoWallpaperGL` `HandlerThread` to `Process.THREAD_PRIORITY_DISPLAY`, and paced `MainActivity` `GLSurfaceView` via `Choreographer` + `RENDERMODE_WHEN_DIRTY` (`<= 60 fps` instead of uncapped `120 fps`).

### Fixed
- **Non-Uniform Branch Mip-Derivative Border Seam:** Replaced implicit-LOD `texture(uMask, ...)` and `texture(uLeaf, ...)` inside non-uniform fragment branches with explicit `textureLod(..., 0.0)`, eliminating 1-pixel vertical border seams on SwiftShader/ANGLE/Mali (`DojoShaderContractTest` enforced).

## [1.3.0] - 2026-12-16

### Added — Production & Google Play 2026 Hardening
- **Android 16 (`compileSdk = 36`, `targetSdk = 36`) & Signed Play Store `.aab`:** Upgraded to AGP `8.9.1`, SHA-256 pinned Gradle `8.11.1`, `16 KB` page-aligned APK + signed Android App Bundle (`bundleRelease`), and Android 15/16 forced edge-to-edge 4-edge `WindowInsets.Type.systemBars() | displayCutout()` padding with dark-surface system bar appearance.
- **Zero-Warning Lint Gate (`warningsAsErrors = true`):** Achieved `No issues found.` (`0` errors, `0` warnings) across `lintDebug` and `lintVitalRelease`; externalized 100% of UI strings to `strings.xml`, relocated adaptive icon to `mipmap-anydpi/` and wallpaper thumbnail to `drawable-nodpi/`.
- **WCAG 2.1 AAA Touch Targets & Zero-Overlap Layout:** Centered `Lock Guide` (`44dp`) directly beneath the preview card (eliminating `720p` `360dp` edge collision), sized all `Switch` toggles to `48dp` with full-row click toggle, and raised FPS pills to `44dp`.
- **Full 20-Target Hardware, Multi-GPU, Breaking-Point & R8 Production Gate Suite:** Added `DojoBreakingPointStressTest` (6-ramp `540p→8K` resolution cliff, `1×→64×` overdraw, 240f soak, 25-cycle EGL churn `<46 KB` delta, 300f adversarial fuzz, `184 MB` OOM recovery), `DojoMainActivityUiTest` (interactive UI, WCAG a11y, zero-overlap, tapjacking, recreation), and `./gradlew verifyProductionRelease` (signed `.apk` + `.aab` audit, R8 live verification, `ac off` Battery Saver `30 fps`, thermal `30 fps`, Direct Boot `user_de`, and `0`-tick `5 s` screen-off zero-burn CPU verification).

### Fixed
- **SwiftShader 4.0 / ANGLE / PowerVR Blank-Frame Driver Bug:** Replaced attributeless `gl_VertexID` fullscreen draw in `dojo_vert.glsl` / `DojoShaderRenderer.kt` with an explicit 24-byte `layout(location = 0) in vec2 aPos` static VBO (`DojoShaderContractTest` guarded; verified vibrant non-black output across `host`, `swangle`, `swiftshader`, and `lavapipe`).
- **`GLSurfaceView` Context Recreation `0x501` Warning:** Added `onGlCreated(contextRecreated = true)` so fresh EGL contexts zero stale handles without calling `glDelete*`.

## [1.2.0] - 2026-12-16

### Added — Flagship Android System Parity
- **True VSync `Choreographer` EGL Loop + Self-Healing Recovery:** Replaced manual sleep loop with `ChoreographerEglLoop` on a dedicated `HandlerThread("DojoWallpaperGL")` with automatic exponential-backoff recovery from `EGL_CONTEXT_LOST` / `EGL_BAD_CONTEXT` / `EGL_BAD_SURFACE` (`up to 5 attempts`).
- **Direct Boot Support (`directBootAware="true"`):** Migrated `SettingsStore` to `createDeviceProtectedStorageContext()` with automatic one-time unlocked migration via `moveSharedPreferencesFrom()`, ensuring saved user preferences render immediately after reboot prior to PIN unlock.
- **Android 10–16 OS Lifecycle Hooks:** Added `PowerManager.OnThermalStatusChangedListener` (auto-throttling to `30 fps` at `THERMAL_STATUS_MODERATE+`), `onZoomChanged(zoom)` depth camera push + mask counter-scale, `onCommand` (`COMMAND_TAP`, `keyguardgoingaway`, `wakingup`, `goingtosleep`) wake/unlock flares, and dynamic Material You `onComputeColors()` + `notifyColorsChanged()`.
- **4-Rotation Gyro & Foldable/Tablet Framing:** Added `rotationQuarterTurns` (`0°/90°/180°/270°`) axis remapping to `GyroTiltTracker`, foldable/tablet aspect-safe cover framing (`viewSpanX` up to `0.96`, width-clamped mask scale), and zero-FBM violet-teal default touch ripples.
- **Settings Studio Polish & Material You Monochrome Icon:** Added toggleable centered **Lock Guide** overlay (`date + clock + fingerprint ring`), active preset chip highlighting, `Gyro Parallax Strength` (`0%–200%`), `Frame Rate Cap` (`Auto / 60 FPS / 30 FPS`), tactile haptics, and Android 13+ `<adaptive-icon>` with `<monochrome>` launcher icon.
- **11-Device Android Emulator Benchmark Suite (`API 26..36`):** Added `DojoDeviceBenchmarkTest` (native-resolution OpenGL ES 3.0 multi-preset benchmark, `glReadPixels` visual sanity, Direct Boot, EGL recovery), `BenchmarkMatrixContractTest`, `tools/benchmark_matrix.json`, `tools/emulator_benchmark_matrix.py`, and Gradle tasks `provisionBenchmarkEmulators` + `benchmarkEmulatorMatrix` (`11/11` supported Android devices verified from Android 8.0 through Android 16 across phones, tablet, and foldable).

### Fixed
- **Android 8.0–9.0 (`API 26..28`) Crash Fix:** Replaced API 29 `SeekBar.minHeight` (`ProgressBar.setMinHeight`) with API 1 `View.minimumHeight`, guarded `onComputeColors()` / `notifyColorsChanged()` for API 27+, added `EGL_OPENGL_ES2_BIT` fallback for ES 3.0 config selection, and enabled full `lintDebug` in GitHub Actions CI.

## [1.1.0] - 2026-12-15

### Performance
- **6.49× faster default GPU shader** (`2.2067 ms` -> `0.3400 ms` at `1080×2404`, `-84.6%`; Satsui `3.91×` faster): replaced procedural 4-hash `vnoise` with a `128 KB` L2-resident `256×256` `RG8` hardware-bilinear `uNoise` LUT, added early-out guards (`uSatsui`, `openBehindSil`, `skyOpen`, aurora `baseH - 0.24`, leaf AABB, and bit-exact `iStart` ray-march sky jump), hoisted loop invariants, and moved color grading to `mediump`.
- **Zero-dependency native Material Dark UI (`-69.0%` APK, `-96.8%` DEX, `-73.1%` managed heap):** replaced Jetpack Compose, Material 3, AndroidX, Coroutines, and 4 native `.so` libraries with pure `android.app.Activity` Views (`395.6 KB` signed APK, `46.8 KB` `classes.dex`, `3.65 MB` Dalvik heap).
- **Zero per-frame Binder IPC & zero sensor heap churn:** cached `PowerManager.isPowerSaveMode` via `BroadcastReceiver`, added `Surface.setFrameRate(60f/30f)` LTPO ARR pacing with `eglSwapInterval(1)` and drift-free deadline loop, disabled unused EGL depth/stencil/MSAA buffers (`~10 MB` tile/VRAM saved), reused one direct staging `ByteBuffer` across texture uploads, removed `Pair` boxing in `50 Hz` `GyroTiltTracker`, and bound preview `GLSurfaceView` + gyro strictly to `ON_RESUME`/`ON_PAUSE`.

### Security
- Enforced `android:allowBackup="false"`, `android:fullBackupContent="false"`, Android 12+ `android:dataExtractionRules` (excluding both `<cloud-backup>` and `<device-transfer>`), `android:usesCleartextTraffic="false"`, and `filterTouchesWhenObscured = true` (CWE-1021 tapjacking defense) with `0` requested Android permissions.
- Disabled legacy v1 JAR signing (pure APK Signature Scheme v2 + v3 RSA-4096), excluded Play `dependenciesInfo` and VCS metadata (`vcsInfo.include = false`), tightened R8 rules, and added non-finite touch-surge guards.
- Pinned `distributionSha256Sum` in `gradle-wrapper.properties`, added `gradle/actions/wrapper-validation`, pinned all GitHub Actions to immutable Node-24 commit SHAs with `permissions: {}` and `persist-credentials: false`, and added automated security invariant unit tests (`23/23` total).

## [1.0.0] - 2026-12-15

### Added
- Native Android `WallpaperService` (`com.shadowcouncildojo.livewallpaper`) powered by OpenGL ES 3.0 (`EGL14`) with adaptive `60 fps` / `30 fps` Battery Saver pacing and zero background GPU/sensor usage when hidden.
- Shared GLSL ES 3.00 fragment shader (`dojo_frag.glsl`) featuring:
  - 18-step interleaved-gradient jittered upward Aurora Borealis curtains forming the lossless RGB-packed Dojo Oni mask stencil.
  - Unpremultiplied `RGBA8` sanctuary backdrop (`dojo_backdrop_rgba.webp`) with sky-openness occlusion matte keeping bottom foreground silhouettes razor-clean behind rising purple volumetric smoke.
  - Optional Satsui no Hadou dark-ki aura, touch-ripple surge, twinkling stars, periodic shooting star, drifting website leaves, and AMOLED black-floor mode.
- `GyroTiltTracker` quaternion local-frame IMU tracker (`TYPE_GAME_ROTATION_VECTOR` with `TYPE_ROTATION_VECTOR` and `TYPE_GRAVITY` fallbacks) providing gimbal-lock-free subtle multi-plane 3D depth parallax and `4.0 s` posture re-centering.
- `WallpaperOffsetMapper` keeping single-screen launchers (including Pixel Launcher `MIN_PARALLAX_PAGE_SPAN = 4`) centered at `0.50` while gliding symmetrically across multi-page setups.
- Jetpack Compose Material 3 companion settings app (`MainActivity`) with live embedded `GLSurfaceView` + gyro preview, 4 presets, and real-time GLSL uniform sliders.
- Deterministic JVM test suite (`19` unit & shader contract tests covering simulation state, offset mapping, quaternion tilt tracking, settings clamping, and GLSL shader regression guards).
- GitHub Actions Android CI workflow (`android-ci.yml`).

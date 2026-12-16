# Changelog

All notable changes to **Shadow Council Dojo — Aurora Oni Live Wallpaper** are documented in this file.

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

# Changelog

All notable changes to **Shadow Council Dojo — Aurora Oni Live Wallpaper** are documented in this file.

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

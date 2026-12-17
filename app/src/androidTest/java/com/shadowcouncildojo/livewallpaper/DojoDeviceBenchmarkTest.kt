package com.shadowcouncildojo.livewallpaper

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * On-device OpenGL ES 3.0, Direct Boot, resource, and EGL recovery benchmark suite.
 * Runs across every supported Android API level (26..36) and device form factor via
 * `./gradlew connectedDebugAndroidTest` or `./gradlew benchmarkEmulatorMatrix`.
 */
class DojoDeviceBenchmarkTest {

    companion object {
        private const val TAG = "DojoBenchmark"
        private const val WARMUP_FRAMES = 20
        private const val TIMED_FRAMES = 60
        private const val RESULT_FILENAME = "dojo_device_benchmark.json"

        private fun round2(v: Double): Double = kotlin.math.round(v * 100.0) / 100.0
        private fun round3(v: Double): Double = kotlin.math.round(v * 1000.0) / 1000.0
    }

    private data class ScenarioStats(
        val name: String,
        val width: Int,
        val height: Int,
        val meanMs: Double,
        val p50Ms: Double,
        val p95Ms: Double,
        val p99Ms: Double,
        val minMs: Double,
        val maxMs: Double,
        val fps: Double,
        val mpixPerSec: Double,
        val glErrors: Int,
        val nonBlackRatio: Double? = null,
        val maxVioletChannel: Int? = null,
        val bottomDarkCount: Int? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("name", name)
            put("width", width)
            put("height", height)
            put("meanMs", round3(meanMs))
            put("p50Ms", round3(p50Ms))
            put("p95Ms", round3(p95Ms))
            put("p99Ms", round3(p99Ms))
            put("minMs", round3(minMs))
            put("maxMs", round3(maxMs))
            put("fps", round2(fps))
            put("mpixPerSec", round2(mpixPerSec))
            put("glErrors", glErrors)
            if (nonBlackRatio != null) put("nonBlackRatio", round3(nonBlackRatio))
            if (maxVioletChannel != null) put("maxVioletChannel", maxVioletChannel)
            if (bottomDarkCount != null) put("bottomDarkCount", bottomDarkCount)
        }
    }

    @Test
    fun testDirectBootAndSettingsPersistence() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val original = SettingsStore.load(ctx)
        try {
            val probe = WallpaperSettings.PRESET_SHUN_GOKU_SATSU.copy(
                parallaxStrength = 1.65f,
                targetFps = 30
            )
            SettingsStore.save(ctx, probe)
            val reloaded = SettingsStore.load(ctx)
            assertEquals(probe.satsui, reloaded.satsui, 1e-4f)
            assertEquals(probe.parallaxStrength, reloaded.parallaxStrength, 1e-4f)
            assertEquals(30, reloaded.targetFps)
            assertTrue(reloaded.matchesVisualPreset(WallpaperSettings.PRESET_SHUN_GOKU_SATSU))

            val colors = WallpaperSettings.computeThemeColors(reloaded)
            assertEquals(3, colors.size)
            assertEquals(0xFFE63946.toInt(), colors[0])
            assertEquals(30, WallpaperSettings.resolveTargetFps(WallpaperSettings.FPS_AUTO, powerSaveMode = true, thermalThrottled = false))
            assertEquals(30, WallpaperSettings.resolveTargetFps(60, powerSaveMode = false, thermalThrottled = true))
        } finally {
            SettingsStore.save(ctx, original)
        }
    }

    @Test
    fun testAdaptiveResourcesAndServiceManifestContract() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertNotNull("Launcher adaptive/monochrome icon must resolve", ctx.getDrawable(R.mipmap.ic_launcher))
        assertNotNull("Wallpaper thumbnail must resolve", ctx.getDrawable(R.drawable.wallpaper_thumb))

        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPremultiplied = false
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }
        val rawTextures = listOf(R.raw.dojo_backdrop_rgba, R.raw.dojo_white_mask, R.raw.dojo_leaf)
        for (resId in rawTextures) {
            val bmp = ctx.resources.openRawResource(resId).use { BitmapFactory.decodeStream(it, null, opts) }
            assertNotNull("Raw texture $resId must decode", bmp)
            assertTrue("Decoded width > 0", bmp!!.width > 0)
            assertTrue("Decoded height > 0", bmp.height > 0)
            bmp.recycle()
        }

        val pm = ctx.packageManager
        val comp = ComponentName(ctx, DojoWallpaperService::class.java)
        val serviceInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getServiceInfo(comp, PackageManager.ComponentInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getServiceInfo(comp, PackageManager.GET_META_DATA)
        }
        assertEquals("android.permission.BIND_WALLPAPER", serviceInfo.permission)
        assertTrue(
            "DojoWallpaperService must be directBootAware",
            serviceInfo.directBootAware
        )

        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(ctx.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
        }
        val requested = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertTrue("App must request zero Android permissions, found=$requested", requested.isEmpty())
    }

    @Test
    fun testOpenGlEs30MultiPresetAndOrientationBenchmark() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val (dispW, dispH, densityDpi) = queryNativeDisplaySize(ctx)

        // Ensure native resolution stays bounded to actual display dimensions on Portrait and Landscape
        val portraitW = min(dispW, dispH).coerceAtLeast(320)
        val portraitH = max(dispW, dispH).coerceAtLeast(320)
        val landscapeW = portraitH
        val landscapeH = portraitW

        val portraitEgl = createOffscreenEgl(portraitW, portraitH)
        val glVendor: String
        val glRenderer: String
        val glVersion: String
        val glslVersion: String
        val glInitMs: Double
        val isSoftwareRenderer: Boolean
        val detectedTier: String
        val detectedAtmosScale: Double
        val detectedRaySteps: Int
        val warmupCount: Int
        val timedCount: Int
        val scenarios = mutableListOf<ScenarioStats>()

        try {
            glVendor = GLES30.glGetString(GLES30.GL_VENDOR) ?: "unknown"
            glRenderer = GLES30.glGetString(GLES30.GL_RENDERER) ?: "unknown"
            glVersion = GLES30.glGetString(GLES30.GL_VERSION) ?: "unknown"
            glslVersion = GLES30.glGetString(GLES30.GL_SHADING_LANGUAGE_VERSION) ?: "unknown"
            isSoftwareRenderer = glRenderer.contains("SwiftShader", ignoreCase = true) ||
                glRenderer.contains("llvmpipe", ignoreCase = true) ||
                glRenderer.contains("Software", ignoreCase = true) ||
                glRenderer.contains("SWANGLE", ignoreCase = true)
            warmupCount = if (isSoftwareRenderer) 3 else WARMUP_FRAMES
            timedCount = if (isSoftwareRenderer) 12 else TIMED_FRAMES

            val renderer = DojoShaderRenderer(ctx)
            val t0 = System.nanoTime()
            renderer.onGlCreated()
            renderer.onResize(portraitW, portraitH)
            GLES30.glFinish()
            glInitMs = (System.nanoTime() - t0) / 1_000_000.0
            detectedTier = renderer.gpuTier.name
            detectedAtmosScale = renderer.currentAtmosLevel.fboScale.toDouble()
            detectedRaySteps = renderer.currentAtmosLevel.raySteps
            assertEquals("Zero GL errors after init", GLES30.GL_NO_ERROR, drainGlErrors())

            // 1. Default Preset (Portrait native resolution) + anti-theatrics pixel sanity
            scenarios += runScenario(
                renderer = renderer,
                name = "dojo_default_portrait",
                width = portraitW,
                height = portraitH,
                settings = WallpaperSettings.DEFAULT,
                warmupFrames = warmupCount,
                timedFrames = timedCount,
                inspectPixels = true
            )

            // 2. Worst-case Satsui no Hadou + surge + zoom
            scenarios += runScenario(
                renderer = renderer,
                name = "satsui_full_portrait",
                width = portraitW,
                height = portraitH,
                settings = WallpaperSettings.PRESET_SHUN_GOKU_SATSU,
                warmupFrames = warmupCount,
                timedFrames = timedCount,
                beforeFrame = { idx ->
                    if (idx % 15 == 0) renderer.onTouchDown(portraitW * 0.5f, portraitH * 0.45f)
                    renderer.sim.setZoom(0.45f)
                }
            )

            // 3. Aurora Sanctuary
            scenarios += runScenario(
                renderer = renderer,
                name = "aurora_sanctuary_portrait",
                width = portraitW,
                height = portraitH,
                settings = WallpaperSettings.PRESET_AURORA_SANCTUARY,
                warmupFrames = warmupCount,
                timedFrames = timedCount
            )

            // 4. AMOLED Stealth
            scenarios += runScenario(
                renderer = renderer,
                name = "amoled_stealth_portrait",
                width = portraitW,
                height = portraitH,
                settings = WallpaperSettings.PRESET_AMOLED_STEALTH,
                warmupFrames = warmupCount,
                timedFrames = timedCount
            )

            // 5. Default Touch Ripple + Zoom + Unlock Flare + 4-Rotation Gyro Sweep
            val tracker = GyroTiltTracker()
            scenarios += runScenario(
                renderer = renderer,
                name = "touch_zoom_gyro_portrait",
                width = portraitW,
                height = portraitH,
                settings = WallpaperSettings.DEFAULT,
                warmupFrames = warmupCount,
                timedFrames = timedCount,
                beforeFrame = { idx ->
                    val rot = idx and 3
                    val angle = 0.08f * kotlin.math.sin(idx * 0.25f)
                    tracker.updateQuaternion(
                        wIn = kotlin.math.cos(angle),
                        xIn = kotlin.math.sin(angle),
                        yIn = kotlin.math.sin(angle * 0.7f),
                        zIn = 0f,
                        dtSec = 0.016f,
                        rotationQuarterTurns = rot
                    )
                    renderer.sim.setTiltTarget(tracker.tiltX, tracker.tiltY)
                    renderer.sim.setZoom((idx % 20) / 20f)
                    if (idx % 20 == 0) renderer.onTouchDown(portraitW * 0.5f, portraitH * 0.5f)
                    if (idx % 30 == 0) renderer.onUnlockFlare()
                }
            )

            // 5b. Explicit Mid-Range 2-Core Mali Profile (0.375x FBO, 10 ray steps, native surface)
            val savedTier = renderer.gpuTier
            renderer.setTierForBenchmark(GpuPerformanceTier.MID_MOBILE)
            scenarios += runScenario(
                renderer = renderer,
                name = "mid_mobile_tier_portrait",
                width = portraitW,
                height = portraitH,
                settings = WallpaperSettings.DEFAULT,
                warmupFrames = warmupCount,
                timedFrames = timedCount,
                inspectPixels = true
            )
            // 5c. Potato DPU-Scaled 420p Profile (ULTRA_LOW level 4, half-rate Pass 1, hardware DPU cap)
            renderer.setTierForBenchmark(GpuPerformanceTier.ULTRA_LOW)
            val (dpuW, dpuH) = AdaptivePerfGovernor.computeSurfaceSize(portraitW, portraitH, renderer.currentAtmosLevel)
            scenarios += runScenario(
                renderer = renderer,
                name = "potato_dpu_portrait",
                width = dpuW,
                height = dpuH,
                settings = WallpaperSettings.DEFAULT,
                warmupFrames = warmupCount,
                timedFrames = timedCount,
                inspectPixels = true
            )
            scenarios += runScenario(
                renderer = renderer,
                name = "potato_dpu_satsui",
                width = dpuW,
                height = dpuH,
                settings = WallpaperSettings.PRESET_SHUN_GOKU_SATSU,
                warmupFrames = warmupCount,
                timedFrames = timedCount
            )
            renderer.setTierForBenchmark(savedTier)

            renderer.release()
        } finally {
            destroyOffscreenEgl(portraitEgl)
        }

        // 6. Landscape / Foldable Rotated Surface + EGL Context Recovery Proof
        val landscapeEgl = createOffscreenEgl(landscapeW, landscapeH)
        var eglRecoveryOk = false
        try {
            val recoveredRenderer = DojoShaderRenderer(ctx)
            recoveredRenderer.onGlCreated()
            recoveredRenderer.onResize(landscapeW, landscapeH)
            GLES30.glFinish()
            assertEquals("Zero GL errors after EGL recovery", GLES30.GL_NO_ERROR, drainGlErrors())
            scenarios += runScenario(
                renderer = recoveredRenderer,
                name = "dojo_default_landscape",
                width = landscapeW,
                height = landscapeH,
                settings = WallpaperSettings.DEFAULT,
                warmupFrames = warmupCount,
                timedFrames = timedCount,
                inspectPixels = true
            )
            eglRecoveryOk = true
            recoveredRenderer.release()
        } finally {
            destroyOffscreenEgl(landscapeEgl)
        }

        assertTrue("EGL teardown + re-initialization recovery must succeed", eglRecoveryOk)

        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
            runCatching { pm.currentThermalStatus }.getOrDefault(-1)
        } else {
            -1
        }

        val report = JSONObject().apply {
            put("apiLevel", Build.VERSION.SDK_INT)
            put("androidRelease", Build.VERSION.RELEASE)
            put("deviceModel", Build.MODEL)
            put("manufacturer", Build.MANUFACTURER)
            put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
            put("displayWidth", dispW)
            put("displayHeight", dispH)
            put("densityDpi", densityDpi)
            put("glVendor", glVendor)
            put("glRenderer", glRenderer)
            put("glVersion", glVersion)
            put("glslVersion", glslVersion)
            put("isSoftwareRenderer", isSoftwareRenderer)
            put("gpuTier", detectedTier)
            put("atmosScale", detectedAtmosScale)
            put("raySteps", detectedRaySteps)
            put("thermalStatus", thermalStatus)
            put("glInitMs", round3(glInitMs))
            put("eglRecoveryOk", eglRecoveryOk)
            put("warmupFrames", warmupCount)
            put("timedFrames", timedCount)
            val arr = JSONObject()
            for (sc in scenarios) {
                arr.put(sc.name, sc.toJson())
            }
            put("scenarios", arr)
        }

        val jsonText = report.toString()
        File(ctx.filesDir, RESULT_FILENAME).writeText(jsonText, Charsets.UTF_8)
        Log.i(TAG, "BENCH_JSON=$jsonText")

        val statusBundle = Bundle().apply {
            putString("dojo_benchmark_json", jsonText)
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, statusBundle)

        // Strict anti-theatrics & zero-error assertions
        for (sc in scenarios) {
            assertEquals("Scenario ${sc.name} must have 0 GL errors", 0, sc.glErrors)
            if (sc.nonBlackRatio != null) {
                assertTrue(
                    "Scenario ${sc.name} rendered blank/black frame (nonBlackRatio=${sc.nonBlackRatio})",
                    sc.nonBlackRatio >= 0.25
                )
            }
            if (sc.maxVioletChannel != null) {
                assertTrue(
                    "Scenario ${sc.name} missing violet/aurora luminance (maxVioletChannel=${sc.maxVioletChannel})",
                    sc.maxVioletChannel >= 35
                )
            }
        }
    }

    private fun runScenario(
        renderer: DojoShaderRenderer,
        name: String,
        width: Int,
        height: Int,
        settings: WallpaperSettings,
        warmupFrames: Int = WARMUP_FRAMES,
        timedFrames: Int = TIMED_FRAMES,
        inspectPixels: Boolean = false,
        beforeFrame: ((Int) -> Unit)? = null
    ): ScenarioStats {
        renderer.settings = settings
        renderer.sim.setSwipe(0.5f)
        renderer.sim.setZoom(0f)
        renderer.sim.setTiltTarget(0f, 0f)
        renderer.onResize(width, height)
        renderer.resetClock()

        for (i in 0 until warmupFrames) {
            beforeFrame?.invoke(i)
            renderer.drawFrame()
        }
        GLES30.glFinish()

        val timesMs = DoubleArray(timedFrames)
        var glErrors = 0
        for (i in 0 until timedFrames) {
            beforeFrame?.invoke(warmupFrames + i)
            val t0 = System.nanoTime()
            renderer.drawFrame()
            GLES30.glFinish()
            timesMs[i] = (System.nanoTime() - t0) / 1_000_000.0
            if (drainGlErrors() != GLES30.GL_NO_ERROR) {
                glErrors++
            }
        }

        var nonBlackRatio: Double? = null
        var maxViolet: Int? = null
        var bottomDarkCount: Int? = null
        if (inspectPixels) {
            val grid = 16
            val pixelBuf = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
            var nonBlack = 0
            var peakViolet = 0
            var bottomDark = 0
            val totalSamples = grid * grid
            for (gy in 0 until grid) {
                val py = ((gy + 0.5) / grid * height).toInt().coerceIn(0, height - 1)
                for (gx in 0 until grid) {
                    val px = ((gx + 0.5) / grid * width).toInt().coerceIn(0, width - 1)
                    pixelBuf.clear()
                    GLES30.glReadPixels(px, py, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBuf)
                    val r = pixelBuf.get(0).toInt() and 0xFF
                    val g = pixelBuf.get(1).toInt() and 0xFF
                    val b = pixelBuf.get(2).toInt() and 0xFF
                    val luma = (r * 3 + g * 6 + b) / 10
                    if (luma >= 10) nonBlack++
                    val violet = max(b, (r + b) / 2)
                    if (violet > peakViolet) peakViolet = violet
                    if (gy == 0 && luma < 45) bottomDark++
                }
            }
            nonBlackRatio = nonBlack.toDouble() / totalSamples.toDouble()
            maxViolet = peakViolet
            bottomDarkCount = bottomDark
        }

        val sorted = timesMs.sortedArray()
        val mean = timesMs.average()
        val p50 = percentile(sorted, 0.50)
        val p95 = percentile(sorted, 0.95)
        val p99 = percentile(sorted, 0.99)
        val fps = if (mean > 0.0001) 1000.0 / mean else 0.0
        val mpixPerSec = (width.toDouble() * height.toDouble() / 1_000_000.0) * fps

        return ScenarioStats(
            name = name,
            width = width,
            height = height,
            meanMs = mean,
            p50Ms = p50,
            p95Ms = p95,
            p99Ms = p99,
            minMs = sorted.first(),
            maxMs = sorted.last(),
            fps = fps,
            mpixPerSec = mpixPerSec,
            glErrors = glErrors,
            nonBlackRatio = nonBlackRatio,
            maxVioletChannel = maxViolet,
            bottomDarkCount = bottomDarkCount
        )
    }

    private data class OffscreenEgl(
        val display: EGLDisplay,
        val context: EGLContext,
        val surface: EGLSurface
    )

    private fun createOffscreenEgl(width: Int, height: Int): OffscreenEgl {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        assertTrue("eglGetDisplay failed", display != EGL14.EGL_NO_DISPLAY)
        val version = IntArray(2)
        assertTrue("eglInitialize failed", EGL14.eglInitialize(display, version, 0, version, 1))

        val config = chooseEglConfig(display, EGLExt.EGL_OPENGL_ES3_BIT_KHR)
            ?: chooseEglConfig(display, EGL14.EGL_OPENGL_ES2_BIT)
        assertNotNull("No OpenGL ES 3.0 Pbuffer EGLConfig found", config)

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val context = EGL14.eglCreateContext(display, config!!, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        assertTrue("eglCreateContext ES3 failed", context != EGL14.EGL_NO_CONTEXT)

        val pbufAttribs = intArrayOf(
            EGL14.EGL_WIDTH, width,
            EGL14.EGL_HEIGHT, height,
            EGL14.EGL_NONE
        )
        val surface = EGL14.eglCreatePbufferSurface(display, config, pbufAttribs, 0)
        assertTrue("eglCreatePbufferSurface ${width}x${height} failed", surface != EGL14.EGL_NO_SURFACE)
        assertTrue("eglMakeCurrent failed", EGL14.eglMakeCurrent(display, surface, surface, context))
        return OffscreenEgl(display, context, surface)
    }

    private fun chooseEglConfig(display: EGLDisplay, renderableBit: Int): EGLConfig? {
        val attribs = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 0,
            EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_RENDERABLE_TYPE, renderableBit,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numCfg = IntArray(1)
        return if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numCfg, 0) && numCfg[0] > 0) {
            configs[0]
        } else {
            null
        }
    }

    private fun destroyOffscreenEgl(egl: OffscreenEgl) {
        EGL14.eglMakeCurrent(egl.display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(egl.display, egl.surface)
        EGL14.eglDestroyContext(egl.display, egl.context)
        EGL14.eglTerminate(egl.display)
    }

    private fun drainGlErrors(): Int {
        var firstErr = GLES30.GL_NO_ERROR
        var err = GLES30.glGetError()
        while (err != GLES30.GL_NO_ERROR) {
            if (firstErr == GLES30.GL_NO_ERROR) firstErr = err
            err = GLES30.glGetError()
        }
        return firstErr
    }

    private fun queryNativeDisplaySize(ctx: Context): Triple<Int, Int, Int> {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val densityDpi = ctx.resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            Triple(b.width(), b.height(), densityDpi)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Triple(dm.widthPixels, dm.heightPixels, dm.densityDpi)
        }
    }

    private fun percentile(sorted: DoubleArray, q: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ceil(q * sorted.size).toInt().coerceIn(1, sorted.size) - 1
        return sorted[idx]
    }
}

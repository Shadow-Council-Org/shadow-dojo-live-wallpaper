package com.shadowcouncildojo.livewallpaper

import android.app.ActivityManager
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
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
 * Breaking-point, degradation-cliff, and crash-ceiling stress benchmark suite.
 *
 * Systematically ramps 6 orthogonal hardware stress axes to empirically identify:
 *  1. Resolution / pixel-fillrate cliff (540p -> 8K) where <60fps, <30fps, <15fps, or EGL/GL alloc fails
 *  2. Multi-pass overdraw multiplier cliff (1x -> 64x) measuring exact GPU headroom multiplier
 *  3. Sustained worst-case soak (240 frames / 60 on SW GPU) measuring thermal/GC frame-time drift
 *  4. Rapid EGL context + 4-texture destroy/recreate churn (25 cycles) measuring native/Java leak delta
 *  5. Adversarial fuzzing (300 frames of NaN/Inf/extreme resizes/dt spikes/24h wraparound)
 *  6. Memory-pressure / OOM envelope (progressive 8 MB heap slabs during live GLES3 rendering)
 */
class DojoBreakingPointStressTest {

    companion object {
        private const val TAG = "DojoBreakingPoint"
        private const val RESULT_FILENAME = "dojo_breaking_point.json"

        // Worst-case shader workload: every branch active (Satsui + max Aurora + max Smoke + Leaves + Embers + Surge + Zoom)
        private val SATSUI_MAX = WallpaperSettings(
            satsui = 1.50f,
            aurora = 1.50f,
            auroraTeal = 0.50f,
            smoke = 1.50f,
            maskScale = 1.45f,
            maskY = 0.46f,
            maskCrispness = 1.20f,
            rayReach = 2.00f,
            eyeGlow = 1.50f,
            amoled = 0.00f,
            showLeaves = true,
            showEmbers = true,
            gyroParallax = true,
            parallaxStrength = 2.00f,
            targetFps = 60
        )

        private fun round2(v: Double): Double = kotlin.math.round(v * 100.0) / 100.0
        private fun round3(v: Double): Double = kotlin.math.round(v * 1000.0) / 1000.0
    }

    private data class OffscreenEgl(
        val display: EGLDisplay,
        val config: EGLConfig,
        val context: EGLContext,
        var surface: EGLSurface
    )

    @Test
    fun testPerformanceBreakingPointAndCrashCeiling() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val (dispW, dispH) = queryNativeDisplaySize(ctx)
        val nativeW = min(dispW, dispH).coerceAtLeast(320)
        val nativeH = max(dispW, dispH).coerceAtLeast(320)

        val egl = createOffscreenEgl(nativeW, nativeH)
        val glRenderer: String
        val glVersion: String
        val maxTextureSize: Int
        val maxRenderbufferSize: Int
        val maxViewportW: Int
        val maxViewportH: Int
        val isSoftwareRenderer: Boolean

        val resolutionReport: JSONObject
        val overdrawReport: JSONObject
        val soakReport: JSONObject
        val fuzzReport: JSONObject
        val memoryReport: JSONObject

        try {
            glRenderer = GLES30.glGetString(GLES30.GL_RENDERER) ?: "unknown"
            glVersion = GLES30.glGetString(GLES30.GL_VERSION) ?: "unknown"
            isSoftwareRenderer = glRenderer.contains("SwiftShader", ignoreCase = true) ||
                glRenderer.contains("llvmpipe", ignoreCase = true) ||
                glRenderer.contains("Software", ignoreCase = true) ||
                glRenderer.contains("SWANGLE", ignoreCase = true)

            val intBuf = IntArray(2)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, intBuf, 0)
            maxTextureSize = intBuf[0]
            GLES30.glGetIntegerv(GLES30.GL_MAX_RENDERBUFFER_SIZE, intBuf, 0)
            maxRenderbufferSize = intBuf[0]
            GLES30.glGetIntegerv(GLES30.GL_MAX_VIEWPORT_DIMS, intBuf, 0)
            maxViewportW = intBuf[0]
            maxViewportH = intBuf[1]

            // 1. Resolution / Fillrate Breaking-Point Cliff (540p -> 8K)
            resolutionReport = runResolutionCliff(ctx, egl, isSoftwareRenderer, maxViewportW, maxViewportH)

            // Restore native surface for Ramps 2, 3, 5, 6
            assertTrue("Restore native pbuffer ${nativeW}x${nativeH}", resizePbuffer(egl, nativeW, nativeH))
            val renderer = DojoShaderRenderer(ctx)
            renderer.onGlCreated()
            renderer.onResize(nativeW, nativeH)
            GLES30.glFinish()
            assertEquals("Zero GL errors before overdraw ramp", GLES30.GL_NO_ERROR, drainGlErrors())

            // 2. Multi-Pass Overdraw Multiplier Cliff (1x -> 64x)
            overdrawReport = runOverdrawCliff(renderer, nativeW, nativeH, isSoftwareRenderer)

            // 3. Sustained Worst-Case Thermal / GC Drift Soak
            soakReport = runSustainedSoak(renderer, nativeW, nativeH, isSoftwareRenderer)

            // 5. Adversarial Pathological Input Fuzzing (300 frames)
            fuzzReport = runAdversarialFuzz(renderer, nativeW, nativeH)

            // 6. Memory Pressure / OOM Envelope during Live Rendering
            memoryReport = runMemoryPressureEnvelope(ctx, renderer, nativeW, nativeH)

            renderer.release()
        } finally {
            destroyOffscreenEgl(egl)
        }

        // 4. Rapid EGL Context Churn & Native/Java Leak Stress (25 full create/draw/destroy cycles)
        val churnReport = runEglContextChurn(ctx, nativeW, nativeH, cycles = if (isSoftwareRenderer) 10 else 25)

        val report = JSONObject().apply {
            put("apiLevel", Build.VERSION.SDK_INT)
            put("androidRelease", Build.VERSION.RELEASE)
            put("nativeWidth", nativeW)
            put("nativeHeight", nativeH)
            put("glRenderer", glRenderer)
            put("glVersion", glVersion)
            put("isSoftwareRenderer", isSoftwareRenderer)
            put("glLimits", JSONObject().apply {
                put("maxTextureSize", maxTextureSize)
                put("maxRenderbufferSize", maxRenderbufferSize)
                put("maxViewportW", maxViewportW)
                put("maxViewportH", maxViewportH)
            })
            put("resolutionCliff", resolutionReport)
            put("overdrawCliff", overdrawReport)
            put("sustainedSoak", soakReport)
            put("eglContextChurn", churnReport)
            put("adversarialFuzz", fuzzReport)
            put("memoryPressureEnvelope", memoryReport)
        }

        val jsonText = report.toString()
        File(ctx.filesDir, RESULT_FILENAME).writeText(jsonText, Charsets.UTF_8)
        Log.i(TAG, "BREAK_JSON=$jsonText")

        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("dojo_breaking_point_json", jsonText)
        })

        // Hard safety invariants (must NEVER crash or leak unboundedly)
        assertEquals("Adversarial fuzz must cause 0 exceptions", 0, fuzzReport.getInt("exceptions"))
        assertEquals("Adversarial fuzz must cause 0 GL errors", 0, fuzzReport.getInt("glErrors"))
        assertTrue("Post-fuzz recovery frame must be non-black", fuzzReport.getDouble("recoveryNonBlackRatio") >= 0.25)
        assertEquals("EGL context churn must have 0 failed cycles", 0, churnReport.getInt("failedCycles"))
        assertTrue("Post-OOM memory recovery render must succeed with 0 GL errors", memoryReport.getBoolean("recoveredCleanly"))
    }

    private fun runResolutionCliff(
        ctx: Context,
        egl: OffscreenEgl,
        isSw: Boolean,
        maxVpW: Int,
        maxVpH: Int
    ): JSONObject {
        val ladder = listOf(
            Pair(540, 960),     // 0.52 MP
            Pair(720, 1600),    // 1.15 MP (Budget HD+)
            Pair(1080, 2400),   // 2.59 MP (Flagship FHD+)
            Pair(1440, 3120),   // 4.49 MP (Flagship QHD+)
            Pair(2160, 3840),   // 8.29 MP (4K UHD)
            Pair(2880, 5120),   // 14.75 MP (5K)
            Pair(3840, 6826),   // 26.21 MP (6.8K)
            Pair(4096, 8192)    // 33.55 MP (8K ceiling)
        )
        val renderer = DojoShaderRenderer(ctx)
        renderer.onGlCreated()

        val stepsArr = JSONArray()
        var defTank60: String? = null
        var defTank30: String? = null
        var defTank15: String? = null
        var satTank60: String? = null
        var satTank30: String? = null
        var satTank15: String? = null
        var firstAllocFailure: String? = null

        val warmup = if (isSw) 2 else 6
        val timed = if (isSw) 6 else 18

        for ((w, h) in ladder) {
            val resLabel = "${w}x${h}"
            val mp = round2((w.toDouble() * h.toDouble()) / 1_000_000.0)
            if (w > maxVpW || h > maxVpH) {
                if (firstAllocFailure == null) firstAllocFailure = "$resLabel (exceeds GL_MAX_VIEWPORT_DIMS ${maxVpW}x${maxVpH})"
                stepsArr.put(JSONObject().apply {
                    put("res", resLabel)
                    put("mp", mp)
                    put("allocFailed", true)
                    put("reason", "exceeds_gl_max_viewport")
                })
                break
            }

            if (!resizePbuffer(egl, w, h)) {
                val eglErr = EGL14.eglGetError()
                if (firstAllocFailure == null) firstAllocFailure = "$resLabel (EGL 0x${eglErr.toString(16)})"
                stepsArr.put(JSONObject().apply {
                    put("res", resLabel)
                    put("mp", mp)
                    put("allocFailed", true)
                    put("reason", "egl_pbuffer_alloc_failed_0x${eglErr.toString(16)}")
                })
                break
            }

            renderer.onResize(w, h)
            val (defMean, defP95, defErr) = measurePreset(renderer, WallpaperSettings.DEFAULT, w, h, warmup, timed, surge = false)
            val (satMean, satP95, satErr) = measurePreset(renderer, SATSUI_MAX, w, h, warmup, timed, surge = true)
            val glErr = if (defErr != 0) defErr else satErr

            if (glErr != 0 && firstAllocFailure == null) {
                firstAllocFailure = "$resLabel (GL 0x${glErr.toString(16)})"
            }
            if (defTank60 == null && defP95 > 16.67) defTank60 = "$resLabel (${mp}MP, p95=${round2(defP95)}ms)"
            if (defTank30 == null && defP95 > 33.33) defTank30 = "$resLabel (${mp}MP, p95=${round2(defP95)}ms)"
            if (defTank15 == null && defP95 > 66.67) defTank15 = "$resLabel (${mp}MP, p95=${round2(defP95)}ms)"
            if (satTank60 == null && satP95 > 16.67) satTank60 = "$resLabel (${mp}MP, p95=${round2(satP95)}ms)"
            if (satTank30 == null && satP95 > 33.33) satTank30 = "$resLabel (${mp}MP, p95=${round2(satP95)}ms)"
            if (satTank15 == null && satP95 > 66.67) satTank15 = "$resLabel (${mp}MP, p95=${round2(satP95)}ms)"

            stepsArr.put(JSONObject().apply {
                put("res", resLabel)
                put("mp", mp)
                put("allocFailed", false)
                put("defaultMeanMs", round3(defMean))
                put("defaultP95Ms", round3(defP95))
                put("defaultFps", round2(if (defMean > 0.001) 1000.0 / defMean else 0.0))
                put("satsuiMeanMs", round3(satMean))
                put("satsuiP95Ms", round3(satP95))
                put("satsuiFps", round2(if (satMean > 0.001) 1000.0 / satMean else 0.0))
                put("glError", glErr)
            })

            // Cap software GPU ramp once frame exceeds 750ms (<1.3 fps) so test stays bounded in runtime
            if (isSw && satMean > 750.0) break
            if (glErr != 0) break
        }
        renderer.release()

        return JSONObject().apply {
            put("defaultTanksBelow60FpsAt", defTank60 ?: "never_up_to_8K")
            put("defaultTanksBelow30FpsAt", defTank30 ?: "never_up_to_8K")
            put("defaultTanksBelow15FpsAt", defTank15 ?: "never_up_to_8K")
            put("satsuiTanksBelow60FpsAt", satTank60 ?: "never_up_to_8K")
            put("satsuiTanksBelow30FpsAt", satTank30 ?: "never_up_to_8K")
            put("satsuiTanksBelow15FpsAt", satTank15 ?: "never_up_to_8K")
            put("firstAllocOrGlFailureAt", firstAllocFailure ?: "none_up_to_8K")
            put("steps", stepsArr)
        }
    }

    private fun runOverdrawCliff(
        renderer: DojoShaderRenderer,
        w: Int,
        h: Int,
        isSw: Boolean
    ): JSONObject {
        val multipliers = listOf(1, 2, 4, 8, 12, 16, 24, 32, 48, 64)
        renderer.settings = SATSUI_MAX
        renderer.onResize(w, h)
        renderer.sim.setZoom(0.4f)
        renderer.onTouchDown(w * 0.5f, h * 0.45f)

        val steps = JSONArray()
        var maxAt60 = 0
        var maxAt30 = 0
        var tank60At: Int? = null
        var tank30At: Int? = null
        val samples = if (isSw) 4 else 12

        for (m in multipliers) {
            // Warmup 1 pass
            for (k in 0 until m) renderer.drawFrame()
            GLES30.glFinish()

            val times = DoubleArray(samples)
            for (i in 0 until samples) {
                val t0 = System.nanoTime()
                for (k in 0 until m) {
                    renderer.drawFrame()
                }
                GLES30.glFinish()
                times[i] = (System.nanoTime() - t0) / 1_000_000.0
            }
            val sorted = times.sortedArray()
            val mean = times.average()
            val p95 = percentile(sorted, 0.95)
            if (p95 <= 16.67) maxAt60 = m else if (tank60At == null) tank60At = m
            if (p95 <= 33.33) maxAt30 = m else if (tank30At == null) tank30At = m

            steps.put(JSONObject().apply {
                put("passesPerFrame", m)
                put("meanMs", round3(mean))
                put("p95Ms", round3(p95))
                put("fps", round2(if (mean > 0.001) 1000.0 / mean else 0.0))
            })
            if (p95 > 120.0) break
        }

        return JSONObject().apply {
            put("maxSatsuiPassesAt60Fps", maxAt60)
            put("maxSatsuiPassesAt30Fps", maxAt30)
            put("tanksBelow60FpsAtMultiplier", tank60At ?: -1)
            put("tanksBelow30FpsAtMultiplier", tank30At ?: -1)
            put("steps", steps)
        }
    }

    private fun runSustainedSoak(
        renderer: DojoShaderRenderer,
        w: Int,
        h: Int,
        isSw: Boolean
    ): JSONObject {
        val totalFrames = if (isSw) 40 else 240
        val win = if (isSw) 10 else 50
        renderer.settings = SATSUI_MAX
        renderer.onResize(w, h)
        renderer.resetClock()

        val rt = Runtime.getRuntime()
        val javaStartKb = (rt.totalMemory() - rt.freeMemory()) / 1024L
        val nativeStartKb = Debug.getNativeHeapAllocatedSize() / 1024L

        val times = DoubleArray(totalFrames)
        var glErrors = 0
        for (i in 0 until totalFrames) {
            if (i % 20 == 0) renderer.onTouchDown(w * 0.5f, h * 0.45f)
            renderer.sim.setZoom(((i % 30) / 30f))
            renderer.sim.setTiltTarget(kotlin.math.sin(i * 0.1f), kotlin.math.cos(i * 0.1f))
            val t0 = System.nanoTime()
            renderer.drawFrame()
            GLES30.glFinish()
            times[i] = (System.nanoTime() - t0) / 1_000_000.0
            if (drainGlErrors() != GLES30.GL_NO_ERROR) glErrors++
        }

        val javaEndKb = (rt.totalMemory() - rt.freeMemory()) / 1024L
        val nativeEndKb = Debug.getNativeHeapAllocatedSize() / 1024L
        val firstWin = times.sliceArray(0 until win).sortedArray()
        val lastWin = times.sliceArray((totalFrames - win) until totalFrames).sortedArray()
        val firstP95 = percentile(firstWin, 0.95)
        val lastP95 = percentile(lastWin, 0.95)
        val drift = if (firstP95 > 0.001) lastP95 / firstP95 else 1.0

        return JSONObject().apply {
            put("frames", totalFrames)
            put("firstWindowP95Ms", round3(firstP95))
            put("lastWindowP95Ms", round3(lastP95))
            put("driftRatio", round3(drift))
            put("maxSpikeMs", round3(times.maxOrNull() ?: 0.0))
            put("glErrors", glErrors)
            put("javaHeapDeltaKb", javaEndKb - javaStartKb)
            put("nativeHeapDeltaKb", nativeEndKb - nativeStartKb)
        }
    }

    private fun runEglContextChurn(ctx: Context, w: Int, h: Int, cycles: Int): JSONObject {
        System.gc()
        val rt = Runtime.getRuntime()
        val javaStartKb = (rt.totalMemory() - rt.freeMemory()) / 1024L
        val nativeStartKb = Debug.getNativeHeapAllocatedSize() / 1024L

        var completed = 0
        var failed = 0
        var totalMs = 0.0

        for (i in 0 until cycles) {
            val t0 = System.nanoTime()
            var cycleEgl: OffscreenEgl? = null
            try {
                cycleEgl = createOffscreenEgl(w, h)
                val r = DojoShaderRenderer(ctx)
                r.onGlCreated()
                r.onResize(w, h)
                r.settings = if (i % 2 == 0) WallpaperSettings.DEFAULT else SATSUI_MAX
                r.drawFrame()
                GLES30.glFinish()
                val err = drainGlErrors()
                r.release()
                if (err == GLES30.GL_NO_ERROR) completed++ else failed++
            } catch (t: Throwable) {
                Log.e(TAG, "EGL churn cycle $i failed", t)
                failed++
            } finally {
                if (cycleEgl != null) destroyOffscreenEgl(cycleEgl)
            }
            totalMs += (System.nanoTime() - t0) / 1_000_000.0
        }

        System.gc()
        val javaEndKb = (rt.totalMemory() - rt.freeMemory()) / 1024L
        val nativeEndKb = Debug.getNativeHeapAllocatedSize() / 1024L

        return JSONObject().apply {
            put("cyclesRequested", cycles)
            put("cyclesCompleted", completed)
            put("failedCycles", failed)
            put("avgCycleMs", round2(if (cycles > 0) totalMs / cycles else 0.0))
            put("nativeHeapStartKb", nativeStartKb)
            put("nativeHeapEndKb", nativeEndKb)
            put("nativeHeapDeltaKb", nativeEndKb - nativeStartKb)
            put("javaHeapDeltaKb", javaEndKb - javaStartKb)
        }
    }

    private fun runAdversarialFuzz(renderer: DojoShaderRenderer, w: Int, h: Int): JSONObject {
        val frames = 300
        val tracker = GyroTiltTracker()
        val mapper = WallpaperOffsetMapper()
        val presets = listOf(
            WallpaperSettings.DEFAULT,
            SATSUI_MAX,
            WallpaperSettings.PRESET_AURORA_SANCTUARY,
            WallpaperSettings.PRESET_AMOLED_STEALTH
        )
        var exceptions = 0
        var glErrors = 0

        for (i in 0 until frames) {
            try {
                when (i % 7) {
                    0 -> {
                        renderer.onTouchDown(Float.NaN, Float.POSITIVE_INFINITY)
                        renderer.sim.setZoom(Float.NaN)
                        renderer.sim.setSwipe(Float.NEGATIVE_INFINITY)
                        renderer.sim.setTiltTarget(Float.POSITIVE_INFINITY, Float.NaN)
                    }
                    1 -> {
                        renderer.onResize(1, 1)
                        renderer.sim.step(999.0f, true)
                    }
                    2 -> {
                        renderer.onResize(w, h)
                        renderer.sim.step(-50.0f, false)
                    }
                    3 -> {
                        tracker.updateQuaternion(Float.NaN, 0f, 0f, 0f, Float.POSITIVE_INFINITY, i and 3)
                        tracker.updateGravity(1e20f, -1e20f, Float.NaN, 0.016f, i and 3)
                        mapper.map(Float.NaN, -1f, isPreview = false, isVisible = true)
                    }
                    4 -> {
                        renderer.settings = WallpaperSettings(
                            satsui = 999f, aurora = -50f, auroraTeal = Float.NaN,
                            smoke = 1e6f, maskScale = 0f, maskY = 99f,
                            maskCrispness = -10f, rayReach = 999f, eyeGlow = -5f, amoled = 5f,
                            parallaxStrength = 999f, targetFps = -99
                        ).clamped()
                    }
                    5 -> {
                        renderer.onTouchDown(-1e9f, 1e9f)
                        renderer.onUnlockFlare()
                        renderer.sim.fireShootingStar()
                    }
                    else -> {
                        renderer.settings = presets[i % presets.size]
                        renderer.onResize(w, h)
                    }
                }
                renderer.drawFrame()
                if (drainGlErrors() != GLES30.GL_NO_ERROR) glErrors++
            } catch (t: Throwable) {
                Log.e(TAG, "Adversarial fuzz exception at frame $i", t)
                exceptions++
            }
        }
        GLES30.glFinish()

        // Verify clean recovery render after pathological fuzzing
        renderer.settings = WallpaperSettings.DEFAULT
        renderer.onResize(w, h)
        renderer.sim.setSwipe(0.5f)
        renderer.sim.setZoom(0f)
        renderer.sim.setTiltTarget(0f, 0f)
        renderer.drawFrame()
        GLES30.glFinish()
        if (drainGlErrors() != GLES30.GL_NO_ERROR) glErrors++
        val recoveryNonBlack = sampleNonBlackRatio(w, h)

        return JSONObject().apply {
            put("frames", frames)
            put("exceptions", exceptions)
            put("glErrors", glErrors)
            put("recoveryNonBlackRatio", round3(recoveryNonBlack))
        }
    }

    private fun runMemoryPressureEnvelope(
        ctx: Context,
        renderer: DojoShaderRenderer,
        w: Int,
        h: Int
    ): JSONObject {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val totalMemMb = round2(mi.totalMem / (1024.0 * 1024.0))
        val availBeforeMb = round2(mi.availMem / (1024.0 * 1024.0))
        val memClassMb = am.memoryClass
        val largeMemClassMb = am.largeMemoryClass

        // Progressively allocate 8 MB Java slabs until OOM (capped at memoryClass * 1.5) while rendering each step
        val slabs = ArrayList<ByteArray>()
        val slabMb = 8
        val maxSlabs = ((memClassMb * 3) / (2 * slabMb)).coerceIn(4, 48)
        var hitOom = false
        var oomAtAllocatedMb = -1
        var renderErrorsUnderPressure = 0

        try {
            for (s in 1..maxSlabs) {
                slabs.add(ByteArray(slabMb * 1024 * 1024))
                renderer.settings = SATSUI_MAX
                renderer.drawFrame()
                GLES30.glFinish()
                if (drainGlErrors() != GLES30.GL_NO_ERROR) renderErrorsUnderPressure++
            }
        } catch (_: OutOfMemoryError) {
            hitOom = true
            oomAtAllocatedMb = slabs.size * slabMb
        } finally {
            slabs.clear()
            System.gc()
        }

        // Verify live shader continues rendering cleanly post-OOM recovery
        renderer.settings = WallpaperSettings.DEFAULT
        renderer.onResize(w, h)
        renderer.drawFrame()
        GLES30.glFinish()
        val postErr = drainGlErrors()
        val postNonBlack = sampleNonBlackRatio(w, h)

        return JSONObject().apply {
            put("deviceTotalRamMb", totalMemMb)
            put("availRamBeforeMb", availBeforeMb)
            put("dalvikMemoryClassMb", memClassMb)
            put("dalvikLargeMemoryClassMb", largeMemClassMb)
            put("hitOomBoundary", hitOom)
            put("maxPressureAllocatedMb", if (hitOom) oomAtAllocatedMb else maxSlabs * slabMb)
            put("renderErrorsUnderPressure", renderErrorsUnderPressure)
            put("recoveredCleanly", postErr == GLES30.GL_NO_ERROR && postNonBlack >= 0.25)
            put("postRecoveryNonBlackRatio", round3(postNonBlack))
        }
    }

    private fun measurePreset(
        renderer: DojoShaderRenderer,
        settings: WallpaperSettings,
        w: Int,
        h: Int,
        warmup: Int,
        timed: Int,
        surge: Boolean
    ): Triple<Double, Double, Int> {
        renderer.settings = settings
        renderer.sim.setSwipe(0.5f)
        renderer.sim.setZoom(if (surge) 0.45f else 0f)
        renderer.sim.setTiltTarget(0f, 0f)
        renderer.resetClock()

        for (i in 0 until warmup) {
            if (surge && i == 0) renderer.onTouchDown(w * 0.5f, h * 0.45f)
            renderer.drawFrame()
        }
        GLES30.glFinish()
        drainGlErrors()

        val times = DoubleArray(timed)
        var firstErr = GLES30.GL_NO_ERROR
        for (i in 0 until timed) {
            if (surge && i % 6 == 0) renderer.onTouchDown(w * 0.5f, h * 0.45f)
            val t0 = System.nanoTime()
            renderer.drawFrame()
            GLES30.glFinish()
            times[i] = (System.nanoTime() - t0) / 1_000_000.0
            val err = drainGlErrors()
            if (err != GLES30.GL_NO_ERROR && firstErr == GLES30.GL_NO_ERROR) firstErr = err
        }
        val sorted = times.sortedArray()
        return Triple(times.average(), percentile(sorted, 0.95), firstErr)
    }

    private fun sampleNonBlackRatio(width: Int, height: Int): Double {
        val grid = 12
        val buf = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        var nonBlack = 0
        for (gy in 0 until grid) {
            val py = ((gy + 0.5) / grid * height).toInt().coerceIn(0, height - 1)
            for (gx in 0 until grid) {
                val px = ((gx + 0.5) / grid * width).toInt().coerceIn(0, width - 1)
                buf.clear()
                GLES30.glReadPixels(px, py, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
                val r = buf.get(0).toInt() and 0xFF
                val g = buf.get(1).toInt() and 0xFF
                val b = buf.get(2).toInt() and 0xFF
                if ((r * 3 + g * 6 + b) / 10 >= 10) nonBlack++
            }
        }
        return nonBlack.toDouble() / (grid * grid).toDouble()
    }

    private fun createOffscreenEgl(width: Int, height: Int): OffscreenEgl {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        assertTrue("eglGetDisplay failed", display != EGL14.EGL_NO_DISPLAY)
        val version = IntArray(2)
        assertTrue("eglInitialize failed", EGL14.eglInitialize(display, version, 0, version, 1))

        val config = chooseEglConfig(display, EGLExt.EGL_OPENGL_ES3_BIT_KHR)
            ?: chooseEglConfig(display, EGL14.EGL_OPENGL_ES2_BIT)
        assertNotNull("No ES3 EGLConfig found", config)

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val context = EGL14.eglCreateContext(display, config!!, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        assertTrue("eglCreateContext ES3 failed", context != EGL14.EGL_NO_CONTEXT)

        val pbufAttribs = intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE)
        val surface = EGL14.eglCreatePbufferSurface(display, config, pbufAttribs, 0)
        assertTrue("eglCreatePbufferSurface failed", surface != EGL14.EGL_NO_SURFACE)
        assertTrue("eglMakeCurrent failed", EGL14.eglMakeCurrent(display, surface, surface, context))
        return OffscreenEgl(display, config, context, surface)
    }

    private fun resizePbuffer(egl: OffscreenEgl, width: Int, height: Int): Boolean {
        val attribs = intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE)
        val next = EGL14.eglCreatePbufferSurface(egl.display, egl.config, attribs, 0)
        if (next == EGL14.EGL_NO_SURFACE) return false
        if (!EGL14.eglMakeCurrent(egl.display, next, next, egl.context)) {
            EGL14.eglDestroySurface(egl.display, next)
            return false
        }
        EGL14.eglDestroySurface(egl.display, egl.surface)
        egl.surface = next
        return true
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

    private fun queryNativeDisplaySize(ctx: Context): Pair<Int, Int> {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            Pair(b.width(), b.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun percentile(sorted: DoubleArray, q: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ceil(q * sorted.size).toInt().coerceIn(1, sorted.size) - 1
        return sorted[idx]
    }
}

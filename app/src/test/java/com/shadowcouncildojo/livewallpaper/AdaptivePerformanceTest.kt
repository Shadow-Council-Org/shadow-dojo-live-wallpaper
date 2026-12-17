package com.shadowcouncildojo.livewallpaper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AdaptivePerformanceTest {

    @Test
    fun classifiesFullAndroidEs30HardwareSpectrumFromFloorToFlagship() {
        // Tier 3 — ULTRA_LOW (Absolute OpenGL ES 3.0 floor & CPU software GPUs)
        assertEquals(GpuPerformanceTier.ULTRA_LOW, GpuPerformanceTier.classify("Adreno (TM) 304"))
        assertEquals(GpuPerformanceTier.ULTRA_LOW, GpuPerformanceTier.classify("Adreno (TM) 306"))
        assertEquals(GpuPerformanceTier.ULTRA_LOW, GpuPerformanceTier.classify("PowerVR Rogue GE8100"))
        assertEquals(GpuPerformanceTier.ULTRA_LOW, GpuPerformanceTier.classify("Mali-T720"))
        assertEquals(GpuPerformanceTier.ULTRA_LOW, GpuPerformanceTier.classify("SwiftShader Device (Subzero)"))
        assertEquals(GpuPerformanceTier.ULTRA_LOW, GpuPerformanceTier.classify("ANGLE (Google, Vulkan 1.3.0 (SwiftShader Device))"))
        assertEquals(GpuPerformanceTier.ULTRA_LOW, GpuPerformanceTier.classify("llvmpipe (LLVM 15.0.7, 256 bits)"))
        assertEquals(GpuPerformanceTier.ULTRA_LOW, GpuPerformanceTier.classify("Mesa Lavapipe"))
        assertEquals(30, GpuPerformanceTier.ULTRA_LOW.autoTargetFps)

        // Tier 2 — LOW_MOBILE (Entry-level < 1.0 GTex/s mobile GPUs)
        assertEquals(GpuPerformanceTier.LOW_MOBILE, GpuPerformanceTier.classify("Mali-G31 MP2"))
        assertEquals(GpuPerformanceTier.LOW_MOBILE, GpuPerformanceTier.classify("Mali-T830"))
        assertEquals(GpuPerformanceTier.LOW_MOBILE, GpuPerformanceTier.classify("PowerVR Rogue GE8300"))
        assertEquals(GpuPerformanceTier.LOW_MOBILE, GpuPerformanceTier.classify("PowerVR Rogue GE8320"))
        assertEquals(GpuPerformanceTier.LOW_MOBILE, GpuPerformanceTier.classify("Adreno (TM) 308"))
        assertEquals(GpuPerformanceTier.LOW_MOBILE, GpuPerformanceTier.classify("Adreno (TM) 405"))
        assertEquals(30, GpuPerformanceTier.LOW_MOBILE.autoTargetFps)

        // Tier 1 — MID_MOBILE (Xiaomi Redmi Note 14 Pro 4G/5G/Pro+ & mainstream 2-core mobile GPUs)
        assertEquals(GpuPerformanceTier.MID_MOBILE, GpuPerformanceTier.classify("Mali-G57 MC2"))
        assertEquals(GpuPerformanceTier.MID_MOBILE, GpuPerformanceTier.classify("Mali-G615 MC2"))
        assertEquals(GpuPerformanceTier.MID_MOBILE, GpuPerformanceTier.classify("Adreno (TM) 710"))
        assertEquals(GpuPerformanceTier.MID_MOBILE, GpuPerformanceTier.classify("Adreno (TM) 720"))
        assertEquals(GpuPerformanceTier.MID_MOBILE, GpuPerformanceTier.classify("Mali-G68 MC4"))
        assertEquals(GpuPerformanceTier.MID_MOBILE, GpuPerformanceTier.classify("Mali-G52"))
        assertEquals(GpuPerformanceTier.MID_MOBILE, GpuPerformanceTier.classify("Adreno (TM) 505"))
        assertEquals(GpuPerformanceTier.MID_MOBILE, GpuPerformanceTier.classify("Adreno (TM) 619"))
        assertEquals(GpuPerformanceTier.MID_MOBILE, GpuPerformanceTier.classify("PowerVR B-Series BXM-8-256"))
        assertEquals(60, GpuPerformanceTier.MID_MOBILE.autoTargetFps)

        // Tier 0 — FLAGSHIP (Pixel 10/11, Snapdragon 8, Dimensity 9xxx, RTX emulator host)
        assertEquals(GpuPerformanceTier.FLAGSHIP, GpuPerformanceTier.classify("Immortalis-G720 MC12"))
        assertEquals(GpuPerformanceTier.FLAGSHIP, GpuPerformanceTier.classify("Mali-G715 MC7"))
        assertEquals(GpuPerformanceTier.FLAGSHIP, GpuPerformanceTier.classify("Adreno (TM) 750"))
        assertEquals(GpuPerformanceTier.FLAGSHIP, GpuPerformanceTier.classify("Adreno (TM) 830"))
        assertEquals(GpuPerformanceTier.FLAGSHIP, GpuPerformanceTier.classify("PowerVR DXT-48-1536"))
        assertEquals(GpuPerformanceTier.FLAGSHIP, GpuPerformanceTier.classify("Android Emulator OpenGL ES Translator (NVIDIA GeForce RTX 4080 SUPER)"))
        assertEquals(60, GpuPerformanceTier.FLAGSHIP.autoTargetFps)
    }

    @Test
    fun computeFboAndDpuSurfaceSizePreserveAspectAndEvenAlignment() {
        // Redmi Note 14 Pro 5G (1220x2712, MID_MOBILE level 1): 100% NATIVE surface, 0.375x FBO clamped <= 960
        val mid = AdaptivePerfGovernor.LEVELS[1]
        assertEquals(Pair(1220, 2712), AdaptivePerfGovernor.computeSurfaceSize(1220, 2712, mid))
        val (w5g, h5g) = AdaptivePerfGovernor.computeFboSize(1220, 2712, mid)
        assertTrue("1.5K FBO long edge clamped <= 960 (got $h5g)", h5g <= 960)
        assertTrue("Aspect ratio preserved", abs((w5g.toFloat() / h5g.toFloat()) - (1220f / 2712f)) < 0.01f)

        // PowerVR GE8320 FHD+ trap (1080x2400) on Level 3 (Potato 540p, cap=1200) -> 540x1200 even aligned
        val potato540 = AdaptivePerfGovernor.LEVELS[3]
        val (sw3, sh3) = AdaptivePerfGovernor.computeSurfaceSize(1080, 2400, potato540)
        assertEquals(540, sw3)
        assertEquals(1200, sh3)
        assertEquals(0, sw3 and 1)
        assertEquals(0, sh3 and 1)

        // Emergency Potato 420p (Level 4, cap=960) on 1080x2400 -> 432x960 even aligned
        val potato420 = AdaptivePerfGovernor.LEVELS[4]
        val (sw4, sh4) = AdaptivePerfGovernor.computeSurfaceSize(1080, 2400, potato420)
        assertEquals(432, sw4)
        assertEquals(960, sh4)
        assertEquals(0, sw4 and 1)
        assertEquals(0, sh4 and 1)

        // Adversarial 1x1 fuzz resize must never exceed 1x1
        assertEquals(Pair(1, 1), AdaptivePerfGovernor.computeFboSize(1, 1, AdaptivePerfGovernor.LEVELS[0]))
        assertEquals(Pair(1, 1), AdaptivePerfGovernor.computeSurfaceSize(1, 1, potato420))

        // 8K stress test (4096x8192) clamps FBO to maxLongEdge = 1200
        assertEquals(Pair(600, 1200), AdaptivePerfGovernor.computeFboSize(4096, 8192, AdaptivePerfGovernor.LEVELS[0]))
    }

    @Test
    fun tierAwareAutoFpsDefaultsTo30OnLowAndPotatoGpus() {
        assertEquals(60, WallpaperSettings.resolveTargetFps(WallpaperSettings.FPS_AUTO, false, false, gpuAutoFps = 60))
        assertEquals(30, WallpaperSettings.resolveTargetFps(WallpaperSettings.FPS_AUTO, false, false, gpuAutoFps = 30))
        // Explicit user 60 FPS override still respected when cool
        assertEquals(60, WallpaperSettings.resolveTargetFps(60, false, false, gpuAutoFps = 30))
        // Thermal always enforces 30 FPS
        assertEquals(30, WallpaperSettings.resolveTargetFps(60, false, true, gpuAutoFps = 60))
    }

    @Test
    fun computeMaskTransformMatchesExactMaskCenterAndBounds() {
        val out = FloatArray(4)
        DojoShaderRenderer.computeMaskTransform(
            aspect = 1080f / 2400f,
            maskScale = 1.22f,
            maskY = 0.46f,
            zoom = 0f,
            tiltX = 0.5f,
            tiltY = -0.25f,
            out = out
        )
        // At exact maskCenterUv = (0.5 - 0.5*0.018, 1.0 - 0.46 + (-0.25)*0.014), maskUv MUST equal (0.5, 0.5)
        val cx = 0.5f - 0.5f * 0.018f
        val cy = 1.0f - 0.46f + (-0.25f) * 0.014f
        val mx = cx * out[0] + out[1]
        val my = cy * out[2] + out[3]
        assertEquals(0.5f, mx, 1e-4f)
        assertEquals(0.5f, my, 1e-4f)
    }

    @Test
    fun governorStepsAcrossAll5LevelsWithHysteresisAndCeiling() {
        val gov = AdaptivePerfGovernor(GpuPerformanceTier.MID_MOBILE)
        assertEquals(1, gov.currentIndex)

        // Step down 1 -> 2 -> 3 -> 4
        for (expected in 2..4) {
            for (i in 0 until 19) {
                assertFalse(gov.recordFrame(workMs = 24f, actualIntervalMs = 33f, targetFps = 60))
            }
            assertTrue(gov.recordFrame(workMs = 24f, actualIntervalMs = 33f, targetFps = 60))
            assertEquals(expected, gov.currentIndex)
        }

        // Never drops below level 4
        for (i in 0 until 30) {
            assertFalse(gov.recordFrame(workMs = 50f, actualIntervalMs = 50f, targetFps = 60))
        }
        assertEquals(4, gov.currentIndex)

        // Cool down EMA + 180 fast frames -> steps up 4 -> 3
        var stepped = false
        for (i in 0 until 210) {
            if (gov.recordFrame(workMs = 3f, actualIntervalMs = 16.6f, targetFps = 60)) {
                stepped = true
                break
            }
        }
        assertTrue(stepped)
        assertEquals(3, gov.currentIndex)

        // Step up 3 -> 2 -> 1 cleanly (180 frames each), then never exceed tier ceiling 1
        for (expected in listOf(2, 1)) {
            for (i in 0 until 179) {
                assertFalse(gov.recordFrame(workMs = 3f, actualIntervalMs = 16.6f, targetFps = 60))
            }
            assertTrue(gov.recordFrame(workMs = 3f, actualIntervalMs = 16.6f, targetFps = 60))
            assertEquals(expected, gov.currentIndex)
        }
        for (i in 0 until 300) {
            assertFalse(gov.recordFrame(workMs = 1f, actualIntervalMs = 16.6f, targetFps = 60))
        }
        assertEquals(1, gov.currentIndex)
    }

    @Test
    fun governorIgnoresNonFiniteAndNegativeInputsSafely() {
        val gov = AdaptivePerfGovernor(GpuPerformanceTier.FLAGSHIP)
        assertFalse(gov.recordFrame(Float.NaN, 16f, 60))
        assertFalse(gov.recordFrame(Float.POSITIVE_INFINITY, 16f, 60))
        assertFalse(gov.recordFrame(-5f, 16f, 60))
        assertEquals(0, gov.currentIndex)
    }
}

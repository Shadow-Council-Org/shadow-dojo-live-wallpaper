package com.shadowcouncildojo.livewallpaper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperSettingsTest {

    @Test
    fun defaultsMatchUserApprovedValues() {
        val d = WallpaperSettings.DEFAULT
        assertEquals(0.00f, d.satsui, 1e-5f)
        assertEquals(1.05f, d.aurora, 1e-5f)
        assertEquals(0.58f, d.auroraTeal, 1e-5f)
        assertEquals(1.50f, d.smoke, 1e-5f)
        assertEquals(1.22f, d.maskScale, 1e-5f)
        assertEquals(0.46f, d.maskY, 1e-5f)
        assertEquals(0.30f, d.maskCrispness, 1e-5f)
        assertEquals(1.00f, d.rayReach, 1e-5f)
        assertEquals(1.45f, d.eyeGlow, 1e-5f)
        assertEquals(0.00f, d.amoled, 1e-5f)
        assertTrue(d.showLeaves)
        assertFalse(d.showEmbers)
        assertTrue(d.gyroParallax)
    }

    @Test
    fun clampedEnforcesExactValidShaderRanges() {
        val extremeLow = WallpaperSettings(
            satsui = -5f, aurora = -2f, auroraTeal = -1f, smoke = -3f,
            maskScale = 0.1f, maskY = 0.0f, maskCrispness = 0.0f,
            rayReach = -1f, eyeGlow = -0.5f, amoled = -1f
        ).clamped()
        assertEquals(0.00f, extremeLow.satsui, 1e-5f)
        assertEquals(0.00f, extremeLow.aurora, 1e-5f)
        assertEquals(0.00f, extremeLow.auroraTeal, 1e-5f)
        assertEquals(0.00f, extremeLow.smoke, 1e-5f)
        assertEquals(0.55f, extremeLow.maskScale, 1e-5f)
        assertEquals(0.32f, extremeLow.maskY, 1e-5f)
        assertEquals(0.20f, extremeLow.maskCrispness, 1e-5f)
        assertEquals(0.00f, extremeLow.rayReach, 1e-5f)
        assertEquals(0.00f, extremeLow.eyeGlow, 1e-5f)
        assertEquals(0.00f, extremeLow.amoled, 1e-5f)

        val extremeHigh = WallpaperSettings(
            satsui = 9f, aurora = 9f, auroraTeal = 9f, smoke = 9f,
            maskScale = 9f, maskY = 9f, maskCrispness = 9f,
            rayReach = 9f, eyeGlow = 9f, amoled = 9f
        ).clamped()
        assertEquals(1.50f, extremeHigh.satsui, 1e-5f)
        assertEquals(1.50f, extremeHigh.aurora, 1e-5f)
        assertEquals(1.00f, extremeHigh.auroraTeal, 1e-5f)
        assertEquals(1.50f, extremeHigh.smoke, 1e-5f)
        assertEquals(1.45f, extremeHigh.maskScale, 1e-5f)
        assertEquals(0.64f, extremeHigh.maskY, 1e-5f)
        assertEquals(1.50f, extremeHigh.maskCrispness, 1e-5f)
        assertEquals(2.00f, extremeHigh.rayReach, 1e-5f)
        assertEquals(1.50f, extremeHigh.eyeGlow, 1e-5f)
        assertEquals(1.00f, extremeHigh.amoled, 1e-5f)
    }

    @Test
    fun allPresetsPreserveLockScreenMaskGeometry() {
        val presets = listOf(
            WallpaperSettings.PRESET_BALANCED,
            WallpaperSettings.PRESET_SHUN_GOKU_SATSU,
            WallpaperSettings.PRESET_AURORA_SANCTUARY,
            WallpaperSettings.PRESET_AMOLED_STEALTH
        )
        for (p in presets) {
            assertEquals(p, p.clamped())
            assertEquals(1.22f, p.maskScale, 1e-5f)
            assertEquals(0.46f, p.maskY, 1e-5f)
        }
    }
}

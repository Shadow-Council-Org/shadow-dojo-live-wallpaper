package com.shadowcouncildojo.livewallpaper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DojoSimStateTest {

    @Test
    fun surgeDecaysDeterministicallyToZero() {
        val sim = DojoSimState(initialTime = 0f, nextStarIntervalProvider = { 20f })
        sim.triggerSurge(0.12f, -0.08f)
        assertEquals(1.0f, sim.surge, 1e-5f)
        assertEquals(0.12f, sim.surgeOriginX, 1e-5f)
        assertEquals(-0.08f, sim.surgeOriginY, 1e-5f)

        repeat(40) { sim.step(0.025f, gyroEnabled = false) }
        assertEquals(0.0f, sim.surge, 1e-5f)
    }

    @Test
    fun dtIsCappedToPreventPostSleepJump() {
        val sim = DojoSimState(initialTime = 1.0f, nextStarIntervalProvider = { 20f })
        sim.step(10.0f, gyroEnabled = false)
        assertEquals(1.05f, sim.simTime, 1e-5f)
    }

    @Test
    fun shootingStarFiresAndCompletesCleanly() {
        val sim = DojoSimState(initialTime = 0f, nextStarIntervalProvider = { 12f })
        assertTrue(sim.starPhase < 0f)
        sim.fireShootingStar()
        assertEquals(0.0f, sim.starPhase, 1e-5f)

        // Advance 0.55s -> halfway through 1.1s pass
        repeat(11) { sim.step(0.05f, gyroEnabled = false) }
        assertEquals(0.5f, sim.starPhase, 0.02f)

        // Advance another 0.7s -> star finishes and returns to idle (-1)
        repeat(14) { sim.step(0.05f, gyroEnabled = false) }
        assertTrue(sim.starPhase < 0f)
    }

    @Test
    fun gyroDisabledRecenterTiltSmoothlyToZero() {
        val sim = DojoSimState(initialTime = 0f)
        sim.setTiltTarget(0.9f, -0.8f)
        repeat(40) { sim.step(0.02f, gyroEnabled = true) }
        assertTrue(sim.tiltCurX > 0.7f)
        assertTrue(sim.tiltCurY < -0.6f)

        repeat(100) { sim.step(0.02f, gyroEnabled = false) }
        assertEquals(0.0f, sim.tiltCurX, 0.01f)
        assertEquals(0.0f, sim.tiltCurY, 0.01f)
    }

    @Test
    fun swipeIsClampedAndSmoothed() {
        val sim = DojoSimState(initialTime = 0f)
        sim.setSwipe(-2.0f)
        assertEquals(0.0f, sim.swipeTarget, 1e-5f)
        sim.setSwipe(4.5f)
        assertEquals(1.0f, sim.swipeTarget, 1e-5f)
        repeat(50) { sim.step(0.02f, gyroEnabled = false) }
        assertEquals(1.0f, sim.swipeCur, 0.01f)
    }

    @Test
    fun singleScreenPixelLauncherStaysCenteredDespiteNonZeroStep() {
        // Regression: Pixel Launcher sends xOffset=0.0f with xOffsetStep=0.33333334f on 1 home screen
        val mapper = WallpaperOffsetMapper()
        assertEquals(0.5f, mapper.map(0.0f, 1f / 3f, isPreview = false, isVisible = false), 1e-5f)
        assertEquals(0.5f, mapper.map(0.0f, 1f / 3f, isPreview = false, isVisible = true), 1e-5f)
        // Tiny float jitter still snaps cleanly to exact center
        assertEquals(0.5f, mapper.map(0.002f, 1f / 3f, isPreview = false, isVisible = true), 1e-5f)
    }

    @Test
    fun rtlAndConstantSingleScreenLaunchersStayCentered() {
        val rtl = WallpaperOffsetMapper()
        assertEquals(0.5f, rtl.map(1.0f, 1f / 3f, isPreview = false, isVisible = true), 1e-5f)
        assertEquals(0.5f, rtl.map(1.0f, 1f / 3f, isPreview = false, isVisible = true), 1e-5f)

        val preview = WallpaperOffsetMapper()
        assertEquals(0.5f, preview.map(0.0f, 0.25f, isPreview = true, isVisible = true), 1e-5f)
        assertEquals(0.5f, preview.map(Float.NaN, 0.25f, isPreview = false, isVisible = true), 1e-5f)
        assertEquals(0.5f, preview.map(0.0f, 0.0f, isPreview = false, isVisible = true), 1e-5f)
    }

    @Test
    fun invisibleSystemOffsetDoesNotBreakSingleScreenCentering() {
        val mapper = WallpaperOffsetMapper()
        assertEquals(0.5f, mapper.map(0.0f, 1f / 3f, isPreview = false, isVisible = false), 1e-5f)
        // Spurious lockscreen/keyguard offset while invisible must not expand tracked range
        assertEquals(0.5f, mapper.map(0.5f, 1f / 3f, isPreview = false, isVisible = false), 1e-5f)
        assertEquals(0.5f, mapper.map(0.0f, 1f / 3f, isPreview = false, isVisible = true), 1e-5f)
    }

    @Test
    fun multiScreenPixelLauncherPansMonotonicallyAndSymmetrically() {
        val mapper = WallpaperOffsetMapper()
        // 2-screen Pixel Launcher starts centered on Page 1
        val p0 = mapper.map(0.0f, 1f / 3f, isPreview = false, isVisible = true)
        assertEquals(0.5f, p0, 1e-5f)

        // First swipe right from 0.0 -> 0.3333 moves smoothly right without jumping backward
        val pMid = mapper.map(0.16f, 1f / 3f, isPreview = false, isVisible = true)
        val p2 = mapper.map(1f / 3f, 1f / 3f, isPreview = false, isVisible = true)
        assertTrue(pMid > p0 && p2 > pMid)
        assertEquals(0.5f + 1f / 6f, p2, 1e-4f)

        // Returning to Page 1 is symmetric around 0.5f
        val p1Back = mapper.map(0.0f, 1f / 3f, isPreview = false, isVisible = true)
        assertEquals(0.5f - 1f / 6f, p1Back, 1e-4f)

        // Expanding to 4 screens reaches full [0.0, 1.0] panorama
        assertEquals(1.0f, mapper.map(1.0f, 1f / 3f, isPreview = false, isVisible = true), 1e-4f)
        assertEquals(0.0f, mapper.map(0.0f, 1f / 3f, isPreview = false, isVisible = true), 1e-4f)
        assertEquals(0.5f, mapper.map(0.5f, 1f / 3f, isPreview = false, isVisible = true), 1e-4f)
    }

    @Test
    fun pageStepChangeResetsBackToCenteredSingleScreen() {
        val mapper = WallpaperOffsetMapper()
        mapper.map(0.0f, 0.25f, isPreview = false, isVisible = true)
        mapper.map(1.0f, 0.25f, isPreview = false, isVisible = true)
        assertEquals(0.0f, mapper.map(0.0f, 0.25f, isPreview = false, isVisible = true), 1e-4f)

        // User removes pages -> launcher step changes to 1/3 -> immediately re-centers
        assertEquals(0.5f, mapper.map(0.0f, 1f / 3f, isPreview = false, isVisible = true), 1e-5f)
    }
}

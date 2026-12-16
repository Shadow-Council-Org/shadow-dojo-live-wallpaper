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

    private fun quatFromAxisAngle(ax: Float, ay: Float, az: Float, angleRad: Float): FloatArray {
        val len = kotlin.math.sqrt(ax * ax + ay * ay + az * az)
        val half = angleRad * 0.5f
        val s = kotlin.math.sin(half) / len
        return floatArrayOf(kotlin.math.cos(half), ax * s, ay * s, az * s)
    }

    private fun quatMul(a: FloatArray, b: FloatArray): FloatArray = floatArrayOf(
        a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3],
        a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2],
        a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1],
        a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0]
    )

    @Test
    fun gyroTiltIsGimbalLockFreeAtUpright90DegPosture() {
        // Regression: Euler getOrientation() suffered gimbal lock when holding phone upright at 90 deg pitch
        val tracker = GyroTiltTracker()
        val upright90 = quatFromAxisAngle(1f, 0f, 0f, (Math.PI / 2.0).toFloat())
        val (x0, y0) = tracker.updateQuaternion(upright90[0], upright90[1], upright90[2], upright90[3], 0f)
        assertEquals(0.0f, x0, 1e-5f)
        assertEquals(0.0f, y0, 1e-5f)

        // Gentle 8-degree turn around device local +Y while held completely upright
        val yaw8 = quatFromAxisAngle(0f, 1f, 0f, Math.toRadians(8.0).toFloat())
        val turned = quatMul(upright90, yaw8)
        val (x1, y1) = tracker.updateQuaternion(turned[0], turned[1], turned[2], turned[3], 0.02f)
        assertTrue("Expected noticeable smooth horizontal tilt (>0.45) at 8 deg, got $x1", x1 > 0.45f && x1 < 0.85f)
        assertEquals(0.0f, y1, 0.02f)

        // Gentle 8-degree pitch around device local +X while held upright
        val pitch8 = quatFromAxisAngle(1f, 0f, 0f, Math.toRadians(8.0).toFloat())
        val pitched = quatMul(upright90, pitch8)
        tracker.reset()
        tracker.updateQuaternion(upright90[0], upright90[1], upright90[2], upright90[3], 0f)
        val (x2, y2) = tracker.updateQuaternion(pitched[0], pitched[1], pitched[2], pitched[3], 0.02f)
        assertEquals(0.0f, x2, 0.02f)
        assertTrue("Expected noticeable smooth vertical tilt (>0.45) at 8 deg, got $y2", y2 > 0.45f && y2 < 0.85f)
    }

    @Test
    fun gyroTiltHandlesAntipodalQuaternionSignWithoutJump() {
        val tracker = GyroTiltTracker()
        val base = quatFromAxisAngle(1f, 0f, 0f, Math.toRadians(65.0).toFloat())
        tracker.updateQuaternion(base[0], base[1], base[2], base[3], 0f)
        // Negated quaternion (-q) represents identical 3D orientation and must yield (0, 0)
        val (x, y) = tracker.updateQuaternion(-base[0], -base[1], -base[2], -base[3], 0.02f)
        assertEquals(0.0f, x, 1e-4f)
        assertEquals(0.0f, y, 1e-4f)
    }

    @Test
    fun gyroTiltSmoothlyRecentersWhenHoldingNewPosture() {
        val tracker = GyroTiltTracker(recenterTauSec = 4.0f)
        val base = quatFromAxisAngle(1f, 0f, 0f, Math.toRadians(60.0).toFloat())
        val tilted = quatMul(base, quatFromAxisAngle(0f, 1f, 0f, Math.toRadians(12.0).toFloat()))
        tracker.updateQuaternion(base[0], base[1], base[2], base[3], 0f)

        val (initialX, _) = tracker.updateQuaternion(tilted[0], tilted[1], tilted[2], tilted[3], 0.02f)
        assertTrue(initialX > 0.65f)

        // Hold tilted steady for 12 seconds at 50Hz -> gently re-centers toward neutral
        var lastX = initialX
        repeat(600) {
            lastX = tracker.updateQuaternion(tilted[0], tilted[1], tilted[2], tilted[3], 0.02f).first
        }
        assertTrue("Expected steady posture to recenter (<0.12), got $lastX", kotlin.math.abs(lastX) < 0.12f)
    }

    @Test
    fun gravityFallbackComputesBoundedTiltAndRecenters() {
        val tracker = GyroTiltTracker(recenterTauSec = 4.0f)
        val (x0, y0) = tracker.updateGravity(0f, 8.5f, 4.9f, 0f)
        assertEquals(0.0f, x0, 1e-5f)
        assertEquals(0.0f, y0, 1e-5f)

        val (x1, _) = tracker.updateGravity(2.0f, 8.2f, 4.9f, 0.02f)
        assertTrue("Expected positive tilt on gravity shift, got $x1", x1 > 0.35f && x1 < 1.0f)
    }
}

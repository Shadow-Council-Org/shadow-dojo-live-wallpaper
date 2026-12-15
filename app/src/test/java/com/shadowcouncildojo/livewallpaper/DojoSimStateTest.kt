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
}

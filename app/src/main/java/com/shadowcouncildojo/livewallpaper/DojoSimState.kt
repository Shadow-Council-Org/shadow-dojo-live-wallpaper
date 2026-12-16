package com.shadowcouncildojo.livewallpaper

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Maps raw Android WallpaperService launcher offsets onto a centered [0, 1] viewport pan.
 *
 * AOSP Launcher3 / Pixel Launcher enforces MIN_PARALLAX_PAGE_SPAN = 4, sending
 * xOffset=0.0f and xOffsetStep=0.33333334f even when only a single home screen exists.
 * Tracking the observed live offset span guarantees a single-screen launcher always
 * renders the exact center (0.5f) while multi-screen setups glide smoothly without jumps
 * and stay symmetrically centered around 0.5f.
 */
class WallpaperOffsetMapper {
    private var initialized = false
    private var minObservedX = 0f
    private var maxObservedX = 0f
    private var lastStep = Float.NaN

    fun reset() {
        initialized = false
        minObservedX = 0f
        maxObservedX = 0f
        lastStep = Float.NaN
    }

    fun map(
        xOffset: Float,
        xOffsetStep: Float,
        isPreview: Boolean,
        isVisible: Boolean
    ): Float {
        if (isPreview || !xOffset.isFinite() || !xOffsetStep.isFinite() || xOffsetStep <= 0f) {
            return 0.5f
        }
        val x = xOffset.coerceIn(0f, 1f)
        if (!initialized || abs(xOffsetStep - lastStep) > 0.001f) {
            initialized = true
            minObservedX = x
            maxObservedX = x
            lastStep = xOffsetStep
            return 0.5f
        }
        if (isVisible) {
            if (x < minObservedX) minObservedX = x
            if (x > maxObservedX) maxObservedX = x
        }
        val span = maxObservedX - minObservedX
        if (span < 0.005f) {
            return 0.5f
        }
        val mid = (minObservedX + maxObservedX) * 0.5f
        return (0.5f + (x - mid)).coerceIn(0f, 1f)
    }
}

/**
 * Pure deterministic animation state stepper (JVM unit-testable, zero Android framework deps).
 */
class DojoSimState(
    initialTime: Float = 2.2f,
    private val nextStarIntervalProvider: () -> Float = { 14.0f }
) {
    var simTime: Float = initialTime
        private set
    var swipeTarget: Float = 0.50f
    var swipeCur: Float = 0.50f
        private set
    var tiltTargetX: Float = 0f
    var tiltTargetY: Float = 0f
    var tiltCurX: Float = 0f
        private set
    var tiltCurY: Float = 0f
        private set
    var surge: Float = 0f
        private set
    var surgeOriginX: Float = 0f
        private set
    var surgeOriginY: Float = 0f
        private set
    var starPhase: Float = -1f
        private set
    private var nextStarAt: Float = initialTime + 4.5f

    fun setSwipe(offset: Float) {
        swipeTarget = offset.coerceIn(0f, 1f)
    }

    fun setTiltTarget(nx: Float, ny: Float) {
        tiltTargetX = nx.coerceIn(-1f, 1f)
        tiltTargetY = ny.coerceIn(-1f, 1f)
    }

    fun triggerSurge(aspectX: Float, aspectY: Float) {
        surge = 1.0f
        surgeOriginX = aspectX
        surgeOriginY = aspectY
    }

    fun fireShootingStar() {
        starPhase = 0.0f
    }

    fun step(rawDtSec: Float, gyroEnabled: Boolean) {
        val dt = min(max(rawDtSec, 0f), 0.05f)
        simTime += dt

        // Wrap time cleanly at 24h to preserve float32 shader precision over multi-day uptime
        if (simTime > 86400f) {
            simTime -= 86400f
            nextStarAt = simTime + 6.0f
        }

        // Smooth swipe interpolation (frame-rate independent exponential smoothing)
        val swipeAlpha = 1f - kotlin.math.exp(-dt * 12f)
        swipeCur += (swipeTarget - swipeCur) * swipeAlpha

        val tx = if (gyroEnabled) tiltTargetX else 0f
        val ty = if (gyroEnabled) tiltTargetY else 0f
        val tiltAlpha = 1f - kotlin.math.exp(-dt * 5.5f)
        tiltCurX += (tx - tiltCurX) * tiltAlpha
        tiltCurY += (ty - tiltCurY) * tiltAlpha

        if (surge > 0f) {
            surge = max(0f, surge - dt * 1.15f)
        }

        if (starPhase >= 0f) {
            starPhase += dt / 1.1f
            if (starPhase > 1.0f) {
                starPhase = -1.0f
                nextStarAt = simTime + max(4.0f, nextStarIntervalProvider())
            }
        } else if (simTime >= nextStarAt) {
            starPhase = 0.0f
        }
    }
}

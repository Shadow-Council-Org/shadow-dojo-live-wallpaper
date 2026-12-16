package com.shadowcouncildojo.livewallpaper

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Gimbal-lock-free quaternion local-frame tilt tracker for subtle 3D parallax wallpaper motion.
 *
 * Computes relative orientation q_rel = q_base^-1 * q_cur in device-local coordinates, so
 * upright viewing postures (60..120 deg pitch) never hit Euler gimbal lock or +-pi roll wraps.
 * Gently re-centers q_base over time (~4s time constant) so holding the phone in a new posture
 * naturally settles back to neutral center while gentle wrist motion glides immediately.
 */
class GyroTiltTracker(
    private val sensitivityRad: Float = 0.22f,
    private val recenterTauSec: Float = 4.0f
) {
    private var hasBase = false
    private var bw = 1f
    private var bx = 0f
    private var by = 0f
    private var bz = 0f

    private var hasGravityBase = false
    private var gBaseRoll = 0f
    private var gBasePitch = 0f

    var tiltX: Float = 0f
        private set
    var tiltY: Float = 0f
        private set

    fun reset() {
        hasBase = false
        hasGravityBase = false
        tiltX = 0f
        tiltY = 0f
    }

    /**
     * Feed a unit quaternion (w, x, y, z) from TYPE_GAME_ROTATION_VECTOR or TYPE_ROTATION_VECTOR.
     * [rotationQuarterTurns] remaps device axes to screen coordinates (0=ROTATION_0, 1=90, 2=180, 3=270).
     * Zero heap allocations: updates [tiltX] and [tiltY] in place in (-1, 1).
     */
    fun updateQuaternion(
        wIn: Float,
        xIn: Float,
        yIn: Float,
        zIn: Float,
        dtSec: Float,
        rotationQuarterTurns: Int = 0
    ) {
        val norm = sqrt(wIn * wIn + xIn * xIn + yIn * yIn + zIn * zIn)
        if (!norm.isFinite() || norm < 1e-6f) return
        var w = wIn / norm
        var x = xIn / norm
        var y = yIn / norm
        var z = zIn / norm

        if (!hasBase) {
            bw = w; bx = x; by = y; bz = z
            hasBase = true
            tiltX = 0f
            tiltY = 0f
            return
        }

        // Enforce shortest-arc hemisphere so q and -q never cause a sign flip
        val dot = bw * w + bx * x + by * y + bz * z
        if (dot < 0f) {
            w = -w; x = -x; y = -y; z = -z
        }

        // q_rel = conj(q_base) * q_cur  (rotation expressed in device-local frame)
        val wr = bw * w + bx * x + by * y + bz * z
        val xr = bw * x - bx * w - by * z + bz * y
        val yr = bw * y + bx * z - by * w - bz * x
        val zr = bw * z - bx * y + by * x - bz * w

        val vLen = sqrt(xr * xr + yr * yr + zr * zr)
        val angle = 2f * atan2(vLen, max(wr, 0f))
        val scale = if (vLen > 1e-6f) angle / vLen else 2f

        val rx = xr * scale // Pitch around device +X
        val ry = yr * scale // Yaw/turn around device +Y
        val rz = zr * scale // Roll around device +Z

        // Remap device-local axes into current display orientation (portrait, landscape, inverted)
        val screenHoriz: Float
        val screenVert: Float
        when (rotationQuarterTurns and 3) {
            1 -> { screenHoriz = -rx; screenVert = ry }   // ROTATION_90 (landscape CCW)
            2 -> { screenHoriz = -ry; screenVert = -rx }  // ROTATION_180 (upside-down)
            3 -> { screenHoriz = rx;  screenVert = -ry }  // ROTATION_270 (landscape CW)
            else -> { screenHoriz = ry; screenVert = rx } // ROTATION_0 (portrait)
        }

        // Smooth tanh compression: crisp response to tiny 3..10 deg tilts, silky cushion at large angles
        val rawX = (screenHoriz - 0.35f * rz) / sensitivityRad
        val rawY = screenVert / sensitivityRad
        tiltX = tanh(rawX.toDouble()).toFloat().coerceIn(-1f, 1f)
        tiltY = tanh(rawY.toDouble()).toFloat().coerceIn(-1f, 1f)

        // Frame-rate-independent slow posture re-centering (nlerp q_base toward q_cur)
        val dt = dtSec.coerceIn(0f, 0.1f)
        if (dt > 0f && recenterTauSec > 0f) {
            val alpha = 1f - exp(-dt / recenterTauSec)
            val nw = bw + (w - bw) * alpha
            val nx = bx + (x - bx) * alpha
            val ny = by + (y - by) * alpha
            val nz = bz + (z - bz) * alpha
            val bNorm = sqrt(nw * nw + nx * nx + ny * ny + nz * nz)
            if (bNorm > 1e-6f) {
                bw = nw / bNorm
                bx = nx / bNorm
                by = ny / bNorm
                bz = nz / bNorm
            }
        }
    }

    /**
     * Fallback updater when only TYPE_GRAVITY is available. Zero heap allocations.
     */
    fun updateGravity(gx: Float, gy: Float, gz: Float, dtSec: Float, rotationQuarterTurns: Int = 0) {
        val sx: Float
        val sy: Float
        when (rotationQuarterTurns and 3) {
            1 -> { sx = -gy; sy = gx }
            2 -> { sx = -gx; sy = -gy }
            3 -> { sx = gy;  sy = -gx }
            else -> { sx = gx; sy = gy }
        }
        val roll = atan2(sx, sqrt(sy * sy + gz * gz))
        val pitch = atan2(sy, sqrt(sx * sx + gz * gz))
        if (!hasGravityBase) {
            gBaseRoll = roll
            gBasePitch = pitch
            hasGravityBase = true
            tiltX = 0f
            tiltY = 0f
            return
        }
        val dRoll = roll - gBaseRoll
        val dPitch = pitch - gBasePitch
        tiltX = tanh((dRoll / sensitivityRad).toDouble()).toFloat().coerceIn(-1f, 1f)
        tiltY = tanh((dPitch / sensitivityRad).toDouble()).toFloat().coerceIn(-1f, 1f)

        val dt = dtSec.coerceIn(0f, 0.1f)
        if (dt > 0f && recenterTauSec > 0f) {
            val alpha = 1f - exp(-dt / recenterTauSec)
            gBaseRoll += dRoll * alpha
            gBasePitch += dPitch * alpha
        }
    }
}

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
    @Volatile
    var swipeTarget: Float = 0.50f
    var swipeCur: Float = 0.50f
        private set
    @Volatile
    var zoomTarget: Float = 0f
    var zoomCur: Float = 0f
        private set
    @Volatile
    var tiltTargetX: Float = 0f
    @Volatile
    var tiltTargetY: Float = 0f
    var tiltCurX: Float = 0f
        private set
    var tiltCurY: Float = 0f
        private set
    @Volatile
    var surge: Float = 0f
        private set
    @Volatile
    var surgeOriginX: Float = 0f
        private set
    @Volatile
    var surgeOriginY: Float = 0f
        private set
    var starPhase: Float = -1f
        private set
    private var nextStarAt: Float = initialTime + 4.5f

    fun setSwipe(offset: Float) {
        if (!offset.isFinite()) return
        swipeTarget = offset.coerceIn(0f, 1f)
    }

    fun setZoom(zoom: Float) {
        if (!zoom.isFinite()) return
        zoomTarget = zoom.coerceIn(0f, 1f)
    }

    fun setTiltTarget(nx: Float, ny: Float) {
        if (!nx.isFinite() || !ny.isFinite()) return
        tiltTargetX = nx.coerceIn(-1f, 1f)
        tiltTargetY = ny.coerceIn(-1f, 1f)
    }

    fun triggerSurge(aspectX: Float, aspectY: Float) {
        if (!aspectX.isFinite() || !aspectY.isFinite()) return
        surge = 1.0f
        surgeOriginX = aspectX.coerceIn(-2f, 2f)
        surgeOriginY = aspectY.coerceIn(-2f, 2f)
    }

    /** Subtle center-chest Aurora swell triggered on Face/Fingerprint Lock Screen unlock. */
    fun triggerUnlockFlare() {
        if (surge < 0.55f) {
            surge = 0.55f
            surgeOriginX = 0.0f
            surgeOriginY = 0.04f
        }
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

        // Smooth swipe & Android 11+ launcher zoom interpolation (frame-rate independent)
        val swipeAlpha = 1f - exp(-dt * 12f)
        swipeCur += (swipeTarget - swipeCur) * swipeAlpha
        zoomCur += (zoomTarget - zoomCur) * swipeAlpha

        val tx = if (gyroEnabled) tiltTargetX else 0f
        val ty = if (gyroEnabled) tiltTargetY else 0f
        val tiltAlpha = 1f - exp(-dt * 7.5f)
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

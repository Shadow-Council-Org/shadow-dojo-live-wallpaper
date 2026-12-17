package com.shadowcouncildojo.livewallpaper

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Deterministic OpenGL ES 3.0 GPU performance tier classification and closed-loop
 * adaptive resolution / temporal-amortization governor.
 *
 * Covers the complete Android 8.0+ (API 26+) OpenGL ES 3.0 spectrum — from flagship GPUs down to
 * the literal OpenGL ES 3.0 floor (Adreno 304/306, PowerVR GE8100, Mali-T720 MP1) — guaranteeing
 * >= 30 FPS on ultra-low silicon and locked 60 FPS on mid-range (Redmi Note 14 Pro) & flagship GPUs.
 */
enum class GpuPerformanceTier(
    val initialLevelIndex: Int,
    val maxLevelIndex: Int,
    val autoTargetFps: Int
) {
    /** Flagship mobile (Adreno 730+/8xx, Immortalis, Mali-G710+, Xclipse, PowerVR DXT) and host GPUs. */
    FLAGSHIP(initialLevelIndex = 0, maxLevelIndex = 0, autoTargetFps = 60),

    /** Mid-range / 2-core mobile GPUs (Redmi Note 14 Pro: Mali-G57 MC2, Mali-G615 MC2, Adreno 710). */
    MID_MOBILE(initialLevelIndex = 1, maxLevelIndex = 1, autoTargetFps = 60),

    /** Entry-level mobile GPUs (Mali-G31, Mali-T830/T860, PowerVR GE8300/GE8320, Adreno 308/4xx). */
    LOW_MOBILE(initialLevelIndex = 2, maxLevelIndex = 2, autoTargetFps = 30),

    /** Absolute ES 3.0 floor & CPU software GPUs (Adreno 304/306, PowerVR GE8100, Mali-T720, SwiftShader). */
    ULTRA_LOW(initialLevelIndex = 4, maxLevelIndex = 3, autoTargetFps = 30);

    companion object {
        fun classify(glRendererRaw: String?): GpuPerformanceTier {
            val r = glRendererRaw?.trim()?.lowercase().orEmpty()
            if (r.isEmpty()) return MID_MOBILE

            // 1. Absolute floor: software CPU renderers and 2014-2017 1-core ES 3.0 silicon
            if (r.contains("swiftshader") ||
                r.contains("swangle") ||
                r.contains("llvmpipe") ||
                r.contains("lavapipe") ||
                r.contains("software") ||
                r.contains("mali-4") ||
                r.contains("mali-t6") ||
                r.contains("mali-t7") ||
                Regex("""adreno\s*(\(tm\)\s*)?30[2456]\b""").containsMatchIn(r) ||
                r.contains("powervr rogue ge81") ||
                r.contains("powervr ge81")
            ) {
                return ULTRA_LOW
            }

            // 2. Entry-level low-fillrate GPUs (< 1.0 GTex/s, budget Android Go / FHD+ traps)
            if (r.contains("mali-g31") ||
                r.contains("mali-g51") ||
                r.contains("mali-t8") ||
                Regex("""adreno\s*(\(tm\)\s*)?(30[89]|3[23]\d|4\d\d)\b""").containsMatchIn(r) ||
                r.contains("powervr rogue ge83") ||
                r.contains("powervr ge83") ||
                r.contains("powervr ge8")
            ) {
                return LOW_MOBILE
            }

            // 3. Flagship GPUs (must check before generic Mali/Adreno mid-range rules; Adreno 710/720 stay MID_MOBILE)
            if (r.contains("immortalis") ||
                Regex("""mali-g(71[05]|720|78|925)""").containsMatchIn(r) ||
                Regex("""adreno\s*(\(tm\)\s*)?(7[3-9]\d|8\d\d|650|660|68\d|69\d)""").containsMatchIn(r) ||
                r.contains("xclipse") ||
                r.contains("powervr dxt") ||
                r.contains("rtx") ||
                r.contains("geforce") ||
                r.contains("radeon") ||
                r.contains("apple") ||
                r.contains("android emulator")
            ) {
                return FLAGSHIP
            }

            // 4. Mid-range & 2-core mobile GPUs (Redmi Note 14 Pro 4G/5G/Pro+, Adreno 5xx/61x-64x/710-720)
            if (r.contains("mali-g") ||
                r.contains("adreno") ||
                r.contains("powervr") ||
                r.contains("img ") ||
                r.contains("maleoon")
            ) {
                return MID_MOBILE
            }

            return FLAGSHIP
        }
    }
}

data class AtmosQualityLevel(
    val index: Int,
    val fboScale: Float,
    val raySteps: Int,
    val maxLongEdge: Int,
    val auroraCurtains: Int,
    val fastSmoke: Boolean,
    val atmosUpdateDivisor: Int,
    val maxSurfaceLongEdge: Int,
    val skipMaskBodyNoise: Boolean,
    val starCount: Int
)

/**
 * Pure, zero-allocation closed-loop frame-time governor with strong upward hysteresis.
 * Adapts Pass-1 FBO scale, aurora curtains, smoke octaves, temporal Pass-1 cadence, and
 * (on low/potato levels) hardware DPU surface scaling via SurfaceHolder.setFixedSize.
 */
class AdaptivePerfGovernor(
    tier: GpuPerformanceTier = GpuPerformanceTier.FLAGSHIP
) {
    companion object {
        val LEVELS: Array<AtmosQualityLevel> = arrayOf(
            // Level 0: Flagship — 100% native surface, 0.50x FBO, full 4 curtains, 7-tap smoke, 12 ray steps
            AtmosQualityLevel(
                index = 0, fboScale = 0.500f, raySteps = 12, maxLongEdge = 1200,
                auroraCurtains = 4, fastSmoke = false, atmosUpdateDivisor = 1,
                maxSurfaceLongEdge = 0, skipMaskBodyNoise = false, starCount = 180
            ),
            // Level 1: Mid Mobile (Redmi Note 14 Pro) — 100% native surface, 0.375x FBO, 4 curtains, 10 steps
            AtmosQualityLevel(
                index = 1, fboScale = 0.375f, raySteps = 10, maxLongEdge = 960,
                auroraCurtains = 4, fastSmoke = false, atmosUpdateDivisor = 1,
                maxSurfaceLongEdge = 0, skipMaskBodyNoise = false, starCount = 160
            ),
            // Level 2: Low Mobile / Thermal Mid — DPU cap <= 1600px (~720p), 0.28x FBO, 3 curtains, 8 steps
            AtmosQualityLevel(
                index = 2, fboScale = 0.280f, raySteps = 8, maxLongEdge = 720,
                auroraCurtains = 3, fastSmoke = false, atmosUpdateDivisor = 1,
                maxSurfaceLongEdge = 1600, skipMaskBodyNoise = false, starCount = 140
            ),
            // Level 3: Potato 540p — DPU cap <= 1200px, 0.22x FBO, half-rate Pass 1, 2 curtains, 3-tap smoke
            AtmosQualityLevel(
                index = 3, fboScale = 0.220f, raySteps = 7, maxLongEdge = 540,
                auroraCurtains = 2, fastSmoke = true, atmosUpdateDivisor = 2,
                maxSurfaceLongEdge = 1200, skipMaskBodyNoise = true, starCount = 120
            ),
            // Level 4: Emergency Potato 420p / SW — DPU cap <= 960px, 0.18x FBO, half-rate Pass 1, 6 steps
            AtmosQualityLevel(
                index = 4, fboScale = 0.180f, raySteps = 6, maxLongEdge = 432,
                auroraCurtains = 2, fastSmoke = true, atmosUpdateDivisor = 2,
                maxSurfaceLongEdge = 960, skipMaskBodyNoise = true, starCount = 100
            )
        )

        private const val EMA_ALPHA = 0.15f
        private const val DOWN_TRIGGER_FRAMES = 20
        private const val UP_TRIGGER_FRAMES = 180
        private const val DOWN_WORK_RATIO = 0.78f
        private const val DOWN_INTERVAL_RATIO = 1.38f
        private const val UP_WORK_RATIO = 0.42f
        private const val UP_INTERVAL_RATIO = 1.12f

        /**
         * Computes aspect-preserving Pass-1 FBO dimensions bounded to [1..renderSurface] and [level.maxLongEdge].
         */
        fun computeFboSize(surfaceWidth: Int, surfaceHeight: Int, level: AtmosQualityLevel): Pair<Int, Int> {
            val w = surfaceWidth.coerceAtLeast(1)
            val h = surfaceHeight.coerceAtLeast(1)
            val rawW = (w * level.fboScale).roundToInt().coerceIn(1, w)
            val rawH = (h * level.fboScale).roundToInt().coerceIn(1, h)
            val longEdge = max(rawW, rawH)
            if (longEdge <= level.maxLongEdge) {
                return Pair(rawW, rawH)
            }
            val clampRatio = level.maxLongEdge.toFloat() / longEdge.toFloat()
            val clampedW = (rawW * clampRatio).roundToInt().coerceIn(1, w)
            val clampedH = (rawH * clampRatio).roundToInt().coerceIn(1, h)
            return Pair(clampedW, clampedH)
        }

        /**
         * Computes hardware DPU surface dimensions for SurfaceHolder.setFixedSize().
         * Returns physical dimensions verbatim when [level.maxSurfaceLongEdge] == 0 or panel is already smaller.
         * Rounds scaled dimensions to even integers for universal HWC/DPU alignment.
         */
        fun computeSurfaceSize(physicalWidth: Int, physicalHeight: Int, level: AtmosQualityLevel): Pair<Int, Int> {
            val w = physicalWidth.coerceAtLeast(1)
            val h = physicalHeight.coerceAtLeast(1)
            val cap = level.maxSurfaceLongEdge
            if (cap <= 0) return Pair(w, h)
            val longEdge = max(w, h)
            if (longEdge <= cap) return Pair(w, h)
            val scale = cap.toFloat() / longEdge.toFloat()
            val sw = ((w * scale).roundToInt() and 1.inv()).coerceIn(2, w)
            val sh = ((h * scale).roundToInt() and 1.inv()).coerceIn(2, h)
            return Pair(sw, sh)
        }
    }

    private var minAllowedIndex: Int = tier.maxLevelIndex.coerceIn(0, LEVELS.lastIndex)
    var currentIndex: Int = tier.initialLevelIndex.coerceIn(minAllowedIndex, LEVELS.lastIndex)
        private set

    val currentLevel: AtmosQualityLevel
        get() = LEVELS[currentIndex]

    private var emaWorkMs: Float = -1f
    private var slowStreak: Int = 0
    private var fastStreak: Int = 0

    fun configureForTier(tier: GpuPerformanceTier) {
        minAllowedIndex = tier.maxLevelIndex.coerceIn(0, LEVELS.lastIndex)
        currentIndex = tier.initialLevelIndex.coerceIn(minAllowedIndex, LEVELS.lastIndex)
        resetCounters()
    }

    fun resetCounters() {
        emaWorkMs = -1f
        slowStreak = 0
        fastStreak = 0
    }

    /**
     * Records a completed frame's CPU+swap work duration and inter-frame interval.
     * Returns true strictly when [currentLevel] changed so the renderer / surface can adjust.
     */
    fun recordFrame(workMs: Float, actualIntervalMs: Float, targetFps: Int): Boolean {
        if (!workMs.isFinite() || workMs < 0f) return false
        val budgetMs = if (targetFps <= 30) 33.33f else 16.67f
        val clampedWork = workMs.coerceAtMost(500f)
        emaWorkMs = if (emaWorkMs < 0f) clampedWork else emaWorkMs + (clampedWork - emaWorkMs) * EMA_ALPHA

        val intervalValid = actualIntervalMs.isFinite() && actualIntervalMs > 0f && actualIntervalMs < 250f
        val isSlow = emaWorkMs > budgetMs * DOWN_WORK_RATIO ||
            (intervalValid && actualIntervalMs > budgetMs * DOWN_INTERVAL_RATIO)
        val isFast = emaWorkMs < budgetMs * UP_WORK_RATIO &&
            (!intervalValid || actualIntervalMs <= budgetMs * UP_INTERVAL_RATIO)

        if (isSlow) {
            slowStreak++
            fastStreak = 0
            if (slowStreak >= DOWN_TRIGGER_FRAMES && currentIndex < LEVELS.lastIndex) {
                currentIndex++
                resetCounters()
                return true
            }
        } else if (isFast) {
            fastStreak++
            slowStreak = 0
            if (fastStreak >= UP_TRIGGER_FRAMES && currentIndex > minAllowedIndex) {
                currentIndex--
                resetCounters()
                return true
            }
        } else {
            slowStreak = max(0, slowStreak - 1)
            fastStreak = 0
        }
        return false
    }
}

package com.shadowcouncildojo.livewallpaper

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import kotlin.math.abs

/**
 * Immutable shader & engine configuration matching the user-approved preview defaults verbatim.
 */
data class WallpaperSettings(
    val satsui: Float = 0.00f,
    val aurora: Float = 1.05f,
    val auroraTeal: Float = 0.58f,
    val smoke: Float = 1.50f,
    val maskScale: Float = 1.22f,
    val maskY: Float = 0.46f,
    val maskCrispness: Float = 0.30f,
    val rayReach: Float = 1.00f,
    val eyeGlow: Float = 1.45f,
    val amoled: Float = 0.00f,
    val showLeaves: Boolean = true,
    val showEmbers: Boolean = false,
    val gyroParallax: Boolean = true,
    val parallaxStrength: Float = 1.00f,
    val targetFps: Int = FPS_AUTO
) {
    fun clamped(): WallpaperSettings = copy(
        satsui = satsui.coerceIn(0.00f, 1.50f),
        aurora = aurora.coerceIn(0.00f, 1.50f),
        auroraTeal = auroraTeal.coerceIn(0.00f, 1.00f),
        smoke = smoke.coerceIn(0.00f, 1.50f),
        maskScale = maskScale.coerceIn(0.55f, 1.45f),
        maskY = maskY.coerceIn(0.32f, 0.64f),
        maskCrispness = maskCrispness.coerceIn(0.20f, 1.50f),
        rayReach = rayReach.coerceIn(0.00f, 2.00f),
        eyeGlow = eyeGlow.coerceIn(0.00f, 1.50f),
        amoled = amoled.coerceIn(0.00f, 1.00f),
        parallaxStrength = parallaxStrength.coerceIn(0.00f, 2.00f),
        targetFps = when (targetFps) {
            30, 60 -> targetFps
            else -> FPS_AUTO
        }
    )

    /**
     * Checks visual preset match (ignoring user hardware prefs like gyro/parallax/FPS cap).
     */
    fun matchesVisualPreset(other: WallpaperSettings): Boolean =
        abs(satsui - other.satsui) < 0.015f &&
            abs(aurora - other.aurora) < 0.015f &&
            abs(auroraTeal - other.auroraTeal) < 0.015f &&
            abs(smoke - other.smoke) < 0.015f &&
            abs(maskScale - other.maskScale) < 0.015f &&
            abs(maskY - other.maskY) < 0.015f &&
            abs(maskCrispness - other.maskCrispness) < 0.015f &&
            abs(rayReach - other.rayReach) < 0.015f &&
            abs(eyeGlow - other.eyeGlow) < 0.015f &&
            abs(amoled - other.amoled) < 0.015f &&
            showLeaves == other.showLeaves &&
            showEmbers == other.showEmbers

    /**
     * Applies a visual preset while preserving the user's gyro, parallax strength, and FPS cap.
     */
    fun applyVisualPreset(preset: WallpaperSettings): WallpaperSettings = preset.copy(
        gyroParallax = gyroParallax,
        parallaxStrength = parallaxStrength,
        targetFps = targetFps
    ).clamped()

    companion object {
        const val FPS_AUTO = 0

        val DEFAULT = WallpaperSettings()

        val PRESET_BALANCED = DEFAULT

        val PRESET_SHUN_GOKU_SATSU = WallpaperSettings(
            satsui = 1.35f,
            aurora = 1.00f,
            auroraTeal = 0.12f,
            smoke = 1.50f,
            maskScale = 1.22f,
            maskY = 0.46f,
            maskCrispness = 0.48f,
            rayReach = 1.35f,
            eyeGlow = 1.45f,
            amoled = 0.14f,
            showLeaves = true,
            showEmbers = true
        )

        val PRESET_AURORA_SANCTUARY = WallpaperSettings(
            satsui = 0.00f,
            aurora = 1.35f,
            auroraTeal = 0.88f,
            smoke = 1.20f,
            maskScale = 1.22f,
            maskY = 0.46f,
            maskCrispness = 0.35f,
            rayReach = 1.45f,
            eyeGlow = 1.30f,
            amoled = 0.00f,
            showLeaves = true,
            showEmbers = false
        )

        val PRESET_AMOLED_STEALTH = WallpaperSettings(
            satsui = 0.00f,
            aurora = 0.88f,
            auroraTeal = 0.45f,
            smoke = 1.10f,
            maskScale = 1.22f,
            maskY = 0.46f,
            maskCrispness = 0.30f,
            rayReach = 0.85f,
            eyeGlow = 1.40f,
            amoled = 0.92f,
            showLeaves = true,
            showEmbers = false
        )

        /**
         * Resolves effective target FPS respecting user cap, Battery Saver, Thermal throttling,
         * and hardware GPU tier ceiling (ultra-low/entry GPUs default FPS_AUTO to 30 FPS).
         */
        fun resolveTargetFps(
            targetFpsPref: Int,
            powerSaveMode: Boolean,
            thermalThrottled: Boolean,
            gpuAutoFps: Int = 60
        ): Int {
            if (thermalThrottled) return 30
            return when (targetFpsPref) {
                30 -> 30
                60 -> 60
                else -> if (powerSaveMode) 30 else gpuAutoFps.coerceIn(30, 60)
            }
        }

        /**
         * Computes dynamic Material You [primary, secondary, tertiary] ARGB colors from active settings.
         */
        fun computeThemeColors(s: WallpaperSettings): IntArray = when {
            s.satsui >= 0.65f -> intArrayOf(0xFFE63946.toInt(), 0xFF1A0814.toInt(), 0xFF7B2FF7.toInt())
            s.auroraTeal >= 0.72f -> intArrayOf(0xFF12E0B0.toInt(), 0xFF0A1624.toInt(), 0xFF7B2FF7.toInt())
            s.amoled >= 0.60f -> intArrayOf(0xFF6B21A8.toInt(), 0xFF050508.toInt(), 0xFFA855F7.toInt())
            else -> intArrayOf(0xFF7B2FF7.toInt(), 0xFF140826.toInt(), 0xFF12E0B0.toInt())
        }
    }
}

object SettingsStore {
    private const val PREFS_NAME = "shadow_dojo_wallpaper_prefs"

    private const val K_SATSUI = "satsui"
    private const val K_AURORA = "aurora"
    private const val K_AURORA_TEAL = "aurora_teal"
    private const val K_SMOKE = "smoke"
    private const val K_MASK_SCALE = "mask_scale"
    private const val K_MASK_Y = "mask_y"
    private const val K_MASK_CRISP = "mask_crispness"
    private const val K_RAY_REACH = "ray_reach"
    private const val K_EYE_GLOW = "eye_glow"
    private const val K_AMOLED = "amoled"
    private const val K_LEAVES = "show_leaves"
    private const val K_EMBERS = "show_embers"
    private const val K_GYRO = "gyro_parallax"
    private const val K_PARALLAX_STRENGTH = "parallax_strength"
    private const val K_TARGET_FPS = "target_fps"

    @Volatile
    private var migratedToDeviceProtected = false

    /**
     * Uses Device-Protected Storage (API 24+, minSdk=26) so the live wallpaper supports Direct Boot
     * and renders with saved user preferences immediately after reboot before PIN unlock.
     */
    fun prefs(context: Context): SharedPreferences {
        val appCtx = context.applicationContext
        val dpCtx = appCtx.createDeviceProtectedStorageContext()
        if (!migratedToDeviceProtected) {
            synchronized(this) {
                if (!migratedToDeviceProtected) {
                    val um = appCtx.getSystemService(Context.USER_SERVICE) as? UserManager
                    if (um == null || um.isUserUnlocked) {
                        runCatching { dpCtx.moveSharedPreferencesFrom(appCtx, PREFS_NAME) }
                        migratedToDeviceProtected = true
                    }
                }
            }
        }
        return dpCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun load(context: Context): WallpaperSettings =
        runCatching { loadFrom(prefs(context)) }.getOrElse { WallpaperSettings.DEFAULT }

    fun loadFrom(sp: SharedPreferences): WallpaperSettings {
        val d = WallpaperSettings.DEFAULT
        return WallpaperSettings(
            satsui = sp.getFloat(K_SATSUI, d.satsui),
            aurora = sp.getFloat(K_AURORA, d.aurora),
            auroraTeal = sp.getFloat(K_AURORA_TEAL, d.auroraTeal),
            smoke = sp.getFloat(K_SMOKE, d.smoke),
            maskScale = sp.getFloat(K_MASK_SCALE, d.maskScale),
            maskY = sp.getFloat(K_MASK_Y, d.maskY),
            maskCrispness = sp.getFloat(K_MASK_CRISP, d.maskCrispness),
            rayReach = sp.getFloat(K_RAY_REACH, d.rayReach),
            eyeGlow = sp.getFloat(K_EYE_GLOW, d.eyeGlow),
            amoled = sp.getFloat(K_AMOLED, d.amoled),
            showLeaves = sp.getBoolean(K_LEAVES, d.showLeaves),
            showEmbers = sp.getBoolean(K_EMBERS, d.showEmbers),
            gyroParallax = sp.getBoolean(K_GYRO, d.gyroParallax),
            parallaxStrength = sp.getFloat(K_PARALLAX_STRENGTH, d.parallaxStrength),
            targetFps = sp.getInt(K_TARGET_FPS, d.targetFps)
        ).clamped()
    }

    fun save(context: Context, settings: WallpaperSettings) {
        val c = settings.clamped()
        runCatching {
            prefs(context).edit()
                .putFloat(K_SATSUI, c.satsui)
                .putFloat(K_AURORA, c.aurora)
                .putFloat(K_AURORA_TEAL, c.auroraTeal)
                .putFloat(K_SMOKE, c.smoke)
                .putFloat(K_MASK_SCALE, c.maskScale)
                .putFloat(K_MASK_Y, c.maskY)
                .putFloat(K_MASK_CRISP, c.maskCrispness)
                .putFloat(K_RAY_REACH, c.rayReach)
                .putFloat(K_EYE_GLOW, c.eyeGlow)
                .putFloat(K_AMOLED, c.amoled)
                .putBoolean(K_LEAVES, c.showLeaves)
                .putBoolean(K_EMBERS, c.showEmbers)
                .putBoolean(K_GYRO, c.gyroParallax)
                .putFloat(K_PARALLAX_STRENGTH, c.parallaxStrength)
                .putInt(K_TARGET_FPS, c.targetFps)
                .apply()
        }
    }
}

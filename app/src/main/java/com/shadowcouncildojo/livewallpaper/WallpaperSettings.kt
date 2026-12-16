package com.shadowcouncildojo.livewallpaper

import android.content.Context
import android.content.SharedPreferences

/**
 * Immutable shader configuration matching the user-approved preview defaults verbatim.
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
    val gyroParallax: Boolean = true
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
        amoled = amoled.coerceIn(0.00f, 1.00f)
    )

    companion object {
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

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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
            gyroParallax = sp.getBoolean(K_GYRO, d.gyroParallax)
        ).clamped()
    }

    fun save(context: Context, settings: WallpaperSettings) {
        val c = settings.clamped()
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
            .apply()
    }
}

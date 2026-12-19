package com.shadowcouncildojo.livewallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Pure deterministic lifecycle state reducer for [DojoWallpaperService.DojoEngine].
 *
 * Prevents MIUI / HyperOS / OEM Keyguard lock-screen blackouts caused by:
 *   1. `android.wallpaper.goingtosleep` pausing rendering without a matching
 *      `onVisibilityChanged(false)` or `android.wallpaper.wakingup` on lock-screen wake.
 *   2. Out-of-order `onVisibilityChanged(true)` arriving while `visible` was already `true`.
 */
class WallpaperLifecycleReducer {
    var surfaceReady: Boolean = false
        private set
    var visible: Boolean = false
        private set
    var sleeping: Boolean = false
        private set

    val shouldRenderContinuously: Boolean
        get() = surfaceReady && visible && !sleeping

    fun shouldListenToGyro(gyroEnabled: Boolean): Boolean =
        gyroEnabled && visible && !sleeping

    fun onSurfaceCreated() {
        surfaceReady = true
    }

    fun onSurfaceDestroyed() {
        surfaceReady = false
    }

    fun onVisibilityChanged(isVisible: Boolean) {
        visible = isVisible
        if (isVisible) {
            // Receiving visible=true on lock-screen wake always supersedes any stale sleep command.
            sleeping = false
        }
    }

    fun onCommandGoingToSleep() {
        sleeping = true
    }

    fun onCommandWakingUp() {
        sleeping = false
    }

    fun onCommandKeyguardGoingAway() {
        sleeping = false
    }
}

/**
 * Zero-permission OEM wallpaper compatibility helper for Xiaomi / POCO / Redmi (MIUI & HyperOS)
 * and standard Android lock-screen diagnostics.
 *
 * Uses strictly public Android SDK fields (zero reflection, zero hidden APIs, zero permissions).
 */
object OemLockScreenSupport {

    private val XIAOMI_TOKENS = arrayOf("xiaomi", "poco", "redmi", "blackshark", "miui", "hyperos")

    /**
     * Pure deterministic check (JVM unit-testable) for Xiaomi / POCO / Redmi MIUI & HyperOS devices
     * where `com.android.thememanager` / `com.miui.miwallpaper` gates third-party lock-screen live wallpapers.
     */
    fun isXiaomiFamily(
        manufacturer: String?,
        brand: String?,
        display: String? = null,
        fingerprint: String? = null
    ): Boolean {
        val fields = arrayOf(manufacturer, brand, display, fingerprint)
        for (raw in fields) {
            if (raw.isNullOrBlank()) continue
            val lower = raw.lowercase()
            for (token in XIAOMI_TOKENS) {
                if (lower.contains(token)) return true
            }
        }
        return false
    }

    fun isXiaomiFamilyDevice(): Boolean = isXiaomiFamily(
        manufacturer = Build.MANUFACTURER,
        brand = Build.BRAND,
        display = Build.DISPLAY,
        fingerprint = Build.FINGERPRINT
    )

    /**
     * Pure deterministic check for whether an independent static lock-screen wallpaper (`FLAG_LOCK`)
     * is currently overriding our active home-screen live wallpaper.
     */
    fun isStaticLockOverrideActive(
        isOwnServiceActiveOnHome: Boolean,
        isOwnServiceActiveOnLock: Boolean?,
        lockWallpaperId: Int
    ): Boolean {
        if (isOwnServiceActiveOnLock == true) return false
        return isOwnServiceActiveOnHome && lockWallpaperId >= 0
    }

    /**
     * Zero-permission runtime diagnostic: returns true when `DojoWallpaperService` is active on
     * the Home Screen (`FLAG_SYSTEM`) while Android reports a separate static Lock Screen bitmap
     * (`getWallpaperId(FLAG_LOCK) >= 0`).
     */
    fun isLockScreenBlockedByStatic(context: Context): Boolean = runCatching {
        val wm = WallpaperManager.getInstance(context)
        val pkg = context.packageName
        val homeInfo = wm.wallpaperInfo
        val ownHome = homeInfo != null && homeInfo.packageName == pkg
        val ownLock: Boolean? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val lockInfo = runCatching { wm.getWallpaperInfo(WallpaperManager.FLAG_LOCK) }.getOrNull()
            if (lockInfo != null) lockInfo.packageName == pkg else null
        } else {
            null
        }
        val lockId = wm.getWallpaperId(WallpaperManager.FLAG_LOCK)
        isStaticLockOverrideActive(ownHome, ownLock, lockId)
    }.getOrDefault(false)

    fun buildChangeLiveWallpaperIntent(context: Context): Intent =
        Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(context, DojoWallpaperService::class.java)
            )
        }

    fun buildLiveWallpaperChooserIntent(): Intent =
        Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)

    fun buildSystemWallpaperChooserIntent(chooserTitle: String): Intent =
        Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), chooserTitle)

    fun buildAppDetailsIntent(packageName: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
}

package com.shadowcouncildojo.livewallpaper

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperLifecycleAndOemTest {

    @Test
    fun lifecycleReducerRecoversFromMiuiGoingToSleepWithoutVisibilityFalse() {
        val r = WallpaperLifecycleReducer()
        assertFalse(r.shouldRenderContinuously)

        r.onSurfaceCreated()
        assertFalse("Surface created before visible=true must not spin continuously", r.shouldRenderContinuously)

        r.onVisibilityChanged(true)
        assertTrue(r.shouldRenderContinuously)
        assertTrue(r.shouldListenToGyro(gyroEnabled = true))
        assertFalse(r.shouldListenToGyro(gyroEnabled = false))

        // MIUI lock-screen quirk: CMD_GOING_TO_SLEEP arrives while visible stays true
        r.onCommandGoingToSleep()
        assertFalse("Screen-off sleep command must halt continuous rendering (0-tick burn)", r.shouldRenderContinuously)
        assertFalse("Screen-off sleep command must stop gyro sensor", r.shouldListenToGyro(gyroEnabled = true))

        // Wake without CMD_WAKING_UP: duplicate onVisibilityChanged(true) MUST clear sleeping and resume
        r.onVisibilityChanged(true)
        assertTrue("Duplicate onVisibilityChanged(true) after sleep must resume lock-screen rendering", r.shouldRenderContinuously)
        assertTrue(r.shouldListenToGyro(gyroEnabled = true))
    }

    @Test
    fun lifecycleReducerHandlesWakingUpKeyguardAndSurfaceTeardown() {
        val r = WallpaperLifecycleReducer()
        r.onSurfaceCreated()
        r.onVisibilityChanged(true)
        r.onCommandGoingToSleep()
        assertFalse(r.shouldRenderContinuously)

        r.onCommandWakingUp()
        assertTrue(r.shouldRenderContinuously)

        r.onCommandGoingToSleep()
        r.onCommandKeyguardGoingAway()
        assertTrue(r.shouldRenderContinuously)

        r.onSurfaceDestroyed()
        assertFalse("Destroyed surface must never render continuously", r.shouldRenderContinuously)

        r.onSurfaceCreated()
        assertTrue("Recreated surface while visible must resume", r.shouldRenderContinuously)

        r.onVisibilityChanged(false)
        assertFalse(r.shouldRenderContinuously)
        assertFalse(r.shouldListenToGyro(gyroEnabled = true))
    }

    @Test
    fun xiaomiPocoRedmiMiuiHyperOsDetectionIsAccurateAndSafe() {
        // Poco X3 Pro (vayu) Global MIUI 14
        assertTrue(
            OemLockScreenSupport.isXiaomiFamily(
                manufacturer = "Xiaomi",
                brand = "POCO",
                display = "TKQ1.221013.002",
                fingerprint = "POCO/vayu_global/vayu:13/TKQ1.221013.002/V14.0.3.0.TJUMIXM:user/release-keys"
            )
        )
        // Redmi Note 14 Pro HyperOS
        assertTrue(
            OemLockScreenSupport.isXiaomiFamily(
                manufacturer = "Xiaomi",
                brand = "Redmi",
                display = "OS2.0.4.0.VOFMIXM",
                fingerprint = "Redmi/obsidian/obsidian:15/AP3A.240905.015.A2:user/release-keys"
            )
        )
        // Black Shark & generic HyperOS ROM
        assertTrue(OemLockScreenSupport.isXiaomiFamily("blackshark", "blackshark"))
        assertTrue(OemLockScreenSupport.isXiaomiFamily("Custom", "Custom", display = "HyperOS 2.0"))
        assertTrue(OemLockScreenSupport.isXiaomiFamily("Custom", "Custom", fingerprint = "brand/miui_rom/dev"))

        // Non-Xiaomi OEMs must NOT trigger Xiaomi/POCO banner
        assertFalse(
            OemLockScreenSupport.isXiaomiFamily(
                manufacturer = "Google",
                brand = "google",
                display = "BP2A.250605.031",
                fingerprint = "google/komodo/komodo:16/BP2A:user/release-keys"
            )
        )
        assertFalse(OemLockScreenSupport.isXiaomiFamily("samsung", "samsung", "UP1A.231005.007"))
        assertFalse(OemLockScreenSupport.isXiaomiFamily(null, null, null, null))
        assertFalse(OemLockScreenSupport.isXiaomiFamily("", "   "))
    }

    @Test
    fun staticLockScreenOverrideDetectionDistinguishesBlockedVsSharedLive() {
        // Active on home, independent static lock screen bitmap (id >= 0) -> blocked!
        assertTrue(
            OemLockScreenSupport.isStaticLockOverrideActive(
                isOwnServiceActiveOnHome = true,
                isOwnServiceActiveOnLock = null,
                lockWallpaperId = 7
            )
        )
        // Active on home, lock screen sharing system live wallpaper (id == -1) -> not blocked
        assertFalse(
            OemLockScreenSupport.isStaticLockOverrideActive(
                isOwnServiceActiveOnHome = true,
                isOwnServiceActiveOnLock = null,
                lockWallpaperId = -1
            )
        )
        // API 34+ explicitly confirms our service is active on lock screen -> not blocked even if id >= 0
        assertFalse(
            OemLockScreenSupport.isStaticLockOverrideActive(
                isOwnServiceActiveOnHome = true,
                isOwnServiceActiveOnLock = true,
                lockWallpaperId = 12
            )
        )
        // User has not applied our live wallpaper to home yet -> not blocked
        assertFalse(
            OemLockScreenSupport.isStaticLockOverrideActive(
                isOwnServiceActiveOnHome = false,
                isOwnServiceActiveOnLock = null,
                lockWallpaperId = 7
            )
        )
    }
}

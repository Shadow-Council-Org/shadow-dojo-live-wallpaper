package com.shadowcouncildojo.livewallpaper

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.SeekBar
import android.widget.Switch
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Interactive end-to-end UI, accessibility, spatial non-overlap, tapjacking, and configuration
 * recreation test suite for MainActivity.
 */
class DojoMainActivityUiTest {

    private fun collectViews(root: View, out: MutableList<View>) {
        out.add(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                collectViews(root.getChildAt(i), out)
            }
        }
    }

    private fun findButtonByText(views: List<View>, text: String): Button =
        views.filterIsInstance<Button>().firstOrNull { it.text?.toString() == text }
            ?: error("Button with text '$text' not found")

    private fun findViewByTag(views: List<View>, tag: String): View =
        views.firstOrNull { it.tag == tag }
            ?: error("View with tag '$tag' not found")

    @Test
    fun testAllPresetsFpsSlidersTogglesLockGuideAndResetPersist() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        SettingsStore.save(ctx, WallpaperSettings.DEFAULT)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { act ->
                val root = act.window.decorView.findViewById<View>(android.R.id.content)
                val views = mutableListOf<View>()
                collectViews(root, views)

                // 1. Toggle Lock Guide overlay GONE -> VISIBLE -> GONE
                val lockBtn = findViewByTag(views, "lock_guide_button") as Button
                val lockOverlay = findViewByTag(views, "lock_guide_overlay")
                assertEquals(View.GONE, lockOverlay.visibility)
                lockBtn.performClick()
                assertEquals(View.VISIBLE, lockOverlay.visibility)
                lockBtn.performClick()
                assertEquals(View.GONE, lockOverlay.visibility)

                // 2. Click all 4 presets and verify persistence
                findButtonByText(views, act.getString(R.string.preset_satsui)).performClick()
                assertTrue(SettingsStore.load(ctx).matchesVisualPreset(WallpaperSettings.PRESET_SHUN_GOKU_SATSU))

                findButtonByText(views, act.getString(R.string.preset_aurora)).performClick()
                assertTrue(SettingsStore.load(ctx).matchesVisualPreset(WallpaperSettings.PRESET_AURORA_SANCTUARY))

                findButtonByText(views, act.getString(R.string.preset_amoled)).performClick()
                assertTrue(SettingsStore.load(ctx).matchesVisualPreset(WallpaperSettings.PRESET_AMOLED_STEALTH))

                findButtonByText(views, act.getString(R.string.preset_dojo_default)).performClick()
                assertTrue(SettingsStore.load(ctx).matchesVisualPreset(WallpaperSettings.PRESET_BALANCED))

                // 3. Click FPS cap pills: 30 FPS -> 60 FPS -> Auto
                findButtonByText(views, act.getString(R.string.fps_30)).performClick()
                assertEquals(30, SettingsStore.load(ctx).targetFps)
                findButtonByText(views, act.getString(R.string.fps_60)).performClick()
                assertEquals(60, SettingsStore.load(ctx).targetFps)
                findButtonByText(views, act.getString(R.string.fps_auto)).performClick()
                assertEquals(WallpaperSettings.FPS_AUTO, SettingsStore.load(ctx).targetFps)

                // 4. Toggle all 3 Switches and verify persistence
                val switches = views.filterIsInstance<Switch>()
                assertEquals("Expected 3 toggles (leaves, embers, gyro)", 3, switches.size)
                val before = SettingsStore.load(ctx)
                switches.forEach { it.isChecked = !it.isChecked }
                val after = SettingsStore.load(ctx)
                assertEquals(!before.showLeaves, after.showLeaves)
                assertEquals(!before.showEmbers, after.showEmbers)
                assertEquals(!before.gyroParallax, after.gyroParallax)

                // 5. Verify SeekBars exist and respond cleanly (10 sliders total)
                val sliders = views.filterIsInstance<SeekBar>()
                assertEquals("Expected 10 sliders (9 GLSL + parallax strength)", 10, sliders.size)
                sliders.last().progress = 160 // 80% of [0..2.0] = 1.60
                // Programmatic progress fires onProgressChanged with fromUser=false; Reset restores exact default
                val resetBtn = findViewByTag(views, "reset_button") as Button
                resetBtn.performClick()
                assertEquals(WallpaperSettings.DEFAULT, SettingsStore.load(ctx))

                // 6. Verify POCO / Xiaomi / OEM Lock Screen Fix dialog opens cleanly with all actions
                val helpBtn = findViewByTag(views, "lock_screen_help_button") as Button
                val dialog = act.showLockScreenFixDialog()
                assertTrue("Lock screen fix dialog must be showing", dialog.isShowing)
                assertNotNull(dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE))
                assertNotNull(dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL))
                assertNotNull(dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE))
                dialog.dismiss()
                assertFalse("Lock screen fix dialog must dismiss cleanly", dialog.isShowing)
                assertTrue(helpBtn.contentDescription.toString().isNotBlank())
            }
        }
    }

    @Test
    fun testZeroOverlapSpatialLayoutAccessibilityAndTapjacking() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { act ->
                val root = act.window.decorView.findViewById<View>(android.R.id.content)
                val views = mutableListOf<View>()
                collectViews(root, views)

                // CWE-1021 tapjacking runtime proof
                val rootScroll = findViewByTag(views, "root_scroll")
                assertTrue("root_scroll must enforce filterTouchesWhenObscured", rootScroll.filterTouchesWhenObscured)

                // Spatial alignment proof: Lock Guide pill must NEVER overlap the preview card (even on 720p)
                val preview = findViewByTag(views, "preview_frame")
                val lockBtn = findViewByTag(views, "lock_guide_button")
                val pLoc = IntArray(2)
                val bLoc = IntArray(2)
                preview.getLocationOnScreen(pLoc)
                lockBtn.getLocationOnScreen(bLoc)
                val previewRect = Rect(pLoc[0], pLoc[1], pLoc[0] + preview.width, pLoc[1] + preview.height)
                val lockRect = Rect(bLoc[0], bLoc[1], bLoc[0] + lockBtn.width, bLoc[1] + lockBtn.height)
                assertTrue("Preview must have non-zero size", previewRect.width() > 0 && previewRect.height() > 0)
                assertTrue("Lock Guide button must have non-zero size", lockRect.width() > 0 && lockRect.height() > 0)
                assertFalse(
                    "Lock Guide button ($lockRect) must not overlap preview frame ($previewRect)",
                    Rect.intersects(previewRect, lockRect)
                )

                // Accessibility audit across every interactive control (WCAG 2.1 AAA >= 44dp touch targets)
                val density = act.resources.displayMetrics.density
                val minTargetPx = (43.5f * density).toInt()
                for (btn in views.filterIsInstance<Button>()) {
                    val label = btn.text?.toString().orEmpty().ifBlank { btn.contentDescription?.toString().orEmpty() }
                    assertTrue("Button missing accessible label", label.isNotBlank())
                    assertTrue("Button '$label' height ${btn.height}px < ${minTargetPx}px", btn.height >= minTargetPx)
                }
                for (sw in views.filterIsInstance<Switch>()) {
                    assertNotNull("Switch missing contentDescription", sw.contentDescription)
                    assertTrue("Switch contentDescription blank", sw.contentDescription.toString().isNotBlank())
                }
                for (sb in views.filterIsInstance<SeekBar>()) {
                    assertNotNull("SeekBar missing contentDescription", sb.contentDescription)
                    assertTrue("SeekBar contentDescription blank", sb.contentDescription.toString().isNotBlank())
                }
            }
        }
    }

    @Test
    fun testActivityRecreationPreservesSettingsWithoutCrash() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val custom = WallpaperSettings.PRESET_SHUN_GOKU_SATSU.copy(
            parallaxStrength = 1.55f,
            targetFps = 30
        )
        SettingsStore.save(ctx, custom)

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.recreate()
                scenario.onActivity { act ->
                    val loaded = SettingsStore.load(ctx)
                    assertEquals(30, loaded.targetFps)
                    assertEquals(1.55f, loaded.parallaxStrength, 1e-4f)
                    assertTrue(loaded.matchesVisualPreset(WallpaperSettings.PRESET_SHUN_GOKU_SATSU))
                    assertNotNull(act.window.decorView)
                }
            }
        } finally {
            SettingsStore.save(ctx, WallpaperSettings.DEFAULT)
        }
    }
}

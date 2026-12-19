package com.shadowcouncildojo.livewallpaper

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

/**
 * Zero-dependency native Android Settings Studio + live OpenGL ES 3.0 preview.
 * Pure Android SDK Views (0 Compose/AndroidX/Coroutines runtime dependencies) with Lock Screen
 * alignment overlay, active preset highlights, tactile haptics, Parallax Strength & FPS Cap controls.
 */
class MainActivity : Activity(), SensorEventListener {

    private companion object {
        const val COL_BG = 0xFF0A0A0F.toInt()
        const val COL_CARD = 0xFF14141F.toInt()
        const val COL_BORDER = 0xFF27273A.toInt()
        const val COL_BORDER_ACCENT = 0xFF3B2466.toInt()
        const val COL_PRIMARY = 0xFF7B2FF7.toInt()
        const val COL_PRIMARY_SOFT = 0xFF24143E.toInt()
        const val COL_ACCENT = 0xFFA855F7.toInt()
        const val COL_TEXT = 0xFFF4F4F5.toInt()
        const val COL_MUTED = 0xFFA1A1AA.toInt()
        const val COL_CHIP_TEXT = 0xFFE9D5FF.toInt()
        const val COL_CHIP_BORDER = 0xFF3A2D5C.toInt()
        const val COL_RIPPLE = 0x33A855F7
    }

    private lateinit var renderer: DojoShaderRenderer
    private lateinit var glView: GLSurfaceView
    private lateinit var sensorManager: SensorManager
    private lateinit var lockGuideOverlay: View
    private lateinit var lockGuideButton: Button
    private lateinit var lockFixSlot: FrameLayout
    private var activeLockFixDialog: AlertDialog? = null
    private val tiltTracker = GyroTiltTracker()
    private val quatBuf = FloatArray(4)
    private var lastSensorNs = 0L
    private var sensorActive = false
    private var activityResumed = false
    private var suppressBindings = false
    private var showLockGuide = false
    private var previewLastRenderNs = 0L
    private var previewPacingActive = false

    private val previewFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!previewPacingActive) return
            val minIntervalNs = if (cfg.targetFps == 30) 29_000_000L else 14_000_000L
            if (previewLastRenderNs == 0L || (frameTimeNanos - previewLastRenderNs) >= minIntervalNs) {
                previewLastRenderNs = frameTimeNanos
                glView.requestRender()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private var cfg: WallpaperSettings = WallpaperSettings.DEFAULT
    private val syncBinders = ArrayList<(WallpaperSettings) -> Unit>(20)

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()
    private fun dpF(v: Float): Float = v * resources.displayMetrics.density

    private fun currentRotation(): Int = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation
                ?: Surface.ROTATION_0
        }
    }.getOrDefault(Surface.ROTATION_0)

    private fun tickHaptic(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun confirmHaptic(v: View) {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        v.performHapticFeedback(code)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        renderer = DojoShaderRenderer(applicationContext)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        cfg = SettingsStore.load(this)
        renderer.settings = cfg

        setContentView(buildRootView())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
        syncUiFromConfig()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        cfg = SettingsStore.load(this)
        renderer.settings = cfg
        syncUiFromConfig()
        refreshLockScreenFixBanner()
        glView.onResume()
        startPreviewPacing()
        updateGyroSensorState()
    }

    override fun onPause() {
        activityResumed = false
        stopPreviewPacing()
        stopGyroSensor()
        glView.onPause()
        super.onPause()
    }

    private fun startPreviewPacing() {
        if (previewPacingActive) return
        previewPacingActive = true
        previewLastRenderNs = 0L
        Choreographer.getInstance().postFrameCallback(previewFrameCallback)
    }

    private fun stopPreviewPacing() {
        if (!previewPacingActive) return
        previewPacingActive = false
        Choreographer.getInstance().removeFrameCallback(previewFrameCallback)
    }

    override fun onDestroy() {
        activeLockFixDialog?.dismiss()
        activeLockFixDialog = null
        stopGyroSensor()
        super.onDestroy()
    }

    private fun updateConfig(next: WallpaperSettings, syncControls: Boolean = false) {
        val clamped = next.clamped()
        val prevGyro = cfg.gyroParallax
        cfg = clamped
        renderer.settings = clamped
        SettingsStore.save(this, clamped)
        if (syncControls) syncUiFromConfig() else syncSelectionStatesOnly()
        if (prevGyro != clamped.gyroParallax) updateGyroSensorState()
    }

    private val selectionBinders = ArrayList<(WallpaperSettings) -> Unit>(8)

    private fun syncSelectionStatesOnly() {
        for (i in 0 until selectionBinders.size) {
            selectionBinders[i](cfg)
        }
    }

    private fun syncUiFromConfig() {
        suppressBindings = true
        for (i in 0 until syncBinders.size) {
            syncBinders[i](cfg)
        }
        syncSelectionStatesOnly()
        suppressBindings = false
    }

    private fun updateGyroSensorState() {
        if (activityResumed && cfg.gyroParallax) {
            startGyroSensor()
        } else {
            stopGyroSensor()
        }
    }

    private fun startGyroSensor() {
        if (sensorActive) return
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: return
        tiltTracker.reset()
        lastSensorNs = 0L
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        sensorActive = true
    }

    private fun stopGyroSensor() {
        if (sensorActive) {
            sensorManager.unregisterListener(this)
            sensorActive = false
        }
        lastSensorNs = 0L
        renderer.sim.setTiltTarget(0f, 0f)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!cfg.gyroParallax) return
        val dtSec = if (lastSensorNs == 0L) 0f else ((event.timestamp - lastSensorNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
        lastSensorNs = event.timestamp
        val rot = currentRotation()
        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getQuaternionFromVector(quatBuf, event.values)
                tiltTracker.updateQuaternion(quatBuf[0], quatBuf[1], quatBuf[2], quatBuf[3], dtSec, rot)
            }
            else -> tiltTracker.updateGravity(event.values[0], event.values[1], event.values[2], dtSec, rot)
        }
        renderer.sim.setTiltTarget(tiltTracker.tiltX, tiltTracker.tiltY)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun launchWallpaperPicker() {
        val primary = OemLockScreenSupport.buildChangeLiveWallpaperIntent(this)
        runCatching { startActivity(primary) }.onFailure {
            runCatching { startActivity(OemLockScreenSupport.buildLiveWallpaperChooserIntent()) }.onFailure {
                runCatching {
                    startActivity(
                        OemLockScreenSupport.buildSystemWallpaperChooserIntent(
                            getString(R.string.chooser_system_wallpapers)
                        )
                    )
                }
            }
        }
    }

    private fun openSystemWallpapersOrThemes() {
        val chooser = OemLockScreenSupport.buildSystemWallpaperChooserIntent(
            getString(R.string.chooser_system_wallpapers)
        )
        runCatching { startActivity(chooser) }.onFailure {
            runCatching { startActivity(OemLockScreenSupport.buildLiveWallpaperChooserIntent()) }
        }
    }

    private fun openAppBatterySettings() {
        runCatching { startActivity(OemLockScreenSupport.buildAppDetailsIntent(packageName)) }
    }

    private fun refreshLockScreenFixBanner() {
        if (!::lockFixSlot.isInitialized) return
        val blockedByStatic = OemLockScreenSupport.isLockScreenBlockedByStatic(this)
        val showBanner = blockedByStatic || OemLockScreenSupport.isXiaomiFamilyDevice()
        lockFixSlot.removeAllViews()
        if (!showBanner) {
            lockFixSlot.visibility = View.GONE
            return
        }
        lockFixSlot.visibility = View.VISIBLE
        val btn = Button(this).apply {
            tag = "lock_screen_fix_banner"
            text = getString(
                if (blockedByStatic) R.string.btn_static_lock_blocked else R.string.btn_poco_lock_fix
            )
            isAllCaps = false
            setTextColor(if (blockedByStatic) Color.WHITE else COL_CHIP_TEXT)
            textSize = 12f
            minHeight = dp(48f)
            setPadding(dp(12f), 0, dp(12f), 0)
            background = if (blockedByStatic) {
                rippleBg(COL_PRIMARY_SOFT, COL_PRIMARY, 1.5f, 12f)
            } else {
                rippleBg(COL_CARD, COL_CHIP_BORDER, 1f, 12f)
            }
            contentDescription = getString(R.string.cd_lock_screen_help)
            setOnClickListener {
                tickHaptic(it)
                showLockScreenFixDialog()
            }
        }
        lockFixSlot.addView(
            btn,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48f))
        )
    }

    internal fun showLockScreenFixDialog(): AlertDialog {
        activeLockFixDialog?.dismiss()
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.dialog_lock_fix_title)
            .setMessage(R.string.dialog_lock_fix_body)
            .setPositiveButton(R.string.dialog_btn_open_wallpapers) { _, _ ->
                openSystemWallpapersOrThemes()
            }
            .setNeutralButton(R.string.dialog_btn_battery_info) { _, _ ->
                openAppBatterySettings()
            }
            .setNegativeButton(R.string.dialog_btn_close, null)
            .create()
        activeLockFixDialog = dialog
        dialog.show()
        return dialog
    }

    private fun roundedBg(fill: Int, stroke: Int = 0, strokeWidthDp: Float = 0f, radiusDp: Float = 16f): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dpF(radiusDp)
            if (stroke != 0 && strokeWidthDp > 0f) {
                setStroke(dp(strokeWidthDp), stroke)
            }
        }

    private fun rippleBg(fill: Int, stroke: Int = 0, strokeWidthDp: Float = 0f, radiusDp: Float = 12f): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(COL_RIPPLE),
            roundedBg(fill, stroke, strokeWidthDp, radiusDp),
            null
        )

    private fun buildRootView(): View {
        val scroll = ScrollView(this).apply {
            tag = "root_scroll"
            setBackgroundColor(COL_BG)
            isFillViewport = true
            filterTouchesWhenObscured = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(16f)
            val padV = dp(18f)
            setPadding(padH, padV, padH, padV)
            setOnApplyWindowInsetsListener { v, insets ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val bars = insets.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    v.setPadding(padH + bars.left, padV + bars.top, padH + bars.right, padV + bars.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    val left = insets.systemWindowInsetLeft
                    @Suppress("DEPRECATION")
                    val top = insets.systemWindowInsetTop
                    @Suppress("DEPRECATION")
                    val right = insets.systemWindowInsetRight
                    @Suppress("DEPRECATION")
                    val bottom = insets.systemWindowInsetBottom
                    v.setPadding(padH + left, padV + top, padH + right, padV + bottom)
                }
                insets
            }
        }
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 1. Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.header_brand)
            setTextColor(COL_ACCENT)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.14f
        })
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.header_title)
            setTextColor(COL_TEXT)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(this).apply {
            tag = "reset_button"
            text = getString(R.string.btn_reset)
            isAllCaps = false
            setTextColor(0xFFD4D4D8.toInt())
            textSize = 12f
            minHeight = dp(48f)
            minWidth = dp(68f)
            background = rippleBg(Color.TRANSPARENT, 0xFF2E2E42.toInt(), 1f, 10f)
            contentDescription = getString(R.string.cd_reset)
            setOnClickListener {
                confirmHaptic(it)
                updateConfig(WallpaperSettings.DEFAULT, syncControls = true)
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48f)))
        col.addView(header, lpMatchWrap(bottomDp = 12f))

        // 2. Live OpenGL ES 3.0 Preview Card + Centered Lock Guide Pill (zero overlap on 320dp..2560px)
        val previewSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val previewH = dp(340f)
        val previewW = (previewH * (9f / 19.5f)).roundToInt()
        val previewFrame = FrameLayout(this).apply {
            tag = "preview_frame"
            background = roundedBg(0xFF050508.toInt(), COL_BORDER_ACCENT, 1.5f, 24f)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dpF(24f))
                }
            }
        }
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 0, 0)
            setRenderer(object : GLSurfaceView.Renderer {
                override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = renderer.onGlCreated(contextRecreated = true)
                override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = renderer.onResize(width, height)
                override fun onDrawFrame(gl: GL10?) = renderer.drawFrame()
            })
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            contentDescription = getString(R.string.cd_preview)
            setOnTouchListener { v, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    renderer.onTouchDown(ev.x, ev.y)
                    v.performClick()
                }
                true
            }
        }
        previewFrame.addView(glView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Mock Pixel Lock Screen alignment overlay (clock + fingerprint guide; non-intercepting)
        lockGuideOverlay = buildLockScreenGuideOverlay().apply {
            tag = "lock_guide_overlay"
            visibility = View.GONE
        }
        previewFrame.addView(lockGuideOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Crisp rounded border overlay above SurfaceView
        previewFrame.addView(View(this).apply {
            background = roundedBg(Color.TRANSPARENT, COL_BORDER_ACCENT, 1.5f, 24f)
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        previewSection.addView(previewFrame, LinearLayout.LayoutParams(previewW, previewH).apply {
            bottomMargin = dp(8f)
        })

        // Centered Lock Guide toggle pill directly beneath preview card (guarantees zero edge collision on 720p)
        lockGuideButton = Button(this).apply {
            tag = "lock_guide_button"
            text = getString(R.string.btn_lock_guide)
            isAllCaps = false
            textSize = 12f
            setTextColor(COL_CHIP_TEXT)
            minHeight = dp(44f)
            setPadding(dp(16f), 0, dp(16f), 0)
            background = rippleBg(COL_CARD, COL_CHIP_BORDER, 1f, 10f)
            contentDescription = getString(R.string.cd_lock_guide)
            setOnClickListener {
                tickHaptic(it)
                showLockGuide = !showLockGuide
                lockGuideOverlay.visibility = if (showLockGuide) View.VISIBLE else View.GONE
                background = if (showLockGuide) {
                    rippleBg(COL_PRIMARY_SOFT, COL_PRIMARY, 1.5f, 10f)
                } else {
                    rippleBg(COL_CARD, COL_CHIP_BORDER, 1f, 10f)
                }
            }
        }
        previewSection.addView(lockGuideButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44f)))
        col.addView(previewSection, lpMatchWrap(bottomDp = 12f))

        // 3. Primary CTA
        col.addView(Button(this).apply {
            tag = "set_wallpaper_button"
            text = getString(R.string.btn_set_live_wallpaper)
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            background = rippleBg(COL_PRIMARY, radiusDp = 14f)
            setOnClickListener {
                confirmHaptic(it)
                launchWallpaperPicker()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50f)).apply {
            bottomMargin = dp(10f)
        })

        // Contextual Xiaomi / POCO / blocked static Lock Screen fix slot (hidden with 0 Buttons on clean AOSP)
        lockFixSlot = FrameLayout(this).apply {
            tag = "lock_screen_fix_slot"
            visibility = View.GONE
        }
        col.addView(lockFixSlot, lpMatchWrap(bottomDp = 12f))

        // 4. Presets Card (with live active-state highlighting)
        col.addView(buildSectionCard(getString(R.string.section_presets)) { card ->
            card.addView(buildPresetRow(
                getString(R.string.preset_dojo_default) to WallpaperSettings.PRESET_BALANCED,
                getString(R.string.preset_satsui) to WallpaperSettings.PRESET_SHUN_GOKU_SATSU
            ), lpMatchWrap(bottomDp = 8f))
            card.addView(buildPresetRow(
                getString(R.string.preset_aurora) to WallpaperSettings.PRESET_AURORA_SANCTUARY,
                getString(R.string.preset_amoled) to WallpaperSettings.PRESET_AMOLED_STEALTH
            ), lpMatchWrap())
        }, lpMatchWrap(bottomDp = 14f))

        // 5. Shader Sliders Card
        col.addView(buildSectionCard(getString(R.string.section_live_glsl)) { card ->
            addSlider(card, getString(R.string.slider_aurora_intensity), 0f, 1.50f, { it.aurora }) { v -> updateConfig(cfg.copy(aurora = v)) }
            addSlider(card, getString(R.string.slider_aurora_teal), 0f, 1.00f, { it.auroraTeal }) { v -> updateConfig(cfg.copy(auroraTeal = v)) }
            addSlider(card, getString(R.string.slider_mask_crispness), 0.20f, 1.50f, { it.maskCrispness }) { v -> updateConfig(cfg.copy(maskCrispness = v)) }
            addSlider(card, getString(R.string.slider_ray_reach), 0f, 2.00f, { it.rayReach }) { v -> updateConfig(cfg.copy(rayReach = v)) }
            addSlider(card, getString(R.string.slider_smoke_density), 0f, 1.50f, { it.smoke }) { v -> updateConfig(cfg.copy(smoke = v)) }
            addSlider(card, getString(R.string.slider_satsui_aura), 0f, 1.50f, { it.satsui }) { v -> updateConfig(cfg.copy(satsui = v)) }
            addSlider(card, getString(R.string.slider_mask_scale), 0.55f, 1.45f, { it.maskScale }) { v -> updateConfig(cfg.copy(maskScale = v)) }
            addSlider(card, getString(R.string.slider_mask_y), 0.32f, 0.64f, { it.maskY }) { v -> updateConfig(cfg.copy(maskY = v)) }
            addSlider(card, getString(R.string.slider_eye_glow), 0f, 1.50f, { it.eyeGlow }) { v -> updateConfig(cfg.copy(eyeGlow = v)) }
        }, lpMatchWrap(bottomDp = 14f))

        // 6. Atmosphere, Sensors & Performance Card
        col.addView(buildSectionCard(getString(R.string.section_atmosphere_perf)) { card ->
            addToggle(card, getString(R.string.toggle_drifting_leaves), { it.showLeaves }) { v -> updateConfig(cfg.copy(showLeaves = v)) }
            addToggle(card, getString(R.string.toggle_satsui_embers), { it.showEmbers }) { v -> updateConfig(cfg.copy(showEmbers = v)) }
            addToggle(card, getString(R.string.toggle_gyro_parallax), { it.gyroParallax }) { v -> updateConfig(cfg.copy(gyroParallax = v)) }
            addSlider(card, getString(R.string.slider_parallax_strength), 0f, 2.00f, { it.parallaxStrength }) { v -> updateConfig(cfg.copy(parallaxStrength = v)) }
            addFpsSelector(card)
        }, lpMatchWrap(bottomDp = 12f))

        // 7. Always-accessible OEM / POCO / Xiaomi Lock Screen Help entry (below the fold, WCAG AAA 48dp)
        col.addView(Button(this).apply {
            tag = "lock_screen_help_button"
            text = getString(R.string.btn_lock_screen_help)
            isAllCaps = false
            setTextColor(COL_CHIP_TEXT)
            textSize = 12f
            minHeight = dp(48f)
            setPadding(dp(14f), 0, dp(14f), 0)
            background = rippleBg(COL_CARD, COL_BORDER, 1f, 12f)
            contentDescription = getString(R.string.cd_lock_screen_help)
            setOnClickListener {
                tickHaptic(it)
                showLockScreenFixDialog()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48f)).apply {
            bottomMargin = dp(12f)
        })

        return scroll
    }

    private fun buildLockScreenGuideOverlay(): View {
        val overlay = FrameLayout(this).apply {
            isClickable = false
            isFocusable = false
        }
        val clockCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(24f), 0, 0)
        }
        clockCol.addView(TextView(this).apply {
            text = android.text.format.DateFormat.format("EEE, MMM d", System.currentTimeMillis())
                .toString()
                .uppercase(java.util.Locale.getDefault())
            gravity = Gravity.CENTER_HORIZONTAL
            setTextColor(0xCCF4F4F5.toInt())
            textSize = 8f
            letterSpacing = 0.14f
        })
        clockCol.addView(TextView(this).apply {
            text = getString(R.string.lock_guide_clock_sample)
            gravity = Gravity.CENTER_HORIZONTAL
            setTextColor(0xE6FFFFFF.toInt())
            textSize = 26f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        overlay.addView(clockCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        val fpRing = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x550A0A0F)
                setStroke(dp(1.2f), 0xB3E9D5FF.toInt())
            }
        }
        overlay.addView(fpRing, FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(48f)
        })
        return overlay
    }

    private fun lpMatchWrap(bottomDp: Float = 0f) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(bottomDp)
        }

    private fun buildSectionCard(title: String, populate: (LinearLayout) -> Unit): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(COL_CARD, COL_BORDER, 1f, 16f)
            val p = dp(14f)
            setPadding(p, p, p, p)
        }
        card.addView(TextView(this).apply {
            text = title
            setTextColor(COL_MUTED)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.12f
        }, lpMatchWrap(bottomDp = 10f))
        populate(card)
        return card
    }

    private fun buildPresetRow(
        left: Pair<String, WallpaperSettings>,
        right: Pair<String, WallpaperSettings>
    ): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun chip(label: String, preset: WallpaperSettings): Button {
            val btn = Button(this).apply {
                text = label
                isAllCaps = false
                setTextColor(COL_CHIP_TEXT)
                textSize = 12f
                minHeight = dp(44f)
                background = rippleBg(Color.TRANSPARENT, COL_CHIP_BORDER, 1f, 10f)
                setOnClickListener {
                    tickHaptic(it)
                    updateConfig(cfg.applyVisualPreset(preset), syncControls = true)
                }
            }
            selectionBinders.add { s ->
                val active = s.matchesVisualPreset(preset)
                btn.background = if (active) {
                    rippleBg(COL_PRIMARY_SOFT, COL_PRIMARY, 1.5f, 10f)
                } else {
                    rippleBg(Color.TRANSPARENT, COL_CHIP_BORDER, 1f, 10f)
                }
                btn.setTextColor(if (active) Color.WHITE else COL_CHIP_TEXT)
            }
            return btn
        }
        row.addView(chip(left.first, left.second), LinearLayout.LayoutParams(0, dp(44f), 1f).apply { marginEnd = dp(8f) })
        row.addView(chip(right.first, right.second), LinearLayout.LayoutParams(0, dp(44f), 1f))
        return row
    }

    private fun addFpsSelector(parent: LinearLayout) {
        parent.addView(TextView(this).apply {
            text = getString(R.string.fps_cap_caption)
            setTextColor(COL_MUTED)
            textSize = 11f
        }, lpMatchWrap(bottomDp = 6f).apply { topMargin = dp(6f) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val options = listOf(
            getString(R.string.fps_auto) to WallpaperSettings.FPS_AUTO,
            getString(R.string.fps_60) to 60,
            getString(R.string.fps_30) to 30
        )
        options.forEachIndexed { idx, (label, fpsVal) ->
            val btn = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 12f
                minHeight = dp(44f)
                setOnClickListener {
                    tickHaptic(it)
                    updateConfig(cfg.copy(targetFps = fpsVal))
                }
            }
            selectionBinders.add { s ->
                val active = s.targetFps == fpsVal
                btn.background = if (active) {
                    rippleBg(COL_PRIMARY_SOFT, COL_PRIMARY, 1.5f, 10f)
                } else {
                    rippleBg(Color.TRANSPARENT, COL_CHIP_BORDER, 1f, 10f)
                }
                btn.setTextColor(if (active) Color.WHITE else COL_CHIP_TEXT)
            }
            row.addView(btn, LinearLayout.LayoutParams(0, dp(44f), 1f).apply {
                if (idx < options.lastIndex) marginEnd = dp(6f)
            })
        }
        parent.addView(row, lpMatchWrap())
    }

    private fun addSlider(
        parent: LinearLayout,
        label: String,
        minVal: Float,
        maxVal: Float,
        getter: (WallpaperSettings) -> Float,
        onChange: (Float) -> Unit
    ) {
        val steps = 200
        var lastHapticBucket = -1
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val lbl = TextView(this).apply {
            text = label
            setTextColor(COL_TEXT)
            textSize = 13f
        }
        val pct = TextView(this).apply {
            setTextColor(COL_ACCENT)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        }
        row.addView(lbl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(pct, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        parent.addView(row, lpMatchWrap(bottomDp = 2f))

        val bar = SeekBar(this).apply {
            max = steps
            minimumHeight = dp(40f)
            contentDescription = label
            thumbTintList = ColorStateList.valueOf(COL_ACCENT)
            progressTintList = ColorStateList.valueOf(COL_PRIMARY)
            progressBackgroundTintList = ColorStateList.valueOf(COL_BORDER)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = minVal + (progress.toFloat() / steps) * (maxVal - minVal)
                    val roundedPct = (value * 100f).roundToInt()
                    pct.text = getString(R.string.percent_format, roundedPct)
                    if (fromUser && !suppressBindings) {
                        val bucket = roundedPct / 5
                        if (bucket != lastHapticBucket) {
                            lastHapticBucket = bucket
                            if (seekBar != null) tickHaptic(seekBar)
                        }
                        onChange(value)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        parent.addView(bar, lpMatchWrap(bottomDp = 6f))

        syncBinders.add { s ->
            val v = getter(s).coerceIn(minVal, maxVal)
            pct.text = getString(R.string.percent_format, (v * 100f).roundToInt())
            bar.progress = (((v - minVal) / (maxVal - minVal)) * steps).roundToInt().coerceIn(0, steps)
        }
    }

    private fun addToggle(
        parent: LinearLayout,
        label: String,
        getter: (WallpaperSettings) -> Boolean,
        onChange: (Boolean) -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48f)
            setPadding(0, dp(4f), 0, dp(4f))
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(COL_TEXT)
            textSize = 13f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val sw = Switch(this).apply {
            contentDescription = label
            minimumHeight = dp(48f)
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.WHITE, 0xFFB4B4C2.toInt())
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(COL_PRIMARY, 0xFF2E2E42.toInt())
            )
            setOnCheckedChangeListener { v, checked ->
                if (!suppressBindings) {
                    tickHaptic(v)
                    onChange(checked)
                }
            }
        }
        row.setOnClickListener { sw.toggle() }
        row.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48f)))
        parent.addView(row, lpMatchWrap())

        syncBinders.add { s -> sw.isChecked = getter(s) }
    }
}

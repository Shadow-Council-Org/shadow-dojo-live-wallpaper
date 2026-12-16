package com.shadowcouncildojo.livewallpaper

import android.app.Activity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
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
    private val tiltTracker = GyroTiltTracker()
    private val quatBuf = FloatArray(4)
    private var lastSensorNs = 0L
    private var sensorActive = false
    private var activityResumed = false
    private var suppressBindings = false
    private var showLockGuide = false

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
        syncUiFromConfig()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        cfg = SettingsStore.load(this)
        renderer.settings = cfg
        syncUiFromConfig()
        glView.onResume()
        updateGyroSensorState()
    }

    override fun onPause() {
        activityResumed = false
        stopGyroSensor()
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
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
        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this@MainActivity, DojoWallpaperService::class.java)
            )
        }
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) }
        }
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
                @Suppress("DEPRECATION")
                val top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                val bottom = insets.systemWindowInsetBottom
                v.setPadding(padH, padV + top, padH, padV + bottom)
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
            text = "SHADOW COUNCIL DOJO"
            setTextColor(COL_ACCENT)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.14f
        })
        titleCol.addView(TextView(this).apply {
            text = "Aurora Oni Live Wallpaper"
            setTextColor(COL_TEXT)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(this).apply {
            text = "Reset"
            isAllCaps = false
            setTextColor(0xFFD4D4D8.toInt())
            textSize = 12f
            minHeight = dp(48f)
            minWidth = dp(68f)
            background = rippleBg(Color.TRANSPARENT, 0xFF2E2E42.toInt(), 1f, 10f)
            contentDescription = "Reset all wallpaper settings to Dojo Default"
            setOnClickListener {
                confirmHaptic(it)
                updateConfig(WallpaperSettings.DEFAULT, syncControls = true)
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48f)))
        col.addView(header, lpMatchWrap(bottomDp = 12f))

        // 2. Live OpenGL ES 3.0 Preview Card + Toggleable Pixel Lock Screen Alignment Overlay
        val previewContainer = FrameLayout(this)
        val previewH = dp(348f)
        val previewW = (previewH * (9f / 19.5f)).roundToInt()
        val previewFrame = FrameLayout(this).apply {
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
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            contentDescription = "Live OpenGL ES 3.0 wallpaper preview. Tap to trigger ripple."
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
        lockGuideOverlay = buildLockScreenGuideOverlay().apply { visibility = View.GONE }
        previewFrame.addView(lockGuideOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Crisp rounded border overlay above SurfaceView
        previewFrame.addView(View(this).apply {
            background = roundedBg(Color.TRANSPARENT, COL_BORDER_ACCENT, 1.5f, 24f)
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        previewContainer.addView(previewFrame, FrameLayout.LayoutParams(previewW, previewH, Gravity.CENTER))

        // Floating Lock Guide toggle pill (right of preview frame)
        lockGuideButton = Button(this).apply {
            text = "Lock Guide"
            isAllCaps = false
            textSize = 11f
            setTextColor(COL_CHIP_TEXT)
            minHeight = dp(38f)
            setPadding(dp(10f), 0, dp(10f), 0)
            background = rippleBg(COL_CARD, COL_CHIP_BORDER, 1f, 10f)
            contentDescription = "Toggle Pixel Lock Screen clock and fingerprint alignment guide"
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
        previewContainer.addView(lockGuideButton, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(38f), Gravity.TOP or Gravity.END
        ))
        col.addView(previewContainer, lpMatchWrap(bottomDp = 14f))

        // 3. Primary CTA
        col.addView(Button(this).apply {
            text = "Set as Live Wallpaper"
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
            bottomMargin = dp(14f)
        })

        // 4. Presets Card (with live active-state highlighting)
        col.addView(buildSectionCard("PRESETS") { card ->
            card.addView(buildPresetRow(
                "Dojo Default" to WallpaperSettings.PRESET_BALANCED,
                "Satsui" to WallpaperSettings.PRESET_SHUN_GOKU_SATSU
            ), lpMatchWrap(bottomDp = 8f))
            card.addView(buildPresetRow(
                "Aurora" to WallpaperSettings.PRESET_AURORA_SANCTUARY,
                "AMOLED" to WallpaperSettings.PRESET_AMOLED_STEALTH
            ), lpMatchWrap())
        }, lpMatchWrap(bottomDp = 14f))

        // 5. Shader Sliders Card
        col.addView(buildSectionCard("LIVE GLSL PARAMETERS") { card ->
            addSlider(card, "Aurora Borealis Intensity", 0f, 1.50f, { it.aurora }) { v -> updateConfig(cfg.copy(aurora = v)) }
            addSlider(card, "Aurora Teal-Violet Blend", 0f, 1.00f, { it.auroraTeal }) { v -> updateConfig(cfg.copy(auroraTeal = v)) }
            addSlider(card, "Aurora Mask Crispness", 0.20f, 1.50f, { it.maskCrispness }) { v -> updateConfig(cfg.copy(maskCrispness = v)) }
            addSlider(card, "Aurora Curtain Ray Reach", 0f, 2.00f, { it.rayReach }) { v -> updateConfig(cfg.copy(rayReach = v)) }
            addSlider(card, "Smokey Shader Density", 0f, 1.50f, { it.smoke }) { v -> updateConfig(cfg.copy(smoke = v)) }
            addSlider(card, "Background Satsui Aura", 0f, 1.50f, { it.satsui }) { v -> updateConfig(cfg.copy(satsui = v)) }
            addSlider(card, "Dojo Mask Scale", 0.55f, 1.45f, { it.maskScale }) { v -> updateConfig(cfg.copy(maskScale = v)) }
            addSlider(card, "Mask Vertical Position", 0.32f, 0.64f, { it.maskY }) { v -> updateConfig(cfg.copy(maskY = v)) }
            addSlider(card, "Eye Glow Intensity", 0f, 1.50f, { it.eyeGlow }) { v -> updateConfig(cfg.copy(eyeGlow = v)) }
        }, lpMatchWrap(bottomDp = 14f))

        // 6. Atmosphere, Sensors & Performance Card
        col.addView(buildSectionCard("ATMOSPHERE, SENSORS & PERFORMANCE") { card ->
            addToggle(card, "Website Drifting Leaves", { it.showLeaves }) { v -> updateConfig(cfg.copy(showLeaves = v)) }
            addToggle(card, "Satsui Rising Embers", { it.showEmbers }) { v -> updateConfig(cfg.copy(showEmbers = v)) }
            addToggle(card, "Gyro Tilt Parallax", { it.gyroParallax }) { v -> updateConfig(cfg.copy(gyroParallax = v)) }
            addSlider(card, "Gyro Parallax Strength", 0f, 2.00f, { it.parallaxStrength }) { v -> updateConfig(cfg.copy(parallaxStrength = v)) }
            addFpsSelector(card)
        }, lpMatchWrap(bottomDp = 12f))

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
            text = "12:00"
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
            text = "Frame Rate Cap (Auto drops to 30 on Battery Saver / Thermal)"
            setTextColor(COL_MUTED)
            textSize = 11f
        }, lpMatchWrap(bottomDp = 6f).apply { topMargin = dp(6f) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val options = listOf(
            "Auto" to WallpaperSettings.FPS_AUTO,
            "60 FPS" to 60,
            "30 FPS" to 30
        )
        options.forEachIndexed { idx, (label, fpsVal) ->
            val btn = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 12f
                minHeight = dp(42f)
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
            row.addView(btn, LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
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
                    pct.text = "$roundedPct%"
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
            pct.text = "${(v * 100f).roundToInt()}%"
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
        row.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        parent.addView(row, lpMatchWrap())

        syncBinders.add { s -> sw.isChecked = getter(s) }
    }
}

package com.shadowcouncildojo.livewallpaper

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.view.WindowManager

/**
 * Native Android Live WallpaperService backed by OpenGL ES 3.0 (EGL14) + Choreographer VSync.
 * Features Direct Boot support, self-healing EGL_CONTEXT_LOST recovery, Android 11+ launcher zoom,
 * thermal + Battery Saver throttling, LTPO ARR Surface.setFrameRate, dynamic Material You colors,
 * and display-rotation-aware gimbal-free gyro parallax.
 */
class DojoWallpaperService : WallpaperService() {

    companion object {
        private const val TAG = "DojoWallpaperService"
        private const val CMD_KEYGUARD_GOING_AWAY = "android.wallpaper.keyguardgoingaway"
        private const val CMD_WAKING_UP = "android.wallpaper.wakingup"
        private const val CMD_GOING_TO_SLEEP = "android.wallpaper.goingtosleep"
    }

    override fun onCreateEngine(): Engine = DojoEngine()

    inner class DojoEngine : Engine(), SensorEventListener,
        SharedPreferences.OnSharedPreferenceChangeListener {

        private val renderer = DojoShaderRenderer(applicationContext)
        private val offsetMapper = WallpaperOffsetMapper()
        private val tiltTracker = GyroTiltTracker()
        private val sensorManager by lazy {
            getSystemService(Context.SENSOR_SERVICE) as SensorManager
        }
        private val powerManager by lazy {
            getSystemService(Context.POWER_SERVICE) as PowerManager
        }
        private val quatBuf = FloatArray(4)
        private var lastSensorNs: Long = 0L
        private var sensorRegistered = false
        private var loggedFirstSensorSample = false

        private val mainHandler = Handler(Looper.getMainLooper())
        private val lifecycle = WallpaperLifecycleReducer()
        private var renderLoop: ChoreographerEglLoop? = null
        private var physicalWidth = 0
        private var physicalHeight = 0
        private var appliedFixedW = 0
        private var appliedFixedH = 0
        @Volatile
        private var powerSaveMode = false
        @Volatile
        private var thermalThrottled = false
        @Volatile
        private var displayRotation = Surface.ROTATION_0
        private var lastThemeColors = WallpaperSettings.computeThemeColors(WallpaperSettings.DEFAULT)
        private var powerSaveReceiverRegistered = false
        private var thermalListener: Any? = null

        private val powerSaveReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refreshPowerAndFrameRate()
            }
        }

        private fun queryDisplayRotation(): Int {
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    displayContext?.display?.rotation ?: Surface.ROTATION_0
                } else {
                    @Suppress("DEPRECATION")
                    (getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation
                        ?: Surface.ROTATION_0
                }
            }.getOrDefault(Surface.ROTATION_0)
        }

        private fun effectiveTargetFps(): Int = WallpaperSettings.resolveTargetFps(
            targetFpsPref = renderer.settings.targetFps,
            powerSaveMode = powerSaveMode,
            thermalThrottled = thermalThrottled,
            gpuAutoFps = renderer.gpuTier.autoTargetFps
        )

        private fun syncDpuSurfaceScale(level: AtmosQualityLevel) {
            mainHandler.post {
                val holder = surfaceHolder ?: return@post
                if (physicalWidth <= 0 || physicalHeight <= 0) return@post
                val (targetW, targetH) = AdaptivePerfGovernor.computeSurfaceSize(physicalWidth, physicalHeight, level)
                if (targetW == physicalWidth && targetH == physicalHeight) {
                    if (appliedFixedW > 0 || appliedFixedH > 0) {
                        appliedFixedW = 0
                        appliedFixedH = 0
                        runCatching { holder.setSizeFromLayout() }
                        Log.i(TAG, "DPU surface restored to native ${physicalWidth}x${physicalHeight}")
                    }
                } else if (targetW != appliedFixedW || targetH != appliedFixedH) {
                    appliedFixedW = targetW
                    appliedFixedH = targetH
                    runCatching { holder.setFixedSize(targetW, targetH) }
                    Log.i(TAG, "DPU hardware scaling active: ${targetW}x${targetH} (physical ${physicalWidth}x${physicalHeight}, level=${level.index})")
                }
            }
        }

        private fun refreshPowerAndFrameRate() {
            powerSaveMode = powerManager.isPowerSaveMode
            val fps = effectiveTargetFps()
            renderLoop?.setTargetFps(fps)
            applySurfaceFrameRateHint(surfaceHolder, fps.toFloat())
            Log.i(TAG, "Frame pacing updated: targetFps=$fps powerSave=$powerSaveMode thermalThrottled=$thermalThrottled")
        }

        private fun applySurfaceFrameRateHint(holder: SurfaceHolder?, targetFps: Float) {
            val surface = holder?.surface ?: return
            if (!surface.isValid) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    surface.setFrameRate(
                        targetFps,
                        Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                    )
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    surface.setFrameRate(targetFps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setTouchEventsEnabled(true)
            setOffsetNotificationsEnabled(true)
            val loaded = SettingsStore.load(applicationContext)
            renderer.settings = loaded
            lastThemeColors = WallpaperSettings.computeThemeColors(loaded)
            SettingsStore.prefs(applicationContext).registerOnSharedPreferenceChangeListener(this)

            displayRotation = queryDisplayRotation()
            powerSaveMode = powerManager.isPowerSaveMode
            val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                applicationContext.registerReceiver(powerSaveReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                applicationContext.registerReceiver(powerSaveReceiver, filter)
            }
            powerSaveReceiverRegistered = true

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                thermalThrottled = powerManager.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
                val listener = PowerManager.OnThermalStatusChangedListener { status ->
                    val hot = status >= PowerManager.THERMAL_STATUS_MODERATE
                    if (hot != thermalThrottled) {
                        thermalThrottled = hot
                        val fps = effectiveTargetFps()
                        renderLoop?.setTargetFps(fps)
                        applySurfaceFrameRateHint(this.surfaceHolder, fps.toFloat())
                        Log.i(TAG, "Frame pacing updated: targetFps=$fps powerSave=$powerSaveMode thermalThrottled=$thermalThrottled status=$status")
                    }
                }
                runCatching { powerManager.addThermalStatusListener(listener) }
                thermalListener = listener
            }
        }

        override fun onComputeColors(): WallpaperColors? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
            val c = WallpaperSettings.computeThemeColors(renderer.settings)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                WallpaperColors(
                    Color.valueOf(c[0]),
                    Color.valueOf(c[1]),
                    Color.valueOf(c[2]),
                    WallpaperColors.HINT_SUPPORTS_DARK_THEME
                )
            } else {
                WallpaperColors(
                    Color.valueOf(c[0]),
                    Color.valueOf(c[1]),
                    Color.valueOf(c[2])
                )
            }
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            lifecycle.onSurfaceCreated()
            displayRotation = queryDisplayRotation()
            applySurfaceFrameRateHint(holder, effectiveTargetFps().toFloat())
            startRenderLoop(holder)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            val newRot = queryDisplayRotation()
            if (newRot != displayRotation) {
                displayRotation = newRot
                tiltTracker.reset()
                if (appliedFixedW > 0 || appliedFixedH > 0) {
                    appliedFixedW = 0
                    appliedFixedH = 0
                    runCatching { holder.setSizeFromLayout() }
                }
            }
            if (width != appliedFixedW || height != appliedFixedH) {
                physicalWidth = width
                physicalHeight = height
            }
            renderLoop?.resize(width, height)
            syncDpuSurfaceScale(renderer.currentAtmosLevel)
            if (lifecycle.shouldRenderContinuously) {
                renderLoop?.setPaused(false)
            }
            Log.i(TAG, "Surface resized: ${width}x${height} physical=${physicalWidth}x${physicalHeight} rot=$displayRotation")
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            // Guarantee a fresh, non-black frame synchronously for MIUI / Keyguard lock-screen wake transitions.
            renderLoop?.requestImmediateRedraw(blocking = true)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            val wasVisible = lifecycle.visible
            lifecycle.onVisibilityChanged(visible)
            if (visible) {
                displayRotation = queryDisplayRotation()
                renderer.settings = SettingsStore.load(applicationContext)
                refreshPowerAndFrameRate()
                if (lifecycle.shouldListenToGyro(renderer.settings.gyroParallax)) {
                    registerTiltSensor()
                }
                // Always unpause even if wasVisible == true (recovers from MIUI CMD_GOING_TO_SLEEP without false visibility).
                renderLoop?.setPaused(!lifecycle.shouldRenderContinuously)
                if (!wasVisible) {
                    renderLoop?.requestImmediateRedraw(blocking = false)
                }
            } else {
                unregisterTiltSensor()
                renderLoop?.setPaused(true)
            }
        }

        override fun onOffsetsChanged(
            xOffset: Float,
            yOffset: Float,
            xOffsetStep: Float,
            yOffsetStep: Float,
            xPixelOffset: Int,
            yPixelOffset: Int
        ) {
            super.onOffsetsChanged(xOffset, yOffset, xOffsetStep, yOffsetStep, xPixelOffset, yPixelOffset)
            val effective = offsetMapper.map(
                xOffset = xOffset,
                xOffsetStep = xOffsetStep,
                isPreview = isPreview,
                isVisible = lifecycle.visible
            )
            renderer.sim.setSwipe(effective)
        }

        override fun onZoomChanged(zoom: Float) {
            super.onZoomChanged(zoom)
            renderer.sim.setZoom(zoom)
        }

        override fun onCommand(
            action: String?,
            x: Int,
            y: Int,
            z: Int,
            extras: Bundle?,
            resultRequested: Boolean
        ): Bundle? {
            when (action) {
                WallpaperManager.COMMAND_TAP -> {
                    val tw = if (physicalWidth > 0) physicalWidth else surfaceHolder.surfaceFrame.width()
                    val th = if (physicalHeight > 0) physicalHeight else surfaceHolder.surfaceFrame.height()
                    renderer.onTouchDown(x.toFloat(), y.toFloat(), tw, th)
                }
                CMD_KEYGUARD_GOING_AWAY -> {
                    lifecycle.onCommandKeyguardGoingAway()
                    renderer.onUnlockFlare()
                    if (lifecycle.shouldListenToGyro(renderer.settings.gyroParallax)) registerTiltSensor()
                    renderLoop?.setPaused(!lifecycle.shouldRenderContinuously)
                }
                CMD_WAKING_UP -> {
                    lifecycle.onCommandWakingUp()
                    renderer.onUnlockFlare()
                    if (lifecycle.shouldListenToGyro(renderer.settings.gyroParallax)) registerTiltSensor()
                    renderLoop?.setPaused(!lifecycle.shouldRenderContinuously)
                    if (lifecycle.shouldRenderContinuously) {
                        renderLoop?.requestImmediateRedraw(blocking = false)
                    }
                }
                CMD_GOING_TO_SLEEP -> {
                    lifecycle.onCommandGoingToSleep()
                    unregisterTiltSensor()
                    renderLoop?.setPaused(true)
                }
            }
            return super.onCommand(action, x, y, z, extras, resultRequested)
        }

        override fun onTouchEvent(event: MotionEvent) {
            super.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val tw = if (physicalWidth > 0) physicalWidth else surfaceHolder.surfaceFrame.width()
                val th = if (physicalHeight > 0) physicalHeight else surfaceHolder.surfaceFrame.height()
                renderer.onTouchDown(event.x, event.y, tw, th)
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            lifecycle.onSurfaceDestroyed()
            mainHandler.removeCallbacksAndMessages(null)
            physicalWidth = 0
            physicalHeight = 0
            appliedFixedW = 0
            appliedFixedH = 0
            unregisterTiltSensor()
            stopRenderLoop()
        }

        override fun onDestroy() {
            super.onDestroy()
            SettingsStore.prefs(applicationContext).unregisterOnSharedPreferenceChangeListener(this)
            if (powerSaveReceiverRegistered) {
                runCatching { applicationContext.unregisterReceiver(powerSaveReceiver) }
                powerSaveReceiverRegistered = false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val l = thermalListener as? PowerManager.OnThermalStatusChangedListener
                if (l != null) {
                    runCatching { powerManager.removeThermalStatusListener(l) }
                }
                thermalListener = null
            }
            unregisterTiltSensor()
            stopRenderLoop()
        }

        override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
            if (sp == null) return
            val updated = SettingsStore.loadFrom(sp)
            val prevGyro = renderer.settings.gyroParallax
            val prevFps = renderer.settings.targetFps
            renderer.settings = updated

            if (lifecycle.shouldListenToGyro(true) && updated.gyroParallax != prevGyro) {
                if (updated.gyroParallax) registerTiltSensor() else unregisterTiltSensor()
            }
            if (updated.targetFps != prevFps) {
                val fps = effectiveTargetFps()
                renderLoop?.setTargetFps(fps)
                applySurfaceFrameRateHint(surfaceHolder, fps.toFloat())
            }
            val newColors = WallpaperSettings.computeThemeColors(updated)
            if (!newColors.contentEquals(lastThemeColors)) {
                lastThemeColors = newColors
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    runCatching { notifyColorsChanged() }
                }
            }
        }

        private fun registerTiltSensor() {
            if (!renderer.settings.gyroParallax) {
                unregisterTiltSensor()
                return
            }
            if (sensorRegistered) return
            tiltTracker.reset()
            lastSensorNs = 0L
            loggedFirstSensorSample = false
            val rot = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
                ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
                ?: sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
                ?: return
            val ok = sensorManager.registerListener(this, rot, SensorManager.SENSOR_DELAY_GAME)
            sensorRegistered = ok
            Log.i(TAG, "Tilt sensor registered=$ok type=${rot.type} (${rot.name})")
        }

        private fun unregisterTiltSensor() {
            if (sensorRegistered) {
                sensorManager.unregisterListener(this)
                sensorRegistered = false
            }
            lastSensorNs = 0L
        }

        override fun onSensorChanged(event: SensorEvent) {
            if (!renderer.settings.gyroParallax) return
            val dtSec = if (lastSensorNs == 0L) {
                0f
            } else {
                ((event.timestamp - lastSensorNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
            }
            lastSensorNs = event.timestamp

            when (event.sensor.type) {
                Sensor.TYPE_GAME_ROTATION_VECTOR,
                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getQuaternionFromVector(quatBuf, event.values)
                    tiltTracker.updateQuaternion(
                        quatBuf[0], quatBuf[1], quatBuf[2], quatBuf[3],
                        dtSec, displayRotation
                    )
                }
                else -> {
                    tiltTracker.updateGravity(
                        event.values[0], event.values[1], event.values[2],
                        dtSec, displayRotation
                    )
                }
            }
            renderer.sim.setTiltTarget(tiltTracker.tiltX, tiltTracker.tiltY)
            if (!loggedFirstSensorSample) {
                loggedFirstSensorSample = true
                Log.i(TAG, "First tilt sensor sample received type=${event.sensor.type}")
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

        private fun startRenderLoop(holder: SurfaceHolder) {
            stopRenderLoop()
            renderLoop = ChoreographerEglLoop(
                holder = holder,
                renderer = renderer,
                initialTargetFps = effectiveTargetFps(),
                initialPaused = !lifecycle.shouldRenderContinuously,
                onPipelineReady = {
                    mainHandler.post {
                        refreshPowerAndFrameRate()
                        syncDpuSurfaceScale(renderer.currentAtmosLevel)
                    }
                },
                onQualityChanged = { level ->
                    syncDpuSurfaceScale(level)
                }
            ).also { it.start() }
        }

        private fun stopRenderLoop() {
            renderLoop?.stop()
            renderLoop = null
        }
    }

    /**
     * Dedicated HandlerThread driving EGL14 OpenGL ES 3.0 strictly via Choreographer VSync,
     * with automatic self-healing EGL_CONTEXT_LOST recovery and zero Thread.sleep drift.
     */
    private class ChoreographerEglLoop(
        private val holder: SurfaceHolder,
        private val renderer: DojoShaderRenderer,
        initialTargetFps: Int,
        initialPaused: Boolean,
        private val onPipelineReady: () -> Unit,
        private val onQualityChanged: (AtmosQualityLevel) -> Unit
    ) : Choreographer.FrameCallback {

        private val thread = HandlerThread("DojoWallpaperGL", Process.THREAD_PRIORITY_DISPLAY)
        private lateinit var handler: Handler
        private var choreographer: Choreographer? = null

        @Volatile
        private var stopped = false
        @Volatile
        private var currentTargetFps: Int = initialTargetFps
        @Volatile
        private var minFrameIntervalNs: Long = intervalForFps(initialTargetFps)

        private var paused = initialPaused
        private var frameScheduled = false
        private var eglReady = false
        private var lastRenderedNs = 0L
        private var curW = 0
        private var curH = 0
        private var recoveryAttempts = 0

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        private fun intervalForFps(fps: Int): Long =
            if (fps <= 30) 29_000_000L else 14_000_000L

        fun start() {
            thread.start()
            handler = Handler(thread.looper)
            handler.post {
                if (stopped) return@post
                choreographer = Choreographer.getInstance()
                val rect = holder.surfaceFrame
                curW = rect.width()
                curH = rect.height()
                initializePipeline()
            }
        }

        fun setTargetFps(fps: Int) {
            currentTargetFps = fps
            minFrameIntervalNs = intervalForFps(fps)
        }

        fun setPaused(p: Boolean) {
            if (!::handler.isInitialized || stopped) return
            handler.post {
                if (stopped) return@post
                paused = p
                if (p) {
                    unscheduleFrame()
                } else {
                    renderer.resetClock()
                    renderer.resetGovernorCounters()
                    lastRenderedNs = 0L
                    if (eglReady) scheduleFrame() else if (recoveryAttempts == 0) initializePipeline()
                }
            }
        }

        fun resize(w: Int, h: Int) {
            if (!::handler.isInitialized || stopped) return
            handler.post {
                if (stopped) return@post
                curW = w
                curH = h
                if (eglReady && w > 0 && h > 0) {
                    renderer.onResize(w, h)
                }
            }
        }

        /**
         * Renders and swaps a single fresh frame immediately (used by [onSurfaceRedrawNeeded] and
         * lock-screen wake transitions so MIUI / Android Keyguard never displays an uninitialized black buffer).
         */
        fun requestImmediateRedraw(blocking: Boolean) {
            if (!::handler.isInitialized || stopped) return
            val latch = if (blocking) CountDownLatch(1) else null
            val posted = handler.post {
                try {
                    if (stopped) return@post
                    val surface = holder.surface
                    if (surface == null || !surface.isValid) return@post
                    if (!eglReady) {
                        initializePipeline()
                    } else if (curW > 0 && curH > 0) {
                        renderAndSwapSingleFrame(System.nanoTime())
                    }
                } finally {
                    latch?.countDown()
                }
            }
            if (posted && latch != null) {
                runCatching { latch.await(250L, TimeUnit.MILLISECONDS) }
            }
        }

        fun stop() {
            stopped = true
            if (::handler.isInitialized) {
                handler.removeCallbacksAndMessages(null)
                handler.post {
                    unscheduleFrame()
                    renderer.release()
                    destroyEgl()
                    thread.quitSafely()
                }
                try {
                    thread.join(1500)
                } catch (_: InterruptedException) {
                }
            }
        }

        private fun initializePipeline() {
            if (stopped) return
            val surface = holder.surface
            if (surface == null || !surface.isValid) {
                eglReady = false
                return
            }
            renderer.release()
            destroyEgl()
            if (!initEgl()) {
                Log.e(TAG, "Failed to initialize EGL14 OpenGL ES 3.0")
                scheduleRecovery()
                return
            }
            try {
                renderer.onGlCreated()
                if (curW > 0 && curH > 0) {
                    renderer.onResize(curW, curH)
                }
                eglReady = true
                recoveryAttempts = 0
                lastRenderedNs = 0L
                onPipelineReady()
                // Always present one initial frame even if created while paused so Keyguard / preview never flashes black.
                if (curW > 0 && curH > 0) {
                    renderAndSwapSingleFrame(System.nanoTime())
                }
                if (!paused) scheduleFrame()
            } catch (t: Throwable) {
                Log.e(TAG, "GL shader init error; scheduling recovery", t)
                eglReady = false
                renderer.release()
                destroyEgl()
                scheduleRecovery()
            }
        }

        private fun scheduleRecovery() {
            if (stopped) return
            recoveryAttempts++
            if (recoveryAttempts > 5) {
                Log.e(TAG, "EGL recovery exceeded 5 attempts; pausing until surface reset")
                return
            }
            val delayMs = 250L * recoveryAttempts
            Log.w(TAG, "Scheduling EGL recovery attempt $recoveryAttempts/5 in ${delayMs}ms")
            handler.postDelayed({ if (!stopped) initializePipeline() }, delayMs)
        }

        private fun scheduleFrame() {
            if (stopped || paused || !eglReady || frameScheduled) return
            choreographer?.postFrameCallback(this)
            frameScheduled = true
        }

        private fun unscheduleFrame() {
            if (frameScheduled) {
                choreographer?.removeFrameCallback(this)
                frameScheduled = false
            }
        }

        private fun renderAndSwapSingleFrame(frameTimeNanos: Long): Boolean {
            val surface = holder.surface
            if (surface == null || !surface.isValid) {
                eglReady = false
                scheduleRecovery()
                return false
            }
            return try {
                val tStartNs = System.nanoTime()
                renderer.drawFrame()
                if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                    val err = EGL14.eglGetError()
                    if (err == EGL14.EGL_CONTEXT_LOST ||
                        err == EGL14.EGL_BAD_CONTEXT ||
                        err == EGL14.EGL_BAD_SURFACE
                    ) {
                        Log.w(TAG, "EGL swap error 0x${err.toString(16)}; auto-recovering EGL context")
                        eglReady = false
                        scheduleRecovery()
                        return false
                    }
                } else {
                    val workMs = (System.nanoTime() - tStartNs) / 1_000_000f
                    val intervalMs = if (lastRenderedNs != 0L) (frameTimeNanos - lastRenderedNs) / 1_000_000f else 0f
                    if (renderer.recordFrameTiming(workMs, intervalMs, currentTargetFps)) {
                        onQualityChanged(renderer.currentAtmosLevel)
                    }
                    lastRenderedNs = frameTimeNanos
                    recoveryAttempts = 0
                }
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Wallpaper GL frame error; auto-recovering", t)
                eglReady = false
                scheduleRecovery()
                false
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            if (stopped || paused || !eglReady) return

            if (lastRenderedNs != 0L && (frameTimeNanos - lastRenderedNs) < minFrameIntervalNs) {
                scheduleFrame()
                return
            }

            if (renderAndSwapSingleFrame(frameTimeNanos)) {
                scheduleFrame()
            }
        }

        private fun initEgl(): Boolean {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

            // Explicitly disable depth/stencil/MSAA buffers (saves ~10MB GPU tile/VRAM at 1080x2404)
            fun chooseCfg(renderableType: Int): EGLConfig? {
                val attribs = intArrayOf(
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_DEPTH_SIZE, 0,
                    EGL14.EGL_STENCIL_SIZE, 0,
                    EGL14.EGL_SAMPLE_BUFFERS, 0,
                    EGL14.EGL_RENDERABLE_TYPE, renderableType,
                    EGL14.EGL_NONE
                )
                val configs = arrayOfNulls<EGLConfig>(1)
                val numCfg = IntArray(1)
                return if (EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numCfg, 0) && numCfg[0] > 0) {
                    configs[0]
                } else {
                    null
                }
            }
            val cfg = chooseCfg(EGLExt.EGL_OPENGL_ES3_BIT_KHR)
                ?: chooseCfg(EGL14.EGL_OPENGL_ES2_BIT)
                ?: return false

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, cfg, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) return false

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, cfg, holder, surfAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) return false

            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return false
            EGL14.eglSwapInterval(eglDisplay, 1)
            return true
        }

        private fun destroyEgl() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }
    }
}

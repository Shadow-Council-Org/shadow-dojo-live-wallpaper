package com.shadowcouncildojo.livewallpaper

import android.app.WallpaperColors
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
import android.os.PowerManager
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder

/**
 * Native Android Live WallpaperService running dedicated EGL14 OpenGL ES 3.0 rendering.
 * Pauses GPU work and unregisters sensors completely whenever hidden or screen-off.
 */
class DojoWallpaperService : WallpaperService() {

    companion object {
        private const val TAG = "DojoWallpaperService"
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

        private var renderThread: EglRenderThread? = null
        private var surfaceReady = false
        private var engineVisible = false
        @Volatile
        private var powerSaveMode = false
        private var powerSaveReceiverRegistered = false

        private val powerSaveReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refreshPowerSaveMode()
            }
        }

        private fun refreshPowerSaveMode() {
            val ps = powerManager.isPowerSaveMode
            powerSaveMode = ps
            renderThread?.setPowerSaveMode(ps)
            applySurfaceFrameRateHint(surfaceHolder, ps)
        }

        private fun applySurfaceFrameRateHint(holder: SurfaceHolder?, powerSave: Boolean) {
            val surface = holder?.surface ?: return
            if (!surface.isValid) return
            val targetFps = if (powerSave) 30f else 60f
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
            renderer.settings = SettingsStore.load(applicationContext)
            SettingsStore.prefs(applicationContext).registerOnSharedPreferenceChangeListener(this)
            powerSaveMode = powerManager.isPowerSaveMode
            val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                applicationContext.registerReceiver(powerSaveReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                applicationContext.registerReceiver(powerSaveReceiver, filter)
            }
            powerSaveReceiverRegistered = true
        }

        override fun onComputeColors(): WallpaperColors {
            // Harmonizes Pixel Material You lock-screen clock & system accents with Shadow Council Dojo
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                WallpaperColors(
                    Color.valueOf(0xFF7B2FF7.toInt()),
                    Color.valueOf(0xFF140826.toInt()),
                    Color.valueOf(0xFF12E0B0.toInt()),
                    WallpaperColors.HINT_SUPPORTS_DARK_TEXT.inv() and WallpaperColors.HINT_SUPPORTS_DARK_THEME
                )
            } else {
                WallpaperColors(
                    Color.valueOf(0xFF7B2FF7.toInt()),
                    Color.valueOf(0xFF140826.toInt()),
                    Color.valueOf(0xFF12E0B0.toInt())
                )
            }
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            surfaceReady = true
            applySurfaceFrameRateHint(holder, powerSaveMode)
            startRenderThread(holder)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            renderThread?.resize(width, height)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            if (visible == engineVisible) return
            engineVisible = visible
            if (visible) {
                refreshPowerSaveMode()
                renderer.settings = SettingsStore.load(applicationContext)
                registerTiltSensor()
            } else {
                unregisterTiltSensor()
            }
            renderThread?.setPaused(!visible)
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
                isVisible = engineVisible
            )
            renderer.sim.setSwipe(effective)
        }

        override fun onTouchEvent(event: MotionEvent) {
            super.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                renderer.onTouchDown(event.x, event.y)
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            surfaceReady = false
            unregisterTiltSensor()
            stopRenderThread()
        }

        override fun onDestroy() {
            super.onDestroy()
            SettingsStore.prefs(applicationContext).unregisterOnSharedPreferenceChangeListener(this)
            if (powerSaveReceiverRegistered) {
                runCatching { applicationContext.unregisterReceiver(powerSaveReceiver) }
                powerSaveReceiverRegistered = false
            }
            unregisterTiltSensor()
            stopRenderThread()
        }

        override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
            if (sp != null) {
                val updated = SettingsStore.loadFrom(sp)
                val prevGyro = renderer.settings.gyroParallax
                renderer.settings = updated
                if (engineVisible && updated.gyroParallax != prevGyro) {
                    if (updated.gyroParallax) registerTiltSensor() else unregisterTiltSensor()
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
            // Prefer GAME_ROTATION_VECTOR (IMU gyro+accel fusion, zero magnetometer drift/jumps)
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
                    tiltTracker.updateQuaternion(quatBuf[0], quatBuf[1], quatBuf[2], quatBuf[3], dtSec)
                }
                else -> {
                    tiltTracker.updateGravity(event.values[0], event.values[1], event.values[2], dtSec)
                }
            }
            renderer.sim.setTiltTarget(tiltTracker.tiltX, tiltTracker.tiltY)
            if (!loggedFirstSensorSample) {
                loggedFirstSensorSample = true
                Log.i(TAG, "First tilt sensor sample received type=${event.sensor.type}")
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

        private fun startRenderThread(holder: SurfaceHolder) {
            stopRenderThread()
            val t = EglRenderThread(holder, renderer, powerSaveMode).apply {
                setPaused(!engineVisible)
                start()
            }
            renderThread = t
        }

        private fun stopRenderThread() {
            renderThread?.requestStop()
            renderThread = null
        }
    }

    private class EglRenderThread(
        private val holder: SurfaceHolder,
        private val renderer: DojoShaderRenderer,
        initialPowerSave: Boolean
    ) : Thread("DojoWallpaperGL") {

        private val lock = Object()
        private var running = true
        private var paused = true
        @Volatile
        private var powerSaveMode = initialPowerSave
        private var pendingW = 0
        private var pendingH = 0
        private var sizeDirty = false

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        fun setPowerSaveMode(ps: Boolean) {
            powerSaveMode = ps
        }

        fun setPaused(p: Boolean) {
            synchronized(lock) {
                paused = p
                if (!p) {
                    renderer.resetClock()
                    lock.notifyAll()
                }
            }
        }

        fun resize(w: Int, h: Int) {
            synchronized(lock) {
                pendingW = w
                pendingH = h
                sizeDirty = true
                lock.notifyAll()
            }
        }

        fun requestStop() {
            synchronized(lock) {
                running = false
                lock.notifyAll()
            }
            try {
                join(1500)
            } catch (_: InterruptedException) {
            }
        }

        override fun run() {
            if (!initEgl()) {
                Log.e(TAG, "Failed to initialize EGL14 OpenGL ES 3.0")
                return
            }
            try {
                renderer.onGlCreated()
                val rect = holder.surfaceFrame
                if (rect.width() > 0 && rect.height() > 0) {
                    renderer.onResize(rect.width(), rect.height())
                }

                var nextFrameDeadlineNs = System.nanoTime()

                while (true) {
                    var w = 0
                    var h = 0
                    var doResize = false
                    var keepRunning = true
                    var resumed = false

                    synchronized(lock) {
                        while (running && paused) {
                            resumed = true
                            try {
                                lock.wait()
                            } catch (_: InterruptedException) {
                                running = false
                            }
                        }
                        if (!running) {
                            keepRunning = false
                        } else if (sizeDirty) {
                            w = pendingW
                            h = pendingH
                            doResize = true
                            sizeDirty = false
                        }
                    }

                    if (!keepRunning) break
                    if (resumed) {
                        nextFrameDeadlineNs = System.nanoTime()
                    }

                    if (doResize && w > 0 && h > 0) {
                        renderer.onResize(w, h)
                    }

                    renderer.drawFrame()
                    if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                        val err = EGL14.eglGetError()
                        if (err == EGL14.EGL_CONTEXT_LOST) {
                            Log.w(TAG, "EGL context lost; exiting loop cleanly")
                            break
                        }
                    }

                    // Drift-free adaptive deadline pacing (0 Binder IPCs/frame; 60fps normal / 30fps Battery Saver)
                    val periodNs = if (powerSaveMode) 33_333_333L else 16_666_667L
                    val nowNs = System.nanoTime()
                    nextFrameDeadlineNs += periodNs
                    if (nextFrameDeadlineNs < nowNs) {
                        nextFrameDeadlineNs = nowNs
                    } else {
                        val sleepNs = nextFrameDeadlineNs - nowNs
                        if (sleepNs > 1_000_000L) {
                            try {
                                sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
                            } catch (_: InterruptedException) {
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Wallpaper GL loop error", t)
            } finally {
                renderer.release()
                destroyEgl()
            }
        }

        private fun initEgl(): Boolean {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

            // Explicitly disable depth/stencil/MSAA buffers (saves ~10MB GPU tile/VRAM at 1080x2404)
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 0,
                EGL14.EGL_STENCIL_SIZE, 0,
                EGL14.EGL_SAMPLE_BUFFERS, 0,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numCfg = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numCfg, 0) || numCfg[0] == 0) {
                return false
            }
            val cfg = configs[0] ?: return false

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, cfg, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) return false

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, cfg, holder, surfAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) return false

            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return false
            // Lock EGL buffer swap cleanly to SurfaceFlinger VSync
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

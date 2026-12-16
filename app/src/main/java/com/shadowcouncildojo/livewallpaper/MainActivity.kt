package com.shadowcouncildojo.livewallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

private val DojoColors = darkColorScheme(
    primary = Color(0xFF7B2FF7),
    secondary = Color(0xFFE63946),
    background = Color(0xFF0A0A0F),
    surface = Color(0xFF14141F),
    onPrimary = Color.White,
    onBackground = Color(0xFFF4F4F5),
    onSurface = Color(0xFFF4F4F5)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = DojoColors) {
                Surface(modifier = Modifier.fillMaxSize(), color = DojoColors.background) {
                    DojoSettingsScreen(
                        lifecycle = lifecycle,
                        onApplyWallpaper = { launchWallpaperPicker() }
                    )
                }
            }
        }
    }

    private fun launchWallpaperPicker() {
        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this@MainActivity, DojoWallpaperService::class.java)
            )
        }
        runCatching { startActivity(intent) }.onFailure {
            startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
        }
    }
}

@Composable
private fun DojoSettingsScreen(lifecycle: Lifecycle, onApplyWallpaper: () -> Unit) {
    val context = LocalContext.current
    var cfg by remember { mutableStateOf(SettingsStore.load(context)) }
    val renderer = remember { DojoShaderRenderer(context.applicationContext) }

    fun update(next: WallpaperSettings) {
        val clamped = next.clamped()
        cfg = clamped
        renderer.settings = clamped
        SettingsStore.save(context, clamped)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "SHADOW COUNCIL DOJO",
                    color = Color(0xFFA855F7),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp
                )
                Text(
                    text = "Aurora Oni Live Wallpaper",
                    color = Color(0xFFF4F4F5),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            OutlinedButton(
                onClick = { update(WallpaperSettings.DEFAULT) },
                border = BorderStroke(1.dp, Color(0xFF2E2E42)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Reset", color = Color(0xFFD4D4D8), fontSize = 12.sp)
            }
        }

        // Live OpenGL ES 3.0 Preview Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(340.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .aspectRatio(9f / 19.5f)
                    .clip(RoundedCornerShape(24.dp))
                    .border(1.5.dp, Color(0xFF3B2466), RoundedCornerShape(24.dp))
                    .background(Color(0xFF050508))
            ) {
                LiveGlPreview(renderer = renderer, settings = cfg, lifecycle = lifecycle)
            }
        }

        // Primary CTA
        Button(
            onClick = onApplyWallpaper,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7B2FF7))
        ) {
            Text(
                text = "Set as Live Wallpaper",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
        }

        // Presets
        SectionCard("PRESETS") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PresetChip("Dojo Default", Modifier.weight(1f)) { update(WallpaperSettings.PRESET_BALANCED) }
                PresetChip("Satsui", Modifier.weight(1f)) { update(WallpaperSettings.PRESET_SHUN_GOKU_SATSU) }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PresetChip("Aurora", Modifier.weight(1f)) { update(WallpaperSettings.PRESET_AURORA_SANCTUARY) }
                PresetChip("AMOLED", Modifier.weight(1f)) { update(WallpaperSettings.PRESET_AMOLED_STEALTH) }
            }
        }

        // Shader Sliders
        SectionCard("LIVE GLSL PARAMETERS") {
            ShaderSlider("Aurora Borealis Intensity", cfg.aurora, 0f..1.50f) { update(cfg.copy(aurora = it)) }
            ShaderSlider("Aurora Teal-Violet Blend", cfg.auroraTeal, 0f..1.00f) { update(cfg.copy(auroraTeal = it)) }
            ShaderSlider("Aurora Mask Crispness", cfg.maskCrispness, 0.20f..1.50f) { update(cfg.copy(maskCrispness = it)) }
            ShaderSlider("Aurora Curtain Ray Reach", cfg.rayReach, 0f..2.00f) { update(cfg.copy(rayReach = it)) }
            ShaderSlider("Smokey Shader Density", cfg.smoke, 0f..1.50f) { update(cfg.copy(smoke = it)) }
            ShaderSlider("Background Satsui Aura", cfg.satsui, 0f..1.50f) { update(cfg.copy(satsui = it)) }
            ShaderSlider("Dojo Mask Scale", cfg.maskScale, 0.55f..1.45f) { update(cfg.copy(maskScale = it)) }
            ShaderSlider("Mask Vertical Position", cfg.maskY, 0.32f..0.64f) { update(cfg.copy(maskY = it)) }
            ShaderSlider("Eye Glow Intensity", cfg.eyeGlow, 0f..1.50f) { update(cfg.copy(eyeGlow = it)) }
        }

        // Toggles
        SectionCard("ATMOSPHERE & SENSORS") {
            ToggleRow("Website Drifting Leaves", cfg.showLeaves) { update(cfg.copy(showLeaves = it)) }
            ToggleRow("Satsui Rising Embers", cfg.showEmbers) { update(cfg.copy(showEmbers = it)) }
            ToggleRow("Gyro Tilt Parallax", cfg.gyroParallax) { update(cfg.copy(gyroParallax = it)) }
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun LiveGlPreview(renderer: DojoShaderRenderer, settings: WallpaperSettings, lifecycle: Lifecycle) {
    val context = LocalContext.current
    renderer.settings = settings
    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    // 1. Bind GLSurfaceView strictly to foreground lifecycle (never paused by toggling settings)
    DisposableEffect(lifecycle) {
        val glObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> glViewRef?.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(glObserver)
        onDispose {
            lifecycle.removeObserver(glObserver)
            glViewRef?.onPause()
        }
    }

    // 2. Bind gyro sensor strictly to foreground lifecycle + gyroParallax toggle
    DisposableEffect(lifecycle, settings.gyroParallax) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val tracker = GyroTiltTracker()
        val quatBuf = FloatArray(4)
        var lastNs = 0L
        var sensorActive = false
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val dtSec = if (lastNs == 0L) 0f else ((event.timestamp - lastNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
                lastNs = event.timestamp
                when (event.sensor.type) {
                    Sensor.TYPE_GAME_ROTATION_VECTOR,
                    Sensor.TYPE_ROTATION_VECTOR -> {
                        SensorManager.getQuaternionFromVector(quatBuf, event.values)
                        tracker.updateQuaternion(quatBuf[0], quatBuf[1], quatBuf[2], quatBuf[3], dtSec)
                    }
                    else -> tracker.updateGravity(event.values[0], event.values[1], event.values[2], dtSec)
                }
                renderer.sim.setTiltTarget(tracker.tiltX, tracker.tiltY)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        fun startSensor() {
            if (!settings.gyroParallax || sensor == null || sensorActive) return
            tracker.reset()
            lastNs = 0L
            sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            sensorActive = true
        }

        fun stopSensor() {
            if (sensorActive) {
                sm.unregisterListener(listener)
                sensorActive = false
            }
            renderer.sim.setTiltTarget(0f, 0f)
        }

        val sensorObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> startSensor()
                Lifecycle.Event.ON_PAUSE -> stopSensor()
                else -> Unit
            }
        }
        lifecycle.addObserver(sensorObserver)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            startSensor()
        } else {
            stopSensor()
        }

        onDispose {
            lifecycle.removeObserver(sensorObserver)
            stopSensor()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            GLSurfaceView(ctx).apply {
                setEGLContextClientVersion(3)
                setEGLConfigChooser(8, 8, 8, 8, 0, 0)
                setRenderer(object : GLSurfaceView.Renderer {
                    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                        renderer.onGlCreated()
                    }
                    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
                        renderer.onResize(width, height)
                    }
                    override fun onDrawFrame(gl: GL10?) {
                        renderer.drawFrame()
                    }
                })
                renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                setOnTouchListener { _, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        renderer.onTouchDown(ev.x, ev.y)
                    }
                    true
                }
                glViewRef = this
            }
        }
    )
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF14141F))
            .border(1.dp, Color(0xFF27273A), RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        Text(
            text = title,
            color = Color(0xFFA1A1AA),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.4.sp
        )
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun PresetChip(label: String, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(38.dp),
        border = BorderStroke(1.dp, Color(0xFF3A2D5C)),
        shape = RoundedCornerShape(10.dp)
    ) {
        Text(label, color = Color(0xFFE9D5FF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ShaderSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, color = Color(0xFFF4F4F5), fontSize = 13.sp)
            Text("${(value * 100f).roundToInt()}%", color = Color(0xFFA855F7), fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFFA855F7),
                activeTrackColor = Color(0xFF7B2FF7),
                inactiveTrackColor = Color(0xFF27273A)
            )
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color(0xFFF4F4F5), fontSize = 13.sp)
        Switch(
            checked = checked,
            onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Color(0xFF7B2FF7)
            )
        )
    }
}

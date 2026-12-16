package com.shadowcouncildojo.livewallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * Shared OpenGL ES 3.0 renderer backing both the native WallpaperService (EGL14)
 * and the zero-dependency Android Settings preview (GLSurfaceView).
 */
class DojoShaderRenderer(private val context: Context) {

    companion object {
        private const val TAG = "DojoShaderRenderer"
    }

    val sim = DojoSimState(nextStarIntervalProvider = { 11f + Random.nextFloat() * 10f })

    @Volatile
    var settings: WallpaperSettings = SettingsStore.load(context)

    private var program = 0
    private var vao = 0
    private var vbo = 0
    private val textures = IntArray(4)
    private var width = 1
    private var height = 1
    private var resDirty = true
    private var lastUploadedSettings: WallpaperSettings? = null
    private var lastFrameNs = 0L
    private var initialized = false

    // Uniform locations
    private var uRes = -1
    private var uTime = -1
    private var uSwipe = -1
    private var uZoom = -1
    private var uTilt = -1
    private var uSatsui = -1
    private var uAurora = -1
    private var uAuroraTeal = -1
    private var uSmoke = -1
    private var uMaskScale = -1
    private var uMaskY = -1
    private var uMaskDarken = -1
    private var uMaskFx = -1
    private var uEyeGlow = -1
    private var uSurge = -1
    private var uSurgeOrigin = -1
    private var uStarPhase = -1
    private var uShowLeaves = -1
    private var uShowEmbers = -1
    private var uAmoled = -1

    fun onGlCreated(contextRecreated: Boolean = false) {
        if (contextRecreated) {
            initialized = false
            program = 0
            vao = 0
            vbo = 0
            textures.fill(0)
        } else {
            release()
        }
        val vertSrc = readRawText(R.raw.dojo_vert)
        val fragSrc = readRawText(R.raw.dojo_frag)

        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)

        program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            program = 0
            throw RuntimeException("GLSL link failed: $log")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)

        val vaos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        vao = vaos[0]
        GLES30.glBindVertexArray(vao)

        // Explicit 24-byte fullscreen-triangle VBO ensures universal ES 3.0 compliance
        // across drivers that ignore attributeless gl_VertexID draws (e.g., SwiftShader/ANGLE/PowerVR).
        val vbos = IntArray(1)
        GLES30.glGenBuffers(1, vbos, 0)
        vbo = vbos[0]
        val triData = ByteBuffer.allocateDirect(6 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f))
            position(0)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 6 * 4, triData, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 2 * 4, 0)

        GLES30.glUseProgram(program)
        uRes = GLES30.glGetUniformLocation(program, "uRes")
        uTime = GLES30.glGetUniformLocation(program, "uTime")
        uSwipe = GLES30.glGetUniformLocation(program, "uSwipe")
        uZoom = GLES30.glGetUniformLocation(program, "uZoom")
        uTilt = GLES30.glGetUniformLocation(program, "uTilt")
        uSatsui = GLES30.glGetUniformLocation(program, "uSatsui")
        uAurora = GLES30.glGetUniformLocation(program, "uAurora")
        uAuroraTeal = GLES30.glGetUniformLocation(program, "uAuroraTeal")
        uSmoke = GLES30.glGetUniformLocation(program, "uSmoke")
        uMaskScale = GLES30.glGetUniformLocation(program, "uMaskScale")
        uMaskY = GLES30.glGetUniformLocation(program, "uMaskY")
        uMaskDarken = GLES30.glGetUniformLocation(program, "uMaskDarken")
        uMaskFx = GLES30.glGetUniformLocation(program, "uMaskFx")
        uEyeGlow = GLES30.glGetUniformLocation(program, "uEyeGlow")
        uSurge = GLES30.glGetUniformLocation(program, "uSurge")
        uSurgeOrigin = GLES30.glGetUniformLocation(program, "uSurgeOrigin")
        uStarPhase = GLES30.glGetUniformLocation(program, "uStarPhase")
        uShowLeaves = GLES30.glGetUniformLocation(program, "uShowLeaves")
        uShowEmbers = GLES30.glGetUniformLocation(program, "uShowEmbers")
        uAmoled = GLES30.glGetUniformLocation(program, "uAmoled")

        val uBackdrop = GLES30.glGetUniformLocation(program, "uBackdrop")
        val uMask = GLES30.glGetUniformLocation(program, "uMask")
        val uLeaf = GLES30.glGetUniformLocation(program, "uLeaf")
        val uNoise = GLES30.glGetUniformLocation(program, "uNoise")

        GLES30.glGenTextures(4, textures, 0)
        // Reuse a single direct staging buffer across all 4 uploads to halve peak native heap spike
        var scratchBuf: ByteBuffer? = null
        scratchBuf = uploadUnpremultipliedRawTexture(textures[0], 0, R.raw.dojo_backdrop_rgba, scratchBuf)
        scratchBuf = uploadUnpremultipliedRawTexture(textures[1], 1, R.raw.dojo_white_mask, scratchBuf)
        scratchBuf = uploadUnpremultipliedRawTexture(textures[2], 2, R.raw.dojo_leaf, scratchBuf)
        uploadNoiseLutTexture(textures[3], 3, scratchBuf)

        GLES30.glUniform1i(uBackdrop, 0)
        GLES30.glUniform1i(uMask, 1)
        GLES30.glUniform1i(uLeaf, 2)
        GLES30.glUniform1i(uNoise, 3)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DITHER)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glBindVertexArray(vao)
        resDirty = true
        lastUploadedSettings = null
        lastFrameNs = System.nanoTime()
        initialized = true
        val glErr = GLES30.glGetError()
        if (glErr != GLES30.GL_NO_ERROR) {
            Log.w(TAG, "GLES30 error during init: 0x${glErr.toString(16)}")
        }
        Log.i(TAG, "OpenGL ES 3.0 Dojo shader initialized cleanly (4 textures bound, RG8 noise LUT active)")
    }

    fun onResize(w: Int, h: Int) {
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
        resDirty = true
        GLES30.glViewport(0, 0, width, height)
    }

    fun onTouchDown(xPx: Float, yPx: Float) {
        if (!xPx.isFinite() || !yPx.isFinite()) return
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val aspect = w / h
        val ax = ((xPx / w) - 0.5f) * aspect
        val ay = (1.0f - (yPx / h)) - 0.5f
        sim.triggerSurge(ax, ay)
    }

    fun onUnlockFlare() {
        sim.triggerUnlockFlare()
    }

    fun drawFrame() {
        if (!initialized || program == 0) return

        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else (nowNs - lastFrameNs) / 1_000_000_000f
        lastFrameNs = nowNs

        val cfg = settings
        sim.step(dt, cfg.gyroParallax)

        // Dedicated EGL context keeps program, VAO, and texture units bound; only upload dirty state
        if (resDirty) {
            GLES30.glViewport(0, 0, width, height)
            GLES30.glUniform2f(uRes, width.toFloat(), height.toFloat())
            resDirty = false
        }

        if (cfg !== lastUploadedSettings) {
            GLES30.glUniform1f(uSatsui, cfg.satsui)
            GLES30.glUniform1f(uAurora, cfg.aurora)
            GLES30.glUniform1f(uAuroraTeal, cfg.auroraTeal)
            GLES30.glUniform1f(uSmoke, cfg.smoke)
            GLES30.glUniform1f(uMaskScale, cfg.maskScale)
            GLES30.glUniform1f(uMaskY, cfg.maskY)
            GLES30.glUniform1f(uMaskDarken, cfg.maskCrispness)
            GLES30.glUniform1f(uMaskFx, cfg.rayReach)
            GLES30.glUniform1f(uEyeGlow, cfg.eyeGlow)
            GLES30.glUniform1f(uShowLeaves, if (cfg.showLeaves) 1.0f else 0.0f)
            GLES30.glUniform1f(uShowEmbers, if (cfg.showEmbers) 1.0f else 0.0f)
            GLES30.glUniform1f(uAmoled, cfg.amoled)
            lastUploadedSettings = cfg
        }

        // Dynamic per-frame uniforms only (7 JNI calls instead of 20)
        val pStrength = cfg.parallaxStrength
        GLES30.glUniform1f(uTime, sim.simTime)
        GLES30.glUniform1f(uSwipe, sim.swipeCur)
        GLES30.glUniform1f(uZoom, sim.zoomCur)
        GLES30.glUniform2f(uTilt, sim.tiltCurX * pStrength, sim.tiltCurY * pStrength)
        GLES30.glUniform1f(uSurge, sim.surge)
        GLES30.glUniform2f(uSurgeOrigin, sim.surgeOriginX, sim.surgeOriginY)
        GLES30.glUniform1f(uStarPhase, sim.starPhase)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    fun resetClock() {
        lastFrameNs = System.nanoTime()
    }

    fun release() {
        initialized = false
        if (program != 0) {
            GLES30.glDeleteProgram(program)
            program = 0
        }
        if (vao != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
            vao = 0
        }
        if (vbo != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
            vbo = 0
        }
        if (textures[0] != 0) {
            GLES30.glDeleteTextures(textures.size, textures, 0)
            textures.fill(0)
        }
    }

    private fun readRawText(resId: Int): String =
        context.resources.openRawResource(resId).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun compileShader(type: Int, src: String): Int {
        val sh = GLES30.glCreateShader(type)
        GLES30.glShaderSource(sh, src)
        GLES30.glCompileShader(sh)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(sh)
            GLES30.glDeleteShader(sh)
            throw RuntimeException("GLSL compile error (type=$type): $log")
        }
        return sh
    }

    /**
     * Loads raw WebP strictly UNPREMULTIPLIED so alpha=0 silhouette pixels preserve their exact RGB values
     * and packed RGB channels (stencil/eyes/height) stay bit-exact.
     */
    private fun uploadUnpremultipliedRawTexture(
        texId: Int,
        unit: Int,
        resId: Int,
        reusableBuf: ByteBuffer?
    ): ByteBuffer {
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPremultiplied = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = context.resources.openRawResource(resId).use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        } ?: throw RuntimeException("Failed to decode raw texture resId=$resId")

        val buf = if (reusableBuf != null && reusableBuf.capacity() >= bmp.byteCount) {
            reusableBuf.clear()
            reusableBuf
        } else {
            ByteBuffer.allocateDirect(bmp.byteCount).order(ByteOrder.nativeOrder())
        }

        try {
            bmp.copyPixelsToBuffer(buf)
            buf.flip()

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA8,
                bmp.width,
                bmp.height,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                buf
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        } finally {
            bmp.recycle()
        }
        return buf
    }

    /**
     * Deterministically generates a 256x256 tileable RG8 value-noise LUT (128 KB VRAM, 0 bytes APK)
     * so GPU bilinear hardware evaluates two independent smooth-noise channels in a single texture tap.
     */
    private fun uploadNoiseLutTexture(texId: Int, unit: Int, reusableBuf: ByteBuffer?) {
        val n = 256
        val base = ByteArray(n * n)
        for (y in 0 until n) {
            for (x in 0 until n) {
                var px = (x * 0.1031) % 1.0
                var py = (y * 0.1031) % 1.0
                if (px < 0.0) px += 1.0
                if (py < 0.0) py += 1.0
                var pz = px
                val d = px * (py + 33.33) + py * (pz + 33.33) + pz * (px + 33.33)
                px += d; py += d; pz += d
                var h = ((px + py) * pz) % 1.0
                if (h < 0.0) h += 1.0
                base[y * n + x] = (h * 255.99).toInt().coerceIn(0, 255).toByte()
            }
        }
        val needed = n * n * 2
        val buf = if (reusableBuf != null && reusableBuf.capacity() >= needed) {
            reusableBuf.clear()
            reusableBuf
        } else {
            ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
        }
        for (y in 0 until n) {
            val y2 = (y + 17) and 255
            val row1 = y * n
            val row2 = y2 * n
            for (x in 0 until n) {
                buf.put(base[row1 + x])
                buf.put(base[row2 + ((x + 37) and 255)])
            }
        }
        buf.flip()

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RG8,
            n,
            n,
            0,
            GLES30.GL_RG,
            GLES30.GL_UNSIGNED_BYTE,
            buf
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
    }
}

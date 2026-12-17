package com.shadowcouncildojo.livewallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Shared 3-pass Potato-Proof OpenGL ES 3.0 renderer backing both WallpaperService (EGL14)
 * and the zero-dependency Android Settings preview (GLSurfaceView).
 *
 * Pass 1 (Adaptive Half-Res MRT FBO — dojo_atmos_frag.glsl, optionally half-rate amortized):
 *   Renders smooth low-frequency volumetric atmosphere (ambient aurora, Satsui aura, rising smoke,
 *   zero-trig phasor aurora ray march) into 3xRGBA8 MRT attachments (96 bpp inside Mali 128-bit tile RAM).
 *
 * Pass 2 (Zero-Loop Native/DPU-Scaled Composite — dojo_frag.glsl):
 *   Zero loops, zero hash functions, zero per-pixel divisions, zero vignette sqrt(). Composites crisp
 *   Dojo Sanctuary backdrop, Oni mask stencil & eyes, ACES filmic tone map, and IGN anti-banding dither
 *   using ARM Mali TBDR fast tile-clear (zero previous-frame DRAM readback).
 *
 * Pass 3 (Batched Hardware Particle Quads — dojo_sprite_vert/frag.glsl):
 *   Draws twinkling stars, drifting dark leaves, and rising Satsui embers as tiny hardware-blended
 *   quads covering < 3.5% of screen pixels instead of running per-pixel loops across 100% of screen.
 */
class DojoShaderRenderer(private val context: Context) {

    companion object {
        private const val TAG = "DojoShaderRenderer"
        private const val MAX_STARS = 180
        private const val EMBER_COUNT = 20
        private const val LEAF_COUNT = 6
        private const val MAX_QUADS = MAX_STARS + EMBER_COUNT + LEAF_COUNT
        private const val VERTS_PER_QUAD = 6
        private const val FLOATS_PER_VERT = 8 // ndcX, ndcY, localX, localY, r, g, b, a (32 B cache-aligned)
        private const val MAX_SPRITE_FLOATS = MAX_QUADS * VERTS_PER_QUAD * FLOATS_PER_VERT

        private val ATMOS_ATTACHMENTS = intArrayOf(
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_COLOR_ATTACHMENT1,
            GLES30.GL_COLOR_ATTACHMENT2
        )

        private fun hash12Cpu(px: Double, py: Double): Float {
            var x = (px * 0.1031) % 1.0
            var y = (py * 0.1031) % 1.0
            if (x < 0.0) x += 1.0
            if (y < 0.0) y += 1.0
            var z = x
            val d = x * (y + 33.33) + y * (z + 33.33) + z * (x + 33.33)
            x += d
            y += d
            z += d
            var h = ((x + y) * z) % 1.0
            if (h < 0.0) h += 1.0
            return h.toFloat()
        }

        private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /**
         * Pure deterministic mask UV linear transform matching original shader framing bit-for-bit:
         * maskCenterUv = (0.5 - tiltX * 0.018, 1.0 - maskY + tiltY * 0.014)
         * Returns [scaleX, offX, scaleY, offY] such that maskUv = uv * (scaleX, scaleY) + (offX, offY).
         */
        internal fun computeMaskTransform(
            aspect: Float,
            maskScale: Float,
            maskY: Float,
            zoom: Float,
            tiltX: Float,
            tiltY: Float,
            out: FloatArray
        ) {
            val safeAspect = aspect.coerceAtLeast(0.1f)
            val maskCenterX = 0.5f - tiltX * 0.018f
            val maskCenterY = 1.0f - maskY + tiltY * 0.014f
            val maskH = min(0.385f * maskScale * (1.0f - zoom * 0.035f), (0.96f * safeAspect) / 0.7311828f)
                .coerceAtLeast(0.05f)
            val maskW = (maskH * 0.7311828f).coerceAtLeast(0.05f)
            val sx = safeAspect / maskW
            val ox = 0.5f - maskCenterX * sx
            val sy = -1.0f / maskH
            val oy = 0.5f + maskCenterY / maskH
            out[0] = sx
            out[1] = ox
            out[2] = sy
            out[3] = oy
        }
    }

    val sim = DojoSimState(nextStarIntervalProvider = { 11f + Random.nextFloat() * 10f })

    @Volatile
    var settings: WallpaperSettings = SettingsStore.load(context)

    @Volatile
    var gpuTier: GpuPerformanceTier = GpuPerformanceTier.FLAGSHIP
        private set

    private val governor = AdaptivePerfGovernor(GpuPerformanceTier.FLAGSHIP)

    val currentAtmosLevel: AtmosQualityLevel
        get() = governor.currentLevel

    var atmosWidth: Int = 1
        private set
    var atmosHeight: Int = 1
        private set

    // GL handles
    private var atmosProgram = 0
    private var program = 0
    private var spriteProgram = 0
    private var vao = 0
    private var vbo = 0
    private var spriteVao = 0
    private var spriteVbo = 0
    private var atmosFbo = 0
    private val textures = IntArray(4)
    private val atmosTex = IntArray(3)
    private val singleIntBuf = IntArray(1)

    // Viewport, FBO & temporal cadence state
    private var width = 1
    private var height = 1
    private var resDirty = true
    private var fboDirty = true
    private var fboAllocated = false
    private var qualityDirty = true
    private var atmosFrameCounter = 0
    private var lastAtmosSettings: WallpaperSettings? = null
    private var lastCompositeSettings: WallpaperSettings? = null
    private var lastFrameNs = 0L
    private var initialized = false

    // Reusable zero-allocation CPU math & sprite staging buffers
    private val bgXformBuf = FloatArray(4)
    private val maskXformBuf = FloatArray(4)
    private val starBaseX = FloatArray(MAX_STARS) { i -> hash12Cpu(i.toDouble(), 5.31) }
    private val starBaseY = FloatArray(MAX_STARS) { i -> 0.33f + hash12Cpu(i.toDouble(), 14.77) * 0.65f }
    private val starSpeed = FloatArray(MAX_STARS) { i -> 1.5f + hash12Cpu(i.toDouble(), 29.13) * 3.8f }
    private val starPhase = FloatArray(MAX_STARS) { i -> hash12Cpu(i.toDouble(), 47.89) * 62.0f }
    private val starBright = FloatArray(MAX_STARS) { i -> 0.5f + 0.5f * hash12Cpu(i.toDouble(), 63.41) }
    private val leafSeed1 = FloatArray(LEAF_COUNT) { i -> hash12Cpu(i.toDouble(), 11.7) }
    private val leafSeed2 = FloatArray(LEAF_COUNT) { i -> hash12Cpu(i.toDouble(), 23.4) }
    private val emberSeed = FloatArray(EMBER_COUNT) { i -> hash12Cpu(i.toDouble(), 3.17) }
    private val emberPhase = FloatArray(EMBER_COUNT) { i -> hash12Cpu(i.toDouble(), 9.41) }
    private val emberXBase = FloatArray(EMBER_COUNT) { i -> (hash12Cpu(i.toDouble(), 1.23) - 0.5f) * 1.15f }
    private val spriteFloats = FloatArray(MAX_SPRITE_FLOATS)
    private val spriteDirectBuf: FloatBuffer = ByteBuffer
        .allocateDirect(MAX_SPRITE_FLOATS * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    // Pass 1 (Atmospheric MRT) uniform locations
    private var aAspect = -1
    private var aTime = -1
    private var aSwipe = -1
    private var aTilt = -1
    private var aMaskXform = -1
    private var aSatsui = -1
    private var aAurora = -1
    private var aAuroraTeal = -1
    private var aSmoke = -1
    private var aMaskFx = -1
    private var aSurge = -1
    private var aSurgeOrigin = -1
    private var aRaySteps = -1
    private var aAuroraCurtains = -1
    private var aFastSmoke = -1
    private var aRayPhasor = -1
    private var aRayExpStep = -1

    // Pass 2 (Zero-Loop Native Composite) uniform locations
    private var uAspect = -1
    private var uTime = -1
    private var uZoom = -1
    private var uSatsui = -1
    private var uAurora = -1
    private var uAuroraTeal = -1
    private var uSmoke = -1
    private var uMaskDarken = -1
    private var uEyeGlow = -1
    private var uSurge = -1
    private var uSurgeOrigin = -1
    private var uStarPhase = -1
    private var uAmoled = -1
    private var uSkipMaskNoise = -1
    private var uBgXform = -1
    private var uMaskXform = -1
    private var uFrameAux = -1

    // Pass 3 (Batched Hardware Sprites) uniform locations
    private var sBgXform = -1
    private var sSpriteKind = -1

    fun onGlCreated(contextRecreated: Boolean = false) {
        if (contextRecreated) {
            initialized = false
            atmosProgram = 0
            program = 0
            spriteProgram = 0
            vao = 0
            vbo = 0
            spriteVao = 0
            spriteVbo = 0
            atmosFbo = 0
            fboAllocated = false
            textures.fill(0)
            atmosTex.fill(0)
        } else {
            release()
        }

        val glRendererName = GLES30.glGetString(GLES30.GL_RENDERER)
        gpuTier = GpuPerformanceTier.classify(glRendererName)
        governor.configureForTier(gpuTier)

        val vertSrc = readRawText(R.raw.dojo_vert)
        atmosProgram = linkProgram(vertSrc, readRawText(R.raw.dojo_atmos_frag))
        program = linkProgram(vertSrc, readRawText(R.raw.dojo_frag))
        spriteProgram = linkProgram(
            readRawText(R.raw.dojo_sprite_vert),
            readRawText(R.raw.dojo_sprite_frag)
        )

        // Fullscreen-triangle VAO + 24-byte VBO (universal ES 3.0 driver compliance)
        GLES30.glGenVertexArrays(1, singleIntBuf, 0)
        vao = singleIntBuf[0]
        GLES30.glBindVertexArray(vao)

        GLES30.glGenBuffers(1, singleIntBuf, 0)
        vbo = singleIntBuf[0]
        val triData = ByteBuffer.allocateDirect(6 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f))
            position(0)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 6 * 4, triData, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 2 * 4, 0)

        // Pass 3 Batched Sprite VAO + Stream VBO (32-byte stride: aPos, aLocal, aColor)
        GLES30.glGenVertexArrays(1, singleIntBuf, 0)
        spriteVao = singleIntBuf[0]
        GLES30.glBindVertexArray(spriteVao)

        GLES30.glGenBuffers(1, singleIntBuf, 0)
        spriteVbo = singleIntBuf[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, spriteVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, MAX_SPRITE_FLOATS * 4, null, GLES30.GL_STREAM_DRAW)
        val stride = FLOATS_PER_VERT * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 2 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, stride, 4 * 4)

        // Bind Pass 1 uniforms & samplers (uMask=1, uNoise=3)
        GLES30.glUseProgram(atmosProgram)
        aAspect = GLES30.glGetUniformLocation(atmosProgram, "uAspect")
        aTime = GLES30.glGetUniformLocation(atmosProgram, "uTime")
        aSwipe = GLES30.glGetUniformLocation(atmosProgram, "uSwipe")
        aTilt = GLES30.glGetUniformLocation(atmosProgram, "uTilt")
        aMaskXform = GLES30.glGetUniformLocation(atmosProgram, "uMaskXform")
        aSatsui = GLES30.glGetUniformLocation(atmosProgram, "uSatsui")
        aAurora = GLES30.glGetUniformLocation(atmosProgram, "uAurora")
        aAuroraTeal = GLES30.glGetUniformLocation(atmosProgram, "uAuroraTeal")
        aSmoke = GLES30.glGetUniformLocation(atmosProgram, "uSmoke")
        aMaskFx = GLES30.glGetUniformLocation(atmosProgram, "uMaskFx")
        aSurge = GLES30.glGetUniformLocation(atmosProgram, "uSurge")
        aSurgeOrigin = GLES30.glGetUniformLocation(atmosProgram, "uSurgeOrigin")
        aRaySteps = GLES30.glGetUniformLocation(atmosProgram, "uRaySteps")
        aAuroraCurtains = GLES30.glGetUniformLocation(atmosProgram, "uAuroraCurtains")
        aFastSmoke = GLES30.glGetUniformLocation(atmosProgram, "uFastSmoke")
        aRayPhasor = GLES30.glGetUniformLocation(atmosProgram, "uRayPhasor")
        aRayExpStep = GLES30.glGetUniformLocation(atmosProgram, "uRayExpStep")
        GLES30.glUniform1i(GLES30.glGetUniformLocation(atmosProgram, "uMask"), 1)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(atmosProgram, "uNoise"), 3)

        // Bind Pass 2 uniforms & samplers (0, 1, 3, 4, 5, 6)
        GLES30.glUseProgram(program)
        uAspect = GLES30.glGetUniformLocation(program, "uAspect")
        uTime = GLES30.glGetUniformLocation(program, "uTime")
        uZoom = GLES30.glGetUniformLocation(program, "uZoom")
        uSatsui = GLES30.glGetUniformLocation(program, "uSatsui")
        uAurora = GLES30.glGetUniformLocation(program, "uAurora")
        uAuroraTeal = GLES30.glGetUniformLocation(program, "uAuroraTeal")
        uSmoke = GLES30.glGetUniformLocation(program, "uSmoke")
        uMaskDarken = GLES30.glGetUniformLocation(program, "uMaskDarken")
        uEyeGlow = GLES30.glGetUniformLocation(program, "uEyeGlow")
        uSurge = GLES30.glGetUniformLocation(program, "uSurge")
        uSurgeOrigin = GLES30.glGetUniformLocation(program, "uSurgeOrigin")
        uStarPhase = GLES30.glGetUniformLocation(program, "uStarPhase")
        uAmoled = GLES30.glGetUniformLocation(program, "uAmoled")
        uSkipMaskNoise = GLES30.glGetUniformLocation(program, "uSkipMaskNoise")
        uBgXform = GLES30.glGetUniformLocation(program, "uBgXform")
        uMaskXform = GLES30.glGetUniformLocation(program, "uMaskXform")
        uFrameAux = GLES30.glGetUniformLocation(program, "uFrameAux")
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uBackdrop"), 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uMask"), 1)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uNoise"), 3)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uAtmosSky"), 4)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uAtmosSmoke"), 5)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uAtmosRay"), 6)

        // Bind Pass 3 Sprite uniforms & samplers (uBackdrop=0, uLeaf=2)
        GLES30.glUseProgram(spriteProgram)
        sBgXform = GLES30.glGetUniformLocation(spriteProgram, "uBgXform")
        sSpriteKind = GLES30.glGetUniformLocation(spriteProgram, "uSpriteKind")
        GLES30.glUniform1i(GLES30.glGetUniformLocation(spriteProgram, "uBackdrop"), 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(spriteProgram, "uLeaf"), 2)

        // Upload static source textures (units 0..3) reusing one direct buffer
        GLES30.glGenTextures(4, textures, 0)
        var scratchBuf: ByteBuffer? = null
        scratchBuf = uploadUnpremultipliedRawTexture(textures[0], 0, R.raw.dojo_backdrop_rgba, scratchBuf)
        scratchBuf = uploadUnpremultipliedRawTexture(textures[1], 1, R.raw.dojo_white_mask, scratchBuf)
        scratchBuf = uploadUnpremultipliedRawTexture(textures[2], 2, R.raw.dojo_leaf, scratchBuf)
        uploadNoiseLutTexture(textures[3], 3, scratchBuf)

        // Create Pass 1 MRT framebuffer + 3xRGBA8 attachments on units 4..6
        GLES30.glGenFramebuffers(1, singleIntBuf, 0)
        atmosFbo = singleIntBuf[0]
        GLES30.glGenTextures(3, atmosTex, 0)
        for (i in 0 until 3) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE4 + i)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atmosTex[i])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DITHER)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glBindVertexArray(vao)

        resDirty = true
        fboDirty = true
        fboAllocated = false
        qualityDirty = true
        atmosFrameCounter = 0
        lastAtmosSettings = null
        lastCompositeSettings = null
        lastFrameNs = System.nanoTime()
        initialized = true

        val glErr = GLES30.glGetError()
        if (glErr != GLES30.GL_NO_ERROR) {
            Log.w(TAG, "GLES30 error during init: 0x${glErr.toString(16)}")
        }
        val lvl = governor.currentLevel
        Log.i(
            TAG,
            "OpenGL ES 3.0 Dojo shader initialized cleanly (3-pass Potato-Proof MRT+Sprites, " +
                "renderer=${glRendererName ?: "unknown"}, tier=$gpuTier, atmosScale=${lvl.fboScale}, " +
                "raySteps=${lvl.raySteps}, curtains=${lvl.auroraCurtains}, fastSmoke=${lvl.fastSmoke}, " +
                "atmosDiv=${lvl.atmosUpdateDivisor}, dpuCap=${lvl.maxSurfaceLongEdge})"
        )
    }

    fun onResize(w: Int, h: Int) {
        val nw = w.coerceAtLeast(1)
        val nh = h.coerceAtLeast(1)
        if (nw != width || nh != height) {
            width = nw
            height = nh
            resDirty = true
            fboDirty = true
        }
        GLES30.glViewport(0, 0, width, height)
    }

    fun onTouchDown(xPx: Float, yPx: Float, touchSpaceW: Int = width, touchSpaceH: Int = height) {
        if (!xPx.isFinite() || !yPx.isFinite()) return
        val w = touchSpaceW.toFloat().coerceAtLeast(1f)
        val h = touchSpaceH.toFloat().coerceAtLeast(1f)
        val aspect = w / h
        val ax = ((xPx / w) - 0.5f) * aspect
        val ay = (1.0f - (yPx / h)) - 0.5f
        sim.triggerSurge(ax, ay)
    }

    fun onUnlockFlare() {
        sim.triggerUnlockFlare()
    }

    /**
     * Feeds real-time frame timing into the closed-loop adaptive governor.
     * Returns true when quality level changed so WallpaperService can also adjust DPU surface scaling.
     */
    fun recordFrameTiming(workMs: Float, actualIntervalMs: Float, targetFps: Int): Boolean {
        if (governor.recordFrame(workMs, actualIntervalMs, targetFps)) {
            fboDirty = true
            qualityDirty = true
            val lvl = governor.currentLevel
            Log.i(
                TAG,
                "Adaptive quality adjusted: level=${lvl.index} atmosScale=${lvl.fboScale} " +
                    "raySteps=${lvl.raySteps} curtains=${lvl.auroraCurtains} fastSmoke=${lvl.fastSmoke} " +
                    "atmosDiv=${lvl.atmosUpdateDivisor} dpuCap=${lvl.maxSurfaceLongEdge} " +
                    "(workMs=${"%.1f".format(workMs)} targetFps=$targetFps)"
            )
            return true
        }
        return false
    }

    fun resetGovernorCounters() {
        governor.resetCounters()
    }

    internal fun setTierForBenchmark(tier: GpuPerformanceTier) {
        gpuTier = tier
        governor.configureForTier(tier)
        fboDirty = true
        qualityDirty = true
        atmosFrameCounter = 0
    }

    fun drawFrame() {
        if (!initialized || program == 0 || atmosProgram == 0 || spriteProgram == 0) return

        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else (nowNs - lastFrameNs) / 1_000_000_000f
        lastFrameNs = nowNs

        val cfg = settings
        sim.step(dt, cfg.gyroParallax)

        val level = governor.currentLevel
        val mustRunAtmos = fboDirty || resDirty || qualityDirty ||
            (cfg !== lastAtmosSettings) ||
            sim.surge > 0.70f ||
            level.atmosUpdateDivisor <= 1 ||
            (atmosFrameCounter % level.atmosUpdateDivisor) == 0
        atmosFrameCounter++

        if (fboDirty) {
            ensureAtmosFbo()
            fboDirty = false
        }

        val aspect = width.toFloat() / height.coerceAtLeast(1).toFloat()
        val pStrength = cfg.parallaxStrength
        val tiltX = sim.tiltCurX * pStrength
        val tiltY = sim.tiltCurY * pStrength
        val simTime = sim.simTime

        // CPU-hoisted transforms shared by Pass 1, Pass 2, and Pass 3 (zero per-pixel divisions)
        computeBgTransform(simTime, aspect, sim.swipeCur, sim.zoomCur, tiltX, tiltY, bgXformBuf)
        computeMaskTransform(aspect, cfg.maskScale, cfg.maskY, sim.zoomCur, tiltX, tiltY, maskXformBuf)

        val needQualityUpload = qualityDirty
        val needResUpload = resDirty

        // ── PASS 1: Adaptive Half-Res Volumetric Atmosphere MRT FBO (amortized on Potato tiers) ──
        if (mustRunAtmos) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, atmosFbo)
            GLES30.glViewport(0, 0, atmosWidth, atmosHeight)
            GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 3, ATMOS_ATTACHMENTS, 0)
            GLES30.glUseProgram(atmosProgram)
            GLES30.glBindVertexArray(vao)

            if (needResUpload) {
                GLES30.glUniform1f(aAspect, aspect)
            }
            if (needQualityUpload) {
                val steps = level.raySteps
                val d1 = 3.2 / steps.toDouble()
                val d2 = 4.7 / steps.toDouble()
                GLES30.glUniform1i(aRaySteps, steps)
                GLES30.glUniform1i(aAuroraCurtains, level.auroraCurtains)
                GLES30.glUniform1i(aFastSmoke, if (level.fastSmoke) 1 else 0)
                GLES30.glUniform4f(
                    aRayPhasor,
                    cos(d1).toFloat(),
                    sin(d1).toFloat(),
                    cos(d2).toFloat(),
                    sin(d2).toFloat()
                )
                GLES30.glUniform1f(aRayExpStep, exp(-2.85 / steps.toDouble()).toFloat())
            }
            if (cfg !== lastAtmosSettings) {
                GLES30.glUniform1f(aSatsui, cfg.satsui)
                GLES30.glUniform1f(aAurora, cfg.aurora)
                GLES30.glUniform1f(aAuroraTeal, cfg.auroraTeal)
                GLES30.glUniform1f(aSmoke, cfg.smoke)
                GLES30.glUniform1f(aMaskFx, cfg.rayReach)
                lastAtmosSettings = cfg
            }
            GLES30.glUniform1f(aTime, simTime)
            GLES30.glUniform1f(aSwipe, sim.swipeCur)
            GLES30.glUniform2f(aTilt, tiltX, tiltY)
            GLES30.glUniform4f(aMaskXform, maskXformBuf[0], maskXformBuf[1], maskXformBuf[2], maskXformBuf[3])
            GLES30.glUniform1f(aSurge, sim.surge)
            GLES30.glUniform2f(aSurgeOrigin, sim.surgeOriginX, sim.surgeOriginY)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }

        // ── PASS 2: Zero-Loop Native / DPU-Scaled Composite ──
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)
        GLES30.glBindVertexArray(vao)

        if (needResUpload) {
            GLES30.glUniform1f(uAspect, aspect)
            resDirty = false
        }
        if (needQualityUpload) {
            GLES30.glUniform1i(uSkipMaskNoise, if (level.skipMaskBodyNoise) 1 else 0)
            qualityDirty = false
        }
        if (cfg !== lastCompositeSettings) {
            GLES30.glUniform1f(uSatsui, cfg.satsui)
            GLES30.glUniform1f(uAurora, cfg.aurora)
            GLES30.glUniform1f(uAuroraTeal, cfg.auroraTeal)
            GLES30.glUniform1f(uSmoke, cfg.smoke)
            GLES30.glUniform1f(uMaskDarken, cfg.maskCrispness)
            GLES30.glUniform1f(uEyeGlow, cfg.eyeGlow)
            GLES30.glUniform1f(uAmoled, cfg.amoled)
            lastCompositeSettings = cfg
        }

        val td = simTime.toDouble()
        val valleyPulse = (0.75 + 0.25 * sin(td * 0.55)).toFloat()
        val eyePulse = (0.90 + 0.10 * sin(td * 1.8)).toFloat()
        val grainPhase = ((td - floor(td)) * 0.61803399).toFloat()

        GLES30.glUniform4f(uBgXform, bgXformBuf[0], bgXformBuf[1], bgXformBuf[2], bgXformBuf[3])
        GLES30.glUniform4f(uMaskXform, maskXformBuf[0], maskXformBuf[1], maskXformBuf[2], maskXformBuf[3])
        GLES30.glUniform3f(uFrameAux, valleyPulse, eyePulse, grainPhase)
        GLES30.glUniform1f(uTime, simTime)
        GLES30.glUniform1f(uZoom, sim.zoomCur)
        GLES30.glUniform1f(uSurge, sim.surge)
        GLES30.glUniform2f(uSurgeOrigin, sim.surgeOriginX, sim.surgeOriginY)
        GLES30.glUniform1f(uStarPhase, sim.starPhase)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // ── PASS 3: Batched Hardware Particle Quads (Stars + Embers + Leaves; < 3.5% screen area) ──
        drawSpritePass(simTime, aspect, cfg, level.starCount, sim.swipeCur, sim.surge, tiltX, tiltY)
    }

    private fun drawSpritePass(
        t: Float,
        aspect: Float,
        cfg: WallpaperSettings,
        starCount: Int,
        swipe: Float,
        surge: Float,
        tiltX: Float,
        tiltY: Float
    ) {
        var fIdx = 0
        val safeAspect = aspect.coerceAtLeast(0.1f)
        val invAspect = 1.0f / safeAspect

        // 1. Twinkling sky star quads (additive)
        val starStartVert = 0
        val count = starCount.coerceIn(0, MAX_STARS)
        val shiftX = swipe * 0.08f + tiltX * 0.016f
        val shiftY = -tiltY * 0.010f
        for (i in 0 until count) {
            var sx = starBaseX[i] - shiftX
            sx -= floor(sx.toDouble()).toFloat()
            val sy = starBaseY[i] - shiftY
            if (sy < 0.31f || sy > 1.01f) continue
            val skyFade = smoothstep(0.32f, 0.62f, sy)
            val twinkle = 0.45f + 0.55f * sin((t * starSpeed[i] + starPhase[i]).toDouble()).toFloat()
            val alpha = twinkle * starBright[i] * skyFade * 0.65f
            if (alpha < 0.02f) continue

            val halfH = 0.0028f * (0.75f + 0.50f * starBright[i])
            val halfW = halfH * invAspect
            val cx = sx * 2f - 1f
            val cy = sy * 2f - 1f
            fIdx = emitQuad(
                fIdx,
                cx - halfW, cy - halfH, -1f, -1f,
                cx + halfW, cy - halfH, 1f, -1f,
                cx + halfW, cy + halfH, 1f, 1f,
                cx - halfW, cy + halfH, -1f, 1f,
                0.88f, 0.80f, 1.0f, alpha
            )
        }
        val starVerts = fIdx / FLOATS_PER_VERT

        // 2. Rising Satsui ember quads (additive, skipped completely when uShowEmbers == false)
        val emberStartVert = starVerts
        if (cfg.showEmbers) {
            val td = t.toDouble()
            val sd = surge.toDouble()
            val boost = 0.45f + cfg.satsui * 0.65f
            for (i in 0 until EMBER_COUNT) {
                val seed = emberSeed[i].toDouble()
                val speed = 0.085 + seed * 0.13 + sd * 0.06
                val rawLife = td * speed + emberPhase[i].toDouble()
                val life = rawLife - floor(rawLife)
                val y = (-0.52 + life * 1.12).toFloat()
                val x = (emberXBase[i].toDouble() + sin(td * (1.1 + seed * 1.8) + i * 2.1) * 0.055).toFloat()
                val size = (0.0055 + (0.0020 - 0.0055) * life).toFloat()
                val alpha = (sin(life * PI) * (0.45 + 0.55 * seed)).toFloat() * boost
                if (alpha < 0.015f) continue

                val radY = (size * 5.2f).coerceAtMost(0.055f)
                val radX = radY * invAspect
                val cx = ((x - tiltX * 0.04f) * invAspect) * 2f
                val cy = (y + tiltY * 0.02f) * 2f
                val isRed = (i % 3) < 2
                val cr = if (isRed) 1.0f else 0.76f
                val cg = if (isRed) 0.26f else 0.45f
                val cb = if (isRed) 0.24f else 1.0f
                fIdx = emitQuad(
                    fIdx,
                    cx - radX * 2f, cy - radY * 2f, -1f, -1f,
                    cx + radX * 2f, cy - radY * 2f, 1f, -1f,
                    cx + radX * 2f, cy + radY * 2f, 1f, 1f,
                    cx - radX * 2f, cy + radY * 2f, -1f, 1f,
                    cr, cg, cb, alpha
                )
            }
        }
        val emberVerts = (fIdx / FLOATS_PER_VERT) - emberStartVert

        // 3. Drifting dark leaf quads (alpha blend, rotated in vertex coords -> zero fragment trig)
        val leafStartVert = fIdx / FLOATS_PER_VERT
        if (cfg.showLeaves) {
            val td = t.toDouble()
            for (i in 0 until LEAF_COUNT) {
                val s1 = leafSeed1[i].toDouble()
                val s2 = leafSeed2[i].toDouble()
                val dur = 16.0 + s1 * 18.0
                val rawProg = td / dur + s2
                val prog = rawProg - floor(rawProg)
                val cxUv = (-0.15 + 1.30 * prog).toFloat() - tiltX * 0.055f
                val rawY = 0.18 + s1 * 0.72 - prog * 0.28
                val cyUv = ((rawY - floor(rawY)) + sin(td * 0.7 + i * 1.9) * 0.04).toFloat() + tiltY * 0.028f
                val sz = (0.032 + (0.068 - 0.032) * s1).toFloat()
                val alpha = (sin(prog * PI) * (0.28 + 0.35 * s2)).toFloat()
                if (alpha < 0.01f) continue

                val dir = if ((i and 1) == 0) 1.0 else -1.0
                val ang = -(td * (0.35 + s2 * 0.5) * dir + i)
                val ca = cos(ang).toFloat()
                val sa = sin(ang).toFloat()
                val hs = sz * 0.5f
                val ux = ca * hs
                val uy = sa * hs * safeAspect
                val vx = -sa * hs
                val vy = ca * hs * safeAspect

                val cxNdc = cxUv * 2f - 1f
                val cyNdc = cyUv * 2f - 1f
                val dxU = ux * 2f
                val dyU = uy * 2f
                val dxV = vx * 2f
                val dyV = vy * 2f
                fIdx = emitQuad(
                    fIdx,
                    cxNdc - dxU - dxV, cyNdc - dyU - dyV, 0f, 0f,
                    cxNdc + dxU - dxV, cyNdc + dyU - dyV, 1f, 0f,
                    cxNdc + dxU + dxV, cyNdc + dyU + dyV, 1f, 1f,
                    cxNdc - dxU + dxV, cyNdc - dyU + dyV, 0f, 1f,
                    0.04f, 0.015f, 0.08f, alpha
                )
            }
        }
        val leafVerts = (fIdx / FLOATS_PER_VERT) - leafStartVert
        if (fIdx == 0) return

        // Orphan VBO + upload used slice in a single zero-stall transfer
        spriteDirectBuf.clear()
        spriteDirectBuf.put(spriteFloats, 0, fIdx)
        spriteDirectBuf.flip()

        GLES30.glUseProgram(spriteProgram)
        GLES30.glUniform4f(sBgXform, bgXformBuf[0], bgXformBuf[1], bgXformBuf[2], bgXformBuf[3])
        GLES30.glBindVertexArray(spriteVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, spriteVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, MAX_SPRITE_FLOATS * 4, null, GLES30.GL_STREAM_DRAW)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, fIdx * 4, spriteDirectBuf)

        GLES30.glEnable(GLES30.GL_BLEND)
        if (starVerts > 0 || emberVerts > 0) {
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
            if (starVerts > 0) {
                GLES30.glUniform1i(sSpriteKind, 0)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, starStartVert, starVerts)
            }
            if (emberVerts > 0) {
                GLES30.glUniform1i(sSpriteKind, 2)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, emberStartVert, emberVerts)
            }
        }
        if (leafVerts > 0) {
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glUniform1i(sSpriteKind, 1)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, leafStartVert, leafVerts)
        }
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(vao)
    }

    private fun emitQuad(
        start: Int,
        x0: Float, y0: Float, u0: Float, v0: Float,
        x1: Float, y1: Float, u1: Float, v1: Float,
        x2: Float, y2: Float, u2: Float, v2: Float,
        x3: Float, y3: Float, u3: Float, v3: Float,
        r: Float, g: Float, b: Float, a: Float
    ): Int {
        var i = start
        val buf = spriteFloats
        // Triangle 1: 0, 1, 2
        buf[i++] = x0; buf[i++] = y0; buf[i++] = u0; buf[i++] = v0; buf[i++] = r; buf[i++] = g; buf[i++] = b; buf[i++] = a
        buf[i++] = x1; buf[i++] = y1; buf[i++] = u1; buf[i++] = v1; buf[i++] = r; buf[i++] = g; buf[i++] = b; buf[i++] = a
        buf[i++] = x2; buf[i++] = y2; buf[i++] = u2; buf[i++] = v2; buf[i++] = r; buf[i++] = g; buf[i++] = b; buf[i++] = a
        // Triangle 2: 0, 2, 3
        buf[i++] = x0; buf[i++] = y0; buf[i++] = u0; buf[i++] = v0; buf[i++] = r; buf[i++] = g; buf[i++] = b; buf[i++] = a
        buf[i++] = x2; buf[i++] = y2; buf[i++] = u2; buf[i++] = v2; buf[i++] = r; buf[i++] = g; buf[i++] = b; buf[i++] = a
        buf[i++] = x3; buf[i++] = y3; buf[i++] = u3; buf[i++] = v3; buf[i++] = r; buf[i++] = g; buf[i++] = b; buf[i++] = a
        return i
    }

    private fun computeBgTransform(
        t: Float,
        aspect: Float,
        swipe: Float,
        zoom: Float,
        tiltX: Float,
        tiltY: Float,
        out: FloatArray
    ) {
        val td = t.toDouble()
        val bgAspect = 1.5
        val zoomPush = 1.0 + zoom * 0.065
        val breathe = (1.0 + 0.5 * (sin(td * 0.28559933) + 1.0) * 0.022) * zoomPush
        val swayX = sin(td * 0.22439948 + 0.3) * 0.008
        val swayY = sin(td * 0.33069396 + 1.2) * 0.004

        val viewSpanX = (aspect / bgAspect * 1.42).coerceIn(0.38, 0.96)
        val viewSpanY = ((viewSpanX * bgAspect) / aspect.toDouble().coerceAtLeast(0.25) * 0.66).coerceIn(0.58, 0.94)
        val maxPan = (1.0 - viewSpanX - 0.02).coerceAtLeast(0.02)
        val panX = 0.02 + (maxPan - 0.02) * swipe

        out[0] = (viewSpanX / breathe).toFloat()
        out[1] = (panX + (0.5 - 0.5 / breathe) * viewSpanX + swayX + tiltX * 0.028).toFloat()
        out[2] = (-viewSpanY / breathe).toFloat()
        out[3] = (0.5 + 0.5 * viewSpanY / breathe - swayY + tiltY * 0.018).toFloat()
    }

    private fun ensureAtmosFbo() {
        val (targetW, targetH) = AdaptivePerfGovernor.computeFboSize(width, height, governor.currentLevel)
        if (fboAllocated && targetW == atmosWidth && targetH == atmosHeight && atmosFbo != 0 && atmosTex[0] != 0) {
            return
        }
        atmosWidth = targetW
        atmosHeight = targetH

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, atmosFbo)
        for (i in 0 until 3) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE4 + i)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atmosTex[i])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA8,
                atmosWidth,
                atmosHeight,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                null
            )
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0 + i,
                GLES30.GL_TEXTURE_2D,
                atmosTex[i],
                0
            )
        }
        GLES30.glDrawBuffers(3, ATMOS_ATTACHMENTS, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "Atmospheric MRT FBO incomplete: 0x${status.toString(16)} (${atmosWidth}x${atmosHeight})")
        } else {
            fboAllocated = true
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    fun resetClock() {
        lastFrameNs = System.nanoTime()
    }

    fun release() {
        initialized = false
        fboAllocated = false
        if (atmosProgram != 0) {
            GLES30.glDeleteProgram(atmosProgram)
            atmosProgram = 0
        }
        if (program != 0) {
            GLES30.glDeleteProgram(program)
            program = 0
        }
        if (spriteProgram != 0) {
            GLES30.glDeleteProgram(spriteProgram)
            spriteProgram = 0
        }
        if (atmosFbo != 0) {
            singleIntBuf[0] = atmosFbo
            GLES30.glDeleteFramebuffers(1, singleIntBuf, 0)
            atmosFbo = 0
        }
        if (atmosTex[0] != 0) {
            GLES30.glDeleteTextures(atmosTex.size, atmosTex, 0)
            atmosTex.fill(0)
        }
        if (vao != 0) {
            singleIntBuf[0] = vao
            GLES30.glDeleteVertexArrays(1, singleIntBuf, 0)
            vao = 0
        }
        if (vbo != 0) {
            singleIntBuf[0] = vbo
            GLES30.glDeleteBuffers(1, singleIntBuf, 0)
            vbo = 0
        }
        if (spriteVao != 0) {
            singleIntBuf[0] = spriteVao
            GLES30.glDeleteVertexArrays(1, singleIntBuf, 0)
            spriteVao = 0
        }
        if (spriteVbo != 0) {
            singleIntBuf[0] = spriteVbo
            GLES30.glDeleteBuffers(1, singleIntBuf, 0)
            spriteVbo = 0
        }
        if (textures[0] != 0) {
            GLES30.glDeleteTextures(textures.size, textures, 0)
            textures.fill(0)
        }
    }

    private fun linkProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, singleIntBuf, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (singleIntBuf[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            throw RuntimeException("GLSL link failed: $log")
        }
        return prog
    }

    private fun readRawText(resId: Int): String =
        context.resources.openRawResource(resId).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun compileShader(type: Int, src: String): Int {
        val sh = GLES30.glCreateShader(type)
        GLES30.glShaderSource(sh, src)
        GLES30.glCompileShader(sh)
        GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, singleIntBuf, 0)
        if (singleIntBuf[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(sh)
            GLES30.glDeleteShader(sh)
            throw RuntimeException("GLSL compile error (type=$type): $log")
        }
        return sh
    }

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
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        } finally {
            bmp.recycle()
        }
        return buf
    }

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

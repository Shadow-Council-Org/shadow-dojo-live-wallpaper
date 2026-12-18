package com.shadowcouncildojo.livewallpaper

import android.content.Context
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Captures 100% authentic, borderless, zero-UI OpenGL ES 3.0 renders for Google Play Store
 * screenshots (4 phone presets @ 1080x2400 + tablet @ 1920x1200) and the clean wallpaper
 * picker thumbnail (540x960) directly from DojoShaderRenderer.
 */
class DojoStoreCaptureTest {

    @Test
    fun captureCleanPlayStoreScreenshotsAndThumbnail() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val outDir = File(ctx.filesDir, "store_captures").apply { mkdirs() }

        // 1. Phone 1080x1920 (9:16, strictly <= 2:1 Google Play Console aspect ratio limit)
        captureSet(
            ctx = ctx,
            w = 1080,
            h = 1920,
            jobs = listOf(
                Triple("01_dojo_default.png", WallpaperSettings.PRESET_BALANCED, false),
                Triple("03_satsui_no_hadou.png", WallpaperSettings.PRESET_SHUN_GOKU_SATSU, true),
                Triple("04_aurora_sanctuary.png", WallpaperSettings.PRESET_AURORA_SANCTUARY, false),
                Triple("05_amoled_stealth.png", WallpaperSettings.PRESET_AMOLED_STEALTH, false)
            ),
            outDir = outDir
        )

        // 2. Clean borderless 540x960 thumbnail for Android Wallpaper Picker (res/drawable-nodpi/wallpaper_thumb.webp)
        captureSet(
            ctx = ctx,
            w = 540,
            h = 960,
            jobs = listOf(Triple("wallpaper_thumb_clean.png", WallpaperSettings.PRESET_BALANCED, false)),
            outDir = outDir
        )

        // 3. 10-inch Tablet 1920x1200 landscape showcase for Play Store large-screen listing
        captureSet(
            ctx = ctx,
            w = 1920,
            h = 1200,
            jobs = listOf(Triple("06_tablet_landscape.png", WallpaperSettings.PRESET_BALANCED, false)),
            outDir = outDir
        )
    }

    private fun captureSet(
        ctx: Context,
        w: Int,
        h: Int,
        jobs: List<Triple<String, WallpaperSettings, Boolean>>,
        outDir: File
    ) {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        assertTrue(display != EGL14.EGL_NO_DISPLAY)
        val ver = IntArray(2)
        assertTrue(EGL14.eglInitialize(display, ver, 0, ver, 1))
        val cfg = chooseCfg(display, EGLExt.EGL_OPENGL_ES3_BIT_KHR) ?: chooseCfg(display, EGL14.EGL_OPENGL_ES2_BIT)
        assertNotNull(cfg)
        val eglCtx = EGL14.eglCreateContext(display, cfg!!, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        assertTrue(eglCtx != EGL14.EGL_NO_CONTEXT)
        val surf = EGL14.eglCreatePbufferSurface(display, cfg, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
        assertTrue(surf != EGL14.EGL_NO_SURFACE)
        assertTrue(EGL14.eglMakeCurrent(display, surf, surf, eglCtx))

        val renderer = DojoShaderRenderer(ctx)
        try {
            renderer.onGlCreated()
            renderer.setTierForBenchmark(GpuPerformanceTier.FLAGSHIP)
            renderer.onResize(w, h)
            val rgbaBuf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            val rowBytes = w * 4
            val tmpRow = ByteArray(rowBytes)

            for ((filename, preset, triggerTap) in jobs) {
                renderer.settings = preset
                renderer.sim.setSwipe(0.5f)
                renderer.sim.setZoom(0f)
                renderer.sim.setTiltTarget(0f, 0f)
                renderer.resetClock()
                // Advance cleanly so aurora, smoke, leaves, and embers settle into rich mid-motion state
                for (f in 0 until 24) {
                    if (triggerTap && f == 18) renderer.onTouchDown(w * 0.5f, h * 0.44f)
                    renderer.sim.step(0.033f, false)
                    renderer.drawFrame()
                }
                GLES30.glFinish()
                rgbaBuf.clear()
                GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, rgbaBuf)
                rgbaBuf.rewind()
                val raw = ByteArray(w * h * 4)
                rgbaBuf.get(raw)
                // Flip GL bottom-up buffer vertically into top-down Android Bitmap
                for (y in 0 until h / 2) {
                    val topOff = y * rowBytes
                    val botOff = (h - 1 - y) * rowBytes
                    System.arraycopy(raw, topOff, tmpRow, 0, rowBytes)
                    System.arraycopy(raw, botOff, raw, topOff, rowBytes)
                    System.arraycopy(tmpRow, 0, raw, botOff, rowBytes)
                }
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(raw))
                val outFile = File(outDir, filename)
                FileOutputStream(outFile).use { fos ->
                    assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, fos))
                }
                bmp.recycle()
                assertTrue("Captured $filename must be > 50 KB", outFile.length() > 50_000L)
            }
        } finally {
            renderer.release()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surf)
            EGL14.eglDestroyContext(display, eglCtx)
            EGL14.eglTerminate(display)
        }
    }

    private fun chooseCfg(display: EGLDisplay, bit: Int): EGLConfig? {
        val attribs = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 0, EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_RENDERABLE_TYPE, bit, EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        return if (EGL14.eglChooseConfig(display, attribs, 0, cfgs, 0, 1, num, 0) && num[0] > 0) cfgs[0] else null
    }
}

package com.shadowcouncildojo.livewallpaper

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DojoShaderContractTest {

    private fun readRaw(name: String): String {
        val candidates = listOf(
            File("src/main/res/raw/$name"),
            File("app/src/main/res/raw/$name")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate shader file $name from cwd=${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun shadersDeclareGlslEs300AndRequiredUniforms() {
        val vert = readRaw("dojo_vert.glsl")
        val frag = readRaw("dojo_frag.glsl")

        assertTrue(vert.trimStart().startsWith("#version 300 es"))
        assertTrue(frag.trimStart().startsWith("#version 300 es"))

        val requiredUniforms = listOf(
            "uRes", "uTime", "uSwipe", "uTilt",
            "uSatsui", "uAurora", "uAuroraTeal", "uSmoke",
            "uMaskScale", "uMaskY", "uMaskDarken", "uMaskFx", "uEyeGlow",
            "uSurge", "uSurgeOrigin", "uStarPhase",
            "uShowLeaves", "uShowEmbers", "uAmoled",
            "uBackdrop", "uMask", "uLeaf", "uNoise"
        )
        for (u in requiredUniforms) {
            assertTrue("Missing uniform $u in dojo_frag.glsl", Regex("uniform\\s+\\w+\\s+$u\\b").containsMatchIn(frag))
        }
    }

    @Test
    fun fragmentShaderPreventsKnownVisualRegressions() {
        val frag = readRaw("dojo_frag.glsl")
        // No atan() branch-cut artifacts
        assertFalse("atan() branch cut must not appear in dojo_frag.glsl", frag.contains("atan("))
        // No removed side mouth smoke textures
        assertFalse(frag.contains("uSmokeL"))
        assertFalse(frag.contains("uSmokeR"))
        // No rectangular sky clipping box
        assertFalse(frag.contains("inMaskBounds"))
        // Mask has zero idle uTime bobbing when still, and subtle gyro parallax when phone tilts
        assertTrue(frag.contains("vec2 maskCenterUv = vec2(0.5 - uTilt.x * 0.018, 1.0 - uMaskY + uTilt.y * 0.014);"))
        // Smoke stays cleanly behind black bottom silhouettes
        assertTrue(frag.contains("openBehindSil"))
    }

    @Test
    fun fragmentShaderPreservesCriticalPerformanceGuards() {
        val frag = readRaw("dojo_frag.glsl")
        // Satsui FBM must never run when default uSatsui == 0
        assertTrue("Missing uSatsui early-out guard", frag.contains("if (uSatsui > 0.005)"))
        // Smoke FBM must early-out on black foreground silhouettes & upper sky
        assertTrue("Missing openBehindSil early-out guard", frag.contains("openBehindSil > 0.002"))
        // Hardware-bilinear RG8 noise LUT must back vnoise/vnoise2
        assertTrue("Missing hardware-bilinear uNoise LUT lookup", frag.contains("textureLod(uNoise,"))
        // Aurora mask ray march must exit early when sy >= 1.0 and must not invoke vnoise inside the ray loop
        assertTrue("Missing early-break on sy >= 1.0 in ray march", frag.contains("if (sy >= 1.0) break;"))
        // Leaf AABB cull must reject off-leaf pixels before cos/sin/texture
        assertTrue("Missing leaf AABB reject", frag.contains("if (abs(rel.x) > sz * 0.75 || abs(rel.y) > sz * 0.75) continue;"))
    }
}

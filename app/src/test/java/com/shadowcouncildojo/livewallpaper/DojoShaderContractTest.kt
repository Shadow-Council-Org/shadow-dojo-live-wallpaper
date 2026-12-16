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
            "uBackdrop", "uMask", "uLeaf"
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
}

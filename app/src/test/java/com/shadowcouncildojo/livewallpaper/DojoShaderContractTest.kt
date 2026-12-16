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
        assertTrue("Vertex shader must use explicit aPos attribute (SwiftShader/ANGLE/PowerVR compatibility)", vert.contains("layout(location = 0) in vec2 aPos"))
        assertTrue(frag.trimStart().startsWith("#version 300 es"))

        val requiredUniforms = listOf(
            "uRes", "uTime", "uSwipe", "uZoom", "uTilt",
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
        // Aurora mask ray march must jump past empty sky (iStart) and exit early when sy >= 1.0
        assertTrue("Missing iStart ray-march jump", frag.contains("int iStart ="))
        assertTrue("Missing early-break on sy >= 1.0 in ray march", frag.contains("if (sy >= 1.0) break;"))
        // Aurora curtain loop must pre-reject pixels analytically below curtain band
        assertTrue("Missing aurora pre-reject guard", frag.contains("if (p.y < baseH - 0.24) continue;"))
        // Leaf AABB cull must reject off-leaf pixels before cos/sin/texture
        assertTrue("Missing leaf AABB reject", frag.contains("if (abs(rel.x) > sz * 0.75 || abs(rel.y) > sz * 0.75) continue;"))
    }

    @Test
    fun manifestAndBuildEnforceSecurityAndZeroRuntimeDependencyInvariants() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        val gradle = listOf(File("build.gradle.kts"), File("app/build.gradle.kts"))
            .first { it.exists() && it.readText().contains("applicationId") }.readText(Charsets.UTF_8)

        // Zero dangerous or normal permissions requested
        assertFalse("App must not declare any <uses-permission>", manifest.contains("<uses-permission"))
        // Hardened Android manifest flags (OWASP MASVS)
        assertTrue("allowBackup must be false", manifest.contains("android:allowBackup=\"false\""))
        assertTrue("Android 12+ dataExtractionRules must be wired", manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        assertTrue("usesCleartextTraffic must be false", manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue("WallpaperService must require BIND_WALLPAPER", manifest.contains("android:permission=\"android.permission.BIND_WALLPAPER\""))
        assertTrue("WallpaperService must support Direct Boot", manifest.contains("android:directBootAware=\"true\""))
        assertFalse("MainActivity must not lock portrait on Android 16+ large screens", manifest.contains("screenOrientation=\"portrait\""))
        // Android 13+ adaptive + monochrome Material You icon exists in minSdk-26 clean mipmap-anydpi
        val adaptiveIcon = listOf(File("src/main/res/mipmap-anydpi/ic_launcher.xml"), File("app/src/main/res/mipmap-anydpi/ic_launcher.xml"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Adaptive icon must include monochrome layer for Material You", adaptiveIcon.contains("<monochrome"))
        assertTrue(
            "Wallpaper thumb must live in drawable-nodpi (no density scaling artifacts)",
            File("src/main/res/drawable-nodpi/wallpaper_thumb.webp").isFile ||
                File("app/src/main/res/drawable-nodpi/wallpaper_thumb.webp").isFile
        )
        // Google Play 2026 targetSdk >= 36 & strict zero-warning lint enforcement
        assertTrue("targetSdk must be >= 36 for Google Play production", Regex("""targetSdk\s*=\s*(3[6-9]|[4-9]\d)""").containsMatchIn(gradle))
        assertTrue("Lint must enforce warningsAsErrors = true", gradle.contains("warningsAsErrors = true"))
        // Choreographer VSync + EGL_CONTEXT_LOST auto-recovery + thermal listener + onZoomChanged present
        val svc = listOf(
            File("src/main/java/com/shadowcouncildojo/livewallpaper/DojoWallpaperService.kt"),
            File("app/src/main/java/com/shadowcouncildojo/livewallpaper/DojoWallpaperService.kt")
        ).first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Service must drive frames via Choreographer", svc.contains("Choreographer.getInstance()"))
        assertTrue("Service must auto-recover on EGL_CONTEXT_LOST", svc.contains("scheduleRecovery()"))
        assertTrue("Service must override onZoomChanged", svc.contains("override fun onZoomChanged("))
        assertTrue("Service must listen to thermal status", svc.contains("OnThermalStatusChangedListener"))
        assertTrue("Service must call notifyColorsChanged", svc.contains("notifyColorsChanged()"))
        // Android 12+ D2D exclusion file exists and blocks device-transfer
        val rules = listOf(File("src/main/res/xml/data_extraction_rules.xml"), File("app/src/main/res/xml/data_extraction_rules.xml"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("D2D transfer exclusion missing", rules.contains("<device-transfer>") && rules.contains("<exclude domain=\"root\" path=\".\" />"))
        // Tapjacking mitigation on Settings root view
        val mainAct = listOf(
            File("src/main/java/com/shadowcouncildojo/livewallpaper/MainActivity.kt"),
            File("app/src/main/java/com/shadowcouncildojo/livewallpaper/MainActivity.kt")
        ).first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Tapjacking filterTouchesWhenObscured must be enabled", mainAct.contains("filterTouchesWhenObscured = true"))
        // Gradle wrapper SHA-256 pinning & CI supply-chain hardening
        val wrapperProps = listOf(File("../gradle/wrapper/gradle-wrapper.properties"), File("gradle/wrapper/gradle-wrapper.properties"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Gradle distributionSha256Sum must be pinned", Regex("""distributionSha256Sum=[0-9a-f]{64}""").containsMatchIn(wrapperProps))
        val ci = listOf(File("../.github/workflows/android-ci.yml"), File(".github/workflows/android-ci.yml"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("CI must enforce top-level empty permissions", ci.contains("permissions: {}"))
        assertTrue("CI must disable checkout credential persistence", ci.contains("persist-credentials: false"))
        assertTrue("CI must validate Gradle wrapper JAR", ci.contains("gradle/actions/wrapper-validation@"))
        // Zero third-party runtime dependencies + hardened APK packaging
        assertFalse("Zero third-party implementation() runtime deps allowed", Regex("""\bimplementation\s*\(""").containsMatchIn(gradle))
        assertTrue("Legacy v1 JAR signing must stay disabled for minSdk 26+", gradle.contains("enableV1Signing = false"))
        assertTrue("Play dependenciesInfo block must be excluded", gradle.contains("includeInApk = false"))
        assertTrue("VCS metadata leak must be disabled", gradle.contains("vcsInfo"))
    }
}
